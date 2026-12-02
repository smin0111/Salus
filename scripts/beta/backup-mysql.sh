#!/usr/bin/env bash
# 베타(prod compose) MySQL을 덤프해 압축·암호화해 저장하고, 보관 기간이 지난 백업을 지웁니다.
# 사용법: scripts/beta/backup-mysql.sh
#   BACKUP_DIR               저장 위치(기본 ~/salus-backups). 저장소 밖에 둡니다.
#   BACKUP_RETENTION_DAYS    보관 일수(기본 14). 처리방침의 백업 보관 기간과 같게 맞춥니다.
#   BACKUP_KEY_FILE          암호화 키 파일(필수). 백업에는 건강정보가 있어 암호화 없이 저장하지 않습니다.
#                            예: openssl rand -base64 48 > ~/.salus-backup.key && chmod 600 ~/.salus-backup.key
#   MYSQL_CONTAINER          덤프할 컨테이너(기본 salus-beta-mysql-1)
# 복구: scripts/beta/restore-mysql-check.sh <백업 파일>  (임시 컨테이너에 복구해 확인)
# 비밀번호는 컨테이너 안의 환경변수로만 쓰고 화면이나 파일에 남기지 않습니다.
set -euo pipefail
source "$(dirname -- "${BASH_SOURCE[0]}")/docker-deadline.sh"

BACKUP_DIR="${BACKUP_DIR:-$HOME/salus-backups}"
BACKUP_RETENTION_DAYS="${BACKUP_RETENTION_DAYS:-14}"
MYSQL_CONTAINER="${MYSQL_CONTAINER:-salus-beta-mysql-1}"
BACKUP_KEY_FILE="${BACKUP_KEY_FILE:-}"

fail() { echo "[중단] $*" >&2; exit 1; }

[ -n "$BACKUP_KEY_FILE" ] && [ -f "$BACKUP_KEY_FILE" ] || fail "BACKUP_KEY_FILE(암호화 키 파일)을 지정하세요."
# 맥(BSD stat)과 리눅스(GNU stat)의 권한 조회 옵션이 다릅니다. GNU stat -f는 파일 시스템 정보를 출력한 뒤 실패해
# 두 결과를 이어 붙이면 600과 같지 않으므로, 운영체제별로 한 명령만 씁니다.
if [ "$(uname -s)" = "Darwin" ]; then
    KEY_MODE="$(stat -f '%Lp' "$BACKUP_KEY_FILE")"
else
    KEY_MODE="$(stat -c '%a' "$BACKUP_KEY_FILE")"
fi
[ "$KEY_MODE" = "600" ] \
    || fail "키 파일 권한은 600이어야 합니다: chmod 600 $BACKUP_KEY_FILE"
[[ "$BACKUP_RETENTION_DAYS" =~ ^[0-9]+$ ]] && [ "$BACKUP_RETENTION_DAYS" -ge 1 ] || fail "BACKUP_RETENTION_DAYS는 1 이상의 숫자여야 합니다."
command -v python3 >/dev/null 2>&1 || fail "Docker 요청의 제한 시간을 적용하려면 python3가 필요합니다."
if docker_with_deadline 15 inspect "$MYSQL_CONTAINER" >/dev/null 2>&1; then
    :
else
    if [ "$?" -eq 124 ]; then fail "MySQL 컨테이너 조회가 15초 안에 끝나지 않았습니다."; fi
    fail "MySQL 컨테이너의 상태를 확인하지 못했습니다."
fi

umask 077
mkdir -p "$BACKUP_DIR"
STAMP="$(date +%Y%m%d-%H%M%S)"
STAGING="$(mktemp -d "$BACKUP_DIR/.salus-mysql-$STAMP.XXXXXX")"
OUT="$BACKUP_DIR/salus-mysql-$STAMP.${STAGING##*.}.sql.gz.enc"
ARCHIVE="$STAGING/archive"
CHECKSUM="$STAGING/checksum"
trap 'rm -f -- "$ARCHIVE" "$CHECKSUM"; rmdir -- "$STAGING"' EXIT
[ ! -e "$OUT" ] && [ ! -e "$OUT.sha256" ] || fail "같은 이름의 백업이 이미 있습니다."

