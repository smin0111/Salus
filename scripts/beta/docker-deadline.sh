# 베타 운영 스크립트에서 쓰는 Docker CLI 시간 제한입니다.
command_with_deadline() {
    local seconds="$1"
    local label="$2"
    shift 2
    python3 -c '
import os
import signal
import subprocess
import sys

def stop_command_group():
    try:
        os.killpg(process.pid, signal.SIGKILL)
    except ProcessLookupError:
        pass
    process.wait()

def interrupted(signum, _frame):
    sys.exit(128 + signum)

# Compose may launch a CLI plugin. Killing only the Docker client leaves the plugin running.
with subprocess.Popen(sys.argv[3:], start_new_session=True) as process:
    signal.signal(signal.SIGTERM, interrupted)
    signal.signal(signal.SIGINT, interrupted)
    try:
        result = process.wait(timeout=int(sys.argv[1]))
    except subprocess.TimeoutExpired:
        stop_command_group()
        print(f"[중단] {sys.argv[2]} 응답이 제한 시간을 넘겼습니다.", file=sys.stderr)
        sys.exit(124)
    except SystemExit:
        stop_command_group()
        raise

sys.exit(result)
' "$seconds" "$label" "$@"
}

docker_with_deadline() {
    local seconds="$1"
    shift
    command_with_deadline "$seconds" "Docker $1" docker "$@"
}

# Use Compose interpolation and expose only the published backend, admin, and web ports.
compose_published_ports() {
    local seconds="$1" project="$2" env_file="$3"
    docker_with_deadline "$seconds" compose -p "$project" --env-file "$env_file" -f docker-compose.prod.yml config --format json 2>/dev/null |
        python3 -c '
import json
import sys

services = json.load(sys.stdin)["services"]
ports = []
for service in ("backend", "admin", "web"):
    bindings = [binding for binding in services[service]["ports"]
                if binding["target"] == 8080 and binding.get("protocol", "tcp") == "tcp"]
    if len(bindings) != 1:
        sys.exit(1)
    port = int(bindings[0]["published"])
    if not 1 <= port <= 65535:
        sys.exit(1)
    ports.append(port)
print(*ports)
' 2>/dev/null
}
