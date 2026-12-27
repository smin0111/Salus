# Salus 운영 런북 (초안, 2026-10-29)

현재 운영 형태(맥북 + Docker prod compose + Tailscale Funnel + 호스트 Ollama) 기준입니다. 상시 서버로 옮기면 주소·명령을 다시 맞춥니다.
`[작성 필요]`는 운영자가 정해야 하는 값입니다. 비밀값은 이 문서에 적지 않습니다.

## 1. 연락·책임
- 운영 책임자: SALUS 운영자(개인 운영)
- 개인정보 보호책임자: 운영자 본인, 처리방침 7절의 문의 이메일(2026-10-31 확정)
- 장애 공지 방법: [작성 필요] (예: 서비스 소개 화면 배너, 지인 단체방)

## 2. 켜기·끄기·상태 확인
아래 `C`는 운영 compose 명령을 감싼 셸 함수입니다(저장소 루트에서, zsh·bash 공통): `C() { docker compose -p salus-beta --env-file .env.beta -f docker-compose.prod.yml "$@"; }`
- 사전 점검은 `scripts/beta/start-beta.sh --check`로 실행합니다. 호스트 디스크 여유, 최신 로컬 백업의 시각과 체크섬, 정기 백업 등록 여부를 먼저 출력하고, 환경 파일, 포트, Tailscale 443 공개 설정, Docker Desktop 및 Compose 설정, 실행 중인 Ollama와 필요한 모델을 확인합니다. 포트 충돌과 웹 Funnel 대상은 Compose가 확정한 포트 기준으로 확인합니다. Docker가 응답하지 않아도 먼저 출력한 진단을 볼 수 있습니다. 백업 점검 결과는 기동 점검 종료 코드에 영향을 주지 않습니다. 컨테이너, Ollama, Funnel, 관리자 접근 설정은 변경하지 않습니다. 명령의 응답 시간 제한에 `python3`, Tailscale 상태 확인에 `jq`를 사용합니다. [Docker Compose 설정 명령](https://docs.docker.com/reference/cli/docker/compose/config/)
- 켜기는 `scripts/beta/start-beta.sh`로 실행합니다. Compose 서비스가 준비된 뒤 웹과 `/api/auth/nonce`의 응답을 확인하고 Funnel과 잠자기 방지를 켭니다.
  - Tailscale 443이 비어 있으면 Salus 웹 경로를 적용하고 상태를 다시 확인합니다. Salus만 이미 공개 중이면 기존 설정을 사용합니다. 443에 다른 경로나 비공개 Serve 설정이 있으면 시작을 중단합니다. [Tailscale Serve 상태 확인](https://tailscale.com/docs/reference/tailscale-cli/serve#get-the-status)
  - 백엔드 초기 기동 유예는 4분이며, Compose 서비스의 준비 확인에는 최대 6분을 사용합니다. 정상 응답이 오면 바로 다음 단계로 넘어갑니다. [Docker 헬스체크](https://docs.docker.com/reference/dockerfile/#healthcheck)
- 끄기: `scripts/beta/stop-beta.sh` (DB 볼륨은 유지, 컨테이너와 그 로그는 지워짐 → 로그가 필요하면 먼저 6절 방식으로 저장)
  - 종료 스크립트는 Compose의 웹·관리자 포트를 사용해 Salus 프록시를 가리키는 Funnel을 찾습니다. Compose 설정을 읽지 못하면 환경 파일의 숫자 포트나 기본 포트를 사용합니다. Docker 또는 Funnel 종료를 확인하지 못하면 실패 코드와 점검할 항목을 표시합니다. [Tailscale Funnel 명령](https://tailscale.com/docs/reference/tailscale-cli/funnel)
- 외부 접속만 막기(컨테이너·로그 유지): `C stop web admin`. 다시 열기: `C start admin web`
- 상태: `C ps`, 백엔드 `curl -fsS http://127.0.0.1:8080/actuator/health`
- 로그(컨테이너당 10MB × 5개 회전): `C logs backend --tail 200`
  - 먼저 검색: `... logs backend | grep -nE "ERROR|Exception|FAILED|Caused by"`
  - 로그에는 대화 원문·요청 제목을 남기지 않습니다(길이·해시만). 로그를 외부에 공유하기 전에도 다시 확인합니다.

## 3. 백업과 복구
- 백업: `BACKUP_KEY_FILE=~/.salus-backup.key scripts/beta/backup-mysql.sh`
  - 저장: `~/salus-backups/salus-mysql-<시각>.<고유값>.sql.gz.enc`(AES-256, 키 파일 필수)과 같은 이름의 `.sha256` 파일. 같은 초에 여러 번 실행해도 각각 보관하며, 체크섬을 먼저 저장한 뒤 백업 파일이 나타납니다.
  - 보관: `BACKUP_RETENTION_DAYS`(기본 14일). 다음 백업에 성공하면 보관 시간을 넘긴 백업과 해당 체크섬을 함께 정리합니다. 처리방침 4절의 백업 보관 기간과 같이 14일을 사용합니다.
  - 외부 보관 위치: [작성 필요]. 키 파일은 백업과 다른 곳에 둡니다.
  - 배포 전 백업도 이 스크립트로만 만듭니다. `mysqldump > *.sql` 같은 평문 덤프는 만들지 않습니다.
  - Docker 응답 제한에 `python3`를 사용합니다. 컨테이너 조회는 최대 15초, 데이터 덤프는 최대 15분입니다. 조회나 덤프가 중단되면 기존 백업을 유지하고 이번 실행의 작업 파일을 정리합니다.
  - 예전 평문 덤프(`~/salus-beta-backups/*.sql`)는 `BACKUP_KEY_FILE=... scripts/beta/encrypt-legacy-backups.sh`로 암호화해 옮깁니다(`DRY_RUN=1`로 먼저 확인). 원래 날짜를 유지해 14일 정리 대상이 됩니다.
  - 정기 실행은 아래 macOS LaunchAgent를 사용합니다.
- 최신 백업 점검은 `python3 scripts/beta/check-mysql-backup.py`로 실행합니다. `BACKUP_DIR` 또는 기본 백업 폴더에서 가장 최근 암호화 백업의 파일 수정 시각과 체크섬을 확인합니다. 백업을 다른 장치에 복사할 때 원래 수정 시각을 보존합니다. 기본 허용 경과 시간은 24시간이며 `--max-age-hours`로 지정할 수 있습니다. 최신 백업이 없거나 오래됐거나 손상되면 실패로 종료합니다. 실제 복구 가능 여부는 아래 복구 확인으로 검증합니다.
  - Docker 없이 키와 압축 파일을 확인하려면 `BACKUP_KEY_FILE=~/.salus-backup.key python3 scripts/beta/check-mysql-backup.py --verify-key`를 실행합니다. 복호화한 데이터는 gzip 검사로만 전달되며 파일이나 로그에 저장하지 않습니다.
- 복구 확인(임시 컨테이너, 운영 DB 불변): `BACKUP_KEY_FILE=... scripts/beta/restore-mysql-check.sh <파일>`
  - 백업과 같은 위치에 `.sha256` 파일을 둡니다. Docker 응답 제한에 `python3`를 사용합니다. 데이터 적재는 최대 15분이며, 임시 컨테이너 정리를 확인하지 못하면 이름을 표시하고 실패로 종료합니다.
  - 예전 덤프에 DB 생성·선택 구문이 없으면 `RESTORE_DATABASE` 환경변수에 원래 Salus DB 이름을 지정합니다. 예를 들어 원래 이름이 `mychefai`라면 `RESTORE_DATABASE=mychefai BACKUP_KEY_FILE=... scripts/beta/restore-mysql-check.sh <파일>`을 실행합니다. 임시 컨테이너에서만 이 이름으로 DB를 준비합니다.
  - CI의 MySQL 통합 테스트가 끝난 뒤 같은 테스트 DB의 암호화 백업을 동시에 두 건 생성합니다. 두 건의 체크섬을 확인한 뒤 한 건을 별도 컨테이너에 복구합니다. DB 선택 구문이 없는 옛 방식 덤프도 별도 컨테이너에 복구합니다. 두 복구의 Flyway 버전이 저장소의 마지막 마이그레이션과 일치해야 통과합니다.
  - 체크섬, 복구, 테이블 수, Flyway 마지막 버전·실패 0건을 확인합니다.
  - 2026-12-11에는 베타 MySQL의 암호화 백업을 새로 생성하고 임시 MySQL에 복구했습니다. 테이블 44개, Flyway V37, 실패 기록 0건을 확인한 뒤 임시 컨테이너를 정리했습니다.
  - 2026-12-05에는 합성 데이터가 담긴 V37 백업을 새 볼륨으로 복구한 뒤, 그 볼륨에 연결한 백엔드에서 기존 계정 로그인, 동의, 건강 프로필, 식단, 레시피 카드, 활동 기록을 다시 확인했습니다. 운영 데이터와 키는 사용하지 않았습니다.
  - 로컬 MySQL 8.4의 임시 DB에 Flyway V37까지 적용하고, 동시에 만든 암호화 백업 두 건을 별도 인스턴스에 복구해 테이블 수, Flyway 이력, 합성 데이터가 일치하는 것을 확인했습니다.
- 실제 복구(운영 DB 교체)는 복원 시점 이후 쓰기를 잃을 수 있어 운영 책임자가 결정합니다.
  1. 복구할 백업과 함께 돌아갈 코드 커밋 및 그 커밋의 마지막 Flyway 버전을 기록합니다. 원본 컨테이너가 살아 있으면 현재 마운트를 기록합니다. `docker inspect --format '{{range .Mounts}}{{if eq .Destination "/var/lib/mysql"}}{{.Name}}{{end}}{{end}}' "$(C ps -q mysql)"`
  2. 복구본을 미리 준비합니다. `BACKUP_KEY_FILE=... scripts/beta/stage-mysql-restore.sh <백업> .env.beta <Flyway 숫자 버전>`을 실행합니다. 별도 프로젝트에서 MySQL만 사용하며, 서비스 계정의 접속과 Flyway 버전·실패 건수·핵심 테이블을 확인한 후 새 볼륨을 남깁니다. 같은 DB 이름과 접속 설정을 유지합니다.
  3. 쓰기를 멈춥니다. `C stop web admin backend` 뒤 원본 MySQL이 읽히면 `BACKUP_KEY_FILE=... scripts/beta/backup-mysql.sh`로 현재 데이터를 보관합니다. 기존 볼륨과 기존 볼륨 지정값도 원복용으로 유지합니다.
  4. `.env.beta`의 `SALUS_MYSQL_VOLUME`과 `SALUS_MYSQL_VOLUME_EXTERNAL`을 준비 명령이 출력한 두 값으로 저장합니다. 셸에 같은 이름의 변수가 설정되어 있으면 제거한 뒤 `C up -d --no-deps --force-recreate --wait mysql`을 실행합니다. 1단계의 마운트 확인 명령으로 새 볼륨 이름이 실제로 연결됐는지 확인합니다.
  5. 복구 대상 코드로 `C up -d --build --wait backend`를 실행하고 백엔드 로그에서 Flyway 오류가 없는지 확인합니다. 점검 중에는 1회 결제와 월 구독을 비활성 상태로 둡니다. 검증이 끝나면 `C up -d --build --wait admin web`을 실행해 로그인·대화·내 레시피를 확인합니다.
  6. 원복이 필요하면 웹·어드민·백엔드를 다시 멈추고 기존 코드와 기존 볼륨 지정값을 복원합니다. 원래 두 변수를 쓰지 않았다면 `.env.beta`에서 제거합니다. 4단계와 같은 MySQL 재생성 명령으로 원본 마운트를 확인한 뒤 5단계로 복귀합니다. 두 볼륨은 후속 확인이 끝날 때까지 보존합니다.
- 운영 백엔드는 6시간짜리 임시 레시피 작업 상태를 메모리에만 보관합니다. 백엔드를 재시작하면 작업 상태가 초기화되고, MySQL에 저장된 대화·레시피는 유지됩니다. Redis의 AOF 영속은 검색 횟수 카운터에 사용하며 Redis 볼륨은 별도로 백업하지 않습니다.
- 예전 버전에서 쓴 레시피 작업 상태는 TTL이 지나 Redis에서 읽을 수 없어도 기존 AOF나 스냅숏 파일에 남을 수 있습니다. 전환 후 구버전 쓰기가 끝난 시점을 기준으로 6시간이 지난 뒤 `keys=$(C exec -T redis redis-cli --scan --pattern 'salus:recipe-session:*') && test -z "$keys"`가 성공하는지 확인합니다. 이후 `C exec -T redis redis-cli BGREWRITEAOF`를 실행하고 `C exec -T redis redis-cli INFO persistence`에서 `aof_rewrite_in_progress:0`과 `aof_last_bgrewrite_status:ok`를 확인합니다. 기존 스냅숏이나 별도 사본은 운영자가 보관 위치를 확인해 파기하고, 해당 사본을 복구 대상으로 사용하지 않습니다.

### macOS 정기 백업

기본 일정은 매일 현지 시각 03:00입니다. `--at 19:30`처럼 Docker Desktop과 베타 MySQL이 실행 중인 시간으로 조정할 수 있습니다. 로그인한 사용자에게 등록됩니다. 잠든 동안 놓친 일정은 깨어날 때 실행되고, 전원이 꺼져 있던 동안 놓친 일정은 소급 실행되지 않습니다. [Apple launchd 일정 문서](https://developer.apple.com/library/archive/documentation/MacOSX/Conceptual/BPSystemStartup/Chapters/ScheduledJobs.html)

1. 베타 호스트에서 `DOCKER_CONTEXT=desktop-linux BACKUP_KEY_FILE=~/.salus-backup.key scripts/beta/backup-mysql.sh`와 최신 백업 점검이 먼저 통과해야 합니다. 정기 작업도 같은 Docker Desktop 컨텍스트의 베타 MySQL을 사용합니다. 등록이나 갱신 전에 기존 작업이 있으면 4단계 명령으로 내립니다.
2. 저장소 루트에서 실행 파일을 사용자 전용 디렉터리에 두고 설정을 생성합니다. 키는 원래 위치에 두며 plist에는 경로만 저장됩니다. 기본과 다른 위치를 쓰면 생성 명령에 `BACKUP_KEY_FILE`과 `BACKUP_DIR`를 지정합니다.

   ```sh
   support="$HOME/Library/Application Support/Salus"
   logs="$HOME/Library/Logs/Salus"
   agent="$HOME/Library/LaunchAgents/com.salus.mysql-backup.plist"
   mkdir -p -m 700 "$support" "$logs" "$HOME/Library/LaunchAgents"
   install -m 700 scripts/beta/backup-mysql.sh scripts/beta/docker-deadline.sh "$support/"
   (umask 077 && python3 scripts/beta/render-backup-launch-agent.py --at 03:00 > "$agent")
   plutil -lint "$agent"
   ```

3. `launchctl bootstrap "gui/$(id -u)" "$agent"`로 등록합니다. `launchctl kickstart "gui/$(id -u)/com.salus.mysql-backup"`로 첫 백업을 실행하고, 완료 후 `launchctl print "gui/$(id -u)/com.salus.mysql-backup"`의 마지막 종료 코드와 `$logs/mysql-backup.log`, `$logs/mysql-backup-error.log`를 확인합니다. 최신 백업 점검도 같은 백업 경로로 실행합니다.
4. 중지는 `launchctl bootout "gui/$(id -u)/com.salus.mysql-backup"`로 합니다. 다음 로그인 때도 중지하려면 등록 파일을 `LaunchAgents` 폴더 밖으로 옮깁니다.

## 4. 배포와 롤백
- 배포: 베타에서 확인한 커밋만 올립니다. `git log -1` 커밋 해시를 기록한 뒤 `start-beta.sh`(compose `--build`).
- 롤백(코드): 직전 정상 커밋으로 돌아가 다시 빌드합니다. 기록해 둔 해시를 씁니다.
- 롤백(DB): Flyway는 앞으로만 갑니다. 새 마이그레이션이 들어간 배포를 되돌리면 예전 코드가 `ddl-auto=validate`에서 실패할 수 있습니다.
  - 그래서 배포 전에 백업을 먼저 하고, 마이그레이션이 있는 배포를 되돌릴 때는 그 백업으로 복구합니다(3절).
  - 기존 `V*__*.sql`은 절대 고치지 않습니다. 고칠 일이 있으면 새 버전을 추가합니다.
- 배포 전 확인: 백엔드 전체 테스트, CI의 "백엔드 MySQL 통합 테스트"(빈 MySQL에 V1부터 적용), 웹·어드민 빌드.
- 웹의 개인정보 처리방침과 백엔드가 같은 문서 버전을 제공하는지 확인합니다. 2026-12-13 개정판은 음성 인식 처리와 채팅 저장 내용을 반영했습니다. 개정판 적용 후 기존 회원은 다시 동의합니다.
- 2026-12-11에는 작업 트리에서 백엔드·웹·어드민 이미지를 새로 빌드하고 별도 로컬 Compose 프로젝트에서 MySQL·Redis·SearXNG와 함께 기동했습니다. 베타 호스트의 `--check`, 사용자 로그인·피드 조회, 사용자 주소의 관리자 API 차단, 가짜 포트원 서명 웹훅, 음성 캡처 파일 제공을 확인했습니다.
- 2026-12-11에는 임시 MySQL과 `prod` 프로필로 로컬 백엔드를 두 차례 재시작했습니다. 첫 재시작 후 같은 대화의 승인 김치찌개를 원본 버전과 맵기를 유지한 채 2인분에서 3인분으로 바꿨습니다. 두 번째 재시작 후 해당 레시피를 내일 점심으로 저장하고 `GET /api/meallogs`로 날짜·끼니·3인분 상세를 확인했습니다. 이 검증에서는 Redis와 외부 추론에 연결하지 않았습니다.
- 레시피 이어쓰기는 기본 꺼짐입니다. 승인된 베타에서 검증할 때 `.env.beta`의 `SALUS_RECIPE_CONTINUITY_ENABLED=true`를 백엔드에 반영한 뒤, 조리 피드백 확인과 새 대화에서의 인분 조정을 확인합니다.
- 2026-12-13에는 별도 MySQL 8.4.6에 Flyway V1~V38을 적용하고, 로컬 Ollama와 백엔드 API로 레시피 이어쓰기를 확인했습니다. 확인 전에는 기록을 만든 계정만 후보를 조회하고 확인할 수 있었습니다. 조리 기록만 확인한 뒤 백엔드를 재시작하고 새 대화에서 3인분을 요청하자, 2인분에 넣었던 고추 2개를 3개로 환산했습니다. 별도의 빈 MySQL 8.4.6에서 전체 `*MySqlIT` 108개가 통과했습니다.
- 공유 피드는 기본 꺼짐입니다. 승인된 베타에서 `FEED_ENABLED=true`를 백엔드에 반영한 뒤, 로그인 상태에서 공유·신고·차단과 관리자 검토를 확인합니다.
- PLUS 실시간 음성 모드는 기본 꺼짐입니다. 격리 검증에서는 다국어 모델을 사용하는 로컬 `whisper-server`의 `/inference` 주소를 `SALUS_VOICE_COOKING_WHISPER_URL`로 지정하고 `SALUS_VOICE_COOKING_ENABLED=true`를 사용합니다. 모델 서버는 Salus 백엔드만 연결할 수 있는 내부 주소에서 실행합니다. HTTPS 또는 루프백 주소로 연 지원 브라우저에서 마이크, 한국어 읽기, 끼어들기, 진행 단계와 타이머를 확인합니다. 음성 파일로 인식 API를 점검할 때는 브라우저가 보내는 16 kHz·16비트 모노 PCM과 같은 44바이트 WAV 헤더를 사용합니다. 요리 모드에서 “2분 30초”는 150초로 설정되고, 나머지 시간을 판별할 수 없는 발화는 타이머를 시작하지 않는지 확인합니다.
- 노트북 내장 스피커와 마이크를 함께 쓰는 상태에서 답변을 한 차례 끝까지 듣습니다. 스피커 소리로 새 사용자 메시지가 생기지 않는지 확인합니다. 다음 답변을 읽는 중에 새 질문을 말해 음성이 멈추고 사용자 메시지가 한 번만 들어가는지 확인합니다. 길게 말할 때는 최종 전사 전에 중간 자막이 나타나는지도 확인합니다.
- 2026-12-13에는 최신 웹 빌드를 Chrome에서 열고 Web Audio에 합성 한국어 발화를 입력했습니다. 로컬 Whisper로 중간·최종 전사를 받아 같은 채팅에 두 번 전송하고, 브라우저의 한국어 음성 재생 중 끼어들기와 종료 시 오디오 트랙 해제를 확인했습니다. 같은 음성으로 재실행했을 때 두부 분량 답변은 현재 카드의 2인분 기준 150g을 읽었고, 해당 채팅 API 응답은 개선 전 약 20.4초, 개선 후 60ms였습니다. 이 수치는 전사와 음성 재생 시간을 제외합니다.
- Chrome의 320px·360px 모바일 뷰포트에서 음성 모드를 열고 닫을 때 포커스가 각각 마이크 제어와 실행 버튼으로 이동하는지 확인했습니다. 임시 MySQL에 이전 동의만 있는 PLUS 계정을 만들고, 360px 화면에서 개정 문서를 열고 동의한 뒤 음성 대화까지 진행했습니다. 이전 동의 기록과 새 동의 기록이 DB에 따로 남았습니다.

## 5. 자주 나는 장애
| 증상 | 먼저 볼 것 | 조치 |
|---|---|---|
| 레시피 답이 안 옴·느림 | `curl http://localhost:11434/api/tags`, 백엔드 로그 `[Ollama]` | Ollama 재시작(앱 다시 켜기), 모델(qwen3:8b, gemma3:4b) 존재 확인 |
| 웹 출처 검색 실패 | 로그 `[SearxngSearch]`, `[DuckDuckGoSearch]` | SearXNG 컨테이너 재시작. 상위 엔진 차단이면 시간이 지나면 풀림 |
| 로그인 실패 | 로그 `OAuth`, 각 제공자 콘솔의 리다이렉트 주소 | 도메인·Funnel 주소가 바뀌었으면 제공자 콘솔과 `APP_CORS_ALLOWED_ORIGINS`, 카카오 콜백 갱신 |
| 컨테이너가 반복 재시작 | `docker inspect <컨테이너> --format '{{.State.OOMKilled}}'` | 메모리 상한(compose `mem_limit`) 확인. 백엔드는 `BACKEND_MEM_LIMIT`로 조정 |
| 디스크 부족 | `docker system df`, 백업 폴더 크기 | 오래된 이미지 정리(`docker image prune`), 백업 보관 일수 확인 |
| DB 접속 실패 | `C logs mysql backend` | 볼륨·디스크와 MySQL TLS 제공 여부를 확인합니다. 백엔드는 Compose 내부에서 TLS가 연결되어야 시작됩니다. 복구가 필요하면 3절 |

## 6. 개인정보 유출 대응 (초안, 법률 확인 필요)
아래 기한·기준은 개인정보 보호법 기준 요약이며 최신 법령과 전문가 확인이 필요합니다.
1. 인지 즉시: 외부 접속 차단은 `C stop web admin`으로 합니다. `stop-beta.sh`(compose down)는 컨테이너와 로그를 지우므로 로그를 저장하기 전에는 쓰지 않습니다.
   - 로그·상태 저장(권한 700 폴더): `D=~/salus-incident/$(date +%Y%m%d-%H%M%S); mkdir -p -m 700 "$D"; C logs --no-color --timestamps > "$D/compose.log"; C ps -a > "$D/ps.txt"; docker inspect --format '{{.Name}} {{.State.Status}} {{.State.StartedAt}} {{.State.OOMKilled}}' $(C ps -aq) > "$D/state.txt"` (`docker inspect` 전체 출력은 환경변수의 비밀값을 담으므로 저장하지 않습니다)
   - 저장한 로그에도 개인정보가 있을 수 있어 외부로 보내지 않습니다. 이후 키·토큰을 교체하고 시각·범위를 기록합니다.
2. 범위 파악: 어떤 항목(계정·건강 프로필·검진 수치·대화)이 몇 명분인지. 건강정보는 민감정보입니다.
3. 정보주체 통지: 인지 후 72시간 이내 원칙(항목, 시점·경위, 피해 최소화 방법, 대응 조치, 문의처). [법률 확인 필요]
4. 기관 신고: 1천 명 이상, 민감정보 포함, 또는 외부 불법 접근인 경우 개인정보보호위원회·KISA 신고 대상. [법률 확인 필요]
5. 재발 방지: 원인 수정, 키 교체, 처리방침·런북 갱신, 기록 보관.

### 인증 키 교체와 세션 폐기

1. 전체 세션을 종료해야 하는 사고라면 외부 접속을 차단하고 로그·상태를 보관한 뒤 `C stop backend`로 토큰 발급과 갱신을 멈춥니다. `.env.beta`에서 `JWT_SECRET`과 `JWT_ADMIN_SECRET`을 각각 새 난수 값으로 교체합니다. 두 키는 서로 달라야 합니다.
2. 권한 있는 운영 MySQL 세션에서 Salus 데이터베이스를 선택하고 아래 트랜잭션을 실행합니다. 서명 키를 교체하면 기존 액세스 토큰은 거부됩니다. 이 트랜잭션은 DB에 남은 리프레시 토큰과 관리자 세션도 폐기합니다. 폐기 건수를 기록합니다.

   ```sql
   START TRANSACTION;
   UPDATE refresh_tokens SET revoked_at = CURRENT_TIMESTAMP WHERE revoked_at IS NULL;
   SELECT ROW_COUNT() AS revoked_refresh_tokens;
   UPDATE admin_sessions SET revoked_at = CURRENT_TIMESTAMP WHERE revoked_at IS NULL;
   SELECT ROW_COUNT() AS revoked_admin_sessions;
   COMMIT;
   ```

3. 관리자 TOTP 암호화 키가 유출됐다면 `ADMIN_TOTP_ENCRYPTION_KEY`를 새 32바이트 난수의 Base64 값으로 교체합니다. 기존 등록은 새 키로 읽을 수 없으므로 영향받은 관리자마다 `ADMIN_ID`에 그 관리자 ID를 지정하고, 서버 전용 터미널에서 `C run --rm --no-deps backend --spring.main.web-application-type=none --admin.cli.reset="$ADMIN_ID"`를 실행합니다. 임시 비밀번호는 출력에 한 번 표시됩니다. 복구 대상을 확인한 뒤 전달하고 만료 전에 비밀번호 변경과 TOTP 재등록을 완료합니다.
4. 교체한 설정으로 `C up -d --no-deps --force-recreate --wait backend`를 실행합니다. 외부 접속을 열기 전에 보호된 API에서 이전 액세스 토큰·리프레시 토큰을 거부하고, 새 사용자 로그인과 관리자 로그인이 정상인지 확인합니다.

### 다른 자격 증명

- DB 비밀번호는 서비스 계정과 root에 서로 다른 새 비밀번호를 지정하고, `.env.beta`의 `MYSQL_PASSWORD`와 `MYSQL_ROOT_PASSWORD`를 각 계정에 설정한 값으로 맞춥니다. 기존 데이터 볼륨에서는 Compose 환경 변수만 바꿔도 DB 계정의 비밀번호가 자동으로 바뀌지 않습니다. 같은 데이터 볼륨으로 MySQL과 백엔드를 재생성한 뒤 서비스 계정 연결과 암호화 백업을 확인합니다.
- 소셜 로그인과 외부 API의 비밀값은 발급 서비스에서 교체하고 이전 값을 폐기합니다. 운영 설정을 반영한 뒤 해당 연동을 확인합니다.
- 백업 키는 새 백업에 새 키를 사용하고, 백업 파일마다 어느 키가 필요한지 비밀값 없이 기록합니다. 기존 암호화 백업을 보관해야 하는 동안에는 이전 키를 분리해 보관하고 복구 가능 여부를 확인합니다.
