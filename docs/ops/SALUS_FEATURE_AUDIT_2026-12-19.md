# Salus 기능 점검표 · 76개 항목 재조사

2026-12-27 KST · 18692a1과 미커밋 변경 포함 · 웹 베타 기준 · 최초 점검 12월 19일

## 지금 결정할 일

**첫 방문 U01, 회원 관리 U02, 개인정보 관리 U03, 동의 A09와 채팅 복구 U04, 대화 기억 U05, 검색 한도 U06을 웹 베타 기준으로 완료했다.** 다음 항목은 A07 실제 메일 수신과 두 기기의 재로그인 확인이다. 운영 배포와 실결제 검증은 별도다.

| 구분 | 완료 / 전체 | 완료율 | 검증 대기 | 부분 구현 | 미착수 |
|---|---:|---:|---:|---:|---:|
| P0 공통 | 7 / 14 | 50.0% | 5 | 2 | 0 |
| P0 조건부 | 0 / 13 | 0.0% | 9 | 4 | 0 |
| P1 | 24 / 31 | 77.4% | 0 | 7 | 0 |
| P2 | 0 / 12 | 0.0% | 0 | 4 | 8 |
| P3 | 0 / 6 | 0.0% | 0 | 0 | 6 |
| 합계 | 31 / 76 | 40.8% | 14 | 17 | 14 |

**분모는 서비스 전체 개발량이 아니라 기존 점검표의 인수 조건 76개다.** 이미 작동하던 회원·피드·주문도 여러 상황을 묶은 기준 하나가 남으면 완료 수에는 넣지 않았다. 검증 대기는 주요 구현을 찾았지만 해당 시나리오의 증빙이 더 필요한 항목이다. 부분 구현은 동작·정책 중 빠진 것이 있다. 미착수는 해당 목표의 전용 구현을 확인하지 못한 항목으로, 관련 기반 기능이 있을 수 있다. 네 상태는 중복 없이 한 번씩 집계한다.

## 영역별 완료율

| 구분 | 완료 / 전체 | 완료율 | 검증 대기 | 부분 구현 | 미착수 |
|---|---:|---:|---:|---:|---:|
| 건강정보·검진 | 11 / 12 | 91.7% | 0 | 1 | 0 |
| 식사 기록 | 5 / 5 | 100.0% | 0 | 0 | 0 |
| 내 레시피 | 4 / 4 | 100.0% | 0 | 0 | 0 |
| 회원·개인정보 | 5 / 9 | 55.6% | 3 | 1 | 0 |
| AI 채팅·응답 | 4 / 5 | 80.0% | 1 | 0 | 0 |
| 운영·품질·지원 | 1 / 8 | 12.5% | 1 | 6 | 0 |
| 피드·신고 | 1 / 7 | 14.3% | 4 | 2 | 0 |
| 결제·구독 | 0 / 7 | 0.0% | 3 | 4 | 0 |
| 음성·앱 | 0 / 3 | 0.0% | 2 | 0 | 1 |
| 커뮤니티 확장 | 0 / 8 | 0.0% | 0 | 2 | 6 |
| 생활·건강 확장 | 0 / 5 | 0.0% | 0 | 1 | 4 |
| 회원 간 채팅 | 0 / 3 | 0.0% | 0 | 0 | 3 |
| 합계 | 31 / 76 | 40.8% | 14 | 17 | 14 |

완료 판정은 현재 구현과 기존 웹 모의 검증·단위 시험 기록을 함께 봤다. 모바일 실기기는 V02로 따로 관리한다. 세부 범위는 다음과 같다.

- A14 프론트 로그 정리는 완료됐다. 원래 항목에는 외부 전송과 삭제 기준도 들어 있다.
- D05 이용 횟수는 로그인 이후 서버가 접수한 채팅 요청 기준이다. 실제 모델 실행 횟수나 결제 한도와 구별한다.
- D09는 재료와 조리법에서 식단 제한 관련 표현을 찾아 보여 준다. 실제 영양 성분이나 식단 적합성은 확정하지 않는다.
- H04의 불확실 입력은 후보 밖·미완성 입력 안내를 기준으로 삼았다. 사전 밖 용어의 실제 판정은 별도다. D03은 개별 관리 기준을 통과했지만 삭제 후 재전송 결함도 V40부터 차단한다. 적용 전에 이미 삭제된 간식의 요청 번호는 복구할 수 없다.

## 권장 개발 순서

1. **기록 교정과 복구** · A02와 H06~08을 검증했고 D03의 삭제 후 재전송을 차단했다. A03~05는 웹 베타 회귀를 통과했다.
2. **공개 전 공통 확인** · A07~10 메일·연동·동의·탈퇴, A11~12 관리자·복원, A14 외부 전송을 확인한다. A13과 U04는 함께 다룬다. 오래 걸리는 요청에서 취소 후 질문이 복원되는지 본다. 음성이 켜져 있다면 V01도 이 단계에서 진행한다.
3. **매일 쓰는 경로** · H01·H03·H05·H09와 U01~06은 가입 직후 입력과 복구 흐름에서 검증한다. U11·U12는 화면별로 함께, U09·10·13은 공개 범위에 맞춰 준비한다.
4. **기능별 공개 조건** · 피드는 F01~05와 U08·C09, 결제는 B01~06과 U07, 앱은 V02를 완료한 뒤 각자 공개를 판단한다. 12월 16일 기록은 피드·결제 꺼짐과 음성 켜짐이다. 이번에 운영 설정을 조회하거나 바꾸지 않았다.
5. **확장** · C01~03 프로필·팔로우 → C04~05 인기 추천 실험 → C06 작성자 랭킹 → C07~08 알림·탐색 순을 권한다. E01~03은 반복 사용 수요로 결정한다. M01~03 회원 채팅은 차단·신고 운영이 준비된 뒤 검토한다. M04~06은 수요 검증 후 결정한다. P2·P3를 모두 기다리지 않고 기본 기록·복구가 안정되면 LLM 품질 개선에 집중한다.

## 단순한 화면을 위한 규칙과 적용안

