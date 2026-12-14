# 도메인 규칙

- 기준 자료: 도메인 코드, 유스케이스, 저장 제약, 테스트
- 용어·공개 계약·저장 모델: [DOMAIN_GLOSSARY.md](DOMAIN_GLOSSARY.md), [APIDOC.md](APIDOC.md), [DATA_DESIGN.md](DATA_DESIGN.md)
- 정관 해석 또는 구현과 합의된 정책이 어긋나는 경우: [정책 근거 안내](docs/domain/policy-guide.md)에 따라 Linear에 근거와 결정 기록

## 인증·가입·회원 심사

| 구분 | 주체·조건 | 규칙 |
| --- | --- | --- |
| 앱 로그인 | User | Kakao·Google·Apple OIDC로 식별 |
| 어드민 로그인 | Staff | 전용 계정·토큰으로 접근. 앱의 `STAFF`는 기수 소속 상태 |
| 신규 가입 | 가입 토큰 사용 | 토큰 소비, User·Member 생성, 명단 매칭, 세션 발급을 한 트랜잭션에서 처리 |
| 자동 승인 | 현재 기수의 사용 가능한 명단과 매칭 | `APPROVED`로 전이. 나머지 신규 가입은 `PENDING` 유지 |
| 수동 심사 | Staff, `PENDING` 회원 | `APPROVED` 또는 `REJECTED`로 전이. 처리자·심사 시각 기록, 반려 사유 정규화 |

