# 데이터 설계

Flyway 최종 PostgreSQL 스키마의 테이블·필드·키와 백엔드의 저장 동작을 정리한다. [공식 용어집](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/glossary.md)과 [제품 정책 색인](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/README.md#읽을-파일)을 따른다. [공개 API](APIDOC.md)와 [DB 배포 흐름](SYSTEM_DESIGN.md)을 함께 참고한다.

## 제품 용어와 저장 식별자

| 제품 용어·정책 | 현재 코드·PostgreSQL 식별자와 의미 |
| --- | --- |
| 회원과 기수 소속 · [`MEM-01`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/members.md#mem-01-회원-구분-원문-1-1)·[`MEM-03`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/members.md#mem-03-가입과-승인-원문-1-3-3장) | 로그인 주체는 `User` → [`users`](#users), 전역 가입 심사는 `Member` → [`members.review_status`](#members), 기수별 참여 이력은 `Membership` → [`memberships`](#memberships)다. 구형 기수 가입 신청은 [`membership_applications`](#membership_applications)에 보존한다. |
| 활동회원·정회원 (OB)·수료회원·유예회원·활동 운영진·이전 운영진 · [`MEM-01`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/members.md#mem-01-회원-구분-원문-1-1)·[`MEM-05`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/members.md#mem-05-기능별-권한대상-원문-1-5) | 각각 `memberships.status`의 `PLAYER`, `OB`, `COMPLETED_MEMBER`, `DEFERRED`, 현재 기수의 `STAFF`에 대응한다. 이전 운영진 전용 enum 값은 없다. 과거 기수의 상태는 각 `memberships` 행에 저장한다. `joined_as`는 최초 참여 구분이다. 어드민 인증은 독립 [`staff`](#staff)·[`staff_sessions`](#staff_sessions)를 사용한다. |
| 직군·사전 명단·팀 · [`MEM-02`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/members.md#mem-02-직군-원문-1-2)·[`MEM-03`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/members.md#mem-03-가입과-승인-원문-1-3-3장) · [`ADM-04`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/admin.md#adm-04-회원과-팀-원문-10-6) | `Position`은 `memberships.position`에 저장한다. 대상 선택의 `ALL`은 선택 조건이다. 사전 명단은 [`generation_roster_entries`](#generation_roster_entries), 팀은 [`teams`](#teams)와 `memberships.team_id`로 연결한다. |
| 앱 탈퇴·동아리 탈퇴·제적 · [`MEM-04`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/members.md#mem-04-탈퇴제적-원문-1-4) | 앱 탈퇴는 `users.deleted_at`을 설정하고 저장된 기수 소속을 `WITHDRAWN`으로 변경한다. 해당 상태는 앱의 소속 이력에 사용한다. 제적과 재가입 차단은 현행 저장 흐름에 구현되지 않았다. [앱 탈퇴 계약](APIDOC.md#12-앱-탈퇴) |
| 정규 세션·팀 세션 · [`ATT-01`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/attendance.md#att-01-출석-가능-시간-원문-2-1-2-2)·[`SCH-01`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/attendance.md#sch-01-일정-원문-6장) | `GenerationSession` → [`sessions`](#sessions), `session_type`은 `REGULAR`·`TEAM`이다. 출석 코드는 [`session_attendance_code_states`](#session_attendance_code_states)에 저장한다. |
| 사전 보고·팀 인증 사진 · [`ATT-04`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/attendance.md#att-04-사전-보고-원문-2-5-2-6-4-4)·[`HOME-03`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/attendance.md#home-03-팀-세션-사진-출석-원문-4-3) | 사전 보고는 [`attendance_report_submissions`](#attendance_report_submissions)와 [최신 보고 뷰](#뷰와-마이그레이션-이력), 인증 사진과 제출 당시 참여자 선택은 [`team_attendance_photos`](#team_attendance_photos)·[`team_attendance_photo_members`](#team_attendance_photo_members)에 대응한다. 사진 제출 시각 `submitted_at`과 어드민 심사 시각 `decision_at`을 각각 보존한다. |
| 도착 시각·현장 체크·명찰 전달 · [`ATT-02`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/attendance.md#att-02-출결-판정-원문-2-1-2-3-2-10) · [`ADM-02`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/admin.md#adm-02-세션과-출석-처리-원문-10-2--10-4) | 현재 [`attendance_records.checked_in_at`](#attendance_records)은 인증 시각이며 승인 사진의 선택 회원은 사진 제출 시각을 사용한다. `badge_verified_at`은 명찰 전달 시각이다. 별도 도착 확인 기록과 이를 합친 판정은 미반영이다. |
| 운영진 지정·감점 면제·출석 마감 · [`ATT-05`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/attendance.md#att-05-운영진-지정감점-면제제적-심의수료-원문-2-7)·[`ATT-06`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/attendance.md#att-06-출석-마감-원문-2-8) | 운영진 지정은 `staff_selected_statuses` 등 출결 기록과 감사 이력에 저장한다. 점수는 `score_delta`, 마감은 `sessions.attendance_closed_at`으로 판단한다. 레거시 `EXCUSED_ABSENCE`는 출결 상태다. 별도 감점 면제는 미반영이다. |
| 공지·과제 공지·읽음 처리·회원 글 · [`BOARD-01`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/board.md#board-01-공지-원문-4-6-7-1--7-3)·[`BOARD-02`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/board.md#board-02-회원-글-미반영-원문-7-4) | 공지는 [`posts`](#posts), 과제 공지는 `category_code = ASSIGNMENT`와 [`assignment_post_details`](#assignment_post_details), 읽음은 [`post_acknowledgements`](#post_acknowledgements)다. 회원 글은 미반영이다. |
| 알림함·운영진 알림·푸시 · [`NOTI-01`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/notifications.md#noti-01-알림-공통-원문-5장)·[`NOTI-02`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/notifications.md#noti-02-알림-종류와-이동-원문-5-1) | 알림함은 [`notification_recipients`](#notification_recipients), 발송 작업은 [`notification_jobs`](#notification_jobs) 또는 공지용 [`post_push_jobs`](#post_push_jobs)다. 기기별 배달은 [`notification_deliveries`](#notification_deliveries)와 [`post_push_deliveries`](#post_push_deliveries)에 별도 기록한다. |
| 뒤풀이·정산자·정산 대상·송금 완료 · [`COM-01`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/community.md#com-01-뒤풀이-원문-9-1)·[`COM-02`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/community.md#com-02-정산-원문-9-2) | 뒤풀이는 [`afterparties`](#afterparties)와 초대·응답 [`afterparty_recipients`](#afterparty_recipients)다. 정산자는 [`afterparty_settlements.creator_user_id`](#afterparty_settlements), 정산 대상은 [`afterparty_settlement_recipients`](#afterparty_settlement_recipients), 본인의 송금 표시는 `payment_status`의 `PAID`·`UNPAID`다. 정산 대상의 뒤풀이 초대 행 참조 `afterparty_recipient_id`는 nullable이다. |
| 소모임 · [`COM-03`](https://github.com/YAPP-admin/yapp-plus-policy/pull/5) | 모임장은 [`gatherings.leader_user_id`](#gatherings), 추가 참여자는 [`gathering_members.user_id`](#gathering_members)에 저장한다. |
| 강제 업데이트 · [`MEM-06`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/members.md#mem-06-강제-업데이트-원문-3장) | [`app_version_policies.minimum_build_version`](#app_version_policies)은 플랫폼별 최소 지원 빌드다. 저장 가능한 0은 강제 업데이트 비활성 값이다. |

## 테이블 찾아보기

| 영역 | 찾는 정보 |
| --- | --- |
| [계정·인증·가입](#계정인증가입) | User, 회원 심사, Staff 계정, 앱·Staff 세션, OIDC 및 Apple 자격 증명 |
| [기수·명단·소속·팀](#기수명단소속팀) | 기수 활동 기간, 기수 소속·직군·팀 배정, 사전 명단 |
| [세션·출결](#세션출결) | 세션, 코드, 출결·점수 이력, 사전 보고, 팀 사진 |
| [공지](#공지) · [알림](#알림) | 공지와 수신 범위·읽음, 이미지, 사용자 알림·푸시 배달 |
| [뒤풀이·정산](#뒤풀이정산) | 초대·투표, 정산·납부, 첨부 |
| [소모임](#소모임) | 모임장, 정원, 모집 마감, 모임멤버 |
| [번개 스키마 설계](#번개-스키마-설계) | 개설, 모집, 참여, 기록과 반응의 마이그레이션 전 설계 |
| [앱 버전](#앱-버전) | 플랫폼별 최소 빌드 |
| [뷰와 마이그레이션 이력](#뷰와-마이그레이션-이력) | 현재 뷰, 과거 식별자와 제거된 구조 |
| [개발 전용 FK와 운영 이력](#개발-전용-fk와-운영-이력) | 기본 스키마와 개발의 삭제 규칙 차이 |

## 기준과 주요 관계

- 기준은 [Flyway V1~V59](infra/src/main/resources/db/migration)을 순서대로 적용한 격리 PostgreSQL 17 스키마
- 필드 표의 `필수`는 PostgreSQL `NOT NULL`을 뜻함
- 일반 조회 인덱스와 SQL 기본값은 마이그레이션 참고

| 영역 | 주요 연결 | 관계 요약 |
| --- | --- | --- |
| 회원·소속 | `users` → `members`, `memberships` → `generations`·`teams` | 사용자당 심사 행 최대 한 건. 기수 소속이 User·Member와 기수를 연결하며 팀 배정은 선택 |
| 일정·출결 | `generations` → `sessions` → `attendance_records`·`attendance_report_submissions`·`team_attendance_photos` | 출결과 보고는 기수 소속 단위. 사진은 팀 및 선택된 소속에 연결 |
| 공지 | `posts` → 대상 집합·수신자·읽음·이미지·푸시 작업 | 열람 조건, 사용자 기록, 기기 발송을 별도 저장 |
| 알림 | `notification_recipients` → 알림 작업 또는 `posts` | 운영진·세션·정산 등 작업 또는 공지에서 수신 기록 생성. 기기별 배달 별도 저장 |
| 뒤풀이·정산 | `afterparties` → `afterparty_recipients`·`afterparty_settlements` → `afterparty_settlement_recipients` | 정산 대상의 뒤풀이 초대 참조는 선택. 납부·편집 이력과 첨부는 별도 저장 |

| 주요 CHECK | 제약 기준 |
| --- | --- |
| 회원 심사 | 심사 상태에 맞는 역할·처리자·반려 사유 조합 |
| 세션 | 시작 시각 < 종료 시각 |
| 사전 보고 | 묶음 ID·revision 동시 설정과 순서 일관성 |
| 정산 | 총액·인당 금액 양수 |
| 알림 | 출처에 맞는 작업·공지·세션 등 참조 |
| 앱 최소 빌드 | 0 이상 |

- 상태 enum과 상호 조건은 도메인 코드와 적용 SQL의 CHECK를 함께 확인한다. 기수의 양 끝 활동 날짜를 포함한 중복 방지와 세션의 같은 토요일 유일성은 [V20](infra/src/main/resources/db/migration/V20__rename_regular_session_and_current_generation_constraints.sql)을 참고한다.
- 전역 회원 심사와 기수 소속의 변경 경로는 각각 [가입·심사 유스케이스](application/src/main/kotlin/backend/yappplus/member)와 [소속 상태 모델](domain/src/main/kotlin/backend/yappplus/user/Membership.kt)을 참고한다. 일반 상태 전이와 어드민 정정은 별도 경로다. 일반 전이에서 `PLAYER` → `OB`·`COMPLETED_MEMBER`·`DEFERRED`·`WITHDRAWN`, `DEFERRED` → `PLAYER`·`OB`·`COMPLETED_MEMBER`·`WITHDRAWN`, `COMPLETED_MEMBER` → `OB`·`WITHDRAWN`, `OB`·`STAFF` → `WITHDRAWN`을 허용하며 `WITHDRAWN`은 최종 상태다. 어드민 정정은 최초 참여 구분을 보존하며 `WITHDRAWN`으로 변경하거나 그 상태를 복원할 수 없다. [소속 상태 테스트](domain/src/test/kotlin/backend/yappplus/user/MembershipTest.kt)
- 출결 기록의 상세 저장 상태는 `AttendancePresenceStatus`, 화면 판정은 `AttendanceDisplayStatus`를 사용한다. 출석 인증·감점·운영진 지정은 [출결 모델](domain/src/main/kotlin/backend/yappplus/attendance)과 [HTTP 경계 검증](api/src/test/kotlin/backend/yappplus/attendance)을 참고한다.
- 사전 보고 제출·전체 교체는 관련 행을 잠근 뒤 PostgreSQL `clock_timestamp()`로 접수 가능 여부를 판정한다. 같은 내용의 재전송은 기존 접수 시각을 보존하고 변경된 제출은 새 revision을 남긴다. [제출 어댑터](infra/src/main/kotlin/backend/yappplus/attendance/persistence/PostgresAttendanceReportCommandAdapter.kt) · [교체 어댑터](infra/src/main/kotlin/backend/yappplus/attendance/persistence/PostgresAttendanceReportEditAdapter.kt) · [보고 전환 절차](docs/runbooks/attendance-report-bundle-rollout.md)
- 발행 시 확정하는 공지 대상, 사용자별 알림 기록과 기기 배달의 저장 경계는 [공지 유스케이스](application/src/main/kotlin/backend/yappplus/post)와 [알림 유스케이스](application/src/main/kotlin/backend/yappplus/notification)를 참고한다. 정산 대상·편집·송금 상태 이력과 탈퇴 시 저장 동작은 [정산 어댑터](infra/src/main/kotlin/backend/yappplus/afterparty/persistence/PostgresSettlementAdapter.kt)를 참고한다.

## 계정·인증·가입

### `users`

사용자 계정과 OIDC 연결 및 탈퇴 표지.

- `PK (id)`
- `UNIQUE INDEX (oidc_provider, oidc_subject) WHERE (deleted_at IS NULL)`
- `UNIQUE INDEX (phone_number) WHERE (deleted_at IS NULL)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `name` | `character varying(100)` | — | 이름 |
| `phone_number` | `character varying(20)` | — | E.164 전화번호 |
| `oidc_provider` | `character varying(20)` | 예 | OIDC 제공자 |
| `oidc_subject` | `character varying(255)` | — | 제공자가 발급한 사용자 식별자 |
| `oidc_email` | `character varying(320)` | — | OIDC 이메일 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |
| `updated_at` | `timestamp with time zone` | 예 | 수정 시각 |
| `deleted_at` | `timestamp with time zone` | — | 삭제 표지 시각 |

### `members`

전역 가입 심사와 승인 역할.

- `PK (id)`
- `UNIQUE (user_id)`
- `FK (reviewed_by_staff_id) → staff(id)`
- `FK (user_id) → users(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `user_id` | `bigint` | 예 | 사용자 식별자 |
| `review_status` | `character varying(20)` | 예 | 회원 심사 상태 |
| `role` | `character varying(20)` | — | 승인 또는 현재 도메인 역할 |
| `reviewed_by_staff_id` | `bigint` | — | 검토자의 어드민 Staff 식별자 |
| `reviewed_at` | `timestamp with time zone` | — | 관리자 심사 시각 |
| `rejection_reason` | `text` | — | 심사 반려 사유 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |
| `updated_at` | `timestamp with time zone` | 예 | 수정 시각 |
| `review_source` | `character varying(20)` | — | 심사 경로 |

### `member_review_histories`

전역 가입 심사 감사 기록.

- `PK (id)`
- `FK (generation_id) → generations(id)`
- `FK (member_id) → members(id)`
- `FK (reviewed_by_staff_id) → staff(id)`
- `FK (roster_entry_id, generation_id) → generation_roster_entries(id, generation_id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `member_id` | `bigint` | 예 | 전역 회원 식별자 |
| `event_type` | `character varying(40)` | 예 | 작업 종류 |
| `reviewed_by_staff_id` | `bigint` | — | 검토자의 어드민 Staff 식별자 |
| `role` | `character varying(20)` | — | 승인 또는 현재 도메인 역할 |
| `position` | `character varying(20)` | — | 현재 직군 또는 선택 직군 조건 |
| `generation_id` | `bigint` | — | 기수 식별자 |
| `roster_entry_id` | `bigint` | — | 사전 명단 행 식별자 |
| `rejection_reason` | `text` | — | 심사 반려 사유 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |
| `roster_role_snapshot` | `character varying(20)` | — | 심사 당시 명단의 역할 |
| `selected_membership_status` | `character varying(20)` | — | 심사에서 선택한 소속 상태 |
| `review_source` | `character varying(20)` | — | 심사 경로 |

### `staff`

독립 백오피스 계정.

- `PK (id)`
- `UNIQUE (login_id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `login_id` | `character varying(100)` | 예 | 백오피스 로그인 ID |
| `password_hash` | `character varying(60)` | 예 | 비밀번호 검증 해시 |
| `display_name` | `character varying(20)` | 예 | 표시 이름 |

### `staff_sessions`

백오피스 인증 세션.

- `PK (session_id)`
- `UNIQUE (access_token_hash)`
- `FK (staff_id) → staff(id) ON DELETE CASCADE`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `session_id` | `uuid` | 예 | 백오피스 인증 세션 식별자 |
| `staff_id` | `bigint` | 예 | 어드민 Staff 식별자 |
| `access_token_hash` | `character varying(64)` | 예 | 액세스 토큰 해시 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |

### `auth_sessions`

앱 사용자 로그인 세션.

- `UNIQUE (access_token_hash)`
- `PK (session_id)`
- `UNIQUE (refresh_token_hash)`
- `FK (user_id) → users(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `session_id` | `uuid` | 예 | 앱 로그인 세션 식별자 |
| `user_id` | `bigint` | 예 | 사용자 식별자 |
| `access_token_hash` | `character varying(64)` | 예 | 액세스 토큰 해시 |
| `refresh_token_hash` | `character varying(64)` | 예 | 갱신 토큰 해시 |
| `access_expires_at` | `timestamp with time zone` | 예 | 액세스 토큰 만료 시각 |
| `refresh_expires_at` | `timestamp with time zone` | 예 | 갱신 토큰 만료 시각 |
| `revoked_at` | `timestamp with time zone` | — | 폐기 시각 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |

### `registration_tokens`

가입에 사용하는 단기 토큰.

- `PK (token_hash)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `token_hash` | `character varying(64)` | 예 | 가입 토큰 해시 |
| `oidc_provider` | `character varying(20)` | 예 | OIDC 제공자 |
| `oidc_subject` | `character varying(255)` | 예 | 제공자가 발급한 사용자 식별자 |
| `oidc_email` | `character varying(320)` | — | OIDC 이메일 |
| `expires_at` | `timestamp with time zone` | 예 | 만료 시각 |
| `consumed_at` | `timestamp with time zone` | — | 소비 시각 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |
| `apple_attempt_id` | `uuid` | — | Apple 인증 시도 식별자 |
| `verified_token_issued_at` | `timestamp with time zone` | — | 검증한 Apple 토큰 발급 시각 |

### `oidc_authorization_attempts`

브라우저 OIDC 시작 상태와 검증값.

- `PK (state_hash)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `state_hash` | `character varying(64)` | 예 | OIDC state 해시 |
| `oidc_provider` | `character varying(20)` | 예 | OIDC 제공자 |
| `client_type` | `character varying(20)` | 예 | OIDC 클라이언트 유형 |
| `expected_nonce` | `character varying(255)` | 예 | OIDC nonce 검증값 |
| `pkce_verifier` | `character varying(255)` | — | PKCE 검증값 |
| `expires_at` | `timestamp with time zone` | 예 | 만료 시각 |
| `consumed_at` | `timestamp with time zone` | — | 소비 시각 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |

### `oidc_mobile_handoffs`

네이티브 세션으로 넘기는 일회용 인증 정보.

- `PK (code_hash)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `code_hash` | `character varying(64)` | 예 | OIDC code 해시 |
| `oidc_provider` | `character varying(20)` | 예 | OIDC 제공자 |
| `oidc_subject` | `character varying(255)` | 예 | 제공자가 발급한 사용자 식별자 |
| `oidc_email` | `character varying(320)` | — | OIDC 이메일 |
| `expires_at` | `timestamp with time zone` | 예 | 만료 시각 |
| `consumed_at` | `timestamp with time zone` | — | 소비 시각 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |
| `apple_attempt_id` | `uuid` | — | Apple 인증 시도 식별자 |
| `verified_token_issued_at` | `timestamp with time zone` | — | 검증한 Apple 토큰 발급 시각 |

### `oidc_credential_consumptions`

OIDC 자격 재사용 방지를 위한 소비 기록.

- `PK (credential_fingerprint)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `credential_fingerprint` | `character varying(64)` | 예 | 중복 사용 검사용 자격 지문 |
| `oidc_provider` | `character varying(20)` | 예 | OIDC 제공자 |
| `expires_at` | `timestamp with time zone` | 예 | 만료 시각 |
| `consumed_at` | `timestamp with time zone` | 예 | 소비 시각 |

### `apple_identity_states`

Apple 계정 연결 세대·상태 및 마지막 이벤트.

- `PK (primary_app_id, oidc_subject)`
- `FK (user_id) → users(id) ON DELETE SET NULL`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `primary_app_id` | `character varying(255)` | 예 | Apple 기본 앱 그룹 식별자 |
| `oidc_subject` | `character varying(255)` | 예 | 제공자가 발급한 사용자 식별자 |
| `user_id` | `bigint` | — | 사용자 식별자 |
| `generation_started_at` | `timestamp with time zone` | — | Apple 연결 세대 시작 시각 |
| `unbound_at` | `timestamp with time zone` | — | 해제 시각 |
| `status` | `character varying(24)` | 예 | 현재 상태 |
| `last_event_at` | `timestamp with time zone` | — | Apple 마지막 이벤트 시각 |
| `last_auth_at` | `timestamp with time zone` | — | Apple 마지막 인증 시각 |
| `last_revoke_completed_at` | `timestamp with time zone` | — | Apple 폐기 완료 시각 |
| `reactivation_not_before` | `timestamp with time zone` | — | Apple 재활성화 가능 하한 시각 |
| `email_forwarding_enabled` | `boolean` | — | Apple 이메일 전달 여부 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |
| `updated_at` | `timestamp with time zone` | 예 | 수정 시각 |

### `apple_notification_receipts`

Apple 서버 통지의 수신·중복 판별 기록.

- `PK (jti)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `jti` | `character varying(255)` | 예 | Apple 통지 JWT의 고유 ID |
| `primary_app_id` | `character varying(255)` | 예 | Apple 기본 앱 그룹 식별자 |
| `oidc_subject` | `character varying(255)` | — | 제공자가 발급한 사용자 식별자 |
| `event_type` | `character varying(64)` | 예 | 작업 종류 |
| `event_time` | `timestamp with time zone` | 예 | 발생 시각 |
| `outcome` | `character varying(32)` | 예 | 처리 결과 |
| `processed_at` | `timestamp with time zone` | 예 | 처리 시각 |

### `apple_credentials`

Apple 자격의 상태·암호화된 갱신 토큰.

- `PK (attempt_id)`
- `FK (user_id) → users(id) ON DELETE SET NULL`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `attempt_id` | `uuid` | 예 | Apple 인증 시도 식별자 |
| `primary_app_id` | `character varying(255)` | 예 | Apple 기본 앱 그룹 식별자 |
| `oidc_subject` | `character varying(255)` | 예 | 제공자가 발급한 사용자 식별자 |
| `client_id` | `character varying(255)` | 예 | OIDC 클라이언트 식별자 |
| `user_id` | `bigint` | — | 사용자 식별자 |
| `verified_auth_at` | `timestamp with time zone` | 예 | 검증된 Apple 인증 시각 |
| `encrypted_refresh_token` | `bytea` | 예 | 암호화된 Apple 갱신 토큰 |
| `expires_at` | `timestamp with time zone` | — | 만료 시각 |
| `state` | `character varying(20)` | 예 | 현재 상태 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |
| `updated_at` | `timestamp with time zone` | 예 | 수정 시각 |

### `apple_revoke_outbox`

Apple 자격 폐기 예약·재시도 작업.

- `UNIQUE (credential_id)`
- `PK (id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `uuid` | 예 | 행 식별자 |
| `credential_id` | `uuid` | 예 | Apple 자격 식별자 |
| `primary_app_id` | `character varying(255)` | 예 | Apple 기본 앱 그룹 식별자 |
| `client_id` | `character varying(255)` | 예 | OIDC 클라이언트 식별자 |
| `oidc_subject` | `character varying(255)` | — | 제공자가 발급한 사용자 식별자 |
| `encrypted_refresh_token` | `bytea` | — | 암호화된 Apple 갱신 토큰 |
| `state` | `character varying(20)` | 예 | 현재 상태 |
| `attempts` | `integer` | 예 | 작업 시도 횟수 |
| `next_attempt_at` | `timestamp with time zone` | 예 | 다음 처리 시도 시각 |
| `lease_owner` | `character varying(128)` | — | 작업 선점 주체 |
| `lease_until` | `timestamp with time zone` | — | 작업 선점 만료 시각 |
| `last_error_code` | `character varying(64)` | — | 최근 오류 분류 코드 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |
| `completed_at` | `timestamp with time zone` | — | 최종 완료 시각 |

### `user_admin_name_changes`

Staff 사용자명 정정 내역.

- `PK (id)`
- `FK (changed_by_staff_id) → staff(id)`
- `FK (user_id) → users(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `user_id` | `bigint` | 예 | 사용자 식별자 |
| `before_name` | `character varying(100)` | — | 이름 변경 전 값 |
| `after_name` | `character varying(100)` | — | 이름 변경 후 값 |
| `changed_by_staff_id` | `bigint` | 예 | 변경자의 어드민 Staff 식별자 |
| `changed_at` | `timestamp with time zone` | 예 | 변경 시각 |
| `anonymized_at` | `timestamp with time zone` | — | 개인정보 비식별화 시각 |

## 기수·명단·소속·팀

### `generations`

기수와 활동 기간.

- `PK (id)`
- `UNIQUE (number)`
- `ex_generations_activity_period_overlap`는 시작일·종료일을 포함한 활동 기간의 중첩을 금지한다.

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `number` | `integer` | 예 | 기수 번호 |
| `name` | `character varying(50)` | 예 | 이름 |
| `activity_started_at` | `date` | 예 | 기수 활동 시작일 |
| `activity_ended_at` | `date` | 예 | 기수 활동 종료일 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |
| `updated_at` | `timestamp with time zone` | 예 | 수정 시각 |

### `memberships`

사용자의 기수 소속 및 현재 직군·팀.

- `PK (id)`
- `UNIQUE (id, user_id)`
- `UNIQUE (id, generation_id)`
- `UNIQUE (id, user_id, generation_id)`
- `UNIQUE (user_id, generation_id)`
- `FK (generation_id) → generations(id)`
- `FK (member_id) → members(id)`
- `FK (team_id, generation_id) → teams(id, generation_id)`
- `FK (user_id) → users(id)`
- `UNIQUE INDEX (member_id, generation_id) WHERE (member_id IS NOT NULL)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `user_id` | `bigint` | 예 | 사용자 식별자 |
| `generation_id` | `bigint` | 예 | 기수 식별자 |
| `joined_as` | `character varying(20)` | 예 | 최초 참여 역할 |
| `status` | `character varying(20)` | 예 | 현재 상태 |
| `joined_at` | `timestamp with time zone` | 예 | 가입 시각 |
| `status_changed_at` | `timestamp with time zone` | 예 | 변경 시각 |
| `withdrawn_at` | `timestamp with time zone` | — | 탈퇴 시각 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |
| `updated_at` | `timestamp with time zone` | 예 | 수정 시각 |
| `member_id` | `bigint` | — | 전역 회원 식별자 |
| `position` | `character varying(20)` | — | 현재 직군 또는 선택 직군 조건 |
| `team_id` | `bigint` | — | 팀 식별자 |
| `admin_revision` | `bigint` | 예 | 관리자 편집 충돌 검사용 revision |

### `membership_status_histories`

기수 소속 상태 변경 이력.

- `PK (id)`
- `FK (membership_id) → memberships(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `membership_id` | `bigint` | 예 | 기수 소속 식별자 |
| `previous_status` | `character varying(20)` | 예 | 이전 상태 |
| `changed_status` | `character varying(20)` | 예 | 변경 후 상태 |
| `reason` | `character varying(500)` | — | 상태 변경 사유 |
| `changed_at` | `timestamp with time zone` | 예 | 변경 시각 |

### `membership_admin_changes`

Staff 소속 필드 정정 감사 기록.

- `PK (id)`
- `FK (changed_by_staff_id) → staff(id)`
- `FK (membership_id) → memberships(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `membership_id` | `bigint` | 예 | 기수 소속 식별자 |
| `field_name` | `character varying(20)` | 예 | 변경한 필드 |
| `before_value` | `character varying(30)` | — | 변경 이전 값 |
| `after_value` | `character varying(30)` | — | 변경 이후 값 |
| `changed_by_staff_id` | `bigint` | 예 | 변경자의 어드민 Staff 식별자 |
| `changed_at` | `timestamp with time zone` | 예 | 변경 시각 |

### `membership_applications`

기존 기수별 가입 신청 구조.

- `PK (id)`
- `UNIQUE (approved_membership_id)`
- `FK (approved_membership_id, user_id, generation_id) → memberships(id, user_id, generation_id)`
- `FK (generation_id) → generations(id)`
- `FK (reviewed_by_staff_id) → staff(id)`
- `FK (roster_entry_id, generation_id) → generation_roster_entries(id, generation_id)`
- `FK (user_id) → users(id)`
- `UNIQUE INDEX (roster_entry_id, generation_id) WHERE ((roster_entry_id IS NOT NULL) AND ((status)::text = ANY ((ARRAY['PENDING'::character varying, 'APPROVED'::character varying])::text[])))`
- `UNIQUE INDEX (user_id, generation_id) WHERE ((status)::text = ANY ((ARRAY['PENDING'::character varying, 'APPROVED'::character varying])::text[]))`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `user_id` | `bigint` | 예 | 사용자 식별자 |
| `generation_id` | `bigint` | 예 | 기수 식별자 |
| `roster_entry_id` | `bigint` | — | 사전 명단 행 식별자 |
| `applied_name` | `character varying(100)` | — | 지원서에 입력한 이름 |
| `applied_phone_number` | `character varying(20)` | — | 지원서에 입력한 전화번호 |
| `status` | `character varying(20)` | 예 | 현재 상태 |
| `submitted_at` | `timestamp with time zone` | 예 | 제출 시각 |
| `reviewed_by_staff_id` | `bigint` | — | 검토자의 어드민 Staff 식별자 |
| `reviewed_at` | `timestamp with time zone` | — | 관리자 심사 시각 |
| `rejection_reason` | `text` | — | 심사 반려 사유 |
| `approved_membership_id` | `bigint` | — | 승인된의 기수 소속 식별자 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |
| `updated_at` | `timestamp with time zone` | 예 | 수정 시각 |

### `generation_roster_entries`

사전 명단 행과 매칭 상태.

- `PK (id)`
- `UNIQUE (generation_id, phone_number)`
- `UNIQUE (id, generation_id)`
- `FK (generation_id) → generations(id)`
- `FK (registered_by_staff_id) → staff(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `generation_id` | `bigint` | 예 | 기수 식별자 |
| `name` | `character varying(100)` | — | 이름 |
| `phone_number` | `character varying(20)` | — | E.164 전화번호 |
| `status` | `character varying(20)` | 예 | 현재 상태 |
| `registered_by_staff_id` | `bigint` | 예 | 등록자의 어드민 Staff 식별자 |
| `matched_at` | `timestamp with time zone` | — | 명단 매칭 시각 |
| `cancelled_at` | `timestamp with time zone` | — | 명단 또는 예약 취소 시각 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |
| `updated_at` | `timestamp with time zone` | 예 | 수정 시각 |
| `position` | `character varying(20)` | — | 현재 직군 또는 선택 직군 조건 |
| `roster_role` | `character varying(20)` | — | 명단 등록 역할 |

### `generation_roster_registrations`

명단 일괄 등록 작업.

- `PK (id)`
- `FK (generation_id) → generations(id)`
- `FK (registered_by_staff_id) → staff(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `generation_id` | `bigint` | 예 | 기수 식별자 |
| `registered_by_staff_id` | `bigint` | 예 | 등록자의 어드민 Staff 식별자 |
| `registered_at` | `timestamp with time zone` | 예 | 등록 시각 |
| `row_count` | `integer` | 예 | 배치 입력 행 수 |

### `generation_roster_registration_rows`

일괄 등록의 변경 행별 감사 기록.

- `PK (id)`
- `UNIQUE (registration_id, client_row_id)`
- `FK (changed_by_staff_id) → staff(id)`
- `FK (registration_id) → generation_roster_registrations(id)`
- `FK (roster_entry_id) → generation_roster_entries(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `registration_id` | `bigint` | 예 | 명단 일괄 등록 작업 식별자 |
| `roster_entry_id` | `bigint` | 예 | 사전 명단 행 식별자 |
| `client_row_id` | `character varying(100)` | 예 | 클라이언트 제공 행 식별자 |
| `action` | `character varying(10)` | 예 | 작업 종류 |
| `before_name` | `character varying(100)` | — | 이름 변경 전 값 |
| `before_phone_number` | `character varying(20)` | — | 변경 전 전화번호 |
| `before_position` | `character varying(20)` | — | 변경 전 직군 |
| `before_role` | `character varying(20)` | — | 변경 전 역할 |
| `after_name` | `character varying(100)` | — | 이름 변경 후 값 |
| `after_phone_number` | `character varying(20)` | — | 변경 후 전화번호 |
| `after_position` | `character varying(20)` | — | 변경 후 직군 |
| `after_role` | `character varying(20)` | — | 변경 후 역할 |
| `changed_by_staff_id` | `bigint` | 예 | 변경자의 어드민 Staff 식별자 |
| `changed_at` | `timestamp with time zone` | 예 | 변경 시각 |

### `teams`

기수 내 활동 팀.

- `PK (id)`
- `UNIQUE (id, generation_id)`
- `FK (generation_id) → generations(id)`
- `UNIQUE INDEX (generation_id, name) WHERE (deleted_at IS NULL)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `generation_id` | `bigint` | 예 | 기수 식별자 |
| `name` | `text` | 예 | 이름 |
| `service_name` | `text` | — | 팀 서비스명 |
| `version` | `bigint` | 예 | 편집 또는 발급 순번 |
| `deleted_at` | `timestamp with time zone` | — | 삭제 표지 시각 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |
| `updated_at` | `timestamp with time zone` | 예 | 수정 시각 |

## 세션·출결

### `sessions`

세션 일정과 장소 및 출석 마감.

- `PK (id)`
- `UNIQUE (id, generation_id)`
- `FK (generation_id) → generations(id)`
- `UNIQUE INDEX (generation_id, (((starts_at AT TIME ZONE 'Asia/Seoul'::text))::date)) WHERE ((deleted_at IS NULL) AND (EXTRACT(isodow FROM (starts_at AT TIME ZONE 'Asia/Seoul'::text)) = (6)::numeric))`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `generation_id` | `bigint` | 예 | 기수 식별자 |
| `name` | `character varying(100)` | 예 | 이름 |
| `session_type` | `character varying(20)` | 예 | 세션 유형 |
| `starts_at` | `timestamp with time zone` | 예 | 시작 시각 |
| `ends_at` | `timestamp with time zone` | 예 | 종료 시각 |
| `location_name` | `character varying(200)` | — | 장소명 |
| `location_url` | `character varying(2048)` | — | 장소 URL |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |
| `updated_at` | `timestamp with time zone` | 예 | 수정 시각 |
| `deleted_at` | `timestamp with time zone` | — | 삭제 표지 시각 |
| `attendance_closed_at` | `timestamp with time zone` | — | 출석 마감 시각 |
| `location_road_address` | `character varying(255)` | — | 도로명 주소 |
| `location_latitude` | `numeric(10,7)` | — | 위도 |
| `location_longitude` | `numeric(11,7)` | — | 경도 |
| `location_detail_address` | `character varying(255)` | — | 상세 주소 |

### `session_attendance_code_states`

정규 출석 코드의 최신 발급 상태.

- `PK (session_id)`
- `FK (last_issued_by_staff_id) → staff(id)`
- `FK (session_id, generation_id) → sessions(id, generation_id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `session_id` | `bigint` | 예 | 세션 식별자 |
| `generation_id` | `bigint` | 예 | 기수 식별자 |
| `current_code` | `smallint` | 예 | 현재 출석 코드 |
| `revision` | `bigint` | 예 | 편집 또는 발급 순번 |
| `first_issued_at` | `timestamp with time zone` | 예 | 최초 코드 발급 시각 |
| `last_issued_at` | `timestamp with time zone` | 예 | 최종 발급 시각 |
| `last_issued_by_staff_id` | `bigint` | 예 | 최종 발급자의 어드민 Staff 식별자 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |
| `updated_at` | `timestamp with time zone` | 예 | 수정 시각 |

### `attendance_records`

세션·소속별 출결 판정과 확정 점수.

- `PK (id)`
- `UNIQUE (id, generation_id, session_id, membership_id)`
- `UNIQUE (id, generation_id)`
- `UNIQUE (session_id, membership_id)`
- `FK (badge_verified_by_staff_id) → staff(id)`
- `FK (excused_by_staff_id) → staff(id)`
- `FK (membership_id, generation_id) → memberships(id, generation_id)`
- `FK (staff_override_by_staff_id) → staff(id)`
- `FK (session_id, generation_id) → sessions(id, generation_id)`
- `UNIQUE INDEX (membership_id, generation_id) WHERE ((presence_status)::text = 'EXCUSED_ABSENCE'::text)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `generation_id` | `bigint` | 예 | 기수 식별자 |
| `session_id` | `bigint` | 예 | 세션 식별자 |
| `membership_id` | `bigint` | 예 | 기수 소속 식별자 |
| `presence_status` | `character varying(30)` | 예 | 출결 상세 상태 |
| `checked_in_at` | `timestamp with time zone` | — | 출석 인증 시각 |
| `verification_method` | `character varying(20)` | — | 출석 인증 방식 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |
| `updated_at` | `timestamp with time zone` | 예 | 수정 시각 |
| `excused_absence_reason` | `text` | — | 레거시 `EXCUSED_ABSENCE` 기록 사유 |
| `excused_by_staff_id` | `bigint` | — | 레거시 `EXCUSED_ABSENCE` 처리자의 어드민 Staff 식별자 |
| `excused_at` | `timestamp with time zone` | — | 레거시 `EXCUSED_ABSENCE` 처리 시각 |
| `staff_override_status` | `character varying(30)` | — | Staff 수동 지정 출결 상태 |
| `staff_override_reason` | `character varying(500)` | — | Staff 수동 지정 사유 |
| `staff_override_by_staff_id` | `bigint` | — | 수동 정정자의 어드민 Staff 식별자 |
| `staff_override_at` | `timestamp with time zone` | — | Staff 수동 지정 시각 |
| `badge_verified_by_staff_id` | `bigint` | — | 명찰 전달 처리자의 어드민 Staff 식별자 |
| `badge_verified_at` | `timestamp with time zone` | — | 명찰 전달 시각 |
| `score_delta` | `integer` | — | 출결 적용 점수 |
| `score_calculated_at` | `timestamp with time zone` | — | 출결 점수 확정 시각 |
| `close_generated_at` | `timestamp with time zone` | — | 마감으로 출결 행을 생성한 시각 |
| `early_leave_at` | `timestamp with time zone` | — | 조퇴 시각 |
| `staff_override_policy_version` | `smallint` | 예 | Staff 수동 출결 점수 정책 버전 |
| `staff_selected_statuses` | `character varying(80)` | — | Staff가 선택한 상세 상태 집합 |
| `staff_auto_presence_status` | `character varying(30)` | — | Staff 개입 직전 자동 계산 출결 상태 |
| `normal_present_from_team_photo` | `boolean` | 예 | 팀 사진으로 정상 출석 판정 여부 |
| `retroactively_registered` | `boolean` | 예 | 마감 후 소급 등록 여부 |

### `attendance_incidents`

출결 기록에 속하는 지각·조퇴 등 개별 사건.

- `PK (id)`
- `UNIQUE (attendance_record_id, incident_type)`
- `FK (attendance_record_id) → attendance_records(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `attendance_record_id` | `bigint` | 예 | 출결 기록 식별자 |
| `incident_type` | `character varying(20)` | 예 | 출결 사건 종류 |
| `occurred_at` | `timestamp with time zone` | 예 | 발생 시각 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |

### `attendance_record_histories`

정정 전후 출결 기록 감사 이력.

- `PK (id)`
- `UNIQUE (id, attendance_record_id, generation_id)`
- `FK (changed_by_staff_id) → staff(id)`
- `FK (excused_by_staff_id) → staff(id)`
- `FK (attendance_record_id, generation_id) → attendance_records(id, generation_id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `attendance_record_id` | `bigint` | 예 | 출결 기록 식별자 |
| `generation_id` | `bigint` | 예 | 기수 식별자 |
| `presence_status` | `character varying(30)` | 예 | 출결 상세 상태 |
| `checked_in_at` | `timestamp with time zone` | — | 출석 인증 시각 |
| `verification_method` | `character varying(20)` | — | 출석 인증 방식 |
| `change_reason` | `character varying(500)` | 예 | 상태 변경 사유 |
| `changed_by_staff_id` | `bigint` | 예 | 변경자의 어드민 Staff 식별자 |
| `changed_at` | `timestamp with time zone` | 예 | 변경 시각 |
| `excused_absence_reason` | `text` | — | 레거시 `EXCUSED_ABSENCE` 기록 사유 |
| `excused_by_staff_id` | `bigint` | — | 레거시 `EXCUSED_ABSENCE` 처리자의 어드민 Staff 식별자 |
| `excused_at` | `timestamp with time zone` | — | 레거시 `EXCUSED_ABSENCE` 처리 시각 |
| `early_leave_at` | `timestamp with time zone` | — | 조퇴 시각 |
| `score_delta` | `integer` | — | 출결 적용 점수 |
| `staff_override_policy_version` | `smallint` | 예 | Staff 수동 출결 점수 정책 버전 |
| `staff_override_status` | `character varying(30)` | — | Staff 수동 지정 출결 상태 |
| `previous_staff_selected_statuses` | `character varying(80)` | — | 정정 전 Staff 선택 상태 집합 |
| `next_staff_selected_statuses` | `character varying(80)` | — | 정정 후 Staff 선택 상태 집합 |
| `next_score_delta` | `integer` | — | 정정 후 점수 |

### `attendance_record_history_incidents`

출결 이력의 개별 사건.

- `PK (id)`
- `UNIQUE (attendance_record_history_id, incident_type)`
- `FK (attendance_record_history_id) → attendance_record_histories(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `attendance_record_history_id` | `bigint` | 예 | 출결 변경 이력 식별자 |
| `incident_type` | `character varying(20)` | 예 | 출결 사건 종류 |
| `occurred_at` | `timestamp with time zone` | 예 | 발생 시각 |

### `attendance_report_submissions`

활성·과거 묶음을 포함하는 append-only 사전 보고 행.

- `PK (id)`
- `UNIQUE (id, generation_id, session_id, membership_id)`
- `FK (generation_id) → generations(id)`
- `FK (membership_id) → memberships(id)`
- `FK (session_id) → sessions(id)`
- `UNIQUE INDEX (bundle_revision_id, report_type) WHERE (bundle_revision_id IS NOT NULL)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `generation_id` | `bigint` | 예 | 기수 식별자 |
| `session_id` | `bigint` | 예 | 세션 식별자 |
| `membership_id` | `bigint` | 예 | 기수 소속 식별자 |
| `report_type` | `character varying(30)` | 예 | 보고 유형 |
| `reason` | `character varying(30)` | — | 상태 변경 사유 |
| `submitted_at` | `timestamp with time zone` | 예 | 제출 시각 |
| `bundle_id` | `bigint` | — | 보고 묶음 식별자 |
| `bundle_revision_id` | `bigint` | — | 보고의 전체 교체 버전 식별자 |

### `attendance_reports`

구형 주 단위 출결 보고와 세션 배정.

- `PK (id)`
- `UNIQUE (id, generation_id)`
- `FK (membership_id, generation_id) → memberships(id, generation_id)`
- `FK (resolved_by_staff_id) → staff(id)`
- `FK (target_session_id, generation_id) → sessions(id, generation_id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `generation_id` | `bigint` | 예 | 기수 식별자 |
| `membership_id` | `bigint` | 예 | 기수 소속 식별자 |
| `reporting_week_start` | `date` | 예 | 시작 전 보고 주차 기준일 |
| `resolution_status` | `character varying(30)` | 예 | 구형 보고 처리 상태 |
| `target_session_id` | `bigint` | — | 대상의 세션 식별자 |
| `submitted_at` | `timestamp with time zone` | 예 | 제출 시각 |
| `resolved_by_staff_id` | `bigint` | — | 보고 처리자의 어드민 Staff 식별자 |
| `resolved_at` | `timestamp with time zone` | — | 구형 보고 처리 시각 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |
| `updated_at` | `timestamp with time zone` | 예 | 수정 시각 |

### `attendance_report_items`

구형 출결 보고 항목.

- `PK (id)`
- `UNIQUE (attendance_report_id, report_type)`
- `FK (attendance_report_id) → attendance_reports(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `attendance_report_id` | `bigint` | 예 | 구형 출결 보고 식별자 |
| `report_type` | `character varying(20)` | 예 | 보고 유형 |
| `reason` | `text` | 예 | 상태 변경 사유 |

### `attendance_report_histories`

구형 출결 보고 변경 이력.

- `PK (id)`
- `FK (changed_by_staff_id) → staff(id)`
- `FK (attendance_report_id, generation_id) → attendance_reports(id, generation_id)`
- `FK (resolved_by_staff_id) → staff(id)`
- `FK (target_session_id, generation_id) → sessions(id, generation_id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `attendance_report_id` | `bigint` | 예 | 구형 출결 보고 식별자 |
| `generation_id` | `bigint` | 예 | 기수 식별자 |
| `resolution_status` | `character varying(30)` | 예 | 구형 보고 처리 상태 |
| `target_session_id` | `bigint` | — | 대상의 세션 식별자 |
| `resolved_by_staff_id` | `bigint` | — | 보고 처리자의 어드민 Staff 식별자 |
| `resolved_at` | `timestamp with time zone` | — | 구형 보고 처리 시각 |
| `change_reason` | `character varying(500)` | 예 | 상태 변경 사유 |
| `changed_by_staff_id` | `bigint` | 예 | 변경자의 어드민 Staff 식별자 |
| `changed_at` | `timestamp with time zone` | 예 | 변경 시각 |

### `attendance_report_history_items`

구형 변경 이력의 유형·사유.

- `PK (id)`
- `UNIQUE (attendance_report_history_id, report_type)`
- `FK (attendance_report_history_id) → attendance_report_histories(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `attendance_report_history_id` | `bigint` | 예 | 구형 보고 이력 식별자 |
| `report_type` | `character varying(20)` | 예 | 보고 유형 |
| `reason` | `text` | 예 | 상태 변경 사유 |

### `attendance_event_log`

출결 상세 타임라인의 이벤트.

- `PK (id)`
- `FK (actor_staff_id) → staff(id)`
- `FK (attendance_history_id, attendance_record_id, generation_id) → attendance_record_histories(id, attendance_record_id, generation_id) ON DELETE RESTRICT`
- `FK (membership_id, generation_id) → memberships(id, generation_id) ON DELETE RESTRICT`
- `FK (photo_id, generation_id, session_id) → team_attendance_photos(id, generation_id, session_id) ON DELETE RESTRICT`
- `FK (photo_id, membership_id) → team_attendance_photo_members(photo_id, membership_id) ON DELETE RESTRICT`
- `FK (attendance_record_id, generation_id, session_id, membership_id) → attendance_records(id, generation_id, session_id, membership_id) ON DELETE RESTRICT`
- `FK (report_submission_id, generation_id, session_id, membership_id) → attendance_report_submissions(id, generation_id, session_id, membership_id) ON DELETE RESTRICT`
- `FK (session_id, generation_id) → sessions(id, generation_id) ON DELETE RESTRICT`
- `UNIQUE INDEX (attendance_record_id, checked_in_at) WHERE ((event_type)::text = ANY ((ARRAY['APP_CHECK_IN'::character varying, 'CODE_CHECK_IN'::character varying])::text[]))`
- `UNIQUE INDEX (attendance_history_id) WHERE (attendance_history_id IS NOT NULL)`
- `UNIQUE INDEX (photo_id, membership_id, photo_decision) WHERE (photo_id IS NOT NULL)`
- `UNIQUE INDEX (report_submission_id) WHERE (report_submission_id IS NOT NULL)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `generation_id` | `bigint` | 예 | 기수 식별자 |
| `session_id` | `bigint` | 예 | 세션 식별자 |
| `membership_id` | `bigint` | 예 | 기수 소속 식별자 |
| `event_type` | `character varying(30)` | 예 | 작업 종류 |
| `occurred_at` | `timestamp with time zone` | 예 | 발생 시각 |
| `legacy` | `boolean` | 예 | 이전 구조에서 이전된 이벤트 여부 |
| `report_submission_id` | `bigint` | — | 사전 보고 제출 식별자 |
| `attendance_record_id` | `bigint` | — | 출결 기록 식별자 |
| `attendance_history_id` | `bigint` | — | 출결 변경 이력 식별자 |
| `photo_id` | `bigint` | — | 팀 출석 사진 식별자 |
| `actor_staff_id` | `bigint` | — | 처리자의 어드민 Staff 식별자 |
| `previous_status` | `character varying(30)` | — | 이전 상태 |
| `next_status` | `character varying(30)` | — | 변경 후 상태 |
| `checked_in_at` | `timestamp with time zone` | — | 출석 인증 시각 |
| `early_leave_at` | `timestamp with time zone` | — | 조퇴 시각 |
| `badge_distributed` | `boolean` | — | 명찰 전달 여부 |
| `photo_decision` | `character varying(20)` | — | 팀 사진 심사 판단 |
| `photo_selected` | `boolean` | — | 사진 참석자 선택 여부 |
| `applied` | `boolean` | — | 출결에 반영했는지 여부 |
| `automatic_photo_decision` | `boolean` | 예 | 자동 사진 승인 여부 |

### `attendance_auto_close_activation`

자동 마감의 적용 시작 시각.

- `PK (singleton)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `singleton` | `boolean` | 예 | 싱글턴 키 |
| `activated_at` | `timestamp with time zone` | 예 | 활성화 경계 시각 |

### `team_attendance_photo_uploads`

출석 사진 업로드 예약.

- `UNIQUE (image_key)`
- `PK (id)`
- `FK (generation_id) → generations(id)`
- `FK (session_id) → sessions(id)`
- `FK (team_id) → teams(id)`
- `FK (uploader_membership_id) → memberships(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `generation_id` | `bigint` | 예 | 기수 식별자 |
| `session_id` | `bigint` | 예 | 세션 식별자 |
| `team_id` | `bigint` | 예 | 팀 식별자 |
| `uploader_membership_id` | `bigint` | 예 | 업로더의 기수 소속 식별자 |
| `image_key` | `text` | 예 | S3 객체 키 |
| `content_type` | `character varying(30)` | 예 | 파일 MIME 타입 |
| `size_bytes` | `bigint` | 예 | 파일 크기 바이트 |
| `checksum_sha256` | `character varying(64)` | 예 | 파일 SHA-256 |
| `presigned_at` | `timestamp with time zone` | 예 | 예약 서명 URL 발급 시각 |
| `expires_at` | `timestamp with time zone` | 예 | 만료 시각 |
| `submitted_at` | `timestamp with time zone` | — | 제출 시각 |
| `deleted_at` | `timestamp with time zone` | — | 삭제 표지 시각 |

### `team_attendance_photos`

팀 출석 사진과 심사·삭제 상태.

- `UNIQUE (image_key)`
- `PK (id)`
- `UNIQUE (upload_id)`
- `UNIQUE (id, generation_id, session_id)`
- `FK (decision_by_staff_id) → staff(id)`
- `FK (generation_id) → generations(id)`
- `FK (session_id) → sessions(id)`
- `FK (team_id) → teams(id)`
- `FK (upload_id) → team_attendance_photo_uploads(id)`
- `FK (uploader_membership_id) → memberships(id)`
- `UNIQUE INDEX (session_id, team_id) WHERE ((status)::text = ANY ((ARRAY['PENDING'::character varying, 'APPROVED'::character varying])::text[]))`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `upload_id` | `bigint` | 예 | 업로드 예약 식별자 |
| `generation_id` | `bigint` | 예 | 기수 식별자 |
| `session_id` | `bigint` | 예 | 세션 식별자 |
| `team_id` | `bigint` | 예 | 팀 식별자 |
| `uploader_membership_id` | `bigint` | 예 | 업로더의 기수 소속 식별자 |
| `image_key` | `text` | 예 | S3 객체 키 |
| `object_version_id` | `text` | 예 | S3 객체 버전 |
| `content_type` | `character varying(30)` | 예 | 파일 MIME 타입 |
| `size_bytes` | `bigint` | 예 | 파일 크기 바이트 |
| `checksum_sha256` | `character varying(64)` | 예 | 파일 SHA-256 |
| `uploaded_at` | `timestamp with time zone` | 예 | 객체 업로드 시각 |
| `submitted_at` | `timestamp with time zone` | 예 | 제출 시각 |
| `status` | `character varying(20)` | 예 | 현재 상태 |
| `decision_by_staff_id` | `bigint` | — | 심사자의 어드민 Staff 식별자 |
| `decision_at` | `timestamp with time zone` | — | 심사 시각 |
| `decision_reason` | `character varying(500)` | — | 심사 사유 |
| `deleted_at` | `timestamp with time zone` | — | 삭제 표지 시각 |
| `automatically_approved` | `boolean` | 예 | 자동 사진 승인 여부 |

### `team_attendance_photo_members`

사진에 연결한 팀원과 참석 선택.

- `PK (photo_id, membership_id)`
- `FK (membership_id) → memberships(id)`
- `FK (photo_id) → team_attendance_photos(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `photo_id` | `bigint` | 예 | 팀 출석 사진 식별자 |
| `membership_id` | `bigint` | 예 | 기수 소속 식별자 |
| `user_name` | `character varying(100)` | — | 사진 명단의 표시 이름 |
| `selected` | `boolean` | 예 | 사진 참석자 선택 여부 |

## 공지

### `posts`

게시판 공지와 작성·삭제 정보.

- `PK (id)`
- `UNIQUE (id, generation_id)`
- `FK (author_staff_id) → staff(id)`
- `FK (category_code) → post_categories(code)`
- `FK (deleted_by_staff_id) → staff(id)`
- `FK (generation_id) → generations(id)`
- `FK (visibility_audience_set_id, generation_id) → audience_sets(id, owner_generation_id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `generation_id` | `bigint` | 예 | 기수 식별자 |
| `author_staff_id` | `bigint` | 예 | 작성자의 어드민 Staff 식별자 |
| `visibility_audience_set_id` | `bigint` | — | 열람의 대상 집합 식별자 |
| `category_code` | `character varying(50)` | 예 | 게시 유형 코드 |
| `title` | `character varying(200)` | 예 | 제목 |
| `content_markdown` | `text` | 예 | 공지 Markdown 본문 |
| `published_at` | `timestamp with time zone` | 예 | 발행 시각 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |
| `updated_at` | `timestamp with time zone` | 예 | 수정 시각 |
| `audience_kind` | `character varying(20)` | 예 | 대상의 선택 방식 |
| `audience_group` | `character varying(30)` | — | 일반 공지 수신 그룹 |
| `deleted_at` | `timestamp with time zone` | — | 삭제 표지 시각 |
| `deleted_by_staff_id` | `bigint` | — | 삭제자의 어드민 Staff 식별자 |

### `post_categories`

공지 유형 코드와 표시명.

- `PK (code)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `code` | `character varying(50)` | 예 | 카테고리 코드 |
| `display_name` | `character varying(100)` | 예 | 표시 이름 |
| `is_active` | `boolean` | 예 | 활성 여부 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |

### `audience_sets`

공지의 공개·제출 대상 집합.

- `PK (id)`
- `UNIQUE (id, owner_generation_id)`
- `FK (created_by_staff_id) → staff(id)`
- `FK (owner_generation_id) → generations(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `owner_generation_id` | `bigint` | 예 | 소유의 기수 식별자 |
| `created_by_staff_id` | `bigint` | 예 | 생성자의 어드민 Staff 식별자 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |

### `audience_role_targets`

집합의 역할 조건.

- `PK (id)`
- `UNIQUE (audience_set_id, target_scope, membership_role)`
- `FK (audience_set_id) → audience_sets(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `audience_set_id` | `bigint` | 예 | 대상 집합 식별자 |
| `target_scope` | `character varying(20)` | 예 | 역할 조건의 적용 범위 |
| `membership_role` | `character varying(20)` | 예 | 대상 기수 소속 역할 |

### `audience_user_targets`

집합에 명시한 사용자.

- `PK (id)`
- `UNIQUE (audience_set_id, user_id)`
- `FK (audience_set_id) → audience_sets(id)`
- `FK (user_id) → users(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `audience_set_id` | `bigint` | 예 | 대상 집합 식별자 |
| `user_id` | `bigint` | 예 | 사용자 식별자 |

### `assignment_post_details`

과제 마감·제출 정보.

- `PK (post_id)`
- `FK (submission_audience_set_id, generation_id) → audience_sets(id, owner_generation_id)`
- `FK (post_id, generation_id) → posts(id, generation_id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `post_id` | `bigint` | 예 | 공지 식별자 |
| `generation_id` | `bigint` | 예 | 기수 식별자 |
| `deadline_at` | `timestamp with time zone` | — | 업무 마감 시각 |
| `submission_url` | `character varying(2048)` | 예 | 과제 제출 URL |
| `submission_audience_set_id` | `bigint` | — | 제출의 대상 집합 식별자 |
| `deadline_date` | `date` | 예 | 과제 마감 날짜 |
| `submission_link_text` | `character varying(200)` | 예 | 과제 제출 링크 표시 문구 |

### `post_audience_positions`

과제 대상의 개별 직군.

- `PK (post_id, "position")`
- `FK (post_id) → posts(id) ON DELETE CASCADE`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `post_id` | `bigint` | 예 | 공지 식별자 |
| `position` | `character varying(20)` | 예 | 현재 직군 또는 선택 직군 조건 |

### `post_recipients`

고정 대상 공지의 수신자와 발행 시점 표시 스냅샷.

- `PK (post_id, user_id)`
- `FK (post_id) → posts(id) ON DELETE CASCADE`
- `FK (user_id) → users(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `post_id` | `bigint` | 예 | 공지 식별자 |
| `user_id` | `bigint` | 예 | 사용자 식별자 |
| `name_at_publish` | `character varying(100)` | — | 발행 당시 수신자 이름 |
| `generation_number_at_publish` | `integer` | — | 발행 당시 수신자 기수 번호 |
| `position_at_publish` | `character varying(20)` | — | 발행 당시 수신자 직군 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |

### `post_acknowledgements`

사용자별 공지 읽음.

- `PK (post_id, user_id)`
- `FK (post_id) → posts(id)`
- `FK (user_id) → users(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `post_id` | `bigint` | 예 | 공지 식별자 |
| `user_id` | `bigint` | 예 | 사용자 식별자 |
| `acknowledged_at` | `timestamp with time zone` | 예 | 읽음 기록 시각 |

### `post_creation_requests`

공지 작성 멱등 요청.

- `PK (generation_id, actor_staff_id, idempotency_key)`
- `FK (actor_staff_id) → staff(id)`
- `FK (generation_id) → generations(id)`
- `FK (post_id) → posts(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `generation_id` | `bigint` | 예 | 기수 식별자 |
| `actor_staff_id` | `bigint` | 예 | 처리자의 어드민 Staff 식별자 |
| `idempotency_key` | `character varying(100)` | 예 | 멱등 요청 키 |
| `request_fingerprint` | `character(64)` | 예 | 동일 요청 여부를 비교할 지문 |
| `post_id` | `bigint` | 예 | 공지 식별자 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |

### `post_images`

공지에 등록된 이미지의 메타데이터.

- `PK (id)`
- `UNIQUE (post_id, display_order)`
- `UNIQUE (storage_key)`
- `FK (post_id) → posts(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `post_id` | `bigint` | 예 | 공지 식별자 |
| `storage_key` | `character varying(1024)` | 예 | S3 객체 키 |
| `original_filename` | `character varying(255)` | 예 | 원본 파일명 |
| `content_type` | `character varying(50)` | 예 | 파일 MIME 타입 |
| `size_bytes` | `bigint` | 예 | 파일 크기 바이트 |
| `display_order` | `integer` | 예 | 첨부 표시 순서 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |

### `post_image_uploads`

공지 이미지 업로드 예약·검증 결과.

- `PK (storage_key)`
- `FK (generation_id) → generations(id)`
- `FK (owner_staff_id) → staff(id)`
- `FK (attached_post_id) → posts(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `storage_key` | `character varying(1024)` | 예 | S3 객체 키 |
| `generation_id` | `bigint` | 예 | 기수 식별자 |
| `owner_staff_id` | `bigint` | 예 | 소유의 어드민 Staff 식별자 |
| `original_filename` | `character varying(255)` | 예 | 원본 파일명 |
| `expected_content_type` | `character varying(50)` | 예 | 예약 당시 요청 MIME 타입 |
| `expected_size_bytes` | `bigint` | 예 | 예약 당시 요청 크기 바이트 |
| `expected_checksum_sha256` | `character varying(44)` | 예 | 예약 당시 요청 SHA-256 |
| `verified_content_type` | `character varying(50)` | — | 검증된 MIME 타입 |
| `verified_size_bytes` | `bigint` | — | 검증된 크기 바이트 |
| `verified_checksum_sha256` | `character varying(44)` | — | 검증된 SHA-256 |
| `status` | `character varying(20)` | 예 | 현재 상태 |
| `upload_expires_at` | `timestamp with time zone` | 예 | 업로드 예약 만료 시각 |
| `cleanup_after` | `timestamp with time zone` | — | 정리 대상이 되는 시각 |
| `cleanup_claimed_at` | `timestamp with time zone` | — | 정리 작업을 선점한 시각 |
| `cleanup_attempt_count` | `integer` | 예 | 정리 실행 시도 횟수 |
| `attached_post_id` | `bigint` | — | 연결된의 공지 식별자 |
| `deleted_at` | `timestamp with time zone` | — | 삭제 표지 시각 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |
| `updated_at` | `timestamp with time zone` | 예 | 수정 시각 |

### `post_image_deletion_jobs`

공지 이미지 삭제 재처리.

- `PK (storage_key)`
- `FK (post_id) → posts(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `storage_key` | `character varying(1024)` | 예 | S3 객체 키 |
| `post_id` | `bigint` | 예 | 공지 식별자 |
| `upload_expires_at` | `timestamp with time zone` | 예 | 업로드 예약 만료 시각 |
| `next_check_at` | `timestamp with time zone` | 예 | 다음 확인 시각 |
| `claimed_at` | `timestamp with time zone` | — | 작업 선점 시각 |
| `attempt_count` | `integer` | 예 | 작업 시도 횟수 |
| `last_checked_at` | `timestamp with time zone` | — | 최근 작업 확인 시각 |
| `last_error_at` | `timestamp with time zone` | — | 최근 오류 시각 |

### `post_push_jobs`

공지 최초 발행의 푸시 작업.

- `PK (id)`
- `UNIQUE (post_id)`
- `FK (post_id) → posts(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `post_id` | `bigint` | 예 | 공지 식별자 |
| `title_at_publish` | `character varying(200)` | 예 | 발행 당시 제목 |
| `status` | `character varying(30)` | 예 | 현재 상태 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |
| `first_attempt_at` | `timestamp with time zone` | — | 첫 처리 시도 시각 |
| `finalized_at` | `timestamp with time zone` | — | 최종 판정 시각 |
| `recipient_count` | `integer` | 예 | 대상자 수 |
| `device_count` | `integer` | 예 | 대상 기기 수 |
| `accepted_count` | `integer` | 예 | 전송 수락 수 |
| `failed_count` | `integer` | 예 | 전송 실패 수 |
| `failure_reason` | `character varying(80)` | — | 작업 실패 사유 |
| `push_heading_at_publish` | `character varying(100)` | — | 발행 당시 푸시 제목 |
| `push_body_at_publish` | `character varying(1000)` | — | 발행 당시 푸시 본문 |

### `post_push_recipients`

공지 푸시 수신자 스냅샷.

- `PK (job_id, user_id)`
- `FK (job_id) → post_push_jobs(id)`
- `FK (user_id) → users(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `job_id` | `bigint` | 예 | 작업 식별자 |
| `user_id` | `bigint` | 예 | 사용자 식별자 |

### `post_push_deliveries`

공지 푸시 기기별 전송.

- `PK (id)`
- `UNIQUE (job_id, registration_id)`
- `FK (job_id) → post_push_jobs(id)`
- `FK (job_id, user_id) → post_push_recipients(job_id, user_id)`
- `FK (registration_id) → notification_device_registrations(id) ON DELETE SET NULL`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `job_id` | `bigint` | 예 | 작업 식별자 |
| `user_id` | `bigint` | 예 | 사용자 식별자 |
| `registration_id` | `bigint` | — | 발송 대상 기기 등록 식별자 |
| `status` | `character varying(20)` | 예 | 현재 상태 |
| `attempts` | `integer` | 예 | 작업 시도 횟수 |
| `next_attempt_at` | `timestamp with time zone` | — | 다음 처리 시도 시각 |
| `lease_owner` | `uuid` | — | 작업 선점 주체 |
| `lease_until` | `timestamp with time zone` | — | 작업 선점 만료 시각 |
| `cancellation_requested_at` | `timestamp with time zone` | — | 전송 취소 요청 시각 |
| `accepted_at` | `timestamp with time zone` | — | 최종 전송 수락 시각 |
| `failed_at` | `timestamp with time zone` | — | 최종 실패 시각 |
| `last_error_code` | `character varying(80)` | — | 최근 오류 분류 코드 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |

### `post_push_delivery_attempts`

공지 푸시의 개별 전송 시도.

- `PK (delivery_id, attempt_number)`
- `FK (delivery_id) → post_push_deliveries(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `delivery_id` | `bigint` | 예 | 배달 식별자 |
| `attempt_number` | `integer` | 예 | 개별 시도 번호 |
| `lease_owner` | `uuid` | 예 | 작업 선점 주체 |
| `claimed_at` | `timestamp with time zone` | 예 | 작업 선점 시각 |
| `result_at` | `timestamp with time zone` | — | 개별 시도 결과 기록 시각 |
| `result` | `character varying(30)` | — | 처리 결과 |
| `retry_after_seconds` | `bigint` | — | 권고된 재시도 대기 초 |

## 알림

### `notification_jobs`

운영진·세션·정산 알림 작업과 조회·전송 상태.

- `PK (id)`
- `UNIQUE (staff_id, idempotency_key)`
- `FK (settlement_recipient_id, settlement_id) → afterparty_settlement_recipients(id, settlement_id)`
- `FK (session_id) → sessions(id)`
- `FK (settlement_id) → afterparty_settlements(id)`
- `FK (staff_id) → staff(id)`
- `UNIQUE INDEX (session_id, reminder_kind) WHERE ((source)::text = 'SESSION_REMINDER'::text)`
- `UNIQUE INDEX (idempotency_key) WHERE ((source)::text = 'SETTLEMENT'::text)`
- `UNIQUE INDEX (idempotency_key) WHERE ((source)::text = 'TEAM_PHOTO_APPROVAL'::text)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `staff_id` | `bigint` | — | 어드민 Staff 식별자 |
| `idempotency_key` | `character varying(100)` | 예 | 멱등 요청 키 |
| `request_fingerprint` | `character(64)` | 예 | 동일 요청 여부를 비교할 지문 |
| `content` | `character varying(480)` | 예 | 본문 |
| `target_role` | `character varying(30)` | 예 | 대상 기수 소속 역할 |
| `target_position` | `character varying(20)` | — | 대상 직군 조건 |
| `status` | `character varying(30)` | 예 | 현재 상태 |
| `scheduled_at` | `timestamp with time zone` | — | 예약 발송 시각 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |
| `recipients_resolved_at` | `timestamp with time zone` | — | 대상 확정 시각 |
| `first_attempt_at` | `timestamp with time zone` | — | 첫 처리 시도 시각 |
| `finalized_at` | `timestamp with time zone` | — | 최종 판정 시각 |
| `recipient_count` | `integer` | 예 | 대상자 수 |
| `device_count` | `integer` | 예 | 대상 기기 수 |
| `accepted_count` | `integer` | 예 | 전송 수락 수 |
| `failed_count` | `integer` | 예 | 전송 실패 수 |
| `failure_reason` | `character varying(80)` | — | 작업 실패 사유 |
| `source` | `character varying(30)` | 예 | 알림 발생 출처 |
| `session_id` | `bigint` | — | 세션 식별자 |
| `reminder_kind` | `character varying(40)` | — | 세션 리마인드 종류 |
| `valid_until` | `timestamp with time zone` | — | 발송 가능한 최종 유효 시각 |
| `session_starts_at` | `timestamp with time zone` | — | 시작 시각 |
| `session_ends_at` | `timestamp with time zone` | — | 종료 시각 |
| `settlement_id` | `bigint` | — | 정산 식별자 |
| `settlement_recipient_id` | `bigint` | — | 정산 대상 식별자 |
| `settlement_kind` | `character varying(12)` | — | 정산 알림 유형 |
| `settlement_activation_generation` | `bigint` | — | 정산 대상 재활성화 차수 |
| `settlement_reminder_generation` | `bigint` | — | 정산 리마인드 발송 차수 |
| `settlement_financial_version` | `bigint` | — | 금융 정보 버전 |
| `title` | `character varying(100)` | — | 제목 |
| `push_title` | `character varying(200)` | — | 푸시 전용 제목 |
| `push_body` | `character varying(1000)` | — | 푸시 전용 본문 |
| `navigation_target` | `character varying(30)` | — | 앱 이동 대상 정보 |

### `notification_recipients`

사용자별 인앱 수신 기록.

- `PK (id)`
- `UNIQUE (job_id, user_id)`
- `FK (job_id) → notification_jobs(id)`
- `FK (post_id) → posts(id)`
- `FK (user_id) → users(id)`
- `UNIQUE INDEX (post_id, user_id) WHERE (post_id IS NOT NULL)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `job_id` | `bigint` | — | 작업 식별자 |
| `user_id` | `bigint` | 예 | 사용자 식별자 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |
| `post_id` | `bigint` | — | 공지 식별자 |
| `content_at_create` | `character varying(120)` | — | 기록 생성 당시 알림 본문 |

### `notification_device_registrations`

사용자 세션에 연결된 설치·FCM 토큰.

- `UNIQUE (previous_installation_digest)`
- `UNIQUE (installation_digest)`
- `PK (id)`
- `UNIQUE (previous_token_digest)`
- `UNIQUE (token_digest)`
- `FK (session_id) → auth_sessions(session_id)`
- `FK (user_id) → users(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `user_id` | `bigint` | 예 | 사용자 식별자 |
| `session_id` | `uuid` | 예 | 연결된 앱 로그인 세션 식별자 |
| `installation_digest` | `character(64)` | 예 | 기기 설치 식별자의 요약값 |
| `previous_installation_digest` | `character(64)` | — | 이전 기기 설치 요약값 |
| `token_digest` | `character(64)` | 예 | FCM 토큰 요약값 |
| `previous_token_digest` | `character(64)` | — | 이전 FCM 토큰 요약값 |
| `installation_ciphertext` | `bytea` | 예 | 암호화한 기기 설치 식별자 |
| `token_ciphertext` | `bytea` | 예 | 암호화한 FCM 토큰 |
| `registration_version` | `bigint` | 예 | 설치 등록 변경 버전 |
| `platform` | `character varying(10)` | 예 | 앱 플랫폼 |
| `updated_at` | `timestamp with time zone` | 예 | 수정 시각 |

### `notification_deliveries`

알림 작업의 기기별 전송 상태.

- `PK (id)`
- `UNIQUE (job_id, registration_id)`
- `FK (job_id) → notification_jobs(id)`
- `FK (recipient_id) → notification_recipients(id)`
- `FK (registration_id) → notification_device_registrations(id) ON DELETE SET NULL`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `job_id` | `bigint` | 예 | 작업 식별자 |
| `recipient_id` | `bigint` | 예 | 수신 대상 식별자 |
| `registration_id` | `bigint` | — | 발송 대상 기기 등록 식별자 |
| `status` | `character varying(20)` | 예 | 현재 상태 |
| `attempts` | `integer` | 예 | 작업 시도 횟수 |
| `next_attempt_at` | `timestamp with time zone` | — | 다음 처리 시도 시각 |
| `lease_owner` | `uuid` | — | 작업 선점 주체 |
| `lease_until` | `timestamp with time zone` | — | 작업 선점 만료 시각 |
| `accepted_at` | `timestamp with time zone` | — | 최종 전송 수락 시각 |
| `failed_at` | `timestamp with time zone` | — | 최종 실패 시각 |
| `last_error_code` | `character varying(80)` | — | 최근 오류 분류 코드 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |

### `notification_delivery_attempts`

알림 전송의 개별 시도.

- `PK (id)`
- `UNIQUE (delivery_id, attempt_number)`
- `FK (delivery_id) → notification_deliveries(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `delivery_id` | `bigint` | 예 | 배달 식별자 |
| `attempt_number` | `integer` | 예 | 개별 시도 번호 |
| `lease_owner` | `uuid` | 예 | 작업 선점 주체 |
| `claimed_at` | `timestamp with time zone` | 예 | 작업 선점 시각 |
| `result_at` | `timestamp with time zone` | — | 개별 시도 결과 기록 시각 |
| `result` | `character varying(30)` | — | 처리 결과 |
| `retry_after_seconds` | `bigint` | — | 권고된 재시도 대기 초 |

### `notification_status_history`

작업 상태 변경 기록.

- `PK (id)`
- `FK (job_id) → notification_jobs(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `job_id` | `bigint` | 예 | 작업 식별자 |
| `status` | `character varying(30)` | 예 | 현재 상태 |
| `changed_at` | `timestamp with time zone` | 예 | 변경 시각 |

### `session_reminder_dispatch_state`

세션 알림의 적용 시작 시각.

- `PK (singleton)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `singleton` | `boolean` | 예 | 싱글턴 키 |
| `activated_at` | `timestamp with time zone` | 예 | 활성화 경계 시각 |

## 뒤풀이·정산

### `afterparties`

기수 뒤풀이 및 투표 일정.

- `UNIQUE (id, generation_id)`
- `PK (id)`
- `FK (created_by_staff_id) → staff(id)`
- `FK (generation_id) → generations(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `generation_id` | `bigint` | 예 | 기수 식별자 |
| `title` | `character varying(50)` | 예 | 제목 |
| `content` | `character varying(2000)` | 예 | 본문 |
| `hyperlink` | `character varying(2048)` | — | 본문과 별도의 HTTP(S) URL. 기존 행의 값은 `NULL` |
| `starts_at` | `timestamp with time zone` | 예 | 시작 시각 |
| `deadline` | `timestamp with time zone` | 예 | 뒤풀이 투표 마감 시각 |
| `created_by_staff_id` | `bigint` | 예 | 생성자의 어드민 Staff 식별자 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |

### `afterparty_invitation_roles`

초대할 기수 소속 상태.

- `PK (afterparty_id, status)`
- `FK (afterparty_id) → afterparties(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `afterparty_id` | `bigint` | 예 | 뒤풀이 식별자 |
| `status` | `character varying(20)` | 예 | 뒤풀이에 초대할 기수 소속 상태 |

### `afterparty_recipients`

초대 대상과 생성 당시 역할·팀 및 참석 응답.

- `UNIQUE (afterparty_id, user_id)`
- `PK (id)`
- `UNIQUE (id, afterparty_id, user_id, membership_id)`
- `FK (afterparty_id, generation_id) → afterparties(id, generation_id)`
- `FK (membership_id, user_id, generation_id) → memberships(id, user_id, generation_id)`
- `FK (team_id_at_creation, generation_id) → teams(id, generation_id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `afterparty_id` | `bigint` | 예 | 뒤풀이 식별자 |
| `generation_id` | `bigint` | 예 | 기수 식별자 |
| `membership_id` | `bigint` | 예 | 기수 소속 식별자 |
| `user_id` | `bigint` | 예 | 사용자 식별자 |
| `role_at_creation` | `character varying(20)` | 예 | 초대 당시 기수 소속 상태 |
| `team_id_at_creation` | `bigint` | — | 초대 당시 팀 식별자 |
| `team_name_at_creation` | `text` | — | 초대 당시 팀 이름 |
| `response` | `character varying(20)` | 예 | 참석 응답 |
| `responded_at` | `timestamp with time zone` | — | 참석 응답 시각 |

### `afterparty_response_histories`

Staff 참석 응답 정정 감사 기록.

- `PK (id)`
- `FK (changed_by_staff_id) → staff(id)`
- `FK (recipient_id) → afterparty_recipients(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `recipient_id` | `bigint` | 예 | 뒤풀이 초대 행 식별자 |
| `previous_response` | `character varying(20)` | 예 | 변경 전 참석 응답 |
| `response` | `character varying(20)` | 예 | 참석 응답 |
| `previous_responded_at` | `timestamp with time zone` | — | 변경 전 참석 응답 시각 |
| `responded_at` | `timestamp with time zone` | — | 참석 응답 시각 |
| `changed_by_staff_id` | `bigint` | 예 | 변경자의 어드민 Staff 식별자 |
| `changed_at` | `timestamp with time zone` | 예 | 변경 시각 |

### `afterparty_settlements`

정산자·계좌 암호문·금액·편집 버전.

- `UNIQUE (id, afterparty_id)`
- `PK (id)`
- `FK (afterparty_id) → afterparties(id)`
- `FK (creator_recipient_id, afterparty_id, creator_user_id, creator_membership_id) → afterparty_recipients(id, afterparty_id, user_id, membership_id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `afterparty_id` | `bigint` | 예 | 뒤풀이 식별자 |
| `creator_recipient_id` | `bigint` | 예 | 정산자의 뒤풀이 초대 행 식별자 |
| `creator_user_id` | `bigint` | 예 | 정산자의 사용자 식별자 |
| `creator_membership_id` | `bigint` | 예 | 정산자의 기수 소속 식별자 |
| `total_amount` | `bigint` | 예 | 총액(원) |
| `per_person_amount` | `bigint` | 예 | 인당 금액(원) |
| `bank` | `character varying(24)` | 예 | 은행 코드 |
| `encrypted_account_payload` | `bytea` | — | 암호화한 계좌번호·예금주 |
| `revision` | `bigint` | 예 | 편집 또는 발급 순번 |
| `financial_version` | `bigint` | 예 | 금융 정보 버전 |
| `created_at` | `timestamp with time zone` | 예 | 생성 시각 |
| `updated_at` | `timestamp with time zone` | 예 | 수정 시각 |
| `disabled_at` | `timestamp with time zone` | — | 정산 비활성화 시각 |

### `afterparty_settlement_recipients`

정산 대상의 송금 상태와 자동 알림 일정.

- `UNIQUE (id, settlement_id)`
- `PK (id)`
- `UNIQUE (settlement_id, user_id)`
- `FK (afterparty_recipient_id, afterparty_id, user_id, membership_id) → afterparty_recipients(id, afterparty_id, user_id, membership_id)`
- `FK (settlement_id, afterparty_id) → afterparty_settlements(id, afterparty_id)`
- `FK (membership_id, user_id) → memberships(id, user_id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `settlement_id` | `bigint` | 예 | 정산 식별자 |
| `afterparty_id` | `bigint` | 예 | 뒤풀이 식별자 |
| `afterparty_recipient_id` | `bigint` | — | 뒤풀이 초대 행 식별자 |
| `user_id` | `bigint` | 예 | 사용자 식별자 |
| `membership_id` | `bigint` | 예 | 기수 소속 식별자 |
| `payment_status` | `character varying(10)` | 예 | 현재 송금 상태 |
| `status_changed_at` | `timestamp with time zone` | 예 | 변경 시각 |
| `added_at` | `timestamp with time zone` | 예 | 정산 대상 추가 시각 |
| `removed_at` | `timestamp with time zone` | — | 대상 또는 첨부 제거 시각 |
| `activation_generation` | `bigint` | 예 | 정산 대상 재활성화 차수 |
| `reminder_generation` | `bigint` | 예 | 정산 리마인드 발송 차수 |
| `next_reminder_at` | `timestamp with time zone` | — | 다음 리마인드 예정 시각 |

### `afterparty_settlement_payment_histories`

납부 상태 변경 이력.

- `PK (id)`
- `FK (actor_user_id) → users(id)`
- `FK (recipient_id) → afterparty_settlement_recipients(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `recipient_id` | `bigint` | 예 | 정산 대상 식별자 |
| `actor_user_id` | `bigint` | 예 | 처리자의 사용자 식별자 |
| `previous_status` | `character varying(10)` | 예 | 변경 전 송금 상태 |
| `status` | `character varying(10)` | 예 | 변경 후 송금 상태 |
| `changed_at` | `timestamp with time zone` | 예 | 변경 시각 |
| `activation_generation` | `bigint` | 예 | 정산 대상 재활성화 차수 |

### `afterparty_settlement_change_histories`

정산 편집의 변경 필드와 revision.

- `PK (id)`
- `FK (actor_user_id) → users(id)`
- `FK (settlement_id) → afterparty_settlements(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `settlement_id` | `bigint` | 예 | 정산 식별자 |
| `actor_user_id` | `bigint` | 예 | 처리자의 사용자 식별자 |
| `revision` | `bigint` | 예 | 편집 또는 발급 순번 |
| `changed_fields` | `text` | 예 | 변경 필드 목록 |
| `changed_at` | `timestamp with time zone` | 예 | 변경 시각 |

### `settlement_image_uploads`

정산의 첨부 예약·검증·보존 메타데이터.

- `UNIQUE (image_key)`
- `PK (id)`
- `FK (afterparty_id) → afterparties(id)`
- `FK (owner_user_id) → users(id)`
- `FK (settlement_id, afterparty_id) → afterparty_settlements(id, afterparty_id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 행 식별자 |
| `image_key` | `text` | 예 | S3 객체 키 |
| `owner_user_id` | `bigint` | 예 | 소유의 사용자 식별자 |
| `afterparty_id` | `bigint` | 예 | 뒤풀이 식별자 |
| `settlement_id` | `bigint` | — | 정산 식별자 |
| `content_type` | `character varying(30)` | 예 | 파일 MIME 타입 |
| `size_bytes` | `bigint` | 예 | 파일 크기 바이트 |
| `checksum_sha256` | `character varying(44)` | 예 | 파일 SHA-256 |
| `reserved_until` | `timestamp with time zone` | 예 | 업로드 예약 만료 시각 |
| `verified_version` | `text` | — | S3 객체 버전 |
| `registered_at` | `timestamp with time zone` | — | 등록 시각 |
| `expires_at` | `timestamp with time zone` | — | 만료 시각 |
| `display_order` | `integer` | — | 첨부 표시 순서 |
| `removed_at` | `timestamp with time zone` | — | 대상 또는 첨부 제거 시각 |
| `deleted_at` | `timestamp with time zone` | — | 삭제 표지 시각 |

### `settlement_image_deletion_jobs`

정산 첨부 삭제 작업.

- `PK (image_id)`
- `FK (image_id) → settlement_image_uploads(id)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `image_id` | `bigint` | 예 | 첨부 이미지 식별자 |
| `next_retry_at` | `timestamp with time zone` | 예 | 다음 처리 시도 시각 |
| `lease_owner` | `uuid` | — | 작업 선점 주체 |
| `lease_until` | `timestamp with time zone` | — | 작업 선점 만료 시각 |
| `completed_at` | `timestamp with time zone` | — | 최종 완료 시각 |
| `attempts` | `integer` | 예 | 작업 시도 횟수 |

## 소모임

[V59](infra/src/main/resources/db/migration/V59__create_gatherings.sql) · [V60](infra/src/main/resources/db/migration/V60__create_gathering_activity.sql) · [공통 조회와 모집 상태](docs/domain/gathering.md)

### `gatherings`

- `PK (id)`, `UNIQUE (id, leader_user_id)`, `FK (leader_user_id) → users(id)`
- `capacity >= 2`, `created_at < recruitment_closes_at`, `deleted_at >= created_at`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `id` | `bigint` | 예 | 소모임 식별자 |
| `leader_user_id` | `bigint` | 예 | 정원에 포함되는 모임장 |
| `title` | `character varying(30)` | 예 | 비어 있지 않은 제목 |
| `subtitle` | `text` | 예 | 비어 있지 않은 부제 |
| `thumbnail_reference` | `text` | 예 | 대표 이미지 한 장의 참조 |
| `capacity` | `integer` | 예 | 모임장 포함 정원 |
| `created_at` | `timestamp with time zone` | 예 | 생성 및 모집 시작 시각 |
| `recruitment_closes_at` | `timestamp with time zone` | 예 | 생성 시 입력하는 모집 마감 시각 |
| `activity_ended_at` | `timestamp with time zone` | — | 모집 마감 후 조기 종료 시각. null이면 한국 시간 기준 14주차 종료를 계산한다. |
| `deleted_at` | `timestamp with time zone` | — | 공통 목록·단건 조회에서 제외하는 삭제 표지 |

[V66](infra/src/main/resources/db/migration/V66__prepare_gathering_activity_period.sql)는 새 계약 전환에 필요한 필드를 추가한다. 기존 모집 마감 시각과 조기 종료 시각, 인증 글의 주차는 유지한다. 기존 부제는 소개로 재사용한다.

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `opening_generation_id` | `bigint` | — | 등록일에 활동한 기수의 ID. 기존 모임에 해당 기수가 없으면 null로 두고 전 기수 조회 대상으로 처리한다. |
| `activity_start_date`, `activity_end_date` | `date` | — | 한국 시간 기준 시작일과 예정 종료일. 기존 모임은 모집 마감일과 14주차 일요일을 보존한다. 구버전 저장 경로는 두 값이 모두 null일 수 있다. |
| `open_chat_url` | `text` | — | 선택 입력인 오픈채팅 URL |

[V67](infra/src/main/resources/db/migration/V67__allow_explicit_gathering_periods.sql)부터 새 모임의 `capacity`와 `subtitle`은 null을 허용한다. 새 모임의 `recruitment_closes_at`은 시작일 KST 0시를 저장하는 기존 시각 컬럼으로 사용한다. `activity_week`은 양의 정수이며 활동 기간에 맞춰 검증한다. 기존 개설 시각과 활동 기간은 보존한다.

### `gathering_target_generations`

[V62](infra/src/main/resources/db/migration/V62__create_gathering_target_generations.sql)는 소모임별 참여 대상 기수를 연결한다. 복합 기본 키는 `(generation_id, gathering_id)`이고 각각 `generations.id`, `gatherings.id`를 참조한다. 소모임 생성과 기수 연결은 같은 트랜잭션에 저장한다. 기존 행에는 기수 연결을 자동 생성하지 않는다. Staff 목록과 탭 집계는 개설 기수와 미상인 기존 모임을 기준으로 조회한다. [ADM-01](https://github.com/YAPP-admin/yapp-plus-policy/blob/96f7493a983cb276987106d34b5ffc80da568be6/admin.md#adm-01-공통-미반영-원문-10-0) · [MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/pull/5)

### `gathering_target_member_categories`

[V64](infra/src/main/resources/db/migration/V64__create_gathering_target_member_categories.sql)는 소모임별 선택 분류를 저장한다. 기본 키는 `(gathering_id, member_category)`이며 소모임 FK와 `PLAYER`, `ACTIVE_STAFF`, `FORMER_STAFF`, `OB`, `COMPLETED_MEMBER` CHECK 제약을 둔다. 소모임, 대상 기수, 회원 분류는 같은 트랜잭션에서 저장한다. 대상이 비어 있는 기존 소모임은 해당 축 전체를 허용한다. 기존 행에 대상 연결을 일괄 생성하는 마이그레이션은 없다. [YAP-217](https://linear.app/yappplus/issue/YAP-217)

### `gathering_members`

- `PK (gathering_id, user_id)`
- `FK (gathering_id, leader_user_id) → gatherings(id, leader_user_id)`, `FK (user_id) → users(id)`
- `user_id <> leader_user_id`로 모임장의 중복 등록을 방지한다.

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `gathering_id` | `bigint` | 예 | 소속 소모임 |
| `leader_user_id` | `bigint` | 예 | 복합 외래 키와 모임장 중복 검사에 쓰이는 소모임의 모임장 |
| `user_id` | `bigint` | 예 | 추가 참여자 |
| `joined_at` | `timestamp with time zone` | 예 | 추가 참여 시각. 모집 마감 당시 인원 판정에 사용 |

### 활동 인증 글과 반응

| 테이블 | 필드와 제약 |
| --- | --- |
| `gathering_activity_posts` | `id`(bigint PK), `gathering_id`·`author_user_id`(bigint FK), `activity_week`(integer, 1 이상), `body`(nullable text, 도메인에서 확장 자소 클러스터 500자 검증), `photo_references`(text[], 등록 순서대로 1–10개), `created_at`·`deleted_at`(timestamptz, 삭제만 nullable). |
| `gathering_activity_post_likes` | `post_id`·`user_id`(bigint FK), 두 필드의 복합 PK. 좋아요 변경은 모임 행과 글 행을 순서대로 잠그고 현재 상태를 확인한 뒤 반영한다. 같은 사용자의 추가 재시도는 충돌 시 기존 행을 유지한다. [COM-03·MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/pull/5) |
| `gathering_activity_post_comments` | `id`(bigint PK), `post_id`·`author_user_id`(bigint FK), `body`(비어 있지 않은 text), `created_at`·`edited_at`·`deleted_at`(timestamptz, 수정·삭제 시각 nullable). [V61](infra/src/main/resources/db/migration/V61__add_gathering_comment_edited_at.sql)은 기존 댓글의 수정 시각을 null로 두고, 값이 있으면 최초 작성 시각 이상이도록 제한한다. [COM-03](https://github.com/YAPP-admin/yapp-plus-policy/blob/2bda39a8fe94d298f893656cdab54b08f97f8d9c/gathering.md) · [YAP-203](https://linear.app/yappplus/issue/YAP-203) |

[V63](infra/src/main/resources/db/migration/V63__support_gathering_post_edits.sql)은 인증 글 본문을 text로 바꾸고 사진 업로드 예약을 저장한다. `gathering_post_photo_uploads`는 사진 객체 키 `reference`를 PK로 사용한다. `post_id`와 `uploader_user_id`는 글·업로더 FK다. `content_type`, `size_bytes`, `checksum_sha256`, `expires_at`은 예약 검증에 사용한다. `attached_at`은 글 반영 트랜잭션에서 최초 한 번 기록한다. 삭제된 글과 이미 사용한 예약으로는 신규 첨부할 수 없다.

[V65](infra/src/main/resources/db/migration/V65__support_gathering_post_creation.sql)는 사진 예약에 nullable `gathering_id` FK를 추가하고 `post_id`를 nullable로 바꾼다. 작성용 예약은 `gathering_id`와 업로더로 범위를 지정하고 `post_id` 없이 생성한다. 글 저장과 같은 트랜잭션에서 `post_id`와 `attached_at`을 기록한다. 수정용 예약은 생성 시점부터 `post_id`를 갖고 `gathering_id`는 null이다. 기존 수정용 예약은 그대로 유효하다. [YAP-258](https://linear.app/yappplus/issue/YAP-258)

글과 댓글의 삭제 시각은 작성 시각과 같거나 늦어야 한다. 삭제되지 않은 글에 한해 소모임·인증 주차·작성 시각·ID에 페이지 조회용 부분 인덱스를 사용한다. 삭제되지 않은 댓글은 글 ID 부분 인덱스로 조회·집계한다. 댓글 페이지는 같은 글의 최초 작성 시각과 댓글 ID를 내림차순으로 탐색한다. 주차 완료 상태는 해당 주차의 조회 가능한 글 존재 여부에서 계산한다.

댓글 작성은 작성자 계정, 모임, 인증 글 순으로 잠근 뒤 현재 열람 가능 여부와 활동 상태를 확인한다. 댓글 추가와 삭제되지 않은 댓글의 집계를 같은 트랜잭션에서 처리한다. 동일 본문은 매번 별도 ID로 저장되며 200자 제한은 서버에서 검사한다. [YAP-202](https://linear.app/yappplus/issue/YAP-202) · [COM-03](https://github.com/YAPP-admin/yapp-plus-policy/blob/2bda39a8fe94d298f893656cdab54b08f97f8d9c/gathering.md)

본인 댓글 삭제는 살아 있는 요청자 계정과 모임→글→댓글 순으로 행을 잠근 뒤, 활동 중에 해당 댓글의 `deleted_at`만 갱신한다. 재시도는 기존 삭제 시각을 보존한다. [COM-03·MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/pull/5)

인증 글 삭제는 트랜잭션에서 탈퇴 여부를 확인한 사용자 행, 소모임 행, 해당 인증 글 행 순서로 잠근다. 현재 참여 중인 작성자와 활동 가능 시각을 확인한 후 글의 `deleted_at`만 기록한다. 사진 참조·댓글·좋아요 행은 글에 연결된 상태로 보존한다. 앱과 어드민의 글 및 주차 인증 집계는 `deleted_at IS NULL`인 글을 기준으로 한다. [YAP-205](https://linear.app/yappplus/issue/YAP-205) · [COM-03·MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/pull/5)

## 앱 버전

### `app_version_policies`

플랫폼별 최소 지원 빌드.

- `PK (platform)`

| 필드 | PostgreSQL 타입 | 필수 | 의미 |
| --- | --- | --- | --- |
| `platform` | `text` | 예 | 앱 플랫폼 |
| `minimum_build_version` | `bigint` | 예 | 최소 지원 빌드 번호 |

## 번개 스키마 설계

[YAP-292](https://linear.app/yappplus/issue/YAP-292)의 PostgreSQL 설계안이다. 마이그레이션을 작성할 때 이 설계의 제약과 조회 조건을 적용한다. [앱 Figma](https://www.figma.com/design/LUFGoDnVmwJT43QhecBI8x/YAPP-?node-id=3015-20379) · [어드민 Figma](https://www.figma.com/design/LUFGoDnVmwJT43QhecBI8x/YAPP-?node-id=3193-254320)

정책 기준 SHA는 `7884b7d915ec5ff8a4589a1aa2c339636c2ed173`이다. [COM-04](https://github.com/YAPP-admin/yapp-plus-policy/blob/7884b7d915ec5ff8a4589a1aa2c339636c2ed173/community.md#com-04-%EB%B2%88%EA%B0%9C-%EB%AF%B8%EB%B0%98%EC%98%81-%EC%9B%90%EB%AC%B8-9-4) · [MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/blob/7884b7d915ec5ff8a4589a1aa2c339636c2ed173/members.md#mem-05-%EA%B8%B0%EB%8A%A5%EB%B3%84-%EA%B6%8C%ED%95%9C%EB%8C%80%EC%83%81-%EC%9B%90%EB%AC%B8-1-5) · [ADM-01](https://github.com/YAPP-admin/yapp-plus-policy/blob/7884b7d915ec5ff8a4589a1aa2c339636c2ed173/admin.md#adm-01-%EA%B3%B5%ED%86%B5-%EB%AF%B8%EB%B0%98%EC%98%81-%EC%9B%90%EB%AC%B8-10-0)

이 이슈에서 확정한 규칙을 반영한 설계다. 정책 기준본과 달라진 동작은 [COM-04·MEM-05·ADM-01 정책 변경 PR](https://github.com/YAPP-admin/yapp-plus-policy/pull/11)에서 검토한다.

### 앱 권한과 기수 범위

- 이번 이슈에서 확인한 조건은 가입 승인된 미탈퇴 회원이면 기수와 회원 분류에 관계없이 번개를 개설하고, 목록·상세를 조회하고, 참여할 수 있다는 것이다. 앱 권한 판정에는 `members.review_status = APPROVED`와 `users.deleted_at IS NULL`을 사용한다. 앱 목록·상세 조회와 참여에는 기수나 기수별 소속 조건을 붙이지 않는다. 참여 시에는 모집 마감 여부도 검사한다.
- COM-04는 승인 회원의 개설·참여와 기록 열람을 명시한다. MEM-05는 번개 범위를 전 기수로 두고 앱 접근의 공통 기준을 가입 승인 여부로 정한다. 번개 목록·상세의 앱 조회 자격은 해당 번개 조항에 별도로 명시되어 있지 않으므로 위 확인 사항을 구현 범위로 삼는다.
- MEM-04는 앱 탈퇴 시 세션과 기기 등록을 폐기하고 새 계정으로 가입하면 다시 승인받도록 한다. 미탈퇴 조건은 이 계정 정책과 일치한다. [MEM-04](https://github.com/YAPP-admin/yapp-plus-policy/blob/7884b7d915ec5ff8a4589a1aa2c339636c2ed173/members.md#mem-04-%ED%83%88%ED%87%B4%EC%A0%9C%EC%A0%81-%EC%9B%90%EB%AC%B8-1-4)
- 번개에는 장소 입력과 기수 선택이 없다. 어드민 번개 목록도 전 기수를 대상으로 조회한다.

YAP-294의 V68은 생성에 필요한 `impromptu`, `impromptu_participants`, `impromptu_thumbnail_uploads`를 적용한다. 숨김·수동 마감 컬럼은 V69에서 추가하며 후기 저장 테이블과 인덱스는 V71에서 추가한다. 사진 예약은 참조, 소유자, MIME 유형, 바이트 수, SHA-256과 만료 시각을 저장한다. 생성 트랜잭션이 예약을 소비하고 번개와 방장 참여를 함께 저장한다. 생성된 번개의 사진 참조는 유일하다. DB는 모집 마감이 생성 시각보다 미래이며 시작 시각 이하(미정이면 다음 날 00:00 KST 미만)인지 확인한다.

### `impromptu`

| 필드 | PostgreSQL 타입 및 제약 |
| -- | -- |
| `id` | `BIGINT` identity, PK |
| `host_user_id` | `BIGINT NOT NULL`, FK → `users(id)` |
| `title`, `body` | 각각 `VARCHAR(30)`, `VARCHAR(300)`. 필수이며 공백만으로 채울 수 없다. |
| `thumbnail_reference` | `TEXT NOT NULL`. 공백이 아닌 파일 참조 한 건을 저장한다. |
| `capacity` | `INTEGER NOT NULL`, CHECK 2~30. 참여 인원은 별도로 집계한다. |
| `starts_date` | `DATE NOT NULL`. 번개 날짜는 필수다. |
| `starts_time` | `TIME WITHOUT TIME ZONE`. 번개 시간은 선택이며, 입력하지 않으면 NULL이다. |
| `recruitment_deadline_at` | `TIMESTAMPTZ NOT NULL`. 모집 마감 날짜와 시간을 모두 필수 입력으로 받고 두 값을 하나의 시각으로 저장한다. 화면의 날짜·시간은 한국 시간(`Asia/Seoul`)으로 해석한다. |
| `manually_closed_at`, `closed_by_staff_id` | 각각 nullable `TIMESTAMPTZ`, `BIGINT`. Staff ID는 `staff(id)`를 참조하며 수동 마감 시각이 함께 있어야 한다. Staff ID 없이 수동 마감 시각이 있으면 방장이 마감한 것이다. 수동 마감 시각은 예정 모집 마감 시각보다 앞서야 한다. |
| `open_chat_url` | nullable `TEXT`. 링크를 입력하면 공백이 아닌 값을 저장한다. 앱 상세에서 참여 여부를 확인한 뒤 노출한다. |
| `created_at`, `updated_at` | `TIMESTAMPTZ NOT NULL`. 수정 시각은 생성 시각 이상이다. |
| `deleted_at`, `host_ineligible_at` | nullable `TIMESTAMPTZ`. 방장 삭제와 방장 탈퇴·제적으로 인한 숨김을 각각 기록한다. 두 시각과 수동 마감 시각은 생성 시각 이상이다. |
| `admin_hidden_at` | nullable `TIMESTAMPTZ`. 값이 있으면 어드민이 숨긴 번개다. 생성 시각 이상이어야 한다. |
| `admin_hidden_reason` | nullable `TEXT`. 숨김 시각이 있으면 공백이 아닌 사유가 필수이며, 숨김 시각이 NULL이면 사유도 NULL이어야 한다. 두 값을 같은 트랜잭션으로 저장하고 DB CHECK로 조합을 검증한다. |

### 참여와 후기

| 테이블 | 키와 필드 |
| -- | -- |
| `impromptu_participants` | PK `(impromptu_id, user_id)`, 각각 `impromptu(id)`, `users(id)`를 참조한다. `joined_at TIMESTAMPTZ NOT NULL`과 취소 시각 `cancelled_at TIMESTAMPTZ`를 둔다. 취소 시각은 참여 시각 이상이어야 한다. |
| `impromptu_record_photo_uploads` | V71. 대표 사진 예약과 같은 사진 사양을 저장하며 필수 FK `record_impromptu_id`로 해당 번개에 귀속한다. |
| `impromptu_records` | 번개 참가자가 작성한 후기 원문. PK `id BIGINT` identity. 복합 FK `(impromptu_id, author_user_id)` → `impromptu_participants(impromptu_id, user_id)`. `body TEXT`, 필수 `photo_references TEXT[]`, 필수 `created_at TIMESTAMPTZ`를 둔다. 본문은 최대 500자다. 사진 배열은 1차원이며 1~10건을 포함한다. 배열 원소의 NULL은 DB에서 거부하고 빈 값과 중복 참조는 저장 전에 검증한다. 배열 순서가 표시 순서이며 첫 항목이 기록 대표 사진이다. |

- 개설과 방장 참여 행은 같은 트랜잭션으로 저장한다. 참여 인원과 내 참여 여부는 `cancelled_at IS NULL`인 행에서 구한다. 참여 취소 후 재참여할 때는 같은 행의 참여 시각을 갱신하고 취소 시각을 비운다. 방장 정보와 참여 정보는 기존 사용자 키로 조회한다.
- [YAP-298](https://linear.app/yappplus/issue/YAP-298)은 기존 복합 키로 참여를 저장한다. 참여 트랜잭션은 요청자 자격을 잠금으로 재확인하고 번개 행을 잠근 뒤 공개 여부·기존 참여·모집 마감 시각을 확인한다. 정원은 참고값으로 사용한다. [COM-04·MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/commit/c84b7c8e3f5d2a63dbf75ce3981b0beea52e9009)
- 실제 모집 마감 시각은 `COALESCE(manually_closed_at, recruitment_deadline_at)`이다. 기준 시각이 실제 마감 시각 이상이면 모집을 마감한다. 예정 마감에 도달한 경우 별도로 DB 상태를 갱신하지 않아도 마감으로 조회한다. 조기 마감을 여러 번 요청하면 최초 수동 마감 시각을 유지한다. 참여·취소와 수동 마감은 같은 번개 행을 잠그고 잠금 획득 후 기준 시각으로 재검사한다.
- 추가 모집은 방장이 자동 또는 수동 마감된 공개 번개의 예정 마감 시각과 정원을 다시 설정하는 동작이다. 같은 번개 행을 잠근 트랜잭션에서 잠금 후 시각으로 마감 여부와 새 마감을 검증하고, 수동 마감 시각과 처리 Staff를 함께 비운다. 정원은 2~30명이며 기존 참여자 수보다 작게 설정할 수 있다. 시작 시간이 있으면 새 마감은 시작 시각 이하, 날짜만 있으면 해당 날짜의 다음 날 00:00(한국 시간) 미만이어야 한다. 기존 모집 회차는 별도로 저장하지 않는다.
- 시작 시간이 있는 번개는 시작 시각부터 목록에서 제외한다. 날짜만 있는 번개는 한국 시간 기준 개최일 다음 날 00:00부터 목록에서 제외한다. 목록의 일정 경과 여부는 모집 상태와 별도로 계산한다.
- 후기 작성은 번개 날짜·시각이나 모집 마감 상태에 관계없이 취소하지 않은 참여자에게 허용한다. 복합 FK가 다른 번개의 참여 행으로 후기를 쓰는 것을 막는다. 앱의 목록·상세·후기는 상위 번개의 `deleted_at`, `host_ineligible_at`, `admin_hidden_at`이 모두 NULL인 경우에 노출한다. 앱 참여도 같은 조건을 재검사한다. 어드민의 숨김 탭은 `admin_hidden_at IS NOT NULL`으로 구분하고 숨김 사유를 조회할 수 있다. 어드민 숨김·해제는 삭제되지 않은 번개 행을 잠그고 처리한다. 이미 숨긴 번개의 재요청은 최초 시각과 사유를 유지한다. 숨김을 해제할 때는 숨김 시각과 사유를 함께 비우며 이전 사유는 별도로 보존하지 않는다. 방장 자격 상실 상태와 모집 상태는 별도로 유지한다. [YAP-308](https://linear.app/yappplus/issue/YAP-308)

- [YAP-305](https://linear.app/yappplus/issue/YAP-305)는 업로드 검증 이후 작성자의 회원 자격을 잠그고, 참여·취소와 같은 번개 행을 잠근 뒤 공개 상태와 참여 자격을 재검사한다. 검증한 예약의 소유자·번개·사진 사양·만료를 확인해 소비하고 후기와 함께 커밋한다. 참여 취소 시 같은 트랜잭션에서 해당 번개에 작성한 본인 후기를 삭제한다. 재참여해도 삭제된 후기는 복구하지 않는다. [COM-04·MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/commit/c84b7c8e3f5d2a63dbf75ce3981b0beea52e9009)

### 후기 반응의 범위

번개 자체에는 좋아요 기능을 두지 않는다. COM-04에 명시된 후기 좋아요와 댓글은 후기 ID를 참조한다. `impromptu_record_likes`는 PK `(record_id, user_id)`로 중복 좋아요를 막는다. `impromptu_record_comments`는 identity PK `id`, FK `record_id`와 `author_user_id`, 공백이 아닌 `body TEXT NOT NULL`, `created_at TIMESTAMPTZ NOT NULL`을 둔다. 후기 ID는 `impromptu_records(id)`, 사용자 ID는 `users(id)`를 참조한다.

### 조회 인덱스와 검증 계획

- [YAP-295](https://linear.app/yappplus/issue/YAP-295)의 미래 날짜 제한은 [YAP-297](https://linear.app/yappplus/issue/YAP-297)에서 일정 경계로 변경한다. `IMPROMPTU`와 `ALL`은 시작 시각 전인 번개와 시간 미정인 오늘 번개를 포함한다. `V69__add_impromptu_list_visibility.sql`에서 삭제·숨김 및 수동 마감 컬럼과 공개 목록 부분 인덱스를 추가한다. 상세, 참여 명단, 대표 사진 재발급은 공개 번개를 날짜와 관계없이 조회한다. 목록·상세·명단의 인원은 취소하거나 탈퇴·제적된 참여자를 제외한 인원이다. 정책 확인 SHA는 `c84b7c8e3f5d2a63dbf75ce3981b0beea52e9009`다.
- 앱의 `IMPROMPTU` 필터는 생성 시각 내림차순 뒤 모집 상태·시작 날짜·시간·ID로 정렬한다. 시간 미정은 같은 날 마지막이다. 페이지에 포함된 번개의 취소하지 않은 참여 인원을 함께 집계한다. 방장 계정이 이미 탈퇴한 경우에도 목록에서 제외한다.
- [YAP-296](https://linear.app/yappplus/issue/YAP-296)의 `ALL`은 동일한 번개 공개 조건에서 `starts_date`를 사용한다. 소모임 날짜는 KST 기준 `recruitment_closes_at`의 날짜이며 명시적 활동 기간에서는 `activity_start_date`와 같다. 두 조회가 같은 날짜·유형·ID 경계를 적용하고, 조회한 후보를 합쳐 페이지를 구성한다. 기존 저장 구조를 사용한다. [COM-03·COM-04](https://github.com/YAPP-admin/yapp-plus-policy/blob/e8db256dc43a0296d258f11f0728e9ef0f07464d/community.md)
- [YAP-300](https://linear.app/yappplus/issue/YAP-300)은 수정 시 회원 자격을 잠금으로 재검사한 후 같은 번개 행을 잠근다. 참여·취소·모집 상태 변경도 같은 번개 행을 잠근 뒤 변경한다. 새 사진 예약 소비, 번개 수정, 일정 알림 작업 및 수신자 저장은 같은 트랜잭션이다. `V70__add_impromptu_schedule_notifications.sql`은 `notification_jobs.impromptu_id` FK와 부분 인덱스, `IMPROMPTU_SCHEDULE` 출처 및 `IMPROMPTU_DETAIL` 목적지 제약을 추가한다. 정책 기준은 [COM-04·NOTI-02](https://github.com/YAPP-admin/yapp-plus-policy/tree/c84b7c8e3f5d2a63dbf75ce3981b0beea52e9009)다.

- [YAP-301](https://linear.app/yappplus/issue/YAP-301)은 회원 자격을 잠금으로 재검사한 뒤 수정과 같은 번개 행을 잠그고 최초 `deleted_at`만 기록한다. 후속 참여·취소·후기·후기 반응 쓰기도 변경 전에 같은 행을 잠그고 공개 조건을 재검사한다. 삭제 시 연관 행과 사진 참조는 보존된다. [COM-04·MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/tree/c84b7c8e3f5d2a63dbf75ce3981b0beea52e9009)
- 번개 단독 공개 목록의 생성 시각 정렬에는 `deleted_at`, `host_ineligible_at`, `admin_hidden_at`이 모두 NULL인 부분 인덱스 `(created_at DESC, id DESC)`가 있다. 방장 탈퇴·제적에 따른 갱신에는 `(host_user_id)` 인덱스를 사용한다.
- 내 참여 목록에는 참여 중인 행의 `(user_id, impromptu_id)`, 번개 상세의 후기 목록에는 `(impromptu_id, created_at DESC, id DESC)` 인덱스를 둔다.
- [YAP-304](https://linear.app/yappplus/issue/YAP-304)는 한 공개 번개의 기록을 `(created_at ASC, id ASC)`로 조회한다. 기존 기록 인덱스를 역방향으로 사용할 수 있다. 일반 참여자가 탈퇴·제적된 뒤에도 기록 원문과 사진을 보존하고, 조회 응답에서 작성자 ID와 이름을 비식별화한다.
- 마이그레이션을 구현할 때 PostgreSQL에서 기존 버전 업그레이드, 제목·정원 경계, 필수 날짜와 모집 마감 시각, 시간이 없는 번개의 저장, 중복 참여, 다른 번개 참여자의 후기 작성, 빈 사진 배열, 어드민 숨김 시각과 사유의 조합을 검증한다. 숨김 시각만 있거나 사유만 있는 행, 사유가 공백뿐인 행은 DB에서 거부한다. 유스케이스에서는 정원 초과 참여, 예정 마감 직전과 마감 시각, 조기 수동 마감과 중복·동시 요청, 취소 후 재참여, 후기 작성 자격, 상위 번개 숨김의 전파와 오픈카톡 링크 노출 범위를 확인한다.
- 권한 검증에서는 현재·이전 기수와 회원 분류가 다른 승인 미탈퇴 회원이 개설·조회·참여할 수 있는지, 승인 대기·반려·탈퇴 계정은 세 동작이 모두 차단되는지 확인한다.
- 추가 모집의 새 마감 경계와 마감 상태 초기화, 한국 시간 자정 전후의 탭 이동, 일정 이전 후기 작성과 미참여·취소 회원의 작성 거부, 숨김 해제 시 두 값의 동시 초기화를 확인한다.

## 뷰와 마이그레이션 이력

| 구조 | 읽는 기준 |
| --- | --- |
| `active_attendance_report_submissions` | 세션·소속별 최신 보고 묶음 revision을 읽는 뷰. 묶음이 없는 행은 구형 보고 읽기 정책 적용 |
| `flyway_schema_history` | Flyway의 적용 버전·체크섬·성공 상태를 기록하는 메타데이터 |

- 활성 보고 뷰의 필드: `id`, `generation_id`, `session_id`, `membership_id`, `report_type`, `reason`, `submitted_at`, `bundle_id`, `bundle_revision_id`

| 버전 | 기존 구조 | 변경 또는 현재 상태 |
| --- | --- | --- |
| V11 | 구형 어드민 필드, 소속을 가리키던 처리자 참조 | 구형 필드 정리, 일부 처리자 참조를 User로 변경 |
| V12 | `cohorts`, `cohort_roster_entries` | `generations`, `generation_roster_entries`로 변경. 관련 컬럼과 제약 이름도 변경 |
| V13 | 보고 `assignment` 계열 열 | `resolution` 계열 열로 변경 |
| V16 | `members`의 직군 | `memberships`로 이동 |
| V20 | 세션 유형 `OFFLINE` | `REGULAR`로 변경 |
| V22 | 주 단위 보고 구조 | 새 제출 테이블 `attendance_report_submissions` 추가 |
| V25 | 기존 운영진·권한 모델 | 독립 `staff`·`staff_sessions` 추가, Staff 처리자 열 전환 |
| V50.1 | 행 단위 보고 제출 | 보고 묶음과 revision, 활성 보고 뷰 도입 |

- **V25에서 제거**: `generation_staff`, `user_global_authorities`, `generation_authority_policies`, `generation_authority_policy_histories`, `audience_staff_targets`
- **최종 스키마에 보존된 구형 보고 테이블**: `attendance_reports`, `attendance_report_items`, `attendance_report_histories`, `attendance_report_history_items`
- 현재 보고 읽기 경로는 [보고 전환 절차](docs/runbooks/attendance-report-bundle-rollout.md)와 관련 테스트 참고

## 개발 전용 FK와 운영 이력

| 분류 | 반복 마이그레이션 처리 | 확인 범위 |
| --- | --- | --- |
| 기본 스키마 | Flyway가 `.sql`만 실행 | V59까지 적용하는 PostgreSQL 17 테스트 구성 |
| 논리 개발 | `ENVIRONMENT=dev`와 개발 전용 플래그가 활성일 때 [개발용 반복 마이그레이션](infra/src/main/resources/db/migration/R__dev_test_user_personal_cascade.devsql) 인식 | 격리 개발 스키마에서 기본 스키마와 비교. 테이블·필드는 동일하며 아래 36개 FK를 `ON DELETE CASCADE`로 변경 |
| 운영자 전환 경로 | 전환 전에 성공한 반복 마이그레이션 이력과 체크섬 확인 | 실제 운영 DB의 FK 상태는 별도 확인 대상 |

- 팀 사진·공유 정산 등 보호 관계는 물리 삭제를 막을 수 있음
- Apple 자격 FK의 `SET NULL`과 Apple 연결 상태 불변식 적용
- 앱 탈퇴는 [`MEM-04`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/members.md#mem-04-탈퇴제적-원문-1-4)와 [현행 API 계약](APIDOC.md#12-앱-탈퇴)을 참고한다. 개발 전용 FK 전환의 실행 조건은 [Flyway 코드](infra/src/main/kotlin/backend/yappplus/migration/FlywayMigrationMain.kt)와 [배포 절차](SYSTEM_DESIGN.md) 참고

| 테이블 | 삭제 동작을 전환한 FK |
| --- | --- |
| `afterparty_recipients` | `afterparty_recipients_membership_id_user_id_generation_id_fkey` |
| `afterparty_response_histories` | `afterparty_response_histories_recipient_id_fkey` |
| `attendance_event_log` | `fk_attendance_events_history`, `fk_attendance_events_membership`, `fk_attendance_events_record`, `fk_attendance_events_report` |
| `attendance_incidents` | `fk_attendance_incidents_record` |
| `attendance_record_histories` | `fk_attendance_record_histories_record` |
| `attendance_record_history_incidents` | `fk_attendance_record_history_incidents_history` |
| `attendance_records` | `fk_attendance_records_membership` |
| `attendance_report_histories` | `fk_attendance_report_histories_report` |
| `attendance_report_history_items` | `fk_attendance_report_history_items_history` |
| `attendance_report_items` | `fk_attendance_report_items_report` |
| `attendance_report_submissions` | `attendance_report_submissions_membership_id_fkey` |
| `attendance_reports` | `fk_attendance_reports_membership` |
| `audience_user_targets` | `fk_audience_user_targets_user` |
| `auth_sessions` | `auth_sessions_user_id_fkey` |
| `member_review_histories` | `fk_member_review_histories_member` |
| `members` | `fk_members_user` |
| `membership_admin_changes` | `membership_admin_changes_membership_id_fkey` |
| `membership_applications` | `fk_membership_applications_approved_membership`, `fk_membership_applications_user` |
| `membership_status_histories` | `fk_membership_status_histories_membership` |
| `memberships` | `fk_memberships_member`, `fk_memberships_user` |
| `notification_deliveries` | `notification_deliveries_recipient_id_fkey` |
| `notification_delivery_attempts` | `notification_delivery_attempts_delivery_id_fkey` |
| `notification_device_registrations` | `notification_device_registrations_session_id_fkey`, `notification_device_registrations_user_id_fkey` |
| `notification_recipients` | `notification_recipients_user_id_fkey` |
| `post_acknowledgements` | `fk_post_acknowledgements_user` |
| `post_push_deliveries` | `post_push_deliveries_job_id_user_id_fkey` |
| `post_push_delivery_attempts` | `post_push_delivery_attempts_delivery_id_fkey` |
| `post_push_recipients` | `post_push_recipients_user_id_fkey` |
| `post_recipients` | `fk_post_recipients_user` |
| `user_admin_name_changes` | `user_admin_name_changes_user_id_fkey` |
