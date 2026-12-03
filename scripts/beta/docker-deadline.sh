# 베타 운영 스크립트에서 쓰는 Docker CLI 시간 제한입니다.
command_with_deadline() {
    local seconds="$1"
    local label="$2"
    shift 2
    python3 -c '
import subprocess
import sys

try:
    sys.exit(subprocess.run(sys.argv[3:], timeout=int(sys.argv[1])).returncode)
except subprocess.TimeoutExpired:
    print(f"[중단] {sys.argv[2]} 응답이 제한 시간을 넘겼습니다.", file=sys.stderr)
    sys.exit(124)
' "$seconds" "$label" "$@"
}

docker_with_deadline() {
    local seconds="$1"
    shift
    command_with_deadline "$seconds" "Docker $1" docker "$@"
}
