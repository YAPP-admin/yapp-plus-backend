# 도메인 용어

한글 문구, 코드의 타입·enum, 저장 이름의 대응을 정리한다. 행위와 권한은 [DOMAIN_RULES.md](DOMAIN_RULES.md), 공개 필드는 [APIDOC.md](APIDOC.md), 테이블은 [DATA_DESIGN.md](DATA_DESIGN.md)를 따른다.

## 계정·회원·기수 소속

| 한글명 | 영문명 | 용어 의미 |
| --- | --- | --- |
| 사용자 | `User` | 앱의 로그인 주체. OIDC 제공자와 subject로 식별한다. |
| 회원 | `Member` | 사용자와 연결된 동아리 가입 심사 기록. `reviewStatus`는 `PENDING`, `APPROVED`, `REJECTED`다. |
| 승인 회원 | approved `Member` | 가입 심사가 `APPROVED`인 회원. 개별 업무의 기수·팀·대상·소유권 조건은 별도로 적용된다. |
| 기수 소속 | `Membership` | 사용자의 개별 기수 활동 이력. 최초 참여 구분 `joinedAs`와 현재 `status`를 유지한다. |
| 기수 소속 상태 | `MembershipStatus` | `PLAYER`, `OB`, `COMPLETED_MEMBER`, `DEFERRED`, `STAFF`, `WITHDRAWN`. |
| 앱 운영진 | `MembershipStatus.STAFF` | 특정 기수에서 운영진으로 참여하는 앱 회원. |
| 어드민 운영진 계정 | `Staff` | 별도 로그인 ID와 인증 세션으로 백오피스에 접근하는 계정. |
| 사전 명단 | `GenerationRosterEntry` | 기수 등록 명단의 한 행. `AVAILABLE`, `MATCHED`, `CANCELLED`로 관리한다. |
| 기수 가입 신청 | `MembershipApplication` | 과거 기수별 신청 모델·저장 구조. 현재 신규 가입에서 사용하는 전역 회원 심사는 `Member`에 기록한다. |
| 직군 | `Position` | PM, DESIGN, ANDROID, IOS, WEB, MOBILE, SERVER, AI_NATIVE. 대상 선택의 `ALL`은 조회·발송 조건이다. |
| 계정 탈퇴 | user withdrawal | User를 비활성화하고 연결된 인증·개인정보와 소속을 처리하는 흐름. |

## 기수·일정·팀

| 한글명 | 영문명 | 용어 의미 |
| --- | --- | --- |
| 기수 | `Generation` | 활동 시작일과 종료일, 번호와 이름을 가진 활동 단위. |
| 현재 기수 | current generation | 앱의 업무별 유스케이스가 활동 기간을 기준으로 찾는 기수. 중복·부재 시 처리는 API별로 확인한다. |
| 세션 | `GenerationSession` | 이름·유형·시작·종료·장소를 가진 기수 일정. 저장소는 `sessions`를 사용한다. |
| 정규 세션 | `SessionType.REGULAR` | 코드로 출석을 인증하는 세션 유형. |
| 팀 세션 | `SessionType.TEAM` | 팀 출석 사진으로 인증하는 세션 유형. |
| 홈 선택 세션 | current-week session | 홈의 선택 규칙에 따라 선정한 단일 세션. 전체 일정 조회와 별도의 읽기 모델이다. |
| 팀 | `Team` | 한 기수 안의 활동 단위. 팀 소속은 `Membership.teamId`로 연결한다. |

## 출결·사전 보고

| 한글명 | 영문명 | 용어 의미 |
| --- | --- | --- |
| 출석 코드 | `AttendanceCode` | Staff가 세션별로 발급·갱신하는 정규 출석 인증 수단. |
| 사전 출결 보고 | `AttendanceReportType`, attendance report submission | 세션 전 지각·조퇴·결석을 사유와 함께 보고하는 기록. |
| 보고 묶음 | report bundle | 함께 선택한 보고 유형의 집합. 변경마다 revision을 추가하며 최신 revision이 판정 대상이다. |
| 팀 출석 사진 | team attendance photo | 팀의 세션 참석 사실과 선택된 참석자를 담은 심사 대상. |
| 출결 기록 | `AttendanceRecord` | 세션·기수 소속별 현재 출결 판정. 인증 시각과 Staff 정정·점수 근거를 가질 수 있다. |
| 출결 상태 | `AttendancePresenceStatus`, `AttendanceDisplayStatus` | 상세 저장 상태와 앱 표시용 상태. 표시용 상태는 감점 구간 등 상세 분류를 요약한다. |
| 출결 점수 | `AttendanceScore` | 출결 상태, 시각, 유효 보고 및 수동 선택을 이용한 감점 정책. |
| 출석 마감 | attendance close | 인증을 닫고 사진과 출결·점수 결과를 확정하는 처리. |
| 출결 이벤트 | attendance event log | 제출·인증·판정·정정 등 발생 시점에 남기는 출결 감사 기록. |

## 게시판·알림

| 한글명 | 영문명 | 용어 의미 |
| --- | --- | --- |
| 공지 | `Post` | 세션·과제·운영 유형의 게시물. |
| 과제 공지 | `Assignment`, `ASSIGNMENT` | 기수와 직군으로 대상을 정하고 마감 및 제출 링크를 제공하는 공지 유형. |
| 열람 대상 | `Audience` | 공지 종류별 실시간 공개 조건 또는 발행 시 확정하는 대상. |
| 읽음 | post acknowledgement | 공지와 User에 귀속된 개별 읽음 기록. |
| 알림 작업 | notification job | 운영진 발송 또는 세션·정산 이벤트의 대상 해석과 발송 상태를 관리하는 작업. 공지 푸시는 별도 `post_push_jobs`에서 처리한다. |
| 알림 수신 기록 | notification recipient | 사용자별 앱 알림 목록에 표시하는 기록. |
| 기기 등록 | notification device registration | 앱 설치 ID와 FCM 토큰을 활성 사용자 세션과 연결한 등록. |
| 푸시 배달 | notification delivery | 알림 작업을 특정 등록 기기로 보내기 위한 처리, 재시도 및 결과. |

## 뒤풀이·정산

| 한글명 | 영문명 | 용어 의미 |
| --- | --- | --- |
| 뒤풀이 | `Afterparty` | 특정 기수가 운영하는 참석 조사. 투표 마감과 시작 시각을 별도로 가진다. |
| 초대 대상 | afterparty recipient | 생성 시 확정한 사용자·소속·팀의 초대 행. |
| 참석 응답 | `AfterpartyResponse` | `UNANSWERED`, `ATTENDING`, `NOT_ATTENDING` 중 하나. |
| 정산 | settlement | 정산자, 계좌, 금액, 대상 및 첨부를 관리하는 뒤풀이 하위 기록. |
| 정산자 | settlement creator | 정산을 만든 참석자. 편집과 수금 현황을 관리한다. |
| 정산 대상 | settlement recipient | 납부 상태를 표시할 수 있는 고정 사용자 대상. 초대 명단 밖의 회원도 포함될 수 있다. |
| 송금 상태 | `SettlementPaymentStatus` | 대상자가 직접 표시한 `PAID` 또는 `UNPAID`와 변경 시각. |

## 앱 버전

| 한글명 | 영문명 | 용어 의미 |
| --- | --- | --- |
| 최소 지원 빌드 | minimum build version | `AppPlatform`별로 저장하는 0 이상의 최소 빌드 번호. 0은 강제 업데이트 비활성이다. 회원 승인 및 앱 패치노트와 별도로 관리한다. |
