#!/usr/bin/env bash
# 맥북 베타 서버를 끕니다: Funnel 해제 -> 서비스 종료 -> 잠자기 방지 해제.
# DB 데이터(Docker 볼륨)는 지우지 않으므로 다음에 켜면 그대로 이어집니다. Ollama 는 그대로 둡니다.
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$ROOT"
source scripts/beta/docker-deadline.sh

ENV_FILE=".env.beta"
PROJECT="salus-beta"
CAFFEINATE_PID_FILE="${TMPDIR:-/tmp}/salus-beta-caffeinate.pid"
RESULT=0

command -v python3 >/dev/null || { echo "[중단] 명령 제한 시간에 python3가 필요합니다." >&2; exit 1; }

salus_funnel_ports() {
    local config web_port="$1" admin_port="$2"
    config="$(command_with_deadline 10 'Tailscale 상태 확인' "$TS" funnel status --json)" || return 1
    jq -er --arg web "${web_port:-8090}" --arg admin "${admin_port:-8081}" '
        if type != "object" then error("invalid Funnel status") else
          [(.AllowFunnel // {}) | to_entries[] | select(.value == true) | .key] as $public
          | [(.Web // {}) | to_entries[]
            | select(.key as $host | $public | index($host))
            | (.key | split(":") | last) as $port
            | (.value.Handlers["/"].Proxy // "" | rtrimstr("/")) as $target
            | select(($port == "443" and ($target == ("http://127.0.0.1:" + $web) or $target == ("http://localhost:" + $web)))
              or ($port == "8443" and $target == ("http://127.0.0.1:" + $admin)))
            | $port] | unique | join("\n")
        end' <<< "$config"
}

close_salus_funnels() {
    local compose_ports ports port remaining backend_port admin_port web_port
    if [ -f "$ENV_FILE" ] && compose_ports="$(compose_published_ports 8 "$PROJECT" "$ENV_FILE")"; then
        read -r backend_port admin_port web_port <<< "$compose_ports"
    else
        # Docker 조회가 실패해도 단순 포트 설정으로 기존 Salus 경로를 닫을 수 있습니다.
        web_port="${WEB_PORT:-$(sed -n 's/^WEB_PORT=//p' "$ENV_FILE" 2>/dev/null)}"
        admin_port="${ADMIN_PORT:-$(sed -n 's/^ADMIN_PORT=//p' "$ENV_FILE" 2>/dev/null)}"
        web_port="${web_port:-8090}"
        admin_port="${admin_port:-8081}"
        [[ "$web_port" =~ ^[0-9]+$ && "$admin_port" =~ ^[0-9]+$ ]] || return 1
    fi
    ports="$(salus_funnel_ports "$web_port" "$admin_port")" || return 1
    [ -n "$ports" ] || return 0
    while IFS= read -r port; do
        if ! command_with_deadline 10 "Tailscale Funnel :$port 종료" "$TS" funnel --bg --https="$port" --set-path=/ off; then
            RESULT=1
            echo "[주의] Salus Funnel :$port 종료를 확인하지 못했습니다." >&2
        fi
    done <<< "$ports"
    remaining="$(salus_funnel_ports "$web_port" "$admin_port")" || return 1
    [ -z "$remaining" ]
}

TS="$(command -v tailscale || true)"
[ -z "$TS" ] && [ -x /Applications/Tailscale.app/Contents/MacOS/Tailscale ] && TS=/Applications/Tailscale.app/Contents/MacOS/Tailscale
if [ -n "$TS" ]; then
    if ! close_salus_funnels; then
        echo "[주의] Salus Funnel 상태를 확인하지 못했습니다." >&2
        RESULT=1
    fi
fi

COMPOSE_ARGS=(compose -p "$PROJECT")
if [ -f "$ENV_FILE" ]; then
    COMPOSE_ARGS+=(--env-file "$ENV_FILE")
fi
if ! docker_with_deadline 60 "${COMPOSE_ARGS[@]}" -f docker-compose.prod.yml down; then
    echo "[중단] Docker 서비스의 종료를 확인하지 못했습니다." >&2
    exit 1
fi

if [ -f "$CAFFEINATE_PID_FILE" ]; then
    awake_pid="$(cat "$CAFFEINATE_PID_FILE")"
    if [[ "$awake_pid" =~ ^[1-9][0-9]*$ ]]; then
        awake_command="$(ps -p "$awake_pid" -o comm= 2>/dev/null)"
        if [ "${awake_command##*/}" = caffeinate ]; then
            kill "$awake_pid" 2>/dev/null || true
        fi
    fi
    rm -f "$CAFFEINATE_PID_FILE"
fi

if [ "$RESULT" -ne 0 ]; then
    echo "[주의] Docker 서비스는 종료했습니다. Funnel 상태를 점검하세요." >&2
    exit "$RESULT"
fi
echo "베타 서버를 껐습니다."
