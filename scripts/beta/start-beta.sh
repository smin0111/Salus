#!/usr/bin/env bash
# 맥북 베타 서버를 켭니다: Ollama 확인 -> Docker(prod compose) -> 상태 확인 -> Tailscale Funnel -> 잠자기 방지.
# 사용법: scripts/beta/start-beta.sh [--check]   (끄기: scripts/beta/stop-beta.sh)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$ROOT"
source scripts/beta/docker-deadline.sh

ENV_FILE=".env.beta"
PROJECT="salus-beta"
CAFFEINATE_PID_FILE="${TMPDIR:-/tmp}/salus-beta-caffeinate.pid"
REQUIRED_MODELS=("qwen3:8b" "gemma3:4b")

fail() { echo "[중단] $*" >&2; exit 1; }

CHECK_ONLY=0
case "$#:${1:-}" in
    0:) ;;
    1:--check) CHECK_ONLY=1 ;;
    *) fail "사용법: scripts/beta/start-beta.sh [--check]" ;;
esac
command -v python3 >/dev/null || fail "Docker 응답 시간 제한에 python3가 필요합니다."

if [ "$CHECK_ONLY" -eq 1 ]; then
    if ! df -Pk "$ROOT" | awk 'NR == 2 {
        if ($4 < 1048576) printf "[디스크] 여유 %.0f MiB, 사용률 %s\n", $4 / 1024, $5;
        else printf "[디스크] 여유 %.1f GiB, 사용률 %s\n", $4 / 1048576, $5;
    }'; then
        echo "[주의] 호스트 디스크 여유를 확인하지 못했습니다." >&2
    fi
    if backup_status="$(python3 scripts/beta/check-mysql-backup.py 2>&1)"; then
        printf '%s\n' "$backup_status"
    else
        printf '[백업 주의] %s\n' "${backup_status#\[중단\] }" >&2
    fi
    if command -v launchctl >/dev/null; then
        if launchctl print "gui/$(id -u)/com.salus.mysql-backup" >/dev/null 2>&1; then
            echo "[백업] 정기 작업이 등록되어 있습니다."
        else
            echo "[백업 주의] 현재 로그인 세션에 정기 백업 작업이 등록되어 있지 않습니다." >&2
        fi
    fi
fi

[ -f "$ENV_FILE" ] || fail "$ENV_FILE 이 없습니다. scripts/beta/beta.env.example 을 복사해 값을 채우세요."
for key in MYSQL_PASSWORD MYSQL_ROOT_PASSWORD JWT_SECRET APP_CORS_ALLOWED_ORIGINS; do
    grep -Eq "^${key}=.+" "$ENV_FILE" || fail "$ENV_FILE 의 ${key} 값이 비어 있습니다."
done
grep -q "salus.example.ts.net" "$ENV_FILE" && echo "[주의] APP_CORS_ALLOWED_ORIGINS 에 예시 주소가 남아 있습니다. Funnel 주소로 바꾸세요."
[ -f searxng/settings.yml ] || fail "searxng/settings.yml 이 없습니다."
[ -f frontend/src/secrets.js ] || fail "frontend/src/secrets.js 가 없습니다(웹 빌드에 필요)."

published_ports="$(compose_published_ports 15 "$PROJECT" "$ENV_FILE")" \
    || fail "Compose에서 서비스 포트를 확인할 수 없습니다. .env.beta 값과 Docker Compose 상태를 점검하세요."
read -r BACKEND_PUBLISHED_PORT ADMIN_PUBLISHED_PORT WEB_PORT <<< "$published_ports"

TS="$(command -v tailscale || true)"
[ -z "$TS" ] && [ -x /Applications/Tailscale.app/Contents/MacOS/Tailscale ] && TS=/Applications/Tailscale.app/Contents/MacOS/Tailscale

