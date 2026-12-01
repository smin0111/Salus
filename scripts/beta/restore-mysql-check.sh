#!/usr/bin/env bash
# 백업 파일을 임시 MySQL 컨테이너에 복구해 실제로 되살릴 수 있는지 확인합니다(운영 DB는 건드리지 않음).
# 사용법: BACKUP_KEY_FILE=~/.salus-backup.key scripts/beta/restore-mysql-check.sh <salus-mysql-*.sql.gz.enc>
# 예전 덤프에 CREATE DATABASE/USE가 없으면 RESTORE_DATABASE에 원래 DB 이름을 지정합니다.
# 확인 내용: 체크섬, 복구 성공, 테이블 수, Flyway 마지막 버전과 실패 기록 0건. 끝나면 임시 컨테이너를 지웁니다.
set -euo pipefail
source "$(dirname -- "${BASH_SOURCE[0]}")/docker-deadline.sh"

FILE="${1:-}"
BACKUP_KEY_FILE="${BACKUP_KEY_FILE:-}"
RESTORE_DATABASE="${RESTORE_DATABASE:-}"
IMAGE="mysql:8.0.46@sha256:7dcddc01f13bab2f15cde676d44d01f61fc9f99fe7785e86196dfc07d358ae2b"
NAME="salus-restore-check-$$"

fail() { echo "[중단] $*" >&2; exit 1; }

valid_database_name() {
    [[ "$1" =~ ^[A-Za-z0-9_-]{1,64}$ ]] || return 1
    case "$(printf '%s' "$1" | tr '[:upper:]' '[:lower:]')" in
        mysql|sys|information_schema|performance_schema) return 1 ;;
    esac
}

cleanup() {
    if ! docker_with_deadline 15 rm -f "$NAME" >/dev/null 2>&1; then
        echo "[주의] 임시 컨테이너 정리를 확인하지 못했습니다: $NAME" >&2
        return 1
    fi
}

[ -n "$FILE" ] && [ -f "$FILE" ] || fail "복구할 백업 파일을 지정하세요."
[ -n "$BACKUP_KEY_FILE" ] && [ -f "$BACKUP_KEY_FILE" ] || fail "BACKUP_KEY_FILE(암호화 키 파일)을 지정하세요."
[ -f "$FILE.sha256" ] || fail "백업과 함께 생성된 .sha256 파일이 필요합니다."
EXPECTED="$(cat "$FILE.sha256")"
[[ "$EXPECTED" =~ ^[0-9a-f]{64}$ ]] || fail "체크섬 파일 형식이 올바르지 않습니다."
[ "$(shasum -a 256 "$FILE" | awk '{print $1}')" = "$EXPECTED" ] || fail "체크섬이 다릅니다(파일 손상)."
echo "[확인] 체크섬 일치"
command -v python3 >/dev/null 2>&1 || fail "Docker 요청의 제한 시간을 적용하려면 python3가 필요합니다."

PW="$(openssl rand -hex 16)"
DOCKER_ENV=(-e MYSQL_ROOT_PASSWORD="$PW")
if [ -n "$RESTORE_DATABASE" ]; then
    valid_database_name "$RESTORE_DATABASE" || fail "RESTORE_DATABASE에 원래 Salus 데이터베이스 이름을 지정하세요."
    DOCKER_ENV+=(-e MYSQL_DATABASE="$RESTORE_DATABASE")
fi
if docker_with_deadline 120 run -d --rm --name "$NAME" "${DOCKER_ENV[@]}" "$IMAGE" >/dev/null; then
    trap 'cleanup' EXIT
else
    if [ "$?" = 124 ]; then cleanup || true; fi
    fail "임시 MySQL 컨테이너를 시작하지 못했습니다."
fi
# 초기화 중 임시 서버는 소켓 접속만 받으므로 TCP로 확인해야 최종 서버가 뜬 것입니다.
SQL=(mysql --protocol=TCP -h127.0.0.1 -uroot -p"$PW")
READY=0
DEADLINE=$((SECONDS + 180))
while [ "$SECONDS" -lt "$DEADLINE" ]; do
    if docker_with_deadline 5 exec "$NAME" "${SQL[@]}" -e 'SELECT 1' >/dev/null 2>&1; then
        READY=1
        break
    elif [ "$?" = 124 ]; then
        fail "임시 MySQL의 준비 상태를 확인하는 Docker 요청이 응답하지 않습니다."
    fi
    sleep 2
done
[ "$READY" = 1 ] || fail "임시 MySQL이 3분 안에 준비되지 않았습니다."

RESTORE_SQL=("${SQL[@]}")
if [ -n "$RESTORE_DATABASE" ]; then
    RESTORE_SQL+=(--database="$RESTORE_DATABASE")
fi
openssl enc -d -aes-256-cbc -pbkdf2 -iter 200000 -pass "file:$BACKUP_KEY_FILE" -in "$FILE" \
    | gunzip \
    | docker_with_deadline 900 exec -i "$NAME" "${RESTORE_SQL[@]}" 2>/dev/null \
    || fail "백업 복호화, 압축 해제 또는 MySQL 복구에 실패했습니다."
echo "[확인] 복구 완료"

DB="$(docker_with_deadline 15 exec "$NAME" "${SQL[@]}" --raw -N -e \
    "SELECT schema_name FROM information_schema.schemata WHERE schema_name NOT IN ('mysql','sys','information_schema','performance_schema')" 2>/dev/null)" \
    || fail "복구된 데이터베이스를 조회하지 못했습니다."
[[ -n "$DB" && "$DB" != *$'\n'* ]] || fail "복구된 Salus 데이터베이스가 정확히 하나여야 합니다."
[ -z "$RESTORE_DATABASE" ] || [ "$DB" = "$RESTORE_DATABASE" ] || fail "복구한 데이터베이스 이름이 지정한 이름과 다릅니다."
RESTORED_SQL=("${SQL[@]}" --database="$DB")
TABLES="$(docker_with_deadline 15 exec "$NAME" "${RESTORED_SQL[@]}" -N -e "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()" 2>/dev/null)" \
    || fail "복구된 테이블 수를 확인하지 못했습니다."
LAST="$(docker_with_deadline 15 exec "$NAME" "${RESTORED_SQL[@]}" -N -e "SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1" 2>/dev/null)" \
    || fail "Flyway 적용 버전을 확인하지 못했습니다."
FAILED="$(docker_with_deadline 15 exec "$NAME" "${RESTORED_SQL[@]}" -N -e "SELECT COUNT(*) FROM flyway_schema_history WHERE success=0" 2>/dev/null)" \
    || fail "Flyway 실패 기록을 확인하지 못했습니다."
[[ "$LAST" =~ ^[1-9][0-9]*$ ]] || fail "성공한 Flyway 버전이 없습니다."
echo "[확인] 데이터베이스=$DB 테이블=$TABLES Flyway 마지막 버전=V$LAST 실패 기록=$FAILED"
[ "$FAILED" = "0" ] || fail "Flyway 실패 기록이 있습니다."
trap - EXIT
cleanup || exit 1
echo "[완료] 복구 확인 및 임시 컨테이너 정리 통과."
