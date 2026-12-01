# 백업·복구 스크립트에서 쓰는 Docker CLI 시간 제한입니다.
docker_with_deadline() {
    local seconds="$1"
    shift
    python3 -c '
import subprocess
import sys

try:
    sys.exit(subprocess.run(["docker", *sys.argv[2:]], timeout=int(sys.argv[1])).returncode)
except subprocess.TimeoutExpired:
    print(f"[중단] Docker {sys.argv[2]} 응답이 제한 시간을 넘겼습니다.", file=sys.stderr)
    sys.exit(124)
' "$seconds" "$@"
}
