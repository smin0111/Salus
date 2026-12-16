#!/usr/bin/env bash
# 사용법: BACKUP_KEY_FILE=... scripts/beta/stage-mysql-restore.sh <백업> <env-file> <Flyway 숫자 버전>
# 별도 프로젝트에서 MySQL만 실행합니다. 검증된 새 볼륨 이름을 출력합니다.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
source "$SCRIPT_DIR/docker-deadline.sh"

ARCHIVE="${1:-}"
ENV_FILE="${2:-}"
EXPECTED_VERSION="${3:-}"
KEY="${BACKUP_KEY_FILE:-}"

fail() { echo "[중단] $*" >&2; exit 1; }

[ -f "$ARCHIVE" ] && [ -f "$ARCHIVE.sha256" ] || fail "백업과 .sha256 파일을 지정하세요."
[ -f "$KEY" ] || fail "BACKUP_KEY_FILE을 지정하세요."
[ -f "$ENV_FILE" ] || fail "복구할 환경의 Compose env 파일을 지정하세요."
[[ "$EXPECTED_VERSION" =~ ^[1-9][0-9]*$ ]] || fail "백업의 Flyway 버전을 숫자로 지정하세요."
command -v python3 >/dev/null 2>&1 || fail "Docker 요청의 제한 시간을 적용하려면 python3가 필요합니다."

EXPECTED_CHECKSUM="$(cat "$ARCHIVE.sha256")"
[[ "$EXPECTED_CHECKSUM" =~ ^[0-9a-f]{64}$ ]] || fail "체크섬 파일 형식이 올바르지 않습니다."
[ "$(shasum -a 256 "$ARCHIVE" | awk '{print $1}')" = "$EXPECTED_CHECKSUM" ] || fail "백업의 체크섬이 다릅니다."

PROJECT="salus-restore-$(openssl rand -hex 8)"
VOLUME="${PROJECT}_salus-mysql-data"
# env 파일이 이미 다른 복구 볼륨을 가리키고 있어도 이번 프로젝트의 새 볼륨을 씁니다.
export SALUS_MYSQL_VOLUME="$VOLUME"
export SALUS_MYSQL_VOLUME_EXTERNAL=false
COMPOSE=(compose -p "$PROJECT" --env-file "$ENV_FILE" -f "$SCRIPT_DIR/../../docker-compose.prod.yml")
cleanup() {
    if ! docker_with_deadline 45 "${COMPOSE[@]}" down --volumes --timeout 10 >/dev/null 2>&1; then
        echo "[주의] 임시 복구 프로젝트와 볼륨 정리를 확인하지 못했습니다: $PROJECT / $VOLUME" >&2
    fi
}

trap cleanup EXIT
docker_with_deadline 150 "${COMPOSE[@]}" up -d --no-deps --wait --wait-timeout 130 mysql \
    || fail "복구용 MySQL을 시작하지 못했습니다."

openssl enc -d -aes-256-cbc -pbkdf2 -iter 200000 -pass "file:$KEY" -in "$ARCHIVE" \
    | gunzip \
    | docker_with_deadline 900 "${COMPOSE[@]}" exec -T mysql sh -ec \
        'exec mysql --protocol=TCP -h127.0.0.1 -uroot -p"$MYSQL_ROOT_PASSWORD" --database="$MYSQL_DATABASE"' 2>/dev/null \
    || fail "백업을 복호화하거나 복구용 MySQL에 적재하지 못했습니다."

SCHEMAS="$(docker_with_deadline 15 "${COMPOSE[@]}" exec -T mysql sh -ec \
    'exec mysql --protocol=TCP -h127.0.0.1 -uroot -p"$MYSQL_ROOT_PASSWORD" -NB -e "$1"' sh \
    "SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name NOT IN ('mysql','sys','information_schema','performance_schema')" 2>/dev/null)" \
    || fail "복구된 스키마를 확인하지 못했습니다."
[ "$SCHEMAS" = 1 ] || fail "대상과 다른 이름의 DB가 복구됐습니다. env 파일과 백업의 DB 이름을 확인하세요."

# 운영 백엔드와 같은 DB 사용자로 접속해 Flyway 이력과 핵심 테이블을 확인합니다.
CHECK="$(docker_with_deadline 15 "${COMPOSE[@]}" exec -T mysql sh -ec \
    'exec mysql --protocol=TCP -h127.0.0.1 -u"$MYSQL_USER" -p"$MYSQL_PASSWORD" --database="$MYSQL_DATABASE" -NB -e "$1"' sh \
    "SELECT (SELECT MAX(CAST(version AS UNSIGNED)) FROM flyway_schema_history WHERE success=1),
            (SELECT COUNT(*) FROM flyway_schema_history WHERE success=0),
            (SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()
             AND table_name IN ('users','chat_sessions','chat_messages','health_checkups','meal_logs'))" 2>/dev/null)" \
    || fail "앱의 DB 계정으로 복구본과 Flyway 이력을 확인하지 못했습니다."
read -r VERSION FAILED CORE_TABLES <<< "$CHECK"
[ "$VERSION" = "$EXPECTED_VERSION" ] && [ "$FAILED" = 0 ] && [ "$CORE_TABLES" = 5 ] \
    || fail "Flyway V$EXPECTED_VERSION, 실패 0건, 핵심 테이블 5개를 모두 확인해야 합니다."

docker_with_deadline 45 "${COMPOSE[@]}" down --timeout 10 >/dev/null \
    || fail "복구용 MySQL을 종료하지 못했습니다."
docker_with_deadline 15 volume inspect "$VOLUME" >/dev/null 2>&1 \
    || fail "종료 후 복구 볼륨을 확인하지 못했습니다."
trap - EXIT
echo "[완료] Flyway V$VERSION 복구 검증 완료"
printf 'SALUS_MYSQL_VOLUME=%s\nSALUS_MYSQL_VOLUME_EXTERNAL=true\n' "$VOLUME"