- 앱 업무 요청마다 `APPROVED` 확인
  - 일부 프로필·일정·공지 조회 및 탈퇴: [경로별 인증 조건](APIDOC.md#앱-공통-승인-권한과-로그인-응답) 적용
  - 기기 등록·해제: `APPROVED`·`PENDING`에 허용
- 자동 승인 시 심사 시각 기록
- 기수 활동 추가·기존 정보 정정은 별도 작업. 반려 건 재심사 기능 미제공
- [계정 탈퇴](APIDOC.md#12-계정동아리-통합-탈퇴): 사용자·소속 비활성화, 세션 폐기, 보존 데이터 및 Apple 자격 증명 처리

근거는 [User 도메인](domain/src/main/kotlin/backend/yappplus/user), [사용자 가입·탈퇴와 승인 유스케이스](application/src/main/kotlin/backend/yappplus/user/application), [회원 심사](application/src/main/kotlin/backend/yappplus/member), [회원 HTTP 검증](api/src/test/kotlin/backend/yappplus/member)과 V25·V30·V31·V37·V38이다.

## 기수·소속·일정·팀

| 대상 | 적용 규칙 |
| --- | --- |
| 기수 | 양의 고유 번호. 시작일 ≤ 종료일. 양 끝 날짜를 포함한 활동 기간은 다른 기수와 중복 금지 |
| 기수 소속 | 회원·기수당 한 건. 현재 상태 변경 시 최초 참여 역할 `joinedAs` 보존 |
| 사전 명단 | `AVAILABLE → MATCHED` 또는 `AVAILABLE → CANCELLED`. 매칭 완료 행 재사용 금지 |
| 세션 | 시작 시각 < 종료 시각. 서울 기준 같은 토요일에 기수별 미삭제 세션 최대 한 건 |
| 팀 | 기수별 활성 팀 이름 고유. 팀과 팀원 소속의 기수 일치. 정보 수정·팀원 전체 교체 시 버전 확인 |

- 홈 세션 선택 순서: 현재 활동 기수의 진행 중 → 오늘 예정 → 오늘 종료 → 가장 가까운 미래 세션
- 소속의 일반 상태 전이

| 현재 상태 | 허용 상태 |
| --- | --- |
| PLAYER | OB, COMPLETED_MEMBER, DEFERRED, WITHDRAWN |
| DEFERRED | PLAYER, OB, COMPLETED_MEMBER, WITHDRAWN |
| COMPLETED_MEMBER | OB, WITHDRAWN |
| OB, STAFF | WITHDRAWN |
| WITHDRAWN | 없음 |

- Staff 정보 정정: `WITHDRAWN`으로 변경하거나 탈퇴한 소속을 복원할 수 없음

근거는 [Membership](domain/src/main/kotlin/backend/yappplus/user/Membership.kt), [기수 일정 유스케이스](application/src/main/kotlin/backend/yappplus/session), [팀 유스케이스](application/src/main/kotlin/backend/yappplus/team), [세션 DB 검증](infra/src/test/kotlin/backend/yappplus/session/persistence)과 V17·V19·V20·V41·V43이다.

## 출결·사전 보고·사진

### 세션 시간·출결 시작·마감

| 구분 | 정규 세션 | 팀 세션 |
| --- | --- | --- |
| 세션 시작·종료 | 일정의 `starts_at`·`ends_at` | 일정의 `starts_at`·`ends_at` |
| 앱 출석 인증 가능 시간 | **시작 20분 전부터 종료 직전까지** | **시작 시각부터 종료 직전까지** |
| 앱 인증 방법 | 발급된 4자리 코드 입력. 현재 PLAYER의 미정 출결 행과 현재 코드 일치 필요 | 사진 업로드 URL 발급 및 제출. 미마감 상태의 현재 팀 소속 PLAYER만 가능 |
| 어드민 목록의 출결 시작 `STARTED` | Staff가 출석 코드 최초 발급 | `UNDECIDED`가 아닌 출결 판정이 하나 이상 저장된 시점. 사진 제출·심사 대기만 있으면 `NOT_STARTED` |
| 어드민 출석 마감 상태 | `attendance_closed_at` 없음 → `OPEN`, 있음 → `CLOSED` | `attendance_closed_at` 없음 → `OPEN`, 있음 → `CLOSED` |

- 인증 가능 시간의 시작 시각은 포함, 종료 시각은 제외
- 최초 코드 발급: 해당 기수의 PLAYER 중 출결 행이 없는 회원만 추가. 기존 출결과 세션 일정 보존
- 정규 세션: 인증 시간이 열려도 코드 발급 전에는 인증 불가. 미리 발급한 경우에도 시작 20분 전부터 인증 가능
- `OPEN`은 미마감 상태. 실제 앱 인증에는 시간과 자격 조건이 함께 적용
- 출결 행은 세션·기수 소속당 최대 한 건

### 앱 인증 후 출결 판정

| 세션 | 인증·심사 조건 | 출결 결과 |
| --- | --- | --- |
| 정규 | 코드 인증 가능 시간 내, 세션 시작 + 1분 미만 | 정상 출석 `PRESENT` |
| 정규 | 세션 시작 + 1분 이상 ~ + 1시간 이하 | 1시간 지각 `LATE_ONE_HOUR` |
| 정규 | 세션 시작 + 1시간 초과 ~ + 3시간 이하 | 3시간 지각 `LATE_THREE_HOUR` |
| 정규 | 세션 시작 + 3시간 초과, 세션 종료 전 | 결석 `ABSENT` |
| 팀 | 제출 가능 시간 내 사진 제출, Staff 심사 대기 | 사진 `PENDING`, 기존 출결 판정 유지 |
| 팀 | Staff 승인, 제출 당시 참석자로 선택됨 | 정상 출석 `PRESENT`, 0점. 출석 시각은 사진 제출 시각 |
| 팀 | Staff 승인, 제출 당시 팀원으로 기록됐으나 참석 미선택 | 결석 `ABSENT` |
| 팀 | Staff 반려 | 해당 사진으로 출결을 확정하지 않음. 제출 가능 시간 안에 재제출 가능 |

- 정규 세션 판정 시각: DB에 기록한 코드 인증 시각
- 팀 세션 시각 구분: 사진 승인 시 선택자의 `checked_in_at`은 앱 제출 시각, 사진의 `decision_at`은 Staff 심사 시각으로 기록. 예를 들어 15:50에 제출한 사진을 16:10에 승인하면 선택자의 정상 출석 시각은 15:50
- 팀 사진 제출 시 본인을 참석자에 포함. 제출 당시 같은 팀의 PLAYER만 선택 가능
- 세션·팀별 대기 또는 승인 사진 최대 한 건. 대기 사진은 제출 가능 시간 안에 교체 가능
- 승인 사진이 있는 팀은 재제출 불가. 승인 사진에서 미선택으로 결석 처리된 회원은 같은 세션에서 다른 팀에 합류해도 재제출 불가
- 팀 사진 승인보다 기존 Staff 정정 우선. 승인 후 출석·지각·조퇴로 인정된 선택 대상에게 알림 생성
- 홈의 `CHECKED_IN`: 인증 기록 또는 Staff의 출석·지각·조퇴 인정이 있다는 표시. 상세 출결과 감점은 별도 판정
- 사진 보관과 정리: [시스템 설계](SYSTEM_DESIGN.md)

### 자동 감점

| 구분 | 시간 비교 | 유효 보고 있음 | 보고 없음·인정 기준 미충족 |
| --- | --- | --- | --- |
| 지각·조퇴 없음 | 차이 1분 미만 | 0점 | 0점 |
| 1시간 지각·조퇴 | 1분 이상 ~ 1시간 이하 | −4점 | −10점 |
| 3시간 지각·조퇴 | 1시간 초과 ~ 3시간 이하 | −8점 | −14점 |
| 결석 | 마감 시 미정, 저장 상태가 결석, 또는 자동 지각·조퇴가 3시간 초과 | −12점 | −20점 |

- 지각: 세션 시작부터 기록된 인증 시각까지의 차이
- 조퇴: 기록된 조퇴 시각부터 세션 종료까지 남은 시간
- 유효 보고: 지각은 인증 시각보다 먼저, 조퇴는 조퇴 시각보다 먼저 접수. 결석은 최종 접수 시각이 시작 48시간 전과 같거나 더 이른 경우
- 지각과 조퇴가 모두 적용되면 합산. 한쪽이라도 3시간 초과 시 결석 감점 한 번 적용
- 마감 전 예상 점수 계산. 마감 시 미정 출결을 결석으로 바꾸고 확정 점수 저장

### 어드민 처리 시점

| 작업 | 행위자 | 허용 시점·결과 |
| --- | --- | --- |
| 정규 출석 코드 최초 발급 | Staff | 세션 일정과 독립적으로 한 번 발급. 앱 인증 시간은 일정 기준 |
| 정규 코드 재발급 | Staff | 기존 코드가 있고 미마감이며 종료 전 |
| 팀 사진 승인·반려 | Staff | 대기 사진이 있고 미마감. 세션 종료 후에도 가능 |
| 정규 수동 마감 | Staff | 세션 종료 전에도 가능 |
| 팀 수동 마감 | Staff | 세션 종료 시각부터 가능. 대기 사진이 있으면 마감 불가 |
| 마감 취소 | Staff | 마감된 세션의 종료 전. 종료 시각부터 기존 마감 유지 |
| 자동 마감 | 예약 작업 | 활성화 시각과 같거나 이후에 끝난 미마감 세션을 종료 시각부터 처리. 대기 사진이 있는 팀 세션은 다음 실행에서 재확인 |
| 출결 정정 | Staff | 마감 전·후 가능. 마감 후 기존 확정 출결을 정정하면 마감 시각을 유지하고 해당 회원 점수 갱신 |

- 수동·자동 마감은 동일한 확정 로직 사용
- Staff 정정 선택
  - 출석·일반 결석·무단 결석은 단독 선택
  - 지각과 조퇴는 각 유형에서 최대 한 항목 선택
  - 현재 정정 정책은 선택 상태로 점수 확정. 빈 선택은 기존 자동 판정 복원
- 마감 후 소급 확정: 마감 이후 가입한 현재 PLAYER의 출결 행이 없거나 미정·미채점이면 비어 있지 않은 상태 선택으로 등록 가능
- 정정 시 정책 버전과 점수 변경 이력 보존

### 사전 보고

| 작업 | 행위자 | 대상 | 시간 조건 |
| --- | --- | --- | --- |
| 최초 제출 | 승인 회원인 앱 PLAYER | 홈에서 선택된 세션의 본인 보고 | 미마감이며 잠금 획득 후 DB 시각 < 세션 시작 시각 |
| 전체 교체 | 승인 회원인 앱 PLAYER | 보고 ID에 연결된 원래 세션의 본인 활성 보고 | 최초 제출과 동일 |
| 본인 보고 조회 | 승인 회원인 앱 PLAYER | 홈에서 선택된 세션의 본인 활성 보고 | 세션 시작·마감 후에도 조회 가능 |
| 출결 명단·상세·팀 사진에서 보고 조회 | Staff | 지정 세션의 보고 | 앱 제출 시간창 적용 없음. 조회로 보고를 변경하지 않음 |

- 접수 기준 시각: 관련 행의 잠금 획득 후 PostgreSQL `clock_timestamp()`로 확인
  - 이미 출석 마감되었거나 잠금 대기 중 시작 시각에 도달하면 제출·수정 거절
  - 최초 제출은 최종 접수 시각 기준으로 대상 세션이 달라져도 거절

| 보고 종류 | 선택 규칙 | 제출·수정을 막는 기존 기록 | 감점 인정 기준 |
| --- | --- | --- | --- |
| 지각 `LATE` | 단독 또는 조퇴와 함께 | 출석 인증 시각 `checked_in_at` | 실제 인증 시각보다 먼저 접수 |
| 조퇴 `EARLY_LEAVE` | 단독 또는 지각과 함께 | 조퇴 시각 `early_leave_at` | 실제 조퇴 시각보다 먼저 접수 |
| 결석 `ABSENT` | 단독 | 출석 인증 시각 `checked_in_at` | 최종 접수 시각 ≤ 세션 시작 48시간 전 |

- 접수 공통: 유형 중복 금지. 공통 사유는 유효한 Unicode 2~30 코드포인트. 공백만 있는 값과 NUL은 거절
- 기존 보고가 있으면 새 제출 대신 활성 보고를 전체 교체
  - 유형·사유 변경 시 새 접수 시각과 revision 저장
  - 동일 내용이나 선택 순서만 변경한 경우 접수 시각 유지
  - 기존 단일 유형 응답에 표시되지 않던 구형 유형의 제거도 실제 변경으로 처리
- 최신 보고: `attendance_report_submissions`와 활성 보고 뷰 기준. 교체된 제출 이력 및 구형 테이블 보존

근거는 [인증 시간](domain/src/main/kotlin/backend/yappplus/attendance/AttendanceVerificationWindow.kt), [코드 인증](application/src/main/kotlin/backend/yappplus/attendance/application/AttendanceCommandService.kt), [출결 요약 상태](application/src/main/kotlin/backend/yappplus/session/application/SessionUseCases.kt), [출결 점수](domain/src/main/kotlin/backend/yappplus/attendance/AttendanceScore.kt), [보고 제출](infra/src/main/kotlin/backend/yappplus/attendance/persistence/PostgresAttendanceReportCommandAdapter.kt), [보고 수정](infra/src/main/kotlin/backend/yappplus/attendance/persistence/PostgresAttendanceReportEditAdapter.kt), [팀 사진](infra/src/main/kotlin/backend/yappplus/attendance/persistence/PostgresTeamAttendancePhotoAdapter.kt), [출석 마감·정정](infra/src/main/kotlin/backend/yappplus/attendance/persistence/PostgresAdminAttendanceAdapter.kt), [출결 인수 테스트](api/src/test/kotlin/backend/yappplus/attendance)다.

## 공지·알림

| 게시판 항목 | 적용 규칙 |
| --- | --- |
| 공지 종류 | `SESSION`, `ASSIGNMENT`, `OPERATION`. 작성 시 즉시 발행 |
| 일반 `ALL_USERS` | 열람 시 현재 자격 확인 |
| 고정 대상 | 수신자 기록으로 판단. 일반 `PLAYER` 공지는 같은 기수의 승인된 PLAYER·앱 STAFF 포함 |
| 과제 공지 | [직군 및 역할 조건](APIDOC.md#공지-작성) 적용 |
| 푸시 | 최초 발행 당시 수신자에게 앱 알림 기록과 푸시 작업 생성. 수정 시 재발송 없음 |
| 삭제·열람 자격 상실 | 기존 알림 기록을 통해 접근해도 공지 상세 열람 불가 |

- Staff 일반 알림: 즉시 또는 예약 발송
- 멱등 처리: 같은 Staff·키의 동일 요청은 기존 작업 반환, 내용이 다르면 충돌
- 예약 발송 대상은 발송 시점에 확정. 예약 중 취소하면 사용자 수신 기록 미생성
- 인앱 목록: 사용자 수신 기록 기준. 기기 등록과 푸시 전송 결과는 별도 보관
- 기기 등록은 사용자 세션에 연결. 앱 목록 내용과 FCM 푸시 내용은 각각 저장
- 자동 알림 대상·유효 기간: [세션 알림](APIDOC.md#세션-자동-알림과-일정-화면-이동), [정산 알림](APIDOC.md#사용자-afterparty-정산)

근거는 [공지 유스케이스](application/src/main/kotlin/backend/yappplus/post), [알림 유스케이스](application/src/main/kotlin/backend/yappplus/notification), [알림 인수 테스트](api/src/test/kotlin/backend/yappplus/notification), [푸시 전환 절차](docs/runbooks/fcm-payload-rolling-transition.md)와 V34~V36·V39·V42·V50·V53~V55다.

## 뒤풀이·정산

- 뒤풀이 생성 시 기수·소속 역할 기준으로 초대 확정. 초대 당시 팀 정보 보존
- 투표 마감 시각 < 뒤풀이 시작 시각
- 뒤풀이에는 본문과 별도로 HTTP(S) 하이퍼링크를 하나 둘 수 있음

| 작업 | 행위자 | 시간·조건 |
| --- | --- | --- |
| 참석 투표 | 초대받은 앱 사용자 | 투표 마감 전 `OPEN` |
| 제목·소개·하이퍼링크·일정 변경 | Staff | 기존 시작 시각 전. 새 마감이 미래이면 투표 재개 |
| 참석 응답 정정 | Staff | 마감 후에도 가능. 실제 변경만 감사 이력에 기록 |

- 상태 구분: 투표 마감 전 `OPEN` → 투표 마감부터 시작 직전까지 `CLOSED` → 시작 시각부터 `ENDED`

| 정산 작업 | 자격·제약 |
| --- | --- |
| 생성 | 현재 `ATTENDING`인 뒤풀이 초대 대상 |
| 대상 선택 | 정산자 본인을 제외한 승인·미탈퇴 사용자. 타 기수·미초대 포함. 사용자당 한 행으로 소속 기수 ID 제공 |
| 상세 조회 | 정산자 또는 현재 유효한 정산 대상 |
| 전체 편집 | 정산자만 가능. 최신 revision 필요. 송금 완료자가 있으면 금융 정보 수정 제한 |
| 송금 상태 변경 | 대상자 본인의 상태만 변경. `PAID`에서 리마인드 중단, `UNPAID` 복귀 24시간 뒤부터 재예약 |

- 총액과 인당 금액은 각각 양의 원 단위 정수. 실제 계좌 이체 기능 미제공
- 대상 탈퇴 시 해당 대상만 제외. 정산자 탈퇴 시 정산 접근과 발송 중단

근거는 [뒤풀이·정산 유스케이스](application/src/main/kotlin/backend/yappplus/afterparty), [정산 저장 어댑터](infra/src/main/kotlin/backend/yappplus/afterparty/persistence), [뒤풀이·정산 인수 테스트](api/src/test/kotlin/backend/yappplus/afterparty)와 V45·V46·V56이다.

## 최소 앱 빌드와 확인 범위

- Android와 iOS별 최소 빌드 저장·공개 조회
- 허용 범위: 0 이상의 정수. 0은 강제 업데이트 비활성
- 다른 앱 API에서 요청 빌드를 일괄 차단하는 정책은 확인되지 않음
- 근거: [조회 유스케이스](application/src/main/kotlin/backend/yappplus/appversion), [앱 버전 인수 테스트](api/src/test/kotlin/backend/yappplus/appversion), V57
- 별도 확인 대상: 정관 해석, 앱 표시 로직, 운영 데이터·기능 플래그 상태