[이모기 #6](https://www.instagram.com/reel/DgPGFBDT9uA/)의 2초 로딩 비교와 [#26](https://www.instagram.com/leem0gi/reel/DhFM6YdtGfk/)의 기간 전환 예시를 확인했다. 목록의 틀을 유지하고 선택 변화에만 짧게 반응하는 방향을 제안한다. [토스 UX Writing](https://toss.tech/article/design-motivation)의 한 화면 한 메시지, [NNgroup 영상 설명](https://www.youtube.com/watch?v=qlKWPNgPjmw)의 보조 선택지 단계적 공개, [Apple Design 세션](https://developer.apple.com/videos/play/wwdc2026/250/)의 시각적 위계와 명확한 조작 단서를 함께 참고했다. 아래는 구현 전 제안이다.

| 화면 | 먼저 보일 것 | 다음 동작과 실패 처리 |
|---|---|---|
| 첫 방문·채팅 U01·04 | 질문 한 줄과 보내기. 예시는 두 개까지 | 로그인 뒤 작성문 복원. 생성 중 서버가 확인한 상태와 중단 표시. 시간 초과 시 질문 편집 후 재전송. 가짜 진행률과 미검증 초안은 숨김 |
| 검진 A01·02·H06 | 검진일, 입력값과 단위, 저장 버튼 하나 | 선택 수치만 펼치기. 첫 오류로 이동. 예시 배지·복귀·의료 안내는 항상 보이게 하고 예시 저장은 계속 차단 |
| 건강 H02·04 | 선택한 항목과 개수, 대표 후보, 검색 | 전체 목록은 펼치기. 미추가 글자·등록 실패·조회 불가를 해당 입력 옆에 표시. 알레르기 경고는 접지 않기 |
| 달력 D02·05 | 오늘 끼니와 ‘식사 추가’. 예를 들어 ‘기록한 2끼 합계 820 kcal’ | 일부 미상이면 ‘열량을 아는 1끼 450 kcal · 1끼 미상’. 직접 입력을 기본으로 하고 최근·저장본·추천은 한 단계에서 선택. 주·월 전환은 선택 표시만 이동 |
| 내 레시피 D06·09 | 검색과 제목, 알레르기 결과 | 출처와 편집은 상세로. 확인 실패와 겹침은 본문 위에 유지. 실패 시 다시 확인 제공 |
| 피드 F05·C04 | 최신·인기와 글 목록 | 첫 조회만 실제 크기와 같은 자리 표시. 새로고침은 기존 글 유지. 빈 목록·실패·준비 중을 구분해 재시도 제공 |
| 계정·결제 B05·U07 | 상품·금액·주기·현재 상태 | 결과가 불확실할 때는 ‘주문 확인’을 강조하고 중복 주문 방지. 해지와 환불은 별도 경로 |

**공통 제안** · 한 화면에 강조색 버튼 하나, 여백 8·16·24, 본문 16, 터치 영역 48 이상을 기본안으로 쓴다. 움직임 줄이기 설정에서는 정적으로 전환한다. 360px 폭·글자 200%·키보드·다크 모드에서 가림과 초점 복귀를 확인한다. 변경 전후로 한 끼 기록까지의 탭 수, 중단 뒤 재전송 성공률, 미완성 검색어 저장 건수와 이탈을 비교한다. 입력 원문은 수집하지 않는다.

## 읽는 법

원본 ID·제목·인수 문구를 유지했다. 체크한 항목만 완료다. 파일명은 frontend/src 아래 screens·components·components/health·navigation·features/health 또는 backend/src/main/java/com/salus/healthytable 아래 controller·service·security 기준이다. LAUNCH_GATE.md는 docs/ops, handoff.md는 로컬 .codex-review의 이전 검증 기록이다. 미착수 근거는 가장 가까운 기존 경로와 아래 API 목록을 함께 대조한다.

## P0 · 일반 공개 전 공통 확인

- [x] A01 검진 예시 분리 · 예시는 체험 화면 안에만 두고 저장·추천에는 보내지 않는다. 예시를 일부 고쳐도 실기록과 섞이지 않고 기존 초안으로 돌아올 수 있다.
  - **완료** · 예시 수정·반복 중 저장 차단, 복귀 시 원래 작성분과 수동 BMI 복원. 모의 웹 확인. 근거 · HealthCheckupScreen.js:197–246,426 · handoff.md:195
- [x] A02 검진 오입력 복구 · 본인이 기록을 정정·삭제하고 최신 분석과 다음 채팅에 반영되는지 확인한다. 마지막 기록 삭제 시 자료 없음으로 표시한다.
  - **완료** · 본인 이력의 정정·삭제, 타 회원 차단, 이전 버전 거절, 삭제한 요청 차단을 확인했다. 최신 분석과 다음 채팅에 전달할 검진 정보가 갱신되고 마지막 삭제 후 빈 상태로 돌아간다. 근거 · CheckupHistoryService.java:79–98 · HealthCheckupMySqlIT.java:113–171 · HealthCheckupScreen.js:328–377
- [x] A03 건강정보 실패 경로 · 미입력, 명시한 제한, 읽기 실패, 해석 불가를 구별한다. 실패 시 개인화 추천을 보류하고 재시도 후에만 재개한다.
  - **완료** · 건강정보 손상 시 보류한 뒤 같은 대화의 재시도에서 등록 제한을 다시 적용하며, 이후 정상 조회까지 확인했다. 사전 밖 이름은 문자 비교 한계를 표시한다. 근거 · ChatServiceSafetyTest.java:385 · MyRecipeAllergyCheckServiceTest.java · HealthProfileListConverter.java:18
- [x] A04 안전 회귀 · 등록 알레르기와 ‘빼고’ 요청, 대체 재료, 후속 수정, 저장 카드 재사용을 함께 검증한다. 불명확한 원재료를 안전하다고 표시하거나 미검증 초안을 노출한 사례가 없도록 한다.
  - **완료** · 실모델 알레르기·대체재 4건과 녹화 응답 8건 통과. 저장 카드 재사용·후속 수정·미검증 초안 차단은 서비스 회귀 시험으로 확인했다. 근거 · ChatServiceSafetyTest.java:340,593,733,1545 · 아래 검증 기록
- [x] A05 계정 경계 · 같은 브라우저에서 A 로그아웃 후 B 로그인, 뒤로 가기, 늦은 응답, 만료·재로그인을 거쳐도 A의 채팅·검진·식단·결제 상태가 B 화면에 남지 않는다.
  - **완료** · 모의 웹에서 세션 만료·재로그인·뒤로 가기와 타 계정 주문 복귀를 확인했다. 이전 계정의 지연된 결제 성공 응답은 별도 화면 로직 시험에서 무시됐다. 근거 · AppNavigator.js:350,654 · PaymentResultScreen.js:28–50 · PaymentServiceTest.java:204
- [x] A06 DB 검증 · 격리 MySQL에서 신규 설치와 V37→V38 적용, 엔티티 검증, CI의 *MySqlIT를 실행한다. 회원·결제·공유 경합 및 중복 저장 결과를 남긴다.
  - **완료** · 격리한 신규 DB와 V37→V38→V40 업그레이드 DB에서 각각 Hibernate 검증과 MySQL 통합 테스트 16개 클래스 110건이 모두 통과했다. 기존 회원과 토큰의 세션 버전 0, 기존 검진 체중 유지와 수정 버전 0을 확인했다. 근거 · .github/workflows/ci.yml:45–93 · 아래 검증 기록
- [ ] A07 이메일 복구 · 테스트 메일로 가입과 재설정, 코드 만료·재사용·재전송 제한을 확인한다. 재설정 직전 두 기기의 기존 토큰을 다시 사용할 수 없는지 검증하고 폼 설명을 맞춘다.
  - **검증 대기** · 테스트 메일의 인증 코드로 가입과 재설정을 마쳤다. 만료·재사용·재요청 제한과 기존 토큰 폐기를 검증했다. 실제 메일 수신과 두 기기에서 재로그인 확인이 남았다. 근거 · EmailAuthForm.js:80–123 · EmailAuthMySqlIT.java:80–143
- [ ] A08 로그인 연동 · 지원하는 각 소셜 공급자에서 신규·기존·취소·같은 이메일·연결 실패·재인증을 확인한다. 다른 회원과 자동 병합되지 않고 원래 화면으로 복귀해야 한다.
  - **검증 대기** · 네이버 응답 처리 중복을 제거하고 연결 취소 후 대기 요청을 폐기한다. 제공자 인증 실패는 세션 만료와 구분한다. 실제 제공자별 가입·취소·동일 이메일·복귀는 미확인이다. 근거 · AuthContext.js:307–375 · LoginMethodController.java:137–187
- [x] A09 동의 · 필수 누락·연령 미충족·문서 버전 변경·조회 실패 시 서버 저장 제한과 복구를 확인한다. 거절해도 로그아웃·정책·계정 삭제 진입이 가능해야 한다.
  - **완료** · 서버 테스트에서 누락·이전 버전·연령 조건과 검진·건강정보 저장 및 채팅 제한을 검증했다. 모의 웹에서 동의 조회 503 후 계정 설정·탈퇴 진입과 재조회 복구를 확인했다. 근거 · ConsentServiceTest.java:43–114 · HealthProfileControllerTest.java:190 · HealthCheckupControllerTest.java:263 · ChatControllerTest.java:210 · AppNavigator.js:781–790
- [ ] A10 탈퇴 · 비밀번호/소셜 재인증, 진행 주문 차단과 해소, 구독 갱신 중단, 탈퇴 후 로그인·저장 불가를 확인한다. 건강·검진·대화·기억·파일·공유·신고 사본·백업별 잔존 범위를 정책과 대조한다.
  - **검증 대기** · 탈퇴 확인 수단 선택과 취소, 비밀번호 재확인 흐름을 모의 시험했다. 주문 경합은 MySQL에서 검증했다. 실제 소셜 재인증과 구독·신고 사본·백업 등 잔존 범위 대조가 남았다. 근거 · AccountSettingsScreen.js:204–279 · AccountDeletionPaymentMySqlIT.java
- [ ] A11 운영자 경계 · 공개 호스트에서 관리자·관제 API 분리, 관리자 TOTP 등록·로그아웃·만료, 읽기 전용 역할의 조치 거부를 확인한다.
  - **검증 대기** · 공개 경로 차단과 TOTP 구현. 배포 환경에서 만료·로그아웃·조회 전용 역할을 대조한다. 근거 · frontend/deploy/nginx.conf:17–19 · AdminAuthController.java:35–75 · AdminModerationController.java:28–33
- [ ] A12 장애 복구 · 최신 백업을 별도 환경에 복원해 회원·식단 조회까지 점검한다. 암호화한 외부 보관 위치, 보관 기한, 복원 담당자와 장애 공지 수단을 기록한다.
  - **부분 구현** · V37 임시 복원 기록이 있다. V38 복원 후 실제 조회, 외부 보관·담당자·장애 공지 결정을 마친다. 근거 · LAUNCH_GATE.md:13–15
- [ ] A13 대기 시간 · 운영과 동일한 제한으로 정상·저전력·동시 요청에서 첫 응답, 전체 지연, 시간 초과율을 측정한다. 취소·시간 초과 시 대기 표시가 끝나고 실패 초안이 저장되지 않아야 한다.
  - **검증 대기** · 이전 저전력 해제 실측 중앙값 92초, 운영 한도 초과 1건. 동시 요청의 첫 반응·완료·취소 후 저장 여부를 측정한다. 근거 · LAUNCH_GATE.md:94–98 · ChatController.java:256–272
- [ ] A14 개인정보 노출 점검 · 로그·외부 검색어·오류 수집·공유 미리보기에서 식별자, 건강 원문, 인증값, 결제 정보를 점검한다. 지원에 필요한 최소 항목과 삭제 기준을 정한다.
  - **부분 구현** · 외부로 나가는 검색어는 건강 상태·질환·약이 섞이면 보내지 않는다. 검색 실패와 DB 중복 오류의 원문(검색어, 이메일·닉네임)을 서버 로그에 남기지 않는다. 공유 미리보기는 고정 문구다. 프론트 오류 로그도 허용 목록만 남긴다. 결제사·검색 업체로 가는 항목과 로그 보존 기간을 정해야 한다. 근거 · ExternalSearchQueryPolicy.java · application.properties SqlExceptionHelper · DuckDuckGoSearchEngine.java · logger.js:10–32

## P0 · 해당 기능을 열기 전

### 피드

- [ ] F01 공개 범위 확정 · 피드 게시 권리, 출처 제한, 신고·삭제·차단, 신고 사본 보관과 이의제기 창구를 문서·동의 버전·공유 직전 안내에 일치시킨다.
  - **부분 구현** · 공유 기능은 있으나 게시물 규정과 이의제기 절차, 동의 버전과 공개 직전 안내를 맞춰야 한다. 근거 · TermsScreen.js:53–56 · LAUNCH_GATE.md:18
- [ ] F02 공개본 검증 · 두 회원으로 직접 작성본과 외부 출처본을 공유한다. 실명·건강 프로필·비공개 메모·비공개 단계가 노출되지 않고 원본 변경과 공유 삭제 결과가 안내와 맞아야 한다.
  - **검증 대기** · 공유본과 출처별 제한 구현. 두 회원으로 원본 변경 전후 공개 필드와 삭제 결과를 비교한다. 근거 · MyRecipesScreen.js:144–179 · FeedService.java:292
- [ ] F03 신고 처리 · 게시글과 댓글 신고 → 관리자 검토 → 숨김/기각/해제 → 사용자 재조회까지 확인한다. 직접 링크·인기·답글에도 같은 정책이 적용된다.
  - **검증 대기** · 신고·숨김·기각·해제와 재조회 구현. 지워진 글의 신고를 여러 관리자가 동시에 처리하면 드물게 교착으로 실패하던 문제를 고치고 MySQL에서 되풀이해 확인했다. 실제 관리자 계정으로 화면 흐름을 확인한다. 근거 · ModerationService.java act · FeedModerationMySqlIT.java
- [ ] F04 차단·제한 · 차단/해제, 삭제된 부모 댓글, 반복 좋아요·신고·공유 재전송을 확인한다. 일치 없음과 확인 불가를 유지하고 새 집계에서도 숨긴 글이 노출되지 않는다.
  - **검증 대기** · 차단과 집계 제외 구현. 해제·중복 전송·삭제된 부모·확인 불가 상태를 조합 검증한다. 근거 · FeedController.java:126–138 · FeedService.java:215–220 · FeedWriteQuota.java:129
- [ ] F05 비활성 상태 · 플래그가 꺼지면 상세 링크·공유 요청은 차단되고 메뉴와 소개에 준비 상태가 일치한다. 켜기 전 빈 피드·조회 실패를 구분한다.
  - **검증 대기** · 비활성 화면과 서버 검사 구현. 꺼진 상태의 소개·메뉴·공유·직접 링크와 빈 목록·실패 표시를 대조한다. 근거 · FeedScreen.js:166–168,662 · FeedService.java:220

### 결제와 월 구독

- [ ] B01 판매 환경 분리 · 설정 누락·꺼짐·테스트·판매 상태에서 상품명, 가격, 기간, 자동결제 여부가 정확하다. 테스트 문구와 실제 채널이 일치한 경우만 주문을 허용한다.
  - **부분 구현** · 결제 완료로 인정하기 전에 주문에 쓰기로 한 채널로 낸 결제인지 확인한다. 같은 상점의 테스트 채널로 낸 결제나 채널을 읽을 수 없는 결제는 이용권을 주지 않는다. 채널 종류(TEST·LIVE)를 설정에 적지 않으면 결제를 받지 않고, 테스트 채널이면 결제 화면에 실제 대금이 청구되지 않는다고 알린다. 적은 종류와 실제 채널이 다른지는 첫 결제가 끝나야 로그로 알 수 있으므로, 실제 포트원 응답으로 채널 키와 종류를 대조하는 일이 남았다. 근거 · PaymentService.java requireOrderChannel·paymentAvailable · UpgradeScreen.js · PaymentServiceTest.java
- [ ] B02 일회권 · 테스트 채널에서 성공·취소·금액/계정 불일치·중복 클릭·리디렉션 유실·웹훅 중복과 순서 역전을 검증한다. 주문 하나에 이용 기간이 한 번만 반영된다.
  - **검증 대기** · 주문·검증·웹훅 구현. 테스트 결제사에서 금액 불일치, 응답 유실, 중복·역순 통지를 검증한다. 근거 · PaymentController.java:42–75 · PaymentService.java:115–237
- [ ] B03 월 구독 · 최초 승인·갱신·말일·실패·재시작·해지 경합·탈퇴를 시험한다. 해지 후 잔여 기간 유지, 다음 청구 없음과 1회권 중복 방지를 확인한다.
  - **검증 대기** · 구독 등록·활성화·해지 구현. 말일 갱신과 결제 실패, 해지·탈퇴 경합 및 기간 중복을 검증한다. 근거 · MonthlySubscriptionController.java:16–21 · MonthlySubscriptionService.java:51–99,132
- [ ] B04 환불 운영 · 구독 해지와 환불을 분리한다. 주문 식별 → 접수 → 운영자 처리 → 결제사 결과 대조 → 잔여 기간 반영 → 회원 안내까지 확인한다. 부분 취소 지원 범위를 명시한다.
  - **부분 구현** · 환불 통지 반영과 구독 해지는 있다. 환불 접수·부분 취소 기준·운영자 대조·회원 안내가 남았다. 근거 · PaymentService.java:43 · MonthlySubscriptionController.java:21 · admin/src/App.jsx:53–59
- [ ] B05 결과 미확정 · 앱 종료·통신 단절·다른 계정 복귀 시 새 결제 없이 기존 주문을 재조회한다. 장기 미확정 건은 운영자가 찾아 처리할 수 있어야 한다.
  - **부분 구현** · 재결제 전 상태 확인에 더해, 30분이 지난 미확정 주문을 관리자 대시보드에서 찾는다. 처리 중에 멈춘 월 결제는 기간과 상관없이 먼저 보인다. 조회만 하며 확정은 결제사 화면에서 대조한다. 계정 전환 후 복구 확인이 남았다. 근거 · AdminDashboardController.java /unconfirmed-orders · Dashboard.jsx · MemberSelfServiceMySqlIT.java
- [ ] B06 권한 일치 · 무료·PLUS·만료·환불 직후 검색 한도와 음성 접근을 화면과 서버에서 대조한다. 알레르기 확인은 공통으로 유지한다.
  - **검증 대기** · 검색 한도와 음성 접근이 요청마다 같은 이용권 판정(등급·만료 시각)을 읽는다. 만료·등급 회수 직후 바로 무료 한도로 바뀌는 것을 단위 시험으로 확인했다. 알레르기 확인은 등급을 보지 않는다. 실제 결제·환불 직후 화면 대조가 남았다. 근거 · User.java hasActivePlus · NewDishSearchQuotaTest.java · VoiceCookingServiceTest.java · PaymentServiceTest.java

### 음성·앱 배포

- [ ] V01 음성 · 권한 거부, 마이크 분리, 중간 끊기, 재생 중 재발화, 전사 실패, 다른 회원 카드, 화면 이탈을 재현한다. 녹음 종료와 텍스트 복귀를 확인한다.
  - **검증 대기** · 웹 음성 경로가 있다. 마이크 권한·분리·이탈·전사 실패와 녹음 종료를 기기에서 확인한다. 근거 · ChatScreen.js:442,560–566 · VoiceCookingController.java:38–91 · LAUNCH_GATE.md:21
- [ ] V02 앱 배포 전 · iOS·Android 실기기에서 로그인 콜백·키보드·뒤로 가기·저장소·세션·화면 읽기를 점검한다. 지원하지 않는 웹 결제나 음성 진입을 노출하지 않는다.
  - **검증 대기** · Android 설정 검사가 있다. 양 플랫폼 실기기에서 로그인부터 접근성, 지원하지 않는 진입점까지 확인한다. 근거 · .github/workflows/ci.yml:270 · ChatScreen.js:560–566

## P1 · 먼저 완성할 사용자 경험

### 건강정보와 검진

- [x] H01 선택형 첫 설정 · ‘피할 재료 등록 / 나중에’로 시작한다. 알레르기와 단순 기피를 설명하고, 미입력을 ‘없음’으로 채우지 않는다.
  - **완료** · 건강 정보가 모두 비었으면 ‘피할 재료 등록 / 나중에’를 먼저 보여 주고 알레르기와 싫어하는 재료의 차이를 설명한다. 채팅에서는 그 대화의 첫 레시피 답변에만 일반 레시피로 답했다고 알리고 등록 화면으로 잇는다. ‘나중에’를 눌러도 알레르기 없음으로 저장하지 않는다. 근거 · HealthScreen.js · RecipeBasis.js · PersonalizationBasis.java · personalization.test.mjs
- [x] H02 알레르기 빠른 입력 · 빈 칸에서도 자주 쓰는 후보를 보여 준다. 초성·다른 표기·띄어쓰기 검색과 여러 개 선택, 잘못 선택한 항목 취소를 지원한다.
  - **완료** · 대표·전체 후보, 초성·별칭·공백 검색, 다중 선택·삭제 지원. 검색어와 낱자는 저장하지 않으며 엔터도 자동 등록하지 않는다. 근거 · profileModel.js:14–18,122–145 · HealthProfileCard.js:54–82,128,188 · HealthScreen.js:146 · handoff.md:241–244
- [ ] H03 약 이름 찾기 · 제품명·성분명으로 후보를 좁히고 표기·함량·출처를 확인한 뒤 선택한다. 동명이거나 검색이 실패하면 임의 확정하지 않고 직접 입력값을 유지한다.
  - **부분 구현** · 고정 후보 7개와 직접 입력 지원. 제품·성분·함량·출처 확인과 검색 실패 시 원문 유지가 필요하다. 근거 · profileModel.js:50–57
- [x] H04 저장 전 확인 · 선택한 항목, 아직 추가하지 않은 입력, 중복·개수 초과, 해석이 불확실한 항목을 구분한다. 두 창의 충돌·저장 실패·이동 취소에서 작성분이 사라지지 않는다.
  - **완료** · 미추가·후보 밖 문구·제한·변경 표시, 충돌 시 추가분 병합과 삭제 재선택, 이탈 취소·오류 보존을 웹 기준으로 확인. 근거 · HealthScreen.js:90–116,146,216–265 · HealthProfileCard.js:157–193 · AppNavigator.js:232 · handoff.md:249,258
- [x] H05 건강 상태·제한·목표 · 카테고리·검색·직접 입력·일괄 선택을 지원한다. 목표와 강제 제한이 겹치면 제한을 유지하고 사용자가 고칠 수 있다.
  - **완료** · 저장하기 전에 후보를 여러 개 이어서 고르고 한 번에 저장한다. 식단 제한과 건강 목표를 함께 등록하면 제한을 먼저 지키라는 문장을 AI에 보낸다. 채팅·내 레시피·Agent가 같은 제한별 재료 규칙을 쓰고, 채식·비건·페스코에 어긋나는 새 레시피는 내보내지 않는다. 나머지 제한은 확인할 재료를 알린다. 후보는 종류별로 묶어 보여 주고, 건강 상태는 재료 주의를 함께 보여 주는 것과 AI에 참고로만 전달하는 것을 나눠 적는다. 근거 · DietRestrictionReview.java · RecipeDraftValidator.java · HealthProfileCard.js · profileModel.js groupSuggestions
- [x] H06 검진 입력 · 날짜 선택, 숫자 키패드, 단위와 오류 위치, 첫 오류 이동, 부분 입력을 점검한다. 입력하지 않은 값을 0으로 채우지 않는다.
  - **완료** · 웹 날짜 선택·몸무게 범위 오류 시 첫 입력 초점 이동·체중만 저장을 확인했다. 숫자 키패드 설정과 단위 표시, 공백과 0 구분도 확인했다. 네이티브는 날짜 직접 입력이며 실기기 미검증이다. 근거 · HealthCheckupScreen.js:379–387,562–587 · checkupHistory.test.mjs:13–22
- [x] H07 검진 이력 · 날짜별 조회와 이전 결과 비교, 같은 날 중복 안내를 추가한다. 과거 기록을 나중에 입력해도 최신 분석 기준일이 정확하다.
  - **완료** · 날짜별 이력, 이전 검진 선택 및 비교, 같은 날 안내, 과거 자료 추가 후 최신 기준 유지 확인. 기존 중복일은 순번으로 구분한다. 구형 클라이언트의 등록 요청은 호환을 위해 중복일을 허용한다. 근거 · CheckupReport.js:59–149 · CheckupHistoryService.java:40–64
- [x] H08 저장 결과 복구 · 응답 유실 직후 새로고침해도 제출 번호로 결과를 확인한다. 중복 기록이 생기지 않고 데이터가 없을 때와 읽지 못했을 때를 구분한다.
  - **완료** · 모의 서버에서 저장 후 응답을 끊었다. 직접 확인과 같은 탭에서 웹 앱 재시작 모두 제출 번호를 조회했고 이력은 한 건씩만 늘었다. 이탈 경고가 있는 브라우저 기본 새로고침은 별도 미확인이다. 빈 이력과 잘못된 응답을 구분한다. 근거 · HealthCheckupScreen.js:152–214 · HealthCheckupMySqlIT.java:73–108
- [x] H09 개인화 투명성 · 답변에서 참고한 프로필 항목과 검진 기준일을 본인에게만 설명하고 수정으로 연결한다. 반영하지 못한 정보도 구분한다.
  - **완료** · 레시피 답변마다 재료와 비교한 항목, AI에 참고로 전달한 항목, 쓰지 못한 항목과 검진 기준일을 접어서 보여 주고 수정 화면으로 잇는다. 로그인한 본인 응답에만 담고 대화 기록·저장 카드·복사·공유에는 넣지 않는다. 다시 연 대화에서는 보이지 않는다. 근거 · PersonalizationBasis.java · ChatSafetyContextService.java withBasis · RecipeBasis.js

### 식사 기록과 내 레시피

- [x] D01 직접 기록 · 빈 끼니에서 ‘직접 입력 / 내 레시피 / 추천받기’를 선택한다. 텍스트 한 줄만으로 AI 호출 없이 저장·재조회한다.
  - **완료** · 빈 끼니에 직접 입력·내 레시피·최근 식사·추천 선택이 있다. AI 없이 저장·재조회 및 충돌 처리를 모의 웹에서 확인. 근거 · CalendarScreen.js:744–850 · MealLogController.java:53 · handoff.md:259
- [x] D02 기록 수정 · 메뉴·양·날짜·끼니를 수정한다. 이미 채워진 끼니는 교체 전 확인하며 기존 메뉴와 다른 끼니가 의도치 않게 사라지지 않는다.
  - **완료** · 메뉴·인분·총열량·날짜·끼니 수정, 교체와 레시피 연결 해제 확인, 양쪽 날짜의 충돌 차단을 구현했다. 이전 클라이언트의 버전 없는 저장·삭제는 호환된다. 근거 · MealLogService.java:202 · CalendarScreen.js:366,894 · MealLogMySqlIT.java
- [x] D03 간식 · 한 날짜에 두 개 이상 추가하고 하나만 수정·삭제한다. 이미 저장된 간식 묶음도 계속 읽을 수 있어야 한다.
  - **완료** · 개별 추가·수정·삭제와 기존 묶음 호환. 한 건·마지막 건·묶음 삭제 후 같은 요청 재전송을 거절한다. 다른 회원·날짜 또는 새 요청으로 같은 간식 추가는 가능하다. 근거 · MealLogService.java:175–212,278–294 · MealLogMySqlIT.java:165–202
- [x] D04 기록 재사용 · 저장한 레시피·최근 식사를 다른 날짜에 기록한다. 원본을 수정해도 과거 기록이 바뀌지 않는다.
  - **완료** · 내 레시피 및 최근 최대 12개에서 복사한다. 끼니는 이름·알려진 열량, 간식은 이름만 옮긴다. 이탈 직후 저장은 재조회 때 반영될 수 있다. 근거 · CalendarScreen.js:716–833 · handoff.md:271–275
- [x] D05 통계 · 열량 미상과 0을 구분하고 인분 변경·삭제·월 경계 후 일/주/월 합계를 비교한다. AI 이용 횟수와 실제 식사 수를 구분한다.
  - **완료** · 열량 미상과 0, 인분·날짜·삭제 합계, 식사 수와 채팅 접수 횟수·AI 활동 일수를 구분한다. 과거 AI 사용일의 알 수 없는 횟수는 미집계로 표시한다. 근거 · ChatController.java:223 · features/meals/summary.js:86 · ActivityLogMySqlIT.java
- [x] D06 내 레시피 찾기 · 제목·재료 검색, 즐겨찾기, 최근 수정순과 작성 경로 필터를 제공한다. 더 보기 이전의 전체 저장본을 검색할 수 있다.
  - **완료** · 현재 제목·재료 전체 검색, 직접 작성·채팅 필터와 개인 즐겨찾기, 최근 수정순 커서 조회를 구현했다. 근거 · MyRecipesScreen.js:122,497 · UserRecipeMySqlIT.java:236
- [x] D07 작성·수정 · 빈 재료·순서·인분 오류를 해당 줄에 표시한다. 뒤로 가기와 저장 실패 시 복구하고 다른 창과 충돌하면 변경 전후를 보여 준다.
  - **완료** · 입력란별 줄 번호와 숫자 오류, 로그인 세션 안의 초안 복구, 409 발생 시 최신 저장본과 내 초안 비교 후 선택을 확인했다. 새로고침·로그아웃 시 초안은 사라진다. 근거 · MyRecipesScreen.js:368,387,657 · recipeEditor.test.mjs
- [x] D08 저장 신뢰성 · 같은 카드 연타, 출처 없는 텍스트, 삭제된 원본, 공유 중 삭제를 시험한다. 내 레시피 저장과 식사 기록 성공 표시가 구분된다.
  - **완료** · 카드 ID 누락과 연타를 차단한다. 삭제한 대화의 카드는 다시 저장할 수 없으며 기존 저장본은 유지한다. 공유와 삭제가 겹치면 공유본이 보존되거나 원본 없음으로 종료된다. 근거 · ChatScreen.js:1405 · UserRecipeMySqlIT.java:128,166 · FeedMySqlIT.java:164
- [x] D09 다시 요리하기 · 예전 저장본 또는 수정한 레시피를 재사용할 때 현재 등록한 제한으로 다시 확인한다. 확인에 실패한 상태를 정상으로 표시하지 않는다.
  - **완료** · 현재 등록한 알레르기와 식단 제한을 별도로 비교한다. 기본 7종에 대해 관련 표현을 표시한다. 직접 쓴 미지원 항목과 조회 실패, 오래된 버전을 구별한다. 근거 · MyRecipeAllergyCheckService.java:72 · MyRecipesScreen.js:355 · recipeEditor.test.mjs

### 회원·채팅·운영

- [x] U01 첫 방문 · 소개에서 게스트 질문→로그인→원래 목표로 복귀한다. 동의나 닉네임 등록 때문에 공유·작성 중인 내용이 사라지지 않는다.
  - **완료** · 모의 API를 사용한 웹에서 소개 질문을 로그인·동의 후 선택적으로 복원했다. 내 레시피로 복귀하고 닉네임 취소·저장 후 공유 메모가 유지됐다. 질문과 공유 메모는 자동 전송되지 않는다. 근거 · LoginScreen.js:168–175 · AppNavigator.js:726–734 · chatDrafts.js:26–36
- [x] U02 회원 관리 · 인증 메일 재요청 대기시간과 복구 안내를 제공한다. 이메일 비밀번호 변경, 연결 수단 해제, 전체 기기 로그아웃을 검토하고 마지막 로그인 수단은 보존한다.
  - **완료** · 재요청 대기와 남은 인증 시간, 받은 코드 재입력, 비밀번호 변경, 모든 기기 로그아웃과 소셜 연결 해제를 지원한다. 남겨 둘 로그인 수단을 검증한 뒤에만 해제한다. 근거 · EmailAuthForm.js:80–123 · AccountSettingsScreen.js:111–174 · AccountAccessService.java:26–68 · EmailAuthMySqlIT.java:123–166
- [x] U03 개인정보 관리 · 내 동의 내역·변경일과 철회 시 영향, 항목별 삭제와 내보내기 요청 경로를 제공한다. 건강 원문을 일반 문의에 복사하지 않는다.
  - **완료** · 본인 문서별 동의일·현재와 이전 버전, 개별 기록 관리 화면, 필수 동의 철회 영향과 내보내기 문의를 제공한다. 메일은 수신처와 제목만 채우며 사용자가 직접 전송한다. 근거 · ConsentController.java:26–30 · PrivacyControls.js:42–97 · AccountSettingsScreen.js:416–455
- [x] U04 채팅 복구 · 중단·429·네트워크 단절 후 마지막 질문을 편집해 재시도한다. 세션 이동 후 늦게 온 답이 다른 방에 나타나지 않는다.
  - **완료** · 답을 멈춘 마지막 질문을 ‘질문 수정’으로 입력창에 되돌려 고쳐 보낸다. 원래 질문은 함께 보내지 않는다. 429는 남은 초를 알려 주고, 연결 끊김과 함께 질문을 입력창에 복원한다. 모의 웹에서 세 경우와 재전송 후 질문이 한 번만 보이는 것을 확인했다. 서버에 이미 저장된 멈춘 질문은 대화방을 다시 열면 보인다. 근거 · ChatScreen.js editStoppedQuestion · stoppedQuestion.js · chatUsage.test.mjs · ChatRateLimitService.java
- [x] U05 대화 기억 · 저장 제안의 의미와 실제 저장 항목을 표시한다. 사용자가 조리 경험·선호를 조회하고 취소할 수 있고 삭제 후 새 대화에 반영되지 않는다.
  - **완료** · 저장 제안과 별도로 계정 화면에서 본인이 저장한 조리 기억을 보고 지운다. 확인하지 않은 제안과 남의 기억은 조회·삭제되지 않는다. 기억은 행째로 지워져 다음 대화에서 읽히지 않는다. 베타에서는 대화 이어 가기 기능이 꺼져 있다. 근거 · CookingMemoryController.java · CookingMemoryService.java · AccountActivity.js · MemberSelfServiceMySqlIT.java
- [x] U06 검색·한도 · 게스트·무료·PLUS별 남은 사용량 또는 제한 사유와 다시 쓸 수 있는 시점을 보여 준다. 서버 오류 시 사용량 차감 여부를 검증한다.
  - **완료** · 채팅에 오늘 남은 횟수와 자정에 다시 쓸 수 있음을 보여 준다. PLUS는 제한 없음이다. 횟수를 확인하지 못하면 숫자를 보여 주지 않는다. 검색 엔진이 모두 실패해 아무것도 찾지 못하면 차감한 횟수를 돌려주고, 결과 0건이나 검색 성공 뒤의 답변 실패는 돌려주지 않는다. 근거 · ChatUsageController.java · NewDishSearchQuota.java · CompositeRecipeSourceDiscoveryAdapter.java searchWeb · NewDishSearchQuotaTest.java
- [ ] U07 결제 내역 · 계정에서 상품·주문일·금액·상태·다음 결제일/만료일·영수증 또는 문의 경로를 확인한다. 해지 완료 후 새로고침해도 결과가 유지된다.
  - **부분 구현** · 계정에서 상품·주문일·금액·상태·이용 기간·주문번호와 문의처를 확인한다. 결제창만 닫은 오래된 주문은 빼고 최근 50건을 보여 준다. 영수증 바로가기, 실제 결제와 해지 후 새로고침 확인이 남았다. 근거 · PaymentController.java GET /orders · PaymentService.java history · AccountActivity.js · MonthlyPass.js:94–106
- [x] U08 피드 사용성 · 내가 공유한 글과 남긴 댓글을 찾아 삭제한다. 신고 접수 여부와 차단 범위를 안내하고 비공개 메모를 공개 메모와 명확히 구분한다.
  - **완료** · 피드의 ‘내 활동’에서 내 공유·댓글·신고 처리 상태를 모아 보고, 글을 열어 삭제한다. 볼 수 없게 된 글의 제목은 보내지 않는다. 공유할 때 공개 메모와 공유되지 않는 수정 메모를 구분한다. 피드는 꺼져 있고 실제 회원 확인은 F02~04에서 한다. 근거 · FeedController.java /mine/* · MyFeedActivity.js · FeedSocialMySqlIT.java
- [ ] U09 지원 · 계정·결제·오류 화면에서 문의처, 오류 참조번호, 장애 공지로 연결한다. 운영자는 최소 권한으로 회원·주문 상태와 처리 이력을 조회한다.
  - **부분 구현** · 서버 오류 안내에 오류 번호를 붙여 서버 로그와 대조할 수 있다. 정책 링크·문의처와 관리자 미확정 주문 목록이 있다. 장애 공지와 건별 문의 처리 이력이 남았다. 근거 · apiError.js · RequestIdFilter.java · AccountSettingsScreen.js
- [ ] U10 관리자 · 지표 누락 시 숫자 대신 ‘조회 불가’와 재시도를 표시한다. 별도 관제 화면을 연결할지 대시보드로 통합할지 정하고 권한별 접근을 확인한다.
  - **부분 구현** · 값이 없으면 ‘조회 불가’, 점검하지 못한 항목은 ‘확인 안 됨’으로 보여 주고 실패 시 마지막 값과 갱신 시각을 남긴다. 서버 상태는 고정값 대신 실제 점검 결과다. 관제 화면 연결과 역할별 범위를 정해야 한다. 근거 · StatsBoard.jsx · Dashboard.jsx · DashboardStatsService.java · MonitorController.java:21
- [ ] U11 접근성 · 작은 모바일 폭·태블릿·데스크톱에서 글자 확대, 다크 모드, 키보드만 사용, 모달 포커스 복귀, 로딩·빈 화면·오류 재시도를 확인한다.
  - **부분 구현** · 웹은 320·375·768px, 밝은/어두운 테마에서 이름 없는 버튼·대비 부족·24px 미만 버튼·가로 넘침 0건을 확인했고(2026-12-27, 모의 서버), 누른 버튼이 사라지는 화면의 키보드 포커스를 이어 준다. 실제 스크린 리더와 iOS·Android 기기, 음성 화면은 미확인. 근거 · FocusKeeper.js · focusRecovery.js · webIcons.js
- [ ] U12 회귀 자동화 · 최소한 가입/동의, 건강 입력, 기록 수정, 저장, 신고, 주문 복구, 탈퇴를 테스트 계정 기반 웹 시나리오로 반복 가능하게 만든다.
  - **부분 구현** · 가입→동의→건강 입력→레시피 저장·수정→식사 기록→공유·신고→끊긴 주문 복구→탈퇴를 실제 보안 설정·API·MySQL로 이어서 확인하고 CI의 MySQL 작업에 포함된다. 메일과 결제사는 모의다. 2026-12-27에는 격리 DB·실제 서버·웹 빌드로 같은 흐름(가입~탈퇴, 비밀번호 재설정)을 화면에서 직접 눌러 확인했다(결제·소셜 로그인 제외). 이 화면 확인을 자동화하는 일이 남았다. 근거 · MemberJourneyMySqlIT.java · .github/workflows/ci.yml
- [ ] U13 이용 지표 · 질문 원문 없이 첫 레시피 보기→저장→식사 기록→7일 내 재방문 비율, 입력 중 이탈과 저장 오류를 측정한다. 측정 대상과 보관 범위를 문서화한다.
  - **부분 구현** · 관리자 대시보드가 최근 30일 가입자(재이용을 볼 7일이 지난 회원)의 첫 레시피→저장→식사 기록→7일 안 재이용 인원과 비율을 보여 준다. 이미 저장된 기록의 유무만 세고 질문·레시피·식사 내용은 읽지 않으며, 새로 수집하는 항목은 없다. 지운 기록과 탈퇴한 회원은 빠진다. 입력 중 이탈과 저장 오류는 새 수집이 필요해 항목·보관 기간을 정한 뒤 넣는다. 근거 · AdminDashboardController.java /usage-funnel · UserRepository.java countUsageFunnel · UsageFunnel.jsx · MemberSelfServiceMySqlIT.java

## P2 · 재방문과 커뮤니티 확장

- [ ] C01 작성자 프로필 · 닉네임과 공개 공유본만 기본 표시한다. 가입 실명·이메일·건강정보·식단 기록은 노출하지 않는다. 차단·탈퇴 시 직접 링크 정책도 적용한다.
  - **미착수** · 닉네임은 있다. 공개본만 모은 작성자 화면과 차단·탈퇴 시 직접 링크 정책이 필요하다. 근거 · FeedController.java:40–138 · NicknameScreen.js:96–104
- [ ] C02 팔로워·팔로잉 · 팔로우/해제, 양쪽 목록·수, 팔로워 삭제와 공개 범위를 제공한다. 자기 자신·중복 요청·동시 요청을 처리하고 차단 시 관계를 정리한다.
  - **미착수** · 차단 관계만 확인했다. 팔로우 양방향 목록·수·삭제·차단 시 정리와 중복 요청 처리가 필요하다. 근거 · FeedController.java:119–138
- [ ] C03 팔로잉 탭 · 팔로우한 작성자의 최신 공개본만 시간순으로 보여 준다. 팔로우가 없으면 기존 최신 피드로 안내한다. 페이지 이동 사이 삭제·차단도 반영한다.
  - **미착수** · 기존 최신·인기 탭에 C02 이후 팔로잉 목록을 추가한다. 빈 상태와 페이지 사이 차단 반영이 필요하다. 근거 · FeedScreen.js:642–688 · FeedController.java:46–58
- [ ] C04 인기 게시글 추천 · 기존 7일 좋아요 순과 비교한다. 최근 고유 반응자 수, 시간 경과, 작성자 쏠림 완화를 실험한다. 취소·반복·자기 반응과 숨김·차단 글을 제외한다.
  - **부분 구현** · 7일 좋아요 상위 30개와 자기 반응·차단 제외가 있다. 고유 반응자·시간 가중·작성자 다양성을 비교한다. 근거 · FeedService.java:215–220
- [ ] C05 추천 실험 · 노출 대비 상세 열람·저장과 신고율·작성자 다양성을 함께 비교한다. 표본이 부족하면 기존 정렬을 유지한다. 민감한 프로필 정보는 공개 순위 계산에 쓰지 않는다.
  - **미착수** · 정렬별 노출과 열람·저장·신고·다양성을 비교할 실험 및 중단 조건이 필요하다. 근거 · FeedController.java:46–58 · ActivityLogController.java:33–43
- [ ] C06 커뮤니티 랭킹 · 게시글 인기와 구분해 주간 작성자 순위를 시범 제공한다. 공개 참여 선택, 동점 기준, 주간 초기화 시각, 삭제 후 재집계와 비정상 반응 제외를 확인한다.
  - **미착수** · 현재 집계 대상은 글이다. 작성자 주간 순위는 참여 동의·동점·삭제·반복 반응 기준부터 정한다. 근거 · FeedService.java:215–220
- [ ] C07 알림함 · 답글·팔로우·신고 처리·이용권 상태를 나눠 읽음과 수신 설정을 제공한다. 차단한 사람이나 삭제된 글의 본문을 노출하지 않는다.
  - **미착수** · 댓글과 답글 경로가 있다. 통합 알림함·읽음·수신 설정과 차단 시 내용 제거가 남았다. 근거 · AppNavigator.js:96–116 · FeedController.java:88–138
- [ ] C08 피드 탐색 · 요리명·재료·작성자 검색 및 북마크를 추가한다. 원저작자·출처와 단계 비공개 규칙이 저장 후에도 유지된다.
  - **부분 구현** · 최신 탭에서 요리 이름·재료·작성자 닉네임으로 찾는다. 숨김·차단은 목록과 같게 거르고, 출처에 따라 비공개인 조리 단계와 설명은 찾지 않는다. 비공개 북마크가 남았다. 근거 · FeedController.java /posts/search · FeedPostRepository.java search · FeedMySqlIT.java
- [ ] C09 운영 도구 · 반복 신고 대상, 처리 지연, 제재·해제와 이의제기 이력을 확인한다. 신고 수만으로 자동 처벌하지 않고 조치 사유와 권한을 남긴다.
  - **부분 구현** · 대기열에서 다시 신고된 대상과 기다린 날 수를, 상세에서 같은 작성자의 다른 숨김 글 수(참고용)를 본다. 자동 처벌은 없고 조치 사유·관리자·숨김 해제 이력이 남는다. 이의제기 접수 창구와 이력이 남았다. 근거 · ModerationService.java · Moderation.jsx · FeedModerationMySqlIT.java
- [ ] E01 생활 설정 · 조리 시간·인원·예산·도구·숙련도·기피 식재료를 선택 입력한다. 알레르기·식단 제한과 분리하고 미입력 항목을 강제하지 않는다.
  - **미착수** · 건강 항목과 별도로 예산·도구·인원·시간·숙련도와 기피를 선택 입력할 구조가 필요하다. 근거 · profileModel.js:4–8
- [ ] E02 주간 계획과 장보기 · 내 레시피로 주간 끼니를 배치하고 필요한 재료를 합친다. 계획과 실제 섭취를 분리하고 단위가 다른 재료는 임의로 합치지 않는다.
  - **부분 구현** · 내 레시피를 최대 7개 골라 인분을 정하면 재료를 합친 장보기 목록을 만들고 복사한다. 이름과 단위가 같은 재료만 더하고, 읽을 수 없는 양은 적힌 그대로 둔다. 목록은 저장하지 않으며 식사 기록과 섞이지 않는다. 주간 끼니 배치와 저장이 남았다. 근거 · shoppingList.js · ShoppingList.js · shoppingList.test.mjs
- [ ] E03 알림 설정 · 식사 기록 알림을 사용자가 선택한다. 시간대·방해 금지·해제와 기기 권한 거부를 처리하고 잠금 화면에 건강 정보를 표시하지 않는다.
  - **미착수** · 기록 알림의 선택·해제, 시간대와 잠금 화면 정책이 필요하다. 근거 · AppNavigator.js:96–116 · AccountSettingsScreen.js:326–374

## P3 · 수요와 운영 여력을 확인한 뒤

- [ ] M01 실시간 채팅 범위 · 우선 상호 동의한 회원 간 1대1 텍스트로 제한하는 안을 검토한다. 수신 거부·연령 정책·보관 기간·신고 열람 범위를 기능보다 먼저 정한다.
  - **미착수** · 현재는 AI 대화다. 회원 간 메시지 수요와 수신 동의·연령·보관 정책을 먼저 정한다. 근거 · ChatController.java:76–180 · TermsScreen.js:53–56
- [ ] M02 대화 전송 · 회원별 대화방, 전송 확인·읽음·안 읽은 수, 오프라인 재접속과 메시지 순서를 검증한다. 두 기기에서 재전송해도 한 번만 나타난다.
  - **미착수** · AI 응답 스트리밍은 구현돼 있다. 회원 간 전송·읽음·오프라인 복구와 중복 방지는 별도 개발이다. 근거 · ChatController.java:96,175–180
- [ ] M03 대화 보호 · 차단 즉시 양쪽 신규 전송을 중지한다. 제삼자 접근, 도배, 신고 증거 보관, 탈퇴 후 삭제, 알림 미리보기를 검증하기 전에는 공개하지 않는다.
  - **미착수** · 피드 차단 외 회원 대화의 양방향 전송 제한과 신고·삭제·알림 정책이 필요하다. 근거 · FeedController.java:119–138
- [ ] M04 검진표 사진 입력 · 보관·폐기 방식과 비용을 먼저 검토한다. 추출된 날짜·수치·단위를 원문과 대조해 사용자가 확정한 값만 저장한다. 읽지 못한 칸은 비운다.
  - **미착수** · 현재 수동 입력이다. 사진 폐기 원칙과 원문 대조·사용자 확정을 먼저 설계한다. 근거 · HealthCheckupScreen.js:363–420 · HealthCheckupController.java:48
- [ ] M05 복약·건강 변화 이력 · 필요성을 확인한 뒤 시작·중단·수정 이력을 도입한다. 과거 약과 현재 약의 구분, 정정·삭제와 추천 반영을 검증한다.
  - **미착수** · 현재 목록 편집만 확인했다. 복약 시작·중단·정정 이력과 적용 시점 구분이 필요하다. 근거 · HealthProfileController.java:44–55 · profileModel.js:50–57
- [ ] M06 플랫폼 확장 · 앱 내 구매 또는 추가 유료 상품은 웹 결제 성공률·환불 처리 부담·기기별 이용 수요를 확인한 뒤 결정한다.
  - **미착수** · 웹 결제 운영 데이터가 쌓인 뒤 앱 결제와 추가 상품 도입을 판단한다. 근거 · UpgradeScreen.js:405–412 · PaymentController.java:30–75

## 다시 확인할 때 쓸 시나리오

| 흐름 | 준비 | 통과 기준 |
|---|---|---|
| 첫 사용자 | 게스트, 이메일 테스트 계정 | 소개→질문→로그인→동의→선택형 건강 입력→저장→재로그인 조회. 선택 입력을 건너뛰어도 경로 유지 |
| 기록만 쓰는 사용자 | AI 서버를 사용하지 않는 환경 | 아침 직접 기록→수정→간식 두 개 중 하나 삭제→주·월 보기→다음 날 재사용 |
| 건강 정보 교정 | 같은 계정 두 창 | 알레르기 동시 편집→충돌→복원, 검진 예시 체험→실제 입력→응답 유실 복구→기록 교정→분석 재조회 |
| 게시자와 독자 | 회원 2명, 조치 가능·조회 전용 관리자 | 공유→답글→차단→관리자 신고 검토→숨김/복원→삭제. 인기·검색·직접 링크에서 확인 |
| 결제와 계정 종료 | 외부 테스트 채널과 테스트 계정 | 주문→응답 유실→재조회→권한→환불 또는 구독 해지→탈퇴→갱신·개인자료 잔존 확인 |

## 검증 기록과 한계

- A09·U03 변경 후 서버 전체 1,927건 통과, 실시간 레시피 시험 1건 제외. 별도 격리 MySQL에서 동의·탈퇴 주문 통합 시험 9건 통과. Node 52건 및 Expo 웹 내보내기 통과. 웹은 모의 응답으로 조회 오류·재시도, 동의 이력, 관리 화면 이동을 확인했다. 실제 메일 발송과 네이티브 기기 검증은 하지 않았다.

- U01 변경 후 Node 테스트 48건과 Expo 웹 내보내기 통과. 로컬 모의 서버에서 가입 중 약관 열기·닫기, 동의 선택 유지, 브라우저 뒤로·앞으로 이동, 질문 복원 선택·미선택, 로그아웃 초기화를 확인했다. 질문 복원 시 대화 목록 조회는 3회에서 1회로 줄었다. 새로고침·다른 기기로의 초안 이전은 지원하지 않는다.

- 회원 관리 변경 후 Java 17 전체 단위 테스트 1,926건 통과, RecipeAccuracyLiveTest 1건 제외. 별도 MySQL 통합 테스트 119건과 프론트엔드 Node 테스트 46건 통과. Expo 웹 내보내기 성공.
- 메일은 로컬 MIME 수신함으로, 화면은 모의 인증·HTTP 응답을 연결한 컴포넌트 로직으로 확인했다. 실제 메일 전송, 외부 제공자 인증, 네이티브 기기, 운영 계정 삭제·백업 검증은 진행하지 않았다.

- 12월 22일 V43 격리 MySQL 8.4.6 통합 시험 116건 통과. 별도 임시 테이블로 과거 AI 기록 변환 확인. 일반 서버 시험 1,923건 통과, 실모델 선택 시험 1건 제외. 프론트 Node 42건과 Expo 웹 빌드 통과. 이번 추가 기능은 화면 조작과 실기기 시험을 수행하지 않았다.

- 12월 21일 V42 적용 후 MySQL 8.4.6 격리 DB에서 통합 시험 115건 통과. 서버 일반 시험 1,918건 통과, 선택 실행인 RecipeAccuracyLiveTest 1건 제외. Node 40건과 Expo 웹 내보내기 통과.
- 로컬 qwen3:8b에서 우유·밀·새우 알레르기와 돼지고기 대체 사례 각 1회 통과. 별도 replay 8/8 통과. 실제 모델 평가와 저장 카드 연속 대화 회귀는 독립 실행했다. 이 결과로 모든 음식의 안전성을 보증할 수 없다.
- 모의 웹에서 즐겨찾기·소금 검색·빈 줄과 소수 인분 오류·뒤로 가기 후 이어서 수정·409 비교와 덮어쓰기·알레르기 확인 불가·타인 주문 404를 점검했다. 결제 화면의 이전 요청 취소와 늦은 응답은 임시 Node 모의 시험으로 확인했다. 실제 결제사 호출은 없었다.

- 12월 27일 서버 일반 시험 1,940건 중 1,939건 통과, 실모델 1건 제외. 격리 MySQL 8.4.6 새 DB에서 통합 시험 123건 통과. Node 61건, Expo 웹·관리자 빌드 통과. 모의 API로 채팅 복구·남은 횟수·결제 내역·조리 기억 삭제·첫 설정·관리자 조회 불가를 확인했다. 스키마 변경은 없고 배포하지 않았다. 실제 모델 응답, 실제 결제, 네이티브 앱은 미검증이다.
- 12월 21일 V41 기준 격리 MySQL 8.4.6에서 CI와 같은 Spring 컨텍스트 캐시 상한 4로 통합 시험 113건 통과. 서버 일반 시험 1,917건 통과, 실모델 1건 제외. 운영 MySQL 8.0.46과 실기기는 미검증.
- Node 34건과 Expo 웹 내보내기 통과. 375px 모의 웹에서 0.5인분 160 kcal 수정, 교체 확인, 간식 유지, 충돌 후 재조회와 날짜 이동을 확인했다. 이후 합계 문구와 삭제 충돌 안내 변경은 테스트와 빌드만 확인했다.

- 12월 20일 추가 검증에서 MySQL 8.4.6 임시 인스턴스의 신규 DB와 기존 자료를 넣은 업그레이드 DB에 각각 CI와 같은 `*MySqlIT`를 실행했다. 두 실행 모두 실패·오류·건너뜀 0건이다. Flyway가 이 MySQL 버전에 대해 지원 범위 경고를 출력했다.
- 같은 이메일의 동시 가입은 회원 한 명, 결제 확인과 웹훅 경합은 주문 한 번, 중복 공유·저장·검진 요청은 한 건만 반영됐다. 근거 · SocialLoginMySqlIT.java:141 · PaymentWebhookMySqlIT.java:157 · FeedMySqlIT.java:164 · UserRecipeMySqlIT.java:127 · HealthCheckupMySqlIT.java:73
- Expo 웹 빌드와 Node 테스트 27건 통과. 모의 웹에서 검진 정정·삭제와 375px 폭, 부분 입력, 예시 차단·초안 복원, 응답 유실 후 같은 탭에서 앱 재시작을 확인했다. 검진 API와 다음 대화용 검진 정보 구성은 별도 MySQL 통합 테스트로 검증했다. 검진을 지워도 예전 대화는 유지된다.
- 배포 시 Flyway V39~V43과 처리방침 2026-12-22, 건강정보 동의 2026-12-20 화면을 함께 적용한다. 기존 회원도 다시 동의해야 한다. 이번 작업에서는 배포하지 않았다.

- 12월 20일 backend에서 최종 `mvn -q clean test` 성공. Surefire XML 169개에서 1,915건 중 1,914건 통과, RecipeAccuracyLiveTest 1건 건너뜀, 실패·오류 0건.
- frontend에서 EXPO_NO_TELEMETRY=1 npx expo export --platform web --output-dir [임시 폴더], admin에서 npm run build -- --outDir [임시 폴더] 성공.
- 최초 조사에서 모의 웹으로 보았던 예시 저장 가능·빈 끼니의 채팅 직행은 현 코드에서 수정됐다. 이번에는 76개 조건을 코드 및 이전 검증 기록과 대조했다. 이번 추가 검증은 검진 화면에 한정했고 나머지 화면의 클릭 시험은 반복하지 않았다.
- 미실행 범위는 Redis, 실시간 LLM, 실기기, 실제 회원·메일·결제·피드·음성 연동과 배포·복원이다. 베타 기록은 docs/ops/LAUNCH_GATE.md:12–22,94–98 기준이다.

## 부록 · API 대조표

23개 컨트롤러에서 메서드와 경로가 서로 다른 API 115개를 확인했다. 헤더에 따라 달라지는 채팅 응답은 아래에 두 줄로 표시하고 한 번만 집계했다. 등록 경로 수로 운영 활성 여부를 판단하지 않는다.

| 파일명 (.java) | 선언 행과 경로 |
|---|---|
| ActivityLogController | L33 POST /api/activities/log<br>L43 GET /api/activities |
| AdminAuthController | L35 POST /api/admin/auth/login<br>L43 POST /api/admin/auth/password<br>L49 POST /api/admin/auth/totp/setup<br>L55 POST /api/admin/auth/totp/confirm<br>L62 POST /api/admin/auth/totp<br>L69 GET /api/admin/auth/me<br>L75 POST /api/admin/auth/logout |
| AdminDashboardController | L27 GET /api/admin/dashboard/auth-check<br>L35 GET /api/admin/dashboard/stats |
| AdminModerationController | L28 GET /api/admin/moderation/queue<br>L33 GET /api/admin/moderation/targets/{type}/{id}<br>L38 POST /api/admin/moderation/targets/{type}/{id}/actions |
| AuthController | L65 POST /api/auth/google<br>L74 POST /api/auth/kakao<br>L84 POST /api/auth/naver<br>L94 POST /api/auth/apple<br>L104 GET /api/auth/kakao/callback<br>L115 GET /api/auth/kakao/authorize-url<br>L132 POST /api/auth/nonce<br>L141 POST /api/auth/refresh<br>L160 POST /api/auth/logout<br>L169 GET /api/users/me<br>L241 POST /api/auth/link/cancel |
| ChatController | L76 GET /api/chat/sessions<br>L96 GET /api/chat/sessions/{sessionId}/messages<br>L124 PATCH /api/chat/sessions/{sessionId}<br>L148 DELETE /api/chat/sessions/{sessionId}<br>L162 POST /api/chat/sessions/{sessionId}/cooking-feedback/{messageId}/confirm<br>L175 POST /api/chat/message<br>L180 POST /api/chat/message<br>L256 POST /api/chat/cancel/{progressId}<br>L272 GET /api/chat/progress/{progressId}<br>L285 POST /api/chat/stt |
| ChatUsageController | L30 GET /api/chat/usage |
| CookingMemoryController | L24 GET /api/users/me/cooking-memories<br>L29 DELETE /api/users/me/cooking-memories/{id} |
| ConsentController | L26 GET /api/users/me/consents/history<br>L33 GET /api/users/me/consents<br>L39 POST /api/users/me/consents |
| EmailAuthController | L50 POST /api/auth/email/code<br>L63 POST /api/auth/email/signup<br>L78 POST /api/auth/email/login<br>L91 POST /api/auth/email/password-reset |
| FeedController | L40 GET /api/feed/status<br>L46 GET /api/feed/posts<br>L53 GET /api/feed/posts/popular<br>L58 GET /api/feed/posts/{id}<br>L64 POST /api/feed/posts<br>L70 DELETE /api/feed/posts/{id}<br>L77 PUT /api/feed/posts/{id}/like<br>L83 DELETE /api/feed/posts/{id}/like<br>L88 GET /api/feed/posts/{id}/comments<br>L95 GET /api/feed/comments/{rootId}/replies<br>L101 POST /api/feed/posts/{id}/comments<br>L107 PATCH /api/feed/comments/{commentId}<br>L112 DELETE /api/feed/comments/{commentId}<br>L119 POST /api/feed/reports<br>L126 POST /api/feed/blocks<br>L132 GET /api/feed/blocks<br>L138 DELETE /api/feed/blocks/{blockId} |
| HealthCheckupController | L50 POST /api/health-checkups<br>L102 GET /api/health-checkups<br>L108 PUT /api/health-checkups/{id}<br>L117 DELETE /api/health-checkups/{id}<br>L125 PUT /api/health-checkups/weight-goal<br>L157 GET /api/health-checkups/latest<br>L166 GET /api/health-checkups/submission<br>L182 GET /api/health-checkups/analysis |
| HealthProfileController | L44 GET /api/users/me/health-profile<br>L55 PUT /api/users/me/health-profile<br>L72 PATCH /api/users/me/health-profile |
| AccountAccessController | L27 POST /api/users/me/logout-all<br>L33 POST /api/users/me/password<br>L43 POST /api/users/me/login-methods/{target}/disconnect |
| LoginMethodController | L61 GET /api/users/me/login-methods<br>L83 POST /api/users/me/kakao-web-auth<br>L105 POST /api/users/me/reauth/email<br>L122 POST /api/users/me/reauth/{provider}<br>L159 POST /api/users/me/login-methods/{provider} |
| MealLogController | L45 GET /api/meallogs<br>L54 POST /api/meallogs<br>L63 PATCH /api/meallogs/meal<br>L70 DELETE /api/meallogs/{date}/{slot}<br>L82 POST /api/meallogs/{date}/snacks<br>L92 PATCH /api/meallogs/{date}/snacks/{index}<br>L103 DELETE /api/meallogs/{date}/snacks/{index}<br>L114 GET /api/meallogs/analysis/monthly |
| MonitorController | L21 GET /api/monitor/stats |
| MonthlySubscriptionController | L16 GET /api/payments/monthly<br>L17 POST /api/payments/monthly/setup<br>L18 POST /api/payments/monthly/activate<br>L21 POST /api/payments/monthly/cancel |
| MyRecipeAllergyCheckController | L24 GET /api/my-recipes/{id}/allergy-check |
| MyRecipeController | L34 GET /api/my-recipes<br>L43 PATCH /api/my-recipes/{id}/favorite<br>L49 GET /api/my-recipes/{id}<br>L55 POST /api/my-recipes/from-card<br>L61 POST /api/my-recipes<br>L67 PATCH /api/my-recipes/{id}<br>L72 DELETE /api/my-recipes/{id} |
| NicknameController | L31 GET /api/users/me/nickname/check<br>L37 PUT /api/users/me/nickname |
| PaymentController | L30 GET /api/payments/plus<br>L36 GET /api/payments/product<br>L42 GET /api/payments/orders<br>L48 POST /api/payments/orders<br>L56 POST /api/payments/verify<br>L71 POST /api/payments/reconcile<br>L81 POST /api/payments/webhook |
| RecipeController | L35 GET /api/recipes |
| UserAccountController | L41 GET /api/users/me/data-summary<br>L54 DELETE /api/users/me |
| VoiceCookingController | L38 GET /api/voice-cooking/status<br>L43 POST /api/voice-cooking/prepare<br>L51 GET /api/voice-cooking/recipes/{cardId}<br>L56 POST /api/voice-cooking/recipes/{cardId}/turn<br>L65 POST /api/voice-cooking/recipes/{cardId}/turn<br>L74 POST /api/voice-cooking/transcriptions<br>L91 DELETE /api/voice-cooking/turns/{requestId} |