# --single-transaction: 잠금 없이 일관된 시점으로 덤프합니다(InnoDB). 실패하면 부분 파일을 남기지 않습니다.
if docker_with_deadline 900 exec "$MYSQL_CONTAINER" sh -c \
    'exec mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" --single-transaction --routines --triggers --set-gtid-purged=OFF \
        --default-character-set=utf8mb4 --databases "$MYSQL_DATABASE"' 2>/dev/null \
    | gzip -9 \
    | openssl enc -aes-256-cbc -pbkdf2 -iter 200000 -salt -pass "file:$BACKUP_KEY_FILE" -out "$ARCHIVE"; then
    :
else
    if [ "${PIPESTATUS[0]}" -eq 124 ]; then fail "MySQL 덤프가 15분 안에 끝나지 않았습니다."; fi
    fail "MySQL 덤프, 압축 또는 암호화에 실패했습니다."
fi
[ -s "$ARCHIVE" ] || fail "백업 파일이 비어 있습니다."
shasum -a 256 "$ARCHIVE" | awk '{print $1}' > "$CHECKSUM" || fail "백업 체크섬을 만들지 못했습니다."
[[ "$(cat "$CHECKSUM")" =~ ^[0-9a-f]{64}$ ]] || fail "백업 체크섬 형식이 올바르지 않습니다."
# 같은 파일시스템에서 체크섬을 먼저 옮겨, 백업 파일이 보일 때 검증에 필요한 두 파일이 모두 있게 합니다.
mv -- "$CHECKSUM" "$OUT.sha256"
if ! mv -- "$ARCHIVE" "$OUT"; then
    rm -f -- "$OUT.sha256"
    fail "백업 파일을 저장하지 못했습니다."
fi
echo "[완료] $OUT ($(du -h "$OUT" | cut -f1))"

# 백업 파일의 시각으로 체크섬도 함께 정리합니다. 정확히 N일을 넘겼는지 초 단위로 비교합니다.
python3 - "$BACKUP_DIR" "$BACKUP_RETENTION_DAYS" <<'PY'
from pathlib import Path
from stat import S_ISREG
from sys import argv
from time import time

directory = Path(argv[1])
cutoff = time() - int(argv[2]) * 86400

def regular_file(path):
    try:
        info = path.lstat()
        return info if S_ISREG(info.st_mode) else None
    except FileNotFoundError:
        return None

def remove(path):
    try:
        path.unlink()
    except FileNotFoundError:
        return  # 다른 백업 실행이 먼저 정리했습니다.
    print(f"[정리] {path}")

for archive in directory.glob("salus-mysql-*.sql.gz.enc"):
    info = regular_file(archive)
    if info is not None and info.st_mtime < cutoff:
        remove(archive)
        checksum = archive.with_suffix(".enc.sha256")
        if regular_file(checksum) is not None:
            remove(checksum)

for checksum in directory.glob("salus-mysql-*.sql.gz.enc.sha256"):
    info = regular_file(checksum)
    if info is not None and info.st_mtime < cutoff and not checksum.with_suffix("").exists():
        remove(checksum)
PY
# 예전 평문 덤프가 남아 있으면 알립니다(지우지는 않음). encrypt-legacy-backups.sh로 암호화해 옮기세요.
LEGACY_DIR="${LEGACY_BACKUP_DIR:-$HOME/salus-beta-backups}"
if [ -d "$LEGACY_DIR" ] && ls "$LEGACY_DIR"/*.sql >/dev/null 2>&1; then
    echo "[주의] 평문 덤프가 $LEGACY_DIR 에 남아 있습니다. scripts/beta/encrypt-legacy-backups.sh 로 옮기세요." >&2
fi
echo "외부 보관: 이 파일을 다른 장소(외장 디스크·클라우드)에도 복사해 두세요. 키 파일은 백업과 다른 곳에 보관하세요."