web_funnel_state() {
    command_with_deadline 10 'Tailscale Serve 상태 확인' "$TS" serve status --json | jq -esr --arg port "$WEB_PORT" '
        def port_entries: (. // {}) | to_entries | map(select(.key | endswith(":443")));
        def in_use: .TCP["443"] != null or (.Web | port_entries | length > 0)
            or (.AllowFunnel | port_entries | length > 0);
        if length != 1 or (.[0] | type) != "object" then error("invalid Serve status") else .[0] end
        | (.Web | port_entries) as $web
        | (.AllowFunnel | port_entries) as $public
        | if any((.Foreground // {})[]; in_use) then "occupied"
          elif (in_use | not) then "available"
          elif .TCP["443"].HTTPS == true and ($web | length) == 1 and ($public | length) == 1
              and $web[0].key == $public[0].key and $public[0].value == true
              and ($web[0].value.Handlers | keys) == ["/"]
              and ($web[0].value.Handlers["/"].Proxy // "" | rtrimstr("/")
                  | . == ("http://127.0.0.1:" + $port) or . == ("http://localhost:" + $port))
          then "salus"
          else "occupied" end'
}

check_web_funnel() {
    local state
    state="$(web_funnel_state)" || fail "Tailscale 443 설정을 확인하지 못했습니다."
    [ "$state" != occupied ] || fail "이미 사용 중인 Tailscale 443 설정이 있습니다. Salus 공개 설정을 적용할 수 없습니다."
    printf '%s\n' "$state"
}

if [ -n "$TS" ]; then
    command -v jq >/dev/null || fail "Tailscale 공개 설정을 확인하려면 jq가 필요합니다."
    check_web_funnel >/dev/null
fi

# Compose가 실제로 열 호스트 포트만 개발 서버와 겹치는지 확인합니다.
for port in "$BACKEND_PUBLISHED_PORT" "$ADMIN_PUBLISHED_PORT" "$WEB_PORT"; do
    if lsof -nP -iTCP:"$port" -sTCP:LISTEN 2>/dev/null | awk 'NR>1 {print $1}' | grep -vq "com.docke"; then
        fail "${port} 포트를 다른 프로그램이 쓰고 있습니다(개발 서버를 먼저 끄세요): $(lsof -nP -iTCP:"$port" -sTCP:LISTEN | awk 'NR==2 {print $1}')"
    fi
done

if docker_with_deadline 12 info >/dev/null 2>&1; then
    :
else
    [ "$?" -ne 124 ] || fail "Docker Desktop 이 12초 안에 응답하지 않았습니다."
    fail "Docker Desktop 상태를 확인할 수 없습니다."
fi

# 1. Ollama: Docker 밖(맥)에서 돌려야 맥북 GPU를 씁니다.
ollama_tags() { curl -fs --connect-timeout 2 --max-time 4 http://localhost:11434/api/tags; }

if ! TAGS="$(ollama_tags)"; then
    [ "$CHECK_ONLY" -eq 0 ] || fail "Ollama 가 응답하지 않습니다. 앱을 켠 뒤 다시 점검하세요."
    echo "Ollama 를 켭니다..."
    if [ -d /Applications/Ollama.app ]; then open -a Ollama; else nohup ollama serve >/dev/null 2>&1 & fi
    ollama_deadline=$((SECONDS + 30))
    until TAGS="$(ollama_tags)"; do
        [ "$SECONDS" -lt "$ollama_deadline" ] || fail "Ollama 가 응답하지 않습니다."
        sleep 1
    done
fi
for model in "${REQUIRED_MODELS[@]}"; do
    grep -Fq "\"$model\"" <<< "$TAGS" || fail "Ollama 모델 $model 이 없습니다: ollama pull $model"
done

if [ "$CHECK_ONLY" -eq 1 ]; then
    echo "사전 점검을 통과했습니다."
    exit 0
fi

# 2. 서비스 실행(처음이거나 코드가 바뀌었으면 이미지를 다시 만듭니다).
echo "서비스를 시작합니다(처음에는 빌드에 몇 분 걸립니다)..."
docker_with_deadline 1200 compose -p "$PROJECT" --env-file "$ENV_FILE" -f docker-compose.prod.yml up -d --build --wait --wait-timeout 360

# 3. 웹 화면과 /api 경로가 응답할 때까지 기다립니다.
echo "응답을 기다립니다..."
READY=0
ready_deadline=$((SECONDS + 180))
while [ "$SECONDS" -lt "$ready_deadline" ]; do
    if curl -fs --max-time 3 "http://127.0.0.1:${WEB_PORT}/" >/dev/null \
        && curl -fs --max-time 3 -X POST "http://127.0.0.1:${WEB_PORT}/api/auth/nonce" >/dev/null; then
        READY=1; break
    fi
    sleep 2
done
[ "$READY" = 1 ] || fail "3분 안에 응답이 없습니다. 확인: docker compose -p $PROJECT logs backend --tail 100"
echo "로컬 확인: http://127.0.0.1:${WEB_PORT}"

# 4. 외부 공개(Tailscale Funnel).
if [ -n "$TS" ]; then
    funnel_state="$(check_web_funnel)"
    if [ "$funnel_state" = available ]; then
        echo "외부 공개를 켭니다. 처음이면 Funnel 허용 링크가 나오니 브라우저에서 허용하면 이어서 진행됩니다."
        command_with_deadline 120 'Tailscale Funnel 시작' "$TS" funnel --bg --https=443 "http://127.0.0.1:${WEB_PORT}"
    fi
    [ "$(check_web_funnel)" = salus ] || fail "Tailscale 443에서 Salus 공개를 확인하지 못했습니다."
    command_with_deadline 10 'Tailscale Funnel 상태 표시' "$TS" funnel status
else
    echo "[주의] Tailscale 이 없어 외부 공개는 건너뜁니다."
fi

# 관리자 접근 모드를 마지막으로 성공한 모드(기록이 없으면 anywhere)로 되돌립니다. 위 빌드가 admin을 서버 본체 전용으로 다시 만들기 때문입니다.
# 마지막 전환이 실패·중단됐으면 restore는 아무것도 열지 않습니다. 실패하면 실제 상태를 다시 읽어 보여 줍니다.
if [ -n "$TS" ]; then
    if ! ADMIN_PORT="$ADMIN_PUBLISHED_PORT" WEB_PORT="$WEB_PORT" scripts/beta/admin-access.sh restore; then
        echo "[주의] 관리자 접근 모드를 적용하지 못했습니다. 실제 상태:"
        ADMIN_PORT="$ADMIN_PUBLISHED_PORT" WEB_PORT="$WEB_PORT" scripts/beta/admin-access.sh status || true
    fi
fi

# 5. 잠자기 방지(덮개를 닫으면 전원 연결 여부와 상관없이 잠들 수 있으니 열어 두세요).
if [ -f "$CAFFEINATE_PID_FILE" ] && kill -0 "$(cat "$CAFFEINATE_PID_FILE")" 2>/dev/null; then
    :
else
    nohup caffeinate -dis >/dev/null 2>&1 &
    echo $! > "$CAFFEINATE_PID_FILE"
fi

echo "베타 서버가 켜졌습니다. 끄기: scripts/beta/stop-beta.sh"
