# YAPP Plus API 문서

변경 절차는 [AGENTS.md](AGENTS.md)와 [API 및 릴리스 정책](docs/engineering/api-release-policy.md)을 따른다. 제품 용어와 정책은 [공식 용어집](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/glossary.md)과 [제품 정책 색인](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/README.md#읽을-파일)을 따른다. 아래 요청·응답과 권한 조건은 현행 서버 계약을 설명한다. 정책 확인과 갱신은 [백엔드 적용 절차](docs/domain/policy-guide.md)를 참고한다.

## 제품 정책과 현행 API의 차이

최신 제품 기준과 플랫폼별 반영 상태는 각 정책 원문을 확인한다. 이 표는 현행 서버의 동작과 확인 근거를 기록한다.

| 공식 정책 | 현행 서버의 반영 상태 |
| --- | --- |
| [`MEM-02`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/members.md#mem-02-직군-원문-1-2) | 어드민 입력 계약은 여전히 `ANDROID`·`IOS`를 허용한다. 29기 저장 제한은 미반영이다. [명단 등록 계약](#백오피스-기수-명단-일괄-등록) |
| [`MEM-03`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/members.md#mem-03-가입과-승인-원문-1-3-3장) | 일부 조회는 공통 승인 검사 예외이며 공지에는 개별 열람 조건도 적용한다. 반려 후 재신청은 미반영이다. [현행 승인 조건](#앱-공통-승인-권한과-로그인-응답) · [승인 인수 테스트](api/src/test/kotlin/backend/yappplus/auth/UserApprovalGateAcceptanceTest.kt) |
| [`MEM-04`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/members.md#mem-04-탈퇴제적-원문-1-4) | 앱 탈퇴의 소속 상태 변경, 세션 폐기와 보존 이력은 [앱 탈퇴 계약](#12-앱-탈퇴)을 따른다. 제적과 재가입 금지는 미반영이다. |
| [`ATT-01`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/attendance.md#att-01-출석-가능-시간-원문-2-1-2-2)·[`ATT-02`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/attendance.md#att-02-출결-판정-원문-2-1-2-3-2-10) · [`ADM-02`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/admin.md#adm-02-세션과-출석-처리-원문-10-2--10-4) | 서버는 정규 세션에서 발급 코드와 앱 인증 시각을 사용하며, 세션 종료 전 시작 3시간 초과 인증을 결석으로 저장할 수 있다. 명찰 전달 기록은 별도로 저장한다. 코드 없는 위치 인증과 현장 체크를 반영한 자동 판정은 미반영이다. [인증 유스케이스](application/src/main/kotlin/backend/yappplus/attendance/application/AttendanceCommandService.kt) · [어드민 출석 운영 계약](#어드민-출석-운영-계약) |
| [`ATT-04`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/attendance.md#att-04-사전-보고-원문-2-5-2-6-4-4) | 현재 인정 기준은 세션 시작 48시간 전까지다. 지각 감점에는 인증보다 먼저 접수한 지각 보고를 적용한다. [사전 보고·점수 계약](#출결-보고점수team-사진-계약) · [점수 계산](domain/src/main/kotlin/backend/yappplus/attendance/AttendanceScore.kt) |
| [`ATT-05`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/attendance.md#att-05-운영진-지정감점-면제제적-심의수료-원문-2-7)·[`ATT-06`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/attendance.md#att-06-출석-마감-원문-2-8) · [`ADM-02`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/admin.md#adm-02-세션과-출석-처리-원문-10-2--10-4) | 운영진 지정·해제를 지원하지만 사유가 선택 입력이며 기수 종료 제한은 미반영이다. 레거시 `EXCUSED_ABSENCE`는 저장 판정이며 별도 감점 면제는 미반영이다. 종료된 팀 세션은 마지막 사진 심사 뒤 예약 작업의 다음 주기에 마감된다. [마감·정정 구현](infra/src/main/kotlin/backend/yappplus/attendance/persistence/PostgresAdminAttendanceAdapter.kt) |
| [`MEM-05`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/members.md#mem-05-기능별-권한대상-원문-1-5) · [`BOARD-01`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/board.md#board-01-공지-원문-4-6-7-1--7-3) | 공지 `ALL_USERS`는 기수에 관계없이 현재 열람 자격을 평가하며 공지 이미지 API는 최대 20개를 받는다. 공지·운영진 알림의 정책상 다중 대상과 알림의 팀·회원 지정은 미반영이다. [공지 작성](#공지-작성) · [운영진 알림](#운영진-알림과-기기-등록) |
| [`BOARD-02`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/board.md#board-02-회원-글-미반영-원문-7-4) · [`COM-03`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/community.md#com-03-소모임-미반영-원문-9-3)·[`COM-04`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/community.md#com-04-번개-미반영-원문-9-4) | 현행 공지 및 뒤풀이·정산 API는 이 기능들을 제공하지 않는다. |
| [`COM-01`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/community.md#com-01-뒤풀이-원문-9-1) | 현행 생성 경로는 한 기수에 초대를 확정한다. 뒤풀이 삭제와 초대·취소 푸시는 미반영이다. [뒤풀이 계약](#뒤풀이--기수-초대-및-참석-조사) |
| [`COM-02`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/community.md#com-02-정산-원문-9-2) | 투표 마감부터 승인된 초대 회원의 응답과 무관하게 신규 정산을 허용한다. 목록은 본인 관여 정산만 제공한다. [현행 정산 계약](#사용자-정산) · [정산 인수 테스트](api/src/test/kotlin/backend/yappplus/afterparty/SettlementAcceptanceTest.kt) |
| [`NOTI-02`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/notifications.md#noti-02-알림-종류와-이동-원문-5-1) · [`COM-02`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/community.md#com-02-정산-원문-9-2) | 서버는 미송금 상태에서 24시간마다 보내며 `UNPAID` 복귀 24시간 뒤부터 다시 예약한다. [알림 예약 구현](infra/src/main/kotlin/backend/yappplus/notification/persistence/SettlementNotificationPlanner.kt) |
| [`HOME-03`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/attendance.md#home-03-팀-세션-사진-출석-원문-4-3) · [`MEM-05`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/members.md#mem-05-기능별-권한대상-원문-1-5) | [기수별 팀 세션 사진 모아보기](#기수별-팀-세션-사진-모아보기)는 YAP-253의 결정에 따라 운영진 최종 승인 사진만 반환하며 승인 전 팀의 자리표시는 제공하지 않는다. |
| [`MEM-06`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/members.md#mem-06-강제-업데이트-원문-3장) | 아래 [최소 빌드 조회](#앱-최소-지원-빌드)를 제공한다. 백엔드의 다른 앱 API에 요청 빌드를 기준으로 한 공통 차단은 없다. |

## 앱 공통 승인 권한과 로그인 응답

사용자 Bearer 인증 성공과 회원 가입 승인은 별개다. 아래 예외 외 **모든 앱 업무 API는 매 요청 시 `Member.reviewStatus=APPROVED`**를 요구한다. 기존 세션으로 요청해도 최신 DB 상태가 적용된다. PENDING·REJECTED·회원 심사 기록 없음은 `403 MEMBER_APPROVAL_REQUIRED`, 승인 상태 조회 장애는 `503 MEMBER_APPROVAL_CHECK_UNAVAILABLE`이고 업무 처리는 실행되지 않는다. 토큰 없음·무효·만료·탈퇴는 기존 `401 AUTHENTICATION_FAILED`다. 승인 후에도 PLAYER·소속 기수·팀·공지 수신자·본인 소유 등 각 API의 기존 조건은 계속 적용한다.

다음 메서드·경로에는 각 항목에 명시한 인증 및 승인 조건이 적용된다.

- `GET`/`HEAD /api/users/me`, `/api/sessions/current-week`, `/api/generations/current/sessions`, `/api/posts`, `/api/posts/{postId}`: 기존 사용자 인증과 개별 조회 정책 유지.
- `DELETE /api/users/me`: 승인 대기·반려도 기존 탈퇴 허용.
- `/api/users/me/notification-devices/{installationId}`의 `PUT`과 `DELETE`는 승인 회원과 심사 대기 회원에게 허용한다.
- 기존 회원가입·OIDC 인증·세션 갱신·로그아웃: 기존 토큰·cookie 검증 유지.
- 공개 최소 빌드 조회 `GET /api/app-versions/minimum`은 인증 없이 접근할 수 있다. 독립 어드민의 `/api/admin/**`, Apple 서버 간 통지, 문서 노출과 OPTIONS는 각 경로의 경계를 적용한다.

알림 조회, 출결 보고/인증/이력/점수, 팀원·사진 조회/제출, 공지 읽음 처리, 뒤풀이 조회·투표·정산·송금 상태 등은 승인 필수다. 추가 요청 body/header/query/cookie 또는 정상 응답 header는 없다. 신규 앱 업무 경로도 기본 승인 필수로 처리한다.

다음 최종 JSON 응답의 공통 `user`에는 `reviewStatus` 키가 항상 포함된다.

- `POST /api/auth/oidc/google/native-authentications`
- `POST /api/auth/oidc/apple/native-authentications`
- `POST /api/auth/oidc/kakao/native-authentications`
- `POST /api/auth/oidc/mobile-handoffs`
- `POST /api/users`

```json
{ "result": "SIGNED_IN", "user": { "id": 1, "name": "홍길동", "phoneNumber": "+821012345678", "reviewStatus": "APPROVED" }, "session": { "accessToken": "<access-token>", "refreshToken": "<refresh-token>", "expiresIn": 3600 }, "registrationToken": null, "expiresIn": null }
```

`reviewStatus`는 `PENDING`(심사 대기), `APPROVED`(승인), `REJECTED`(반려)의 필수·nullable enum이다. 과거 수동 생성 등 가입 심사 기록이 없는 기존 계정만 null이며 승인으로 간주하지 않는다. 정상 새 가입은 현재 기수 명단 매칭 승인 시 APPROVED, 그 외 PENDING이다. 가입 토큰 소비·사용자 계정과 가입 심사 기록 생성·심사 처리·세션 발급과 같은 트랜잭션에서 상태를 확정한다. 기존 로그인은 응답 생성에 사용되는 현재 심사 상태를 조회하며 그 조회가 실패하면 `503 MEMBER_APPROVAL_CHECK_UNAVAILABLE`이고 세션을 발급하지 않는다. signup의 저장 실패는 기존 `500 USER_REGISTRATION_FAILED` 및 토큰 롤백 정책을 유지한다.

클라이언트는 SIGNED_IN 후 `user.reviewStatus`로 승인 대기/반려 화면과 업무 진입을 구분한다. 서버가 최종 권한을 매 요청 재검사한다. `SIGNUP_REQUIRED`와 세션 갱신의 `user=null`, Web OAuth callback의 기존 302·cookie 흐름은 유지한다. Web redirect URL에 심사 상태를 넣지 않는다. Web Kakao/Google GET callback 및 Apple POST callback에서도 기존 사용자 승인 상태 조회가 실패하면 `503 MEMBER_APPROVAL_CHECK_UNAVAILABLE`이며, 성공 시 기존 302를 유지한다. `GET /api/users/me` 프로필 필드는 변경하지 않는다. 기존 Apple `503 APPLE_REVOKE_PENDING`의 `Retry-After`와 다른 인증 오류도 유지한다.


## 운영진 알림과 기기 등록

| Method | Path | 인증 | 정상 응답 |
| --- | --- | --- | --- |
| `POST` | `/api/admin/notifications` | 어드민 Bearer | `202` `{ "id": 1, "status": "QUEUED|SCHEDULED", "scheduledAt": null }` |
| `GET` | `/api/admin/notifications` | 어드민 Bearer | `200` `{ "items": [...], "nextCursor": null }` |
| `POST` | `/api/admin/notifications/{notificationId}/cancel` | 어드민 Bearer | `204` 본문 없음 |
| `PUT` | `/api/users/me/notification-devices/{installationId}` | 사용자 Bearer | `204` 본문 없음 |
| `DELETE` | `/api/users/me/notification-devices/{installationId}` | 사용자 Bearer | `204` 본문 없음 |
| `GET` | `/api/users/me/notifications` | 사용자 Bearer | `200` `{ "items": [{ "id": 1, "content": "내용", "sentDate": "2026-11-02", "type": "GENERAL", "postId": null, "sessionId": null, "reminderKind": null, "navigationTarget": null }], "nextCursor": null }` |

본인 알림 목록은 `cursor` query를 생략하면 첫 20건을 반환한다. `nextCursor`는 추가 항목이 있을 때만 제공하는 불투명 문자열이며 다음 요청의 `cursor`로 그대로 전달한다. 항목의 `id`는 출처와 관계없이 사용자별 수신 기록 ID다. `type=GENERAL`은 운영진 일반 알림으로 기존 `content`와 날짜를 유지하고 `postId=null`이다. 팀 사진 승인 알림도 `type=GENERAL`로 표시하며, `content`는 서울 시간의 세션 날짜에 따른 `M월 d일(E) 팀 세션`, `sessionId`는 해당 세션 ID, `reminderKind=null`, `navigationTarget=HOME`이다. 일반 운영진 알림과 팀 사진 승인 알림은 같은 타입을 사용하므로 이동은 `navigationTarget`을 확인한다. `type=POST`는 새 공지 최초 발행 때 기록되며 `content`가 정확히 `새 공지가 올라왔어요. 게시판을 확인해 주세요.`이고 `postId`로 `GET /api/posts/{postId}` 상세에 이동한다. 삭제 또는 현재 권한 상실로 상세에 접근할 수 없으면 기존 `404 POST_NOT_FOUND`를 처리한다. 삭제한 공지의 알림 목록 항목은 유지한다. 기존 공지는 소급 등록하지 않으며 발행 당시 수신자로 확정된 사용자에게만 기록한다. `sentDate`는 수신 기록 생성 시각을 `Asia/Seoul` 날짜로 변환한 `YYYY-MM-DD`다. 수신 기록 생성 시각과 ID의 역순으로 일반·공지·세션 자동 알림을 합쳐 정렬하며 푸시 성공·실패·기기 등록 여부와 관계없이 생성된 수신 기록을 표시한다. 현재 역할·직군으로 과거 기록을 다시 거르지 않는다. 예약 대기·발송 전 취소는 수신 기록이 없어 표시되지 않는다. 기존 v1 cursor는 그대로 사용할 수 있다. 목록 조회 중 새 알림이 생겼다면 `cursor` 없이 첫 페이지부터 다시 조회한다. 추가 request body/header/cookie 또는 정상 응답 header/cookie는 없다. 누락·무효 사용자 또는 어드민 토큰, 탈퇴 계정은 `401 AUTHENTICATION_FAILED`; 잘못되거나 다른 사용자에게 발급된 cursor는 `400 INVALID_USER_NOTIFICATION_CURSOR`; 저장소 장애는 `503 NOTIFICATION_UNAVAILABLE`이다.

알림 생성은 `Idempotency-Key` 헤더(1–100자)가 필수이며, JSON 본문은 `{ "content": "내용", "targetRole": "ALL_USERS", "position": "ALL", "scheduledAt": null }`이다. `content`는 공백만으로 구성할 수 없고 Unicode 코드포인트 120개 이하이며 제목·이미지는 없다. `targetRole`은 `ALL_USERS`, `PLAYER`, `OB_AND_PLAYER`, `COMPLETED_MEMBER` 중 하나다. `position`은 **필수·non-null 문자열 enum**이며 `ALL`, `PM`, `DESIGN`, `ANDROID`, `IOS`, `MOBILE`, `WEB`, `SERVER`, `AI_NATIVE` 중 하나다. `ALL`은 모든 targetRole에서 직군 필터를 제거하며 내부 target_position은 NULL로 저장한다. position 누락/null/미지원 문자열(소문자·공백 포함)/숫자 ordinal/boolean/object/array는 `400 INVALID_NOTIFICATION_REQUEST`이고 작업을 생성하지 않는다. `scheduledAt`은 생략 또는 `null`이면 즉시 대기열에 넣고, 값이 있으면 미래의 시간대 포함 ISO-8601 시각이어야 한다. 같은 어드민 계정와 같은 키의 동일 요청은 기존 결과를 반환하며, 내용이 다르면 `409 NOTIFICATION_CONFLICT`다. 예약 대상자는 예약 시점이 아닌 발송 시점에 결정한다. `ALL_USERS`는 승인되고 탈퇴하지 않은 전체 사용자, 직군 지정 시 유효한 과거·현재 기수 소속 중 하나라도 일치하는 사용자다. 다른 역할과 직군의 조합은 동일 기수 소속에서 일치해야 한다. 사용자당 알림 수신 기록은 한 건이다.

취소의 `notificationId`는 양의 정수이며 `SCHEDULED` 상태만 취소할 수 있다. 이미 취소된 예약에 같은 요청을 다시 보내면 `204`다. 그 외 상태는 `409 NOTIFICATION_CONFLICT`, 없는 ID는 `404 NOTIFICATION_NOT_FOUND`다. 알림 기능이 비활성화된 환경에서 생성은 `503 NOTIFICATION_UNAVAILABLE`이다. 생성 요청 형식 오류는 `400 INVALID_NOTIFICATION_REQUEST`이며 어드민 인증 실패는 `401 STAFF_AUTHENTICATION_FAILED`다. 정상 응답에 추가 header/cookie는 없다.

발송 이력 `GET`은 query `cursor`만 선택적으로 받으며 크기는 20건 고정이다. 응답은 `{ "items": [{ "id": 1, "content": "내용", "targetRole": "ALL_USERS", "position": "ALL", "status": "SCHEDULED", "referenceAt": "2026-11-02T12:00:00Z" }], "nextCursor": null }` 형식이다. `position`은 요청과 동일한 필수·non-null 9개 문자열 enum이다. 기존 DB target_position이 NULL이면 `ALL`, 개별 직군은 해당 8개 문자열을 그대로 반환한다. `position=ALL`은 요청 당시 전체 직군 선택을 뜻한다. `status`는 `SCHEDULED`(예약), `IN_PROGRESS`(발송 중), `COMPLETED`(완료), `PARTIALLY_FAILED`(부분 실패), `FAILED`(실패), `NO_RECIPIENTS`(대상 없음), `NO_DEVICES`(기기 없음), `CANCELED`(취소) 중 하나다. 내부 `QUEUED`·`SENDING`·`RETRY_PENDING`은 모두 `IN_PROGRESS`로 표시한다.

`referenceAt`은 정렬 기준 시각이며 ISO-8601 UTC다. 예약은 예정 시각, 발송 중은 마지막 처리 결과 기록 시각(없으면 예약 예정 시각 또는 즉시 발송 생성 시각), 완료·부분 실패·실패는 마지막 처리 결과 기록 시각, 처리 결과가 없는 실패와 대상·기기 없음 및 취소는 최종 판정 시각을 사용한다. 취소의 최종 판정 시각은 취소 시각이다. 처리 결과에는 FCM 응답 외 복호화 실패·안전 차단도 포함되므로 실제 FCM 호출·수락·단말 전달 시각을 뜻하지 않는다. `(referenceAt, id)` 내림차순으로 조회하므로 먼 미래 예약이 완료 건보다 앞설 수 있다.

각 페이지는 요청 시점의 현재 원본을 읽는다. 상태와 정렬 시각이 페이지 사이에 바뀌면 중복·일시적 누락이 가능하다. 클라이언트는 ID로 중복을 제거할 수 있으나 누락 방지는 보장되지 않는다. 새로고침은 최신 첫 페이지를 다시 조회한다. 빈 목록은 `items=[]`, 마지막 페이지는 `nextCursor=null`이다. 잘못된 cursor는 `400 INVALID_NOTIFICATION_HISTORY_CURSOR`, 어드민 인증 실패는 `401 STAFF_AUTHENTICATION_FAILED`, 저장소 장애는 `503 NOTIFICATION_UNAVAILABLE`이다. 별도 request body/header/cookie와 추가 response header/cookie는 없다. 발송 비활성화 설정과 관계없이 조회할 수 있다. 목록에 예약으로 보인 건도 취소 시점의 현재 상태에 따라 취소 API가 `409`를 반환할 수 있다.

기기 등록의 `installationId`는 FID 형식의 영숫자·`_`·`-` 1–128자다. 등록 본문은 `{ "platform": "ANDROID|IOS", "registrationToken": "<fcm-registration-token>" }`이며 registration token은 공백·제어 문자가 없는 UTF-8 1–4096바이트 문자열이다. FID는 설치 식별 키이고 실제 FCM 전송 주소는 registration token이다. 기기 등록은 현재 사용자 액세스 토큰의 세션에 연결된다. 삭제는 현재 세션의 해당 FID만 제거하며, 없는 FID에도 `204`를 반환한다. 두 API에 별도 query/header/cookie 또는 응답 body/header는 없다. 형식 오류는 `400 INVALID_NOTIFICATION_DEVICE_REQUEST`, 만료·무효 세션은 `401 AUTHENTICATION_FAILED`, 등록 충돌은 `409 NOTIFICATION_DEVICE_CONFLICT`, 암호화 설정 부재 등은 `503 NOTIFICATION_UNAVAILABLE`이다.

유효한 refresh token으로 로그아웃하면 해당 세션 기기 등록을 삭제하고, 토큰 없는 로그아웃은 기존 `204` 무동작 계약에 따라 기기를 해제하지 않는다. refresh 시 세션 연결을 새 세션으로 옮기고, 탈퇴 시 모든 기기 등록을 제거한다. 발송 결과는 수신자 없음, 기기 없음, 일부 실패를 별도 상태로 저장한다. FCM payload의 `notificationId`를 클라이언트 중복 표시 억제 키로 사용한다. FCM 수락은 단말 표시 확인을 뜻하지 않으며 응답 유실 뒤 재시도 시 같은 알림이 다시 도착할 수 있다. dev 발송은 최초 수신자 확정 때와 각 기기 전송 직전에 Firebase 서비스 계정의 프로젝트 ID가 기대값과 일치해야 한다. 기본 정책은 승인된 테스트 사용자 allowlist도 요구한다. dev에서 `NOTIFICATION_DEV_ALLOW_ALL_RECIPIENTS=true`를 명시한 경우에만 사용자 ID 목록 검사를 생략하며 프로젝트 일치 검사는 유지한다. 하나라도 일치하지 않으면 FCM 호출 전에 작업을 차단하고 안전 경보를 발생시킨다. FCM과 비밀 키가 준비되지 않은 환경은 기본적으로 발송을 비활성화한다.

이 문서는 클라이언트 개발자와 AI agent가 YAPP Plus Backend의 공개 HTTP 계약을 빠르게 파악하기 위한 저장소 문서다. 실행 중인 애플리케이션의 기계 판독 가능한 계약은 OpenAPI JSON/YAML이며, 대화형 문서는 Swagger UI에서 확인한다.

허용된 브라우저 Origin에는 인증 필터가 반환하는 `401`, `403`, `503`에도 `Access-Control-Allow-Origin`과 `Access-Control-Allow-Credentials: true`가 포함된다. 미허용 Origin의 CORS 요청은 허용 헤더 없이 거부된다.

### 세션 자동 알림과 일정 화면 이동

`GET /api/users/me/notifications`의 `type`은 `GENERAL|POST|SESSION_REMINDER`다. 기존 `postId`와 함께 `sessionId`·`reminderKind`·`navigationTarget`도 항상 응답하고, 세션 자동 알림 외에는 신규 세 필드가 null이다. 자동 알림은 `postId=null`, `sessionId`는 일정 조회에 사용할 세션 ID, `navigationTarget=SESSION_SCHEDULE`이며 별도 알림 상세·읽음 API는 없다.

```json
{ "id": 25, "content": "오늘 세션 출석이 아직 확인되지 않았어요.", "sentDate": "2026-11-21", "type": "SESSION_REMINDER", "postId": null, "sessionId": 42, "reminderKind": "AFTER_REGULAR_START", "navigationTarget": "SESSION_SCHEDULE" }
```

| reminderKind | 세션·예정 시각 (Asia/Seoul) | 내용 | 대상 |
|---|---|---|---|
| `DAY_BEFORE_REGULAR` | REGULAR 전날 18:00 | `내일 세션이 있어요.` + 줄바꿈 + `내일 HH:mm, 정기 세션이 열려요. 늦지 않게 와 주세요.` | 해당 세션 기수의 활성 승인 PLAYER 전체 |
| `BEFORE_ATTENDANCE_END` | REGULAR·TEAM 종료 10분 전 | `10분 뒤에 출석 체크가 끝나요. 얼른 출석해 주세요.` | 해당 세션 기수 미출석 PLAYER |
| `AFTER_REGULAR_START` | REGULAR 시작 10분 후 | `오늘 세션 출석이 아직 확인되지 않았어요.` | 해당 세션 기수 미출석 PLAYER |

미출석 알림 2종은 실제 체크인, 운영진의 최종 수동 정정(UNDECIDED 제외), 접수된 ABSENT 보고가 있는 사람을 제외한다. 결석 보고의 48시간 감점 자격과 알림 제외는 별개다. TEAM은 현재 팀 미배정·삭제 팀, 최신 PENDING 사진에 참석 선택된 사람(현재 팀 이동과 무관한 제출 스냅샷 기준), 현재 팀의 최신 APPROVED 사진으로 사용자 재제출이 불가능한 미선택자·신규 합류자도 제외한다.

기존 1분 주기 발송 worker가 처리하며 정확한 초 단위 수신은 보장하지 않는다. 세션·종류별 논리 발송은 한 번이고 목록 기록은 기기 없음·FCM 실패와 무관하다. 최초 활성화 이전 예정 알림은 소급하지 않으며 장애 후에는 만료 전만 복구한다. 전날 알림은 세션일 자정(KST), 나머지는 세션 종료 시 만료한다. 종료 10분 전이 시작 전인 짧은 세션은 해당 알림을 생략하고, 시작 10분 후가 종료 이상이면 시작 후 알림을 생략한다. 20분 정기 세션에서 두 알림 시각이 같아도 두 종류를 각각 제공한다.

수신자 확정 전 일정 변경은 본문·시각에 반영한다. 목록에 논리 발송한 후에는 내용을 바꾸거나 같은 종류를 다시 발송하지 않고, 시작·종료 시각 변경이나 삭제·출석 마감 시 남은 푸시를 중단한다. 사용자 자격·출결도 claim과 FCM 호출 직전 재검사한다. 이미 생성된 목록 항목은 유지된다. 운영진 일반 알림 이력·예약 취소에는 시스템 자동 알림을 포함하지 않는다.

FCM 세션 알림 data는 `notificationId`, `source=SESSION_REMINDER`, `sessionId`, `reminderKind`, `navigationTarget=SESSION_SCHEDULE`를 문자열로 제공한다. Android TTL·iOS `apns-expiration`은 해당 만료 시각으로 제한한다. 기존 일반 알림·공지 푸시 payload는 유지한다. 외부 전송 성공과 DB 결과 저장은 원자화할 수 없어 장애 재시도 시 물리 푸시가 중복될 가능성은 있으며 안정된 `notificationId`를 전달한다.

## 문서 접근 경로

| 문서 | 경로 |
| --- | --- |
| Swagger UI | `/swagger-ui.html` |
| OpenAPI JSON | `/v3/api-docs` |
| OpenAPI YAML | `/v3/api-docs.yaml` |

- API base path: `/api`
- 브라우저 CORS는 배포 환경의 설정과 CloudFormation 가드가 정한다. 전환된 개발 경로는 개발용 웹·어드민 Worker origin을 요구한다. 운영자 배포는 GitHub `prod` Environment에서 운영용 웹·어드민 origin을 사용한다. 배포 가드는 두 경로에서 해당 origin 목록에 `http://localhost:3000`~`http://localhost:3004`를 함께 포함하는 구성도 허용한다. origin은 끝의 `/` 없이 정확히 일치해야 하며 API와 이미지 S3에 같은 목록을 적용한다. 변경은 해당 환경 배포 후 반영된다. [환경 매핑 및 배포 근거](SYSTEM_DESIGN.md#github-actions와-배포)
- Content-Type: 별도 표기가 없으면 `application/json`
- 현재 API version 표기: `v1`
- Springdoc은 `/api/**`만 공개 API 문서 대상으로 수집한다.
- 운영 환경에서 Swagger/OpenAPI endpoint를 외부에 노출할지는 별도 보안·배포 정책으로 결정한다.

## 계약 원칙

- Controller와 HTTP DTO 및 Swagger annotation이 실행 계약의 원본이다.
- 이 파일은 사람이 읽는 설명과 타 개발팀 AI agent용 색인이다.
- API path, method, request/response field, 필수 여부, enum, status, error code, cookie/header, 인증 또는 redirect가 바뀌면 Swagger와 이 파일을 같은 작업에서 수정한다.
- 공유 DTO, 공통 오류, OIDC 상태, cookie 또는 session 정책 변경이 다른 API에 미치는 영향도 함께 확인한다. 변경 작업을 끝내기 전에 Controller의 메서드·경로와 생성된 `/v3/api-docs`를 이 문서의 API 목록 및 상세 계약과 대조한다. 인증·기능 설정에 따른 노출 차이와 실행하지 못한 검증은 작업 결과에 기록한다.
- 예시의 `<...>` 값은 실제 credential이 아닌 placeholder다.
- OpenAPI 컴포넌트에서 인증 토큰 DTO는 `AuthSessionResponse`, 어드민 일정 항목 DTO는 `AdminSessionResponse`다. `SessionListResponse.sessions[]`는 `AdminSessionResponse`를 참조한다.
- OpenAPI `required`는 JSON에 필드가 존재해야 함을 뜻한다. `null`을 허용하는 필드는 필수 필드여도 `null`이 될 수 있으며, nullable enum은 enum 값 또는 JSON `null`을 허용한다. 기본값이 있는 요청 필드는 생략할 수 있다.

## 공통 응답 모델

### AuthenticationResponse

인증 결과는 `result`로 구분한다.

<a id="기존-user-로그인-또는-가입-완료"></a>

#### 기존 사용자 로그인 또는 가입 완료

```json
{
  "result": "SIGNED_IN",
  "user": {
    "id": 1,
    "name": "홍길동",
    "phoneNumber": "+821012345678"
  },
  "session": {
    "accessToken": "<access-token>",
    "refreshToken": "<refresh-token>",
    "expiresIn": 3600
  },
  "registrationToken": null,
  "expiresIn": null
}
```

- Native 응답은 `session.refreshToken`을 body에 포함한다.
- Web cookie 흐름은 refresh token을 HttpOnly cookie로 전달하며 `session.refreshToken`을 `null`로 응답한다.

<a id="신규-user로-가입-필요"></a>

#### 신규 사용자 가입 필요

```json
{
  "result": "SIGNUP_REQUIRED",
  "user": null,
  "session": null,
  "registrationToken": "<registration-token>",
  "expiresIn": 600
}
```

- Native 응답은 `registrationToken`을 body에 포함한다.
- Web callback은 registration token을 HttpOnly cookie로 전달한 뒤 프론트엔드로 redirect한다.
- registration token은 일회용이며 만료 시간이 있다.

### ErrorResponse

`code`는 JSON 문자열이며, OpenAPI의 `ErrorResponse.code.enum`은 API 원본의 `ApiErrorCode` 목록으로 생성한다. Apple 인증·가입과 계정 변경 알림의 오류도 이 공통 enum에 포함된다.

| code | HTTP 상태 | 적용 및 클라이언트 처리 |
| --- | --- | --- |
| `APPLE_REVOKE_PENDING` | 503 | Native 인증·callback·handoff·가입에서 이전 토큰 철회 대기. `Retry-After: 300` 이후 새 Apple 인증부터 시작 |
| `APPLE_UNAVAILABLE` | 503 | Apple 인증·가입의 일시 장애 또는 Browser 로그인 비활성화. 이 오류 자체에는 `Retry-After`가 없으며, 활성 흐름의 일시 장애라면 새 인증으로 재시도 |
| `APPLE_NOTIFICATION_INVALID` | 400 | 서버 간 계정 알림의 JSON 또는 JWS 검증 실패 |
| `APPLE_NOTIFICATION_UNAVAILABLE` | 503 | 서버 간 계정 알림의 Apple 공개키 조회 일시 장애. 같은 payload로 재시도 |
| `APPLE_NOTIFICATION_FAILED` | 500 | 서버 간 계정 알림 저장 실패 |

마지막 세 코드는 Apple 서버 간 웹훅 응답용이다. iOS 앱에서 해당 웹훅을 호출하지 않는다.

```json
{
  "code": "AUTHENTICATION_STATE_INVALID",
  "message": "Authentication state is invalid or expired."
}
```

클라이언트는 `message` 문자열이 아니라 `code`로 분기한다.
4xx/5xx 응답 본문은 별도 표기가 없으면 이 `ErrorResponse` 형식이다. OpenAPI의 `code` enum에는 실제 HTTP 경계에서 반환하는 세션·출석·팀·공지·회원 승인·인증 오류 코드가 포함된다. 각 operation의 오류 상태와 가능한 코드는 OpenAPI 응답 설명에서 확인한다.
`POST /api/users`는 필요한 경우에만 선택적 `fieldErrors` 배열을 추가한다. 다른 endpoint의 오류 응답에는 이 필드가 없다. 배열 항목은 `field`(`name` 또는 `phoneNumber`), 기계 판독용 `code`와 표시용 `message`로 구성된다.

| HTTP status | code | 의미 |
| --- | --- | --- |
| `400 Bad Request` | `INVALID_REQUEST` | JSON, parameter, enum 또는 전화번호 형식 등 요청 값이 올바르지 않음 |
| `401 Unauthorized` | `AUTHENTICATION_FAILED` | Provider credential, nonce 또는 필수 인증 토큰 검증 실패 |
| `401 Unauthorized` | `AUTHENTICATION_STATE_INVALID` | state, handoff, registration token 또는 refresh token이 만료·폐기·소비됨 |
| `401 Unauthorized` | `STAFF_AUTHENTICATION_FAILED` | 어드민 로그인 정보 또는 어드민 액세스 토큰 검증 실패 |
| `409 Conflict` | `USER_ALREADY_EXISTS` | 동일 OIDC identity 또는 전화번호를 가진 사용자가 이미 존재함 |
| `500 Internal Server Error` | `USER_REGISTRATION_FAILED` | 가입 저장 중 분류할 수 없는 영속성 오류 |

## 인증 경계

- 일반 사용자는 Kakao/Apple/Google OIDC로 인증하고 OpenAPI의 `userBearerAuth` access token을 일반 사용자 API에서 사용한다.
- 어드민 계정은 DBA가 발급한 독립 계정으로 인증하고 `staffBearerAuth` access token을 `/api/admin/**`에서만 사용한다.
- 사용자와 어드민 계정은 서로 연결되지 않으며 어느 한쪽의 access token을 다른 경계에서 사용할 수 없다.
- `POST /api/admin/auth/sessions`만 인증 없이 호출할 수 있다. 그 밖의 `/api/admin/**` 요청은 유효한 어드민 액세스 토큰이 없으면 `401 STAFF_AUTHENTICATION_FAILED`로 거부된다.
- 인증된 어드민 계정은 기수 구분 없이 모든 어드민 기능에 접근한다. 어드민 계정 생성·비밀번호 재설정·삭제 API는 제공하지 않는다.

## Cookie 계약

기본 cookie 이름은 환경 설정으로 변경될 수 있다.

| 용도 | 기본 이름 | 속성 |
| --- | --- | --- |
| Web refresh token | `yapp_refresh_token` | `HttpOnly`, `Path=/`, 환경별 `Secure`, 기본 `SameSite=LAX`, refresh TTL |
| Web registration token | `yapp_registration_token` | `HttpOnly`, `Path=/`, 환경별 `Secure`, 기본 `SameSite=LAX`, registration TTL |

- Web 가입 완료 시 registration cookie를 만료시키고 refresh cookie를 발급한다.
- Web session 갱신 시 refresh token을 회전시키고 새 refresh cookie를 발급한다.
- Web 로그아웃 시 refresh cookie를 만료시킨다.

## 플랫폼별 OIDC 진입점

| 플랫폼 | Kakao | Apple | Google |
| --- | --- | --- | --- |
| Android Native | Native ID Token endpoint | Browser authorization → Android handoff | Native ID Token endpoint |
| iOS Native | Native ID Token endpoint | Native ID Token + authorization code endpoint | Native ID Token endpoint |
| Web | Browser authorization/callback | Browser authorization/form_post callback | Browser authorization/callback |

### 어드민 세션 출석 목록

`GET /api/admin/generations/{generationId}/sessions/{sessionId}/attendance`는 어드민 Bearer 인증을 요구한다. 선택 query `size`는 양수이며 기본 20이다. 선택 query `cursor`는 이전 응답의 `nextCursor`를 사용하며 해당 membershipId보다 큰 회원부터 조회한다. body와 cookie는 없다.

`200` 응답은 `{ "items": [...], "nextCursor": null|number }`다. `items`의 각 항목은 `membershipId`, `userName`, nullable `position`, nullable `latestReportType`, nullable `latestReportReason`, nullable `checkedInAt`, nullable `earlyLeaveAt`, `status`, nullable `scoreDelta`, `badgeVerified`, nullable `badgeVerifiedAt`을 포함한다. 시각은 ISO-8601 UTC다. 지정 기수의 현재 PLAYER를 membershipId 오름차순으로 반환하며 출석 행이 없으면 실제 membershipId와 `UNDECIDED`, null 점수를 반환한다. 보고는 최신 제출 시각과 ID 순으로 선택하고 레거시 지각 종류는 `LATE`로 표시한다. 마감 전에는 예상 점수, 마감 후에는 저장된 확정 점수를 반환한다. `attendanceRegistered`는 출결 행 존재 여부다. `false`이면 출결 미등록으로 표시할 수 있으며 누적 점수에는 포함되지 않는다. 세션 상태·회원 목록·계산용 사전 보고는 같은 읽기 스냅샷에서 조회한다.

추가 페이지가 있으면 `nextCursor`는 마지막 반환 항목의 membershipId이며, 마지막 페이지와 빈 페이지에서는 null이다. 정상 응답에 추가 header는 없다. 잘못된 형식의 query/path 또는 양수가 아닌 size는 `400`, 유효하지 않은 어드민 인증은 `401 STAFF_AUTHENTICATION_FAILED`, 기수에 속한 유효한 세션이 없으면 `404 ATTENDANCE_SESSION_NOT_FOUND`, 저장소 조회 실패는 `503 ATTENDANCE_UNAVAILABLE`로 응답한다. size 검증 오류의 코드는 `INVALID_ATTENDANCE_REQUEST`다.

## API 목록

| Method | Path | 설명 |
| --- | --- | --- |
| `POST` | `/api/auth/oidc/kakao/native-authentications` | Kakao Native OIDC 인증 |
| `POST` | `/api/auth/oidc/google/native-authentications` | Google Android/iOS Native OIDC 인증 |
| `POST` | `/api/auth/oidc/apple/native-authentications` | Apple iOS Native OIDC 인증 |
| `GET` | `/api/auth/oidc/kakao/authorization-requests` | Kakao Web 로그인 시작 |
| `GET` | `/api/auth/oidc/google/authorization-requests` | Google Web 로그인 시작 |
| `GET` | `/api/auth/oidc/apple/authorization-requests` | Apple Web/Android 로그인 시작 |
| `GET` | `/api/auth/oidc/kakao/callback` | Kakao Web callback |
| `GET` | `/api/auth/oidc/google/callback` | Google Web callback |
| `POST` | `/api/auth/oidc/apple/callback` | Apple Web/Android form_post callback |
| `POST` | `/api/auth/oidc/apple/notifications` | Apple 계정 변경 JWS 수신 (기본 비활성) |
| `POST` | `/api/auth/oidc/mobile-handoffs` | Android handoff code 소비 |
| `POST` | `/api/users` | OIDC 가입 완료 및 사용자 생성 |
| `POST` | `/api/auth/session-renewals` | 세션 갱신과 refresh token 회전 |
| `DELETE` | `/api/auth/sessions/current` | 현재 세션 로그아웃 |
| `GET` | `/api/users/me` | 사용자 본인 프로필 조회 |
| `DELETE` | `/api/users/me` | 앱 탈퇴 |
| `POST` | `/api/admin/auth/sessions` | 독립 어드민 계정 로그인 및 어드민 액세스 토큰 발급 |
| `DELETE` | `/api/admin/auth/sessions/current` | 현재 어드민 계정 세션 로그아웃 |
| `GET` | `/api/admin/generations` | STAFF가 관리 가능한 전체 기수 목록 조회 |
| `GET` | `/api/admin/generations/{generationId}` | 기수 상세 및 활동 기간 조회 |
| `GET` | `/api/admin/gatherings/{gatheringId}/certification-status/{weekNumber}/posts` | 어드민 주차별 인증 글 목록 |
| `GET` | `/api/admin/gatherings/{gatheringId}/certification-status/{weekNumber}` | 어드민 소모임 지정 주차 인증 상세 조회 |
| `GET` | `/api/sessions/current-week` | 현재 활동 기수의 오늘 우선·가까운 미래 홈 세션, 출석 UI 상태와 출결 판정 조회 |
| `GET` | `/api/generations` | 승인된 앱 사용자의 전체 기수 선택 목록 조회 |
| `PATCH` | `/api/gatherings/{gatheringId}/posts/{postId}/comments/{commentId}` | 소모임 활동 인증 글의 본인 댓글 본문 수정 |
| `GET` | `/api/gatherings` | 앱 모임 목록 조회 |
| `GET` | `/api/admin/gatherings` | 어드민 소모임 목록과 탭별 집계 조회 |
| `POST` | `/api/admin/gatherings/thumbnail-images/presign` | 어드민 소모임 대표 이미지 업로드 URL 발급 |
| `GET` | `/api/admin/impromptus` | 어드민 번개 목록 |
| `GET` | `/api/admin/impromptus/{impromptuId}` | 어드민 번개 상세 조회 |
| `PUT` | `/api/admin/impromptus/{impromptuId}/hide` | 어드민 번개 숨김 |
| `DELETE` | `/api/admin/impromptus/{impromptuId}/hide` | 어드민 번개 숨김 해제 |
| `POST` | `/api/impromptus/thumbnail-images/presign` | 앱 번개 대표 사진 업로드 예약 |
| `POST` | `/api/impromptus` | 앱 번개 생성 |
| `POST` | `/api/impromptus/{impromptuId}/record-photos/presign` | 앱 번개 기록 사진 업로드 예약 |
| `POST` | `/api/impromptus/{impromptuId}/records` | 앱 번개 기록 등록 |
| `GET` | `/api/impromptus/{impromptuId}/records` | 앱 번개 기록 목록 조회 |
| `PUT` | `/api/impromptus/{impromptuId}` | 방장의 앱 번개 수정 |
| `PUT` | `/api/impromptus/{impromptuId}/recruitment/reopen` | 방장의 앱 번개 추가 모집 |
| `POST` | `/api/impromptus/{id}/participants` | 앱 번개 참여 |
| `DELETE` | `/api/impromptus/{impromptuId}` | 방장의 앱 번개 삭제 |
| `DELETE` | `/api/impromptus/{impromptuId}/participants/me` | 내 앱 번개 참여 취소 |
| `GET` | `/api/impromptus/{impromptuId}` | 앱 번개 상세 조회 |
| `GET` | `/api/impromptus/{id}/participants` | 앱 번개 참여 멤버 조회 |
| `GET` | `/api/impromptus/{id}/thumbnail-image` | 앱 번개 대표 사진 조회 URL 재발급 |
| `POST` | `/api/admin/gatherings` | 어드민 소모임 생성과 참여 대상 지정 |
| `PUT` | `/api/admin/gatherings/{gatheringId}` | 소모임 기본 정보·명단 수정 |
| `DELETE` | `/api/admin/gatherings/{gatheringId}/members/{userId}` | 어드민 소모임 멤버 제외 |
| `POST` | `/api/admin/gatherings/{gatheringId}/end` | 어드민 소모임 조기 종료 |
| `DELETE` | `/api/admin/gatherings/{gatheringId}` | 어드민 소모임 삭제 |
| `GET` | `/api/admin/gatherings/{gatheringId}/members` | 어드민 소모임 멤버 목록 조회 |
| `PUT` | `/api/admin/gatherings/{gatheringId}/members/{userId}` | 어드민 소모임 멤버 추가 |
| `GET` | `/api/gatherings/{gatheringId}/participants` | 앱 소모임 참여자와 현재 인원·정원 조회 |
| `GET` | `/api/gatherings/{gatheringId}/activity` | 주차별 인증 현황과 인증 글 조회 |
| `GET` | `/api/gatherings/{gatheringId}/posts/{postId}` | 인증 글 상세 조회 |
| `POST` | `/api/gatherings/{gatheringId}/posts` | 소모임 활동 인증 글 작성 |
| `POST` | `/api/gatherings/{gatheringId}/post-photo-uploads` | 인증 글 작성 사진 업로드 예약 |
| `PUT` | `/api/gatherings/{gatheringId}/posts/{postId}` | 소모임 활동 인증 글 수정 |
| `POST` | `/api/gatherings/{gatheringId}/posts/{postId}/photo-uploads` | 인증 글 수정 사진 업로드 예약 |
| `GET` | `/api/admin/gatherings/{gatheringId}/certification-status` | 어드민 진행 중·종료 소모임 주차별 인증 현황 조회 |
| `DELETE` | `/api/gatherings/{gatheringId}/posts/{postId}` | 앱 소모임 본인 활동 인증 글 삭제 |
| `GET` | `/api/gatherings/{gatheringId}/posts/{postId}/comments` | 앱 소모임 활동 인증 글의 댓글 목록 조회 |
| `POST` | `/api/gatherings/{gatheringId}/posts/{postId}/comments` | 앱 소모임 활동 인증 글에 댓글 작성 |
| `GET` | `/api/app-versions/minimum` | 플랫폼별 최소 지원 앱 빌드 공개 조회 |
| `GET` | `/api/generations/current/sessions` | 현재 활동 기수의 전체 세션 일정 조회 |
| `GET` | `/api/attendance-history` | 현재 기수 PLAYER의 본인 출석 이력과 세션 진행 요약 조회 |
| `GET` | `/api/attendance-reports/current-week` | 홈 선택 세션의 본인 최신 사전 보고 조회 |
| `PUT` | `/api/attendance-reports/{reportId}` | 본인 활성 사전 보고 전체 교체 |
| `POST` | `/api/attendance-reports` | 사용자 앱 사전 보고 제출 |
| `POST` | `/api/attendance-verifications` | 사용자 앱 4자리 출석 코드 인증 |
| `GET` | `/api/attendance-scores/me` | 현재 기수 본인의 마감 출결 점수와 횟수 조회 |
| `GET` | `/api/admin/generations/{generationId}/attendance-statistics` | 기수별 승인 회원의 확정 출석 통계 조회 |
| `GET` | `/api/admin/generations/{generationId}/memberships/{membershipId}/attendance-statistics` | 회원별 마감 감점 사건 조회 |
| `POST` | `/api/sessions/{sessionId}/team-attendance-photos/presign` | TEAM 출석 사진 업로드 URL 발급 |
| `POST` | `/api/sessions/{sessionId}/team-attendance-photos` | TEAM 출석 사진 최종 제출 |
| `GET` | `/api/sessions/{sessionId}/team-attendance-photos/feed` | 해당 기수의 세션별 승인 사진 상세 피드 조회 |
| `GET` | `/api/admin/generations/{generationId}/sessions/{sessionId}/attendance` | 어드민 세션 출석 현황 조회 |
| `GET` | `/api/admin/generations/{generationId}/sessions/{sessionId}/attendance/{membershipId}` | 어드민 회원별 출결 상세·사건 이력 조회 |
| `PATCH` | `/api/admin/generations/{generationId}/sessions/{sessionId}/attendance/{membershipId}` | 어드민 출결 상태 강제 변경 |
| `PATCH` | `/api/admin/generations/{generationId}/sessions/{sessionId}/attendance/{membershipId}/badge` | 어드민 명찰 전달 기록 토글 |
| `POST` | `/api/admin/generations/{generationId}/sessions/{sessionId}/attendance/close` | 세션 출석 마감 |
| `POST` | `/api/admin/generations/{generationId}/sessions/{sessionId}/attendance/close/cancel` | 세션 출석 마감 취소 |
| `GET` | `/api/sessions/{sessionId}/team-members` | TEAM 사진 참석자 선택용 현재 본인 팀원 조회 |
| `GET` | `/api/sessions/current-week/team-attendance-photos` | 이번 주에 시작한 TEAM 세션의 팀별 인증 현황 조회 |
| `GET` | `/api/sessions/{sessionId}/team-attendance-photos` | 사용자 본인 팀의 최신 제출 사진·업로드 정보 조회 |
| `GET` | `/api/generations/{generationId}/team-attendance-photos` | 앱 기수별 팀 세션 승인 사진 모아보기 |
| `GET` | `/api/admin/generations/{generationId}/sessions/{sessionId}/team-attendance-photos` | 운영진 TEAM 사진·팀원 보고 조회 |
| `POST` | `/api/admin/generations/{generationId}/sessions/{sessionId}/team-attendance-photos/{photoId}/decision` | 운영진 TEAM 사진 승인·거절 |
| `POST` | `/api/admin/generations/{generationId}/roster-registrations` | 기수 사전 명단 1~1,000행 일괄 등록·정정 |
| `GET` | `/api/admin/generations/{generationId}/roster-entries` | 기수의 사용 가능한 사전 명단 20건 커서 조회 |
| `GET` | `/api/admin/membership-approvals` | 가입 심사 대기·거절 회원 조회 |
| `GET` | `/api/admin/membership-approvals/{memberId}` | 가입 대기 회원 상세 조회 |
| `GET` | `/api/admin/users/{userId}/retained-history` | 탈퇴 사용자 보존 사유 이력 조회 |
| `GET` | `/api/admin/membership-approvals/{memberId}/roster-candidates` | 기수 명단 매칭 후보 조회 |
| `POST` | `/api/admin/membership-approvals/{memberId}/approve` | 회원 승인 및 기수 소속 생성 |
| `POST` | `/api/admin/membership-approvals/{memberId}/reject` | 회원 거절 및 사유 기록 |
| `GET` | `/api/admin/generations/{generationId}/members` | 승인 회원 목록·필터·커서 조회 |
| `GET` | `/api/admin/generations/{generationId}/members/{memberId}` | 승인 회원 상세·정정 이력 |
| `PUT` | `/api/admin/generations/{generationId}/members/{memberId}` | 회원 상태·직군 정정 |
| `GET` | `/api/admin/generations/{generationId}/member-team-options` | 필터용 활성 팀·활동회원 수 |
| `POST` | `/api/admin/generations/{generationId}/sessions` | 기수 세션 한 건 등록 |
| `PUT` | `/api/admin/generations/{generationId}/sessions/{sessionId}` | 기수 세션 정보 전체 수정 |
| `GET` | `/api/admin/generations/{generationId}/sessions` | 기수 세션 목록 및 출결 요약 조회 |
| `DELETE` | `/api/admin/generations/{generationId}/sessions/{sessionId}` | 미시작 세션 soft delete |
| `POST` | `/api/admin/generations/{generationId}/teams` | 팀 생성 및 최초 팀원 배정 |
| `GET` | `/api/admin/generations/{generationId}/teams` | 활성 팀 목록과 팀원 조회 |
| `GET` | `/api/admin/generations/{generationId}/teams/{teamId}` | 팀 상세 조회 |
| `PUT` | `/api/admin/generations/{generationId}/teams/{teamId}` | 팀 이름·서비스명 수정 |
| `DELETE` | `/api/admin/generations/{generationId}/teams/{teamId}` | 팀 삭제 표지와 미탈퇴 팀원의 배정 해제(버전 입력 없음) |
| `GET` | `/api/admin/generations/{generationId}/team-member-candidates` | 해당 기수 탈퇴하지 않은 팀원 후보 조회 |
| `PUT` | `/api/admin/generations/{generationId}/teams/{teamId}/members` | 팀원 전체 교체 및 원자적 이동 |
| `POST` | `/api/admin/generations/{generationId}/post-images/presign` | 공지 이미지 S3 업로드 URL 발급 |
| `GET` | `/api/posts` | 사용자 열람 가능 공지 목록 조회 |
| `GET` | `/api/posts/{postId}` | 사용자 공지 상세 조회 |
| `PUT` | `/api/posts/{postId}/read` | 사용자 공지 읽음 처리 |
| `POST` | `/api/admin/generations/{generationId}/posts` | 공지 즉시 게시 |
| `GET` | `/api/admin/generations/{generationId}/posts` | 공지 최신순 cursor 목록 조회 |
| `GET` | `/api/admin/generations/{generationId}/posts/{postId}` | 공지 일반 상세 조회 |
| `GET` | `/api/admin/generations/{generationId}/posts/{postId}/recipients` | 공지 수신자·읽음 현황 조회 |
| `PATCH` | `/api/admin/generations/{generationId}/posts/{postId}` | 공지 제목·본문·이미지 수정 |
| `DELETE` | `/api/admin/generations/{generationId}/posts/{postId}` | 공지 삭제 및 첨부 정리 작업 등록 |
| `POST` | `/api/admin/generations/{generationId}/sessions/{sessionId}/attendance-code` | 세션 출석 코드 발급 및 PLAYER 출석 대상 생성 |
| `GET` | `/api/admin/generations/{generationId}/sessions/{sessionId}/attendance-code` | 세션 현재 출석 코드 조회 |
| `POST` | `/api/admin/generations/{generationId}/sessions/{sessionId}/attendance-code/reissue` | 세션 출석 코드 재발급 |

### 어드민 출석 운영 계약

어드민 출석 조회와 네 변경 API의 `generationId`와 `sessionId`는 모두 필수 path parameter다. 세션이 해당 기수에 속하지 않거나 삭제됐다면 `404 ATTENDANCE_SESSION_NOT_FOUND`를 반환하며, 다른 기수의 출석 데이터는 조회·변경하지 않는다. 이 API는 `staffBearerAuth`가 필요하고 인증 실패는 `401 STAFF_AUTHENTICATION_FAILED`다.

정규 세션의 첫 출석 코드는 앱 출석 가능 시간과 독립적으로 발급하며 해당 기수 활동회원 중 출결 행이 없는 대상만 추가한다. 재발급은 기존 코드가 있고 미마감이며 종료 전일 때 가능하다. 앱 인증 가능 시간은 세션 일정과 현재 코드로 판단한다. [코드 발급·인증 구현](application/src/main/kotlin/backend/yappplus/attendance/application/AttendanceCommandService.kt) · [인증 시간 검증](domain/src/test/kotlin/backend/yappplus/attendance/AttendanceVerificationWindowTest.kt)

`GET /api/admin/generations/{generationId}/sessions/{sessionId}/attendance/{membershipId}`는 독립 어드민의 `Authorization: Bearer <staff-access-token>`과 양의 정수 path ID 세 개를 요구한다. 선택 query `cursor`(최대 512자)는 이전 응답의 `nextCursor`이며 body·cookie는 없다. 앱 회원의 `STAFF` 소속도 조회 대상에 포함되지만 앱 토큰은 이 운영진 API의 인증 수단이 아니다. 같은 기수의 비삭제 세션과 현재 `PLAYER|OB|COMPLETED_MEMBER|DEFERRED|STAFF` 소속만 조회한다. `WITHDRAWN`·soft delete 계정은 이 일반 조회에서 제외한다. `200`은 `{ "summary": { "membershipId", "name", "position": null, "latestReport": null, "rawAttendanceStatus": null, "badgeDistributed": false, "badgeDistributedAt": null }, "items": [], "nextCursor": null }` 형태다. `position`은 직군 또는 null이고, `latestReport`가 있으면 `{ "type": "LATE|EARLY_LEAVE|ABSENT", "reason": null|string, "submittedAt": "ISO-8601 UTC" }`이다. 출결 행이 없으면 `rawAttendanceStatus`는 null이며 저장된 `UNDECIDED`만 그 값으로 표시한다. 한 응답의 요약과 이력은 같은 DB 읽기 스냅샷이다.

이력은 최근 발생 시각·eventId 역순, 고정 20건이다. 각 `items[]`에는 필수 `eventId`, `type`, `occurredAt`, `legacy`와 종류별 nullable 필드 `reportType`, `reason`, `checkedInAt`, `earlyLeaveAt`, `previousStatus`, `nextStatus`, `badgeDistributed`, `photoId`, `photoDecision`, `photoSelected`, `applied`, `actorStaffId`가 있다. `type`은 `REPORT_SUBMITTED|APP_CHECK_IN|CODE_CHECK_IN|BADGE_DISTRIBUTED|BADGE_CANCELLED|STAFF_CORRECTION|TEAM_PHOTO_DECISION`. 기존 CODE 출석의 앱 주체를 증명할 수 없으면 `CODE_CHECK_IN`, `legacy=true`이며 알 수 없는 상태·TEAM 적용 여부는 null이다. TEAM 미선택자도 판단 사건이 남고 운영진 선행 정정으로 출결에 반영되지 않았다면 `applied=false`다. 보고 사유는 원본 자료에서 가져오며 사진 URL·다른 팀원 이름은 제공하지 않는다. 다음 페이지가 있으면 `nextCursor`를 그대로 전달한다. 페이지 사이 새 사건에 대한 전체 시점 고정은 없다. 같은 값의 명찰 PATCH 재시도는 기존 명찰 전달 시각을 보존하며 이력 사건을 추가하지 않는다.

이 상세 GET의 오류는 미인증·앱 토큰·무효 어드민 토큰 `401 STAFF_AUTHENTICATION_FAILED`, 범위 불일치/없는 세션·소속/탈퇴 `404 ATTENDANCE_DETAIL_NOT_FOUND`, 잘못되거나 다른 범위의 커서 `400 INVALID_ATTENDANCE_DETAIL_CURSOR`, 숫자가 아닌 path ID `400 INVALID_ATTENDANCE_REQUEST`, 저장소 장애 `503 ATTENDANCE_UNAVAILABLE`이다. 오류 JSON은 공통 `ErrorResponse`다.

사건 기록과 출결 변경은 같은 트랜잭션에 저장한다. 운영진 출결 정정 `PATCH .../attendance/{membershipId}` 요청 예시는 `{ "statuses": ["LATE_ONE_HOUR", "UNEXCUSED_EARLY_LEAVE_THREE_HOUR"], "reason": "선택 사유" }`다. `statuses`는 필수이고 전체 선택을 교체한다. 출석·일반 결석·무단 결석은 각각 단독 선택한다. 지각과 조퇴는 각 종류를 한 개씩 조합할 수 있다. 빈 배열은 운영진 정정을 제거하고 자동 판정 및 원본 인증 기록을 복원한다. 기존 단일 `status` 입력이나 시간 지정, 지원하지 않는 값, 중복, 다른 복수 조합은 `400 INVALID_ATTENDANCE_REQUEST`다. 성공은 `200` 빈 본문이며, 마감된 세션도 정정 가능하다. 확정 출결이 없고 소급 등록 대상이 아니거나 소급 등록에 빈 선택을 보내면 `409 ATTENDANCE_CORRECTION_CLOSED`다.

새 운영진 정정 점수는 선택값으로만 정한다. 사전 보고·원본 인증 시각·운영진 기록 시각은 이 점수를 바꾸지 않는다. `PRESENT` 0점, `ABSENT` -12점, `UNEXCUSED_ABSENT` -20점이다. `LATE_ONE_HOUR`·`EARLY_LEAVE_ONE_HOUR`는 -4점, `LATE_THREE_HOUR`·`EARLY_LEAVE_THREE_HOUR`는 -8점이다. 각각 앞에 `UNEXCUSED_`가 붙으면 1시간은 -10점, 3시간은 -14점이다. 지각 하나와 조퇴 하나를 조합하면 감점을 합산한다. 운영진 정정이 없을 때만 기존 자동 출결과 사전 보고 기준을 적용한다.

기존 규칙 및 확정 점수는 유지한다. 마감 전 `scoreDelta`는 예상값, 마감 시점에는 최종 확정값을 저장한다. 마감 후 정정은 마감 시각을 유지하고 대상 회원의 확정 점수만 즉시 갱신한다. 마감 후 가입한 해당 기수의 현재 PLAYER에게 출결 행이 없거나 기존 행이 `UNDECIDED`이고 `scoreDelta`가 null이면 비어 있지 않은 선택으로 출결을 소급 확정한다. 기존 미정 행이 있으면 같은 행 ID를 사용한다. 가입 시각을 유지하며 해당 세션의 확정 점수만 앱과 어드민 집계에 포함한다. 소급 등록에 빈 선택을 보내면 `409 ATTENDANCE_CORRECTION_CLOSED`를 반환한다. 빈 배열로 복원한 자동 상태가 미정이면 결석으로 확정한다. 기존 이력에는 변경 전 점수, 마감 후 정정 이력에는 변경 후 점수도 저장한다. 같은 마감 요청의 재시도는 점수를 바꾸지 않는다. 운영진 목록과 상세 요약의 새 `selectedStatuses`는 마지막 정정에서 선택한 상태, `effectiveStatus`는 계산 결과(두 사건 적용 시 `LATE_AND_EARLY_LEAVE`, 3시간 초과 시 `ABSENT`), `correctedAt`은 정정이 기록된 시각이다. 정정 이력에는 `previousSelectedStatuses`와 `nextSelectedStatuses`를 추가한다. 기존 단일 응답 `status`·`rawAttendanceStatus`와 이전 사건의 단일 상태는 호환 형식을 유지한다.

운영진 `POST .../attendance/close`와 세션 종료 후 예약 마감은 같은 트랜잭션에서 출결 및 점수 스냅샷을 확정한다. TEAM은 종료 전 수동 마감에 `409 TEAM_ATTENDANCE_CLOSE_TOO_EARLY`를, 종료 후 PENDING 사진이 남으면 `409 TEAM_ATTENDANCE_PENDING`을 반환한다. 예약 작업은 미심사 사진이 남은 세션을 건너뛰며 마지막 사진을 승인 또는 반려하면 다음 주기에 마감한다. 운영진은 세션 종료 후에도 마감 전까지 심사할 수 있다. 마감 중 저장 실패 시 모두 롤백하여 다시 시도할 수 있다. 이미 마감된 세션 재요청은 기존 결과를 유지한다. 예약 작업은 1분 간격이며 도입 시점 이전에 이미 종료된 세션은 자동으로 소급 마감하지 않는다. 운영진은 그 세션을 수동 마감할 수 있다. 어드민 상세의 TEAM 사진 이력에서 `automaticPhotoDecision=true`는 과거 시스템 판정 기록이며 운영진 ID는 null이다.

홈 `GET /api/sessions/current-week`는 활동회원 자격을 먼저 검사하고 어드민 운영진이 출석·지각·조퇴로 확정하면 실제 인증 시각 없이도 CHECKED_IN을 반환한다. 어드민 운영진이 결석 또는 레거시 `EXCUSED_ABSENCE`로 확정하면 보존된 실제 시각과 무관하게 NOT_OPEN으로 추가 인증을 억제한다. 미정(`UNDECIDED`)이며 운영진 지정이 없을 때의 기존 체크인·팀 심사 대기·인증 시간창 순서는 유지한다.

### 출결 보고·점수·TEAM 사진 계약

어드민 확정 출석 통계는 두 `GET` 모두 `staffBearerAuth`와 필수 path `generationId`를 사용하며 요청 body·cookie는 없다. `GET /api/admin/generations/{generationId}/attendance-statistics`는 선택 query `position`에 `PM|DESIGN|WEB|MOBILE|ANDROID|IOS|SERVER|AI_NATIVE` 중 하나를 받는다. 생략하면 승인된 비탈퇴 PLAYER·OB·COMPLETED_MEMBER·DEFERRED 소속 전체를 이름·`membershipId` 오름차순으로 페이지 없이 반환한다. `200 application/json` 예시는 `{ "items": [{ "membershipId": 7, "name": "회원", "generationNumber": 29, "position": "PM", "totalScore": 80, "attendanceCount": 0, "lateCount": 0, "absentCount": 1, "earlyLeaveCount": 0 }] }`이다. 승인 회원이 없는 유효 기수는 `{ "items": [] }`이며 한번도 PLAYER였던 적 없는 회원은 `totalScore: null`, 횟수 0이다. 현재 OB·수료·유예여도 과거 PLAYER 시기의 확정 점수는 유지한다.

`GET /api/admin/generations/{generationId}/memberships/{membershipId}/attendance-statistics`는 해당 기수 소속의 이름·기수 번호·직군·총점과 마감 세션의 감점 사건만 반환한다. 예시는 `{ "membershipId": 7, "name": "회원", "generationNumber": 29, "position": "PM", "totalScore": 80, "deductions": [{ "sessionId": 3, "sessionName": "정기 세션", "status": "ABSENT", "delta": -20, "checkedInAt": null, "earlyLeaveAt": null }] }`이다. 사건 상태는 `LATE|EARLY_LEAVE|ABSENT`이며 같은 세션의 지각·조퇴는 별도 행으로 표시한다. 각 행의 실제 체크인·퇴장 시각은 ISO-8601 UTC 시각 또는 `null`이다. 결석 행의 체크인 시각은 `null`로 표시한다. 감점값은 총점 0점 하한으로 잘라내지 않은 원 점수다. 세션 시작 시각·ID·사건 순서로 정렬한다. 삭제·미마감 세션, 진행 중 예상값, 이사회 승인 가점·감점 면제는 이번 응답에서 제외한다.

두 어드민 통계 조회는 인증 실패 `401 STAFF_AUTHENTICATION_FAILED`, 기수 없음 `404 GENERATION_NOT_FOUND`, 확정 기록·점수 불일치 `500 ATTENDANCE_SCORE_INCONSISTENT`, 저장소 오류 `503 ATTENDANCE_UNAVAILABLE`을 반환한다. 목록의 잘못된 `position`은 `400 INVALID_REQUEST`, 상세의 대상 소속 없음·기수 불일치는 `404 MEMBERSHIP_NOT_FOUND`다. 오류 JSON 형식은 공통 `ErrorResponse`다.

`GET /api/attendance-reports/current-week`는 승인된 현재 기수 PLAYER 본인의 홈 세션 활성 보고를 조회한다. 사용자 `Authorization: Bearer <access-token>`이 필요하다. `200` 예시는 `{ "reportId": 123, "types": ["LATE", "EARLY_LEAVE"], "submittedAt": "2026-10-24T05:00:00Z", "type": "EARLY_LEAVE", "reason": "필수 사유" }`다. `type`은 레거시 단일 필드이며 새 앱은 `types`를 사용한다. 구형 지각 두 종류는 `LATE`로 읽는다. 활성 묶음이 없는 과거 제출은 최신 한 건(제출 시각, 식별자 내림차순)을 보여준다. 미제출이면 `types`는 빈 배열이고 나머지 네 필드는 null이다. 과거 보고의 사유는 null일 수 있다. 세션 시작·마감 이후에도 조회할 수 있다. 대상 없음은 `404 ATTENDANCE_SESSION_NOT_FOUND`, PLAYER가 아니면 `403 ATTENDANCE_REPORT_NOT_ELIGIBLE`, 활동 기수 중복은 `409 ATTENDANCE_REPORT_SESSION_CONFLICT`다. 두 앱 API의 공통 오류는 미인증 `401 AUTHENTICATION_FAILED`, 미승인 `403 MEMBER_APPROVAL_REQUIRED`, 승인 확인 실패 `503 MEMBER_APPROVAL_CHECK_UNAVAILABLE`, DB 작업 실패 `503 ATTENDANCE_UNAVAILABLE`이다.

`PUT /api/attendance-reports/{reportId}`는 사용자 Bearer 인증과 JSON `{ "types": ["LATE", "EARLY_LEAVE"], "reason": "필수 사유" }`를 받는다. 지각·조퇴만 복수 선택할 수 있고 결석은 단독이다. 사유는 공유하는 2~30 Unicode 코드포인트 원문이며 공백만 입력할 수 없다. ID의 원래 세션에 속한 본인의 활성 보고를 전체 교체한다. 선택 집합 또는 사유가 바뀌면 최종 보고 시각을 새 서버 DB 시각으로 저장한다. 선택 순서만 다르거나 같은 내용을 재전송하면 이전 시각을 반환한다. 단, 구형 단일 조회에는 표시되지 않았던 다른 유효 유형까지 제거하는 첫 수정은 실제 변경으로 처리한다. 응답 `200`은 `reportId`, `sessionId`, `submittedAt`이다. 교체로 제거된 유형은 감점 판정에서 즉시 제외되며 제출 이력은 보존한다. 결석의 48시간 인정 조건은 최종 보고 시각으로 비교한다. 잘못된 ID 형식·조합·사유는 `400 INVALID_ATTENDANCE_REPORT`, 자신의 현재 보고 ID가 아니면 `404 ATTENDANCE_REPORT_NOT_FOUND`, PLAYER가 아니면 `403 ATTENDANCE_REPORT_NOT_ELIGIBLE`, 세션 시작·출석 마감·이미 관련 출결 인증이 진행된 경우는 `409 ATTENDANCE_REPORT_UNAVAILABLE`이다.

`POST /api/attendance-reports`는 사용자 `Authorization: Bearer <access-token>`과 JSON `{ "types": ["LATE", "EARLY_LEAVE"], "reason": "공통 사유" }`를 받는다. 허용되는 조합은 `LATE`, `EARLY_LEAVE`, 두 종류의 조합, 단독 `ABSENT`다. 단건 클라이언트는 기존 `type` 문자열을 사용할 수 있으며 두 선택 필드를 함께 보내거나, 빈 배열·중복·결석 혼합·미지원 종류를 보내면 `400 INVALID_ATTENDANCE_REPORT`다. 한 사유의 2~30 Unicode 코드포인트·원문 보존 정책은 유지된다. 성공 응답은 `200 { "sessionId": 42, "submittedAt": "2026-10-24T05:00:00Z", "reportId": 128 }`이다. 모든 항목과 이력은 세션 잠금 뒤 읽은 동일한 서버 DB 시각으로 한 트랜잭션에 저장한다. 같은 세션에 본인의 보고가 이미 있으면 `409 ATTENDANCE_REPORT_ALREADY_EXISTS`다.

보고 대상은 같은 시각 `GET /api/sessions/current-week`와 동일하다. 오늘 진행 중·예정·종료 세션을 우선하며 오늘 세션이 없으면 가장 가까운 미래 세션을 고른다. 접수는 세션 시작 전과 출석 미마감일 때 가능하다. 보고 종류와 일치하는 실제 도착·퇴장이 이미 저장된 경우 또는 보고 기한 종료는 `409 ATTENDANCE_REPORT_UNAVAILABLE`이다. 활동 기수 중복은 `409 ATTENDANCE_REPORT_SESSION_CONFLICT`, 대상 세션 변경은 `409 ATTENDANCE_REPORT_SESSION_CHANGED`, 대상 없음은 `404 ATTENDANCE_SESSION_NOT_FOUND`, 대상 PLAYER 아님은 `403 ATTENDANCE_REPORT_NOT_ELIGIBLE`이다. 미인증은 `401 AUTHENTICATION_FAILED`, 회원 미승인은 `403 MEMBER_APPROVAL_REQUIRED`, 저장소 오류는 `503 ATTENDANCE_UNAVAILABLE` 또는 `503 MEMBER_APPROVAL_CHECK_UNAVAILABLE`이다. 성공 시 별도 응답 header/cookie는 없다.

앱 조회는 기존 `type`과 `reason` 계약을 유지하며 복수 등록 상태에서는 기존 정렬 규칙대로 대표 항목 한 건을 제공한다. 어드민 출석 명단은 `items[].latestReportTypes` 배열과 `items[].latestReportSubmittedAt`을 반환하고, 개별 이력의 요약은 `summary.latestReport.types`를 반환한다. 팀 사진 조회의 `priorReports[].submittedAt`에는 종류별 최종 보고 시각이 제공되며 미보고면 null이다. 점수와 사전 보고 여부는 활성 보고를 기준으로 판단하며 이전 행은 이력에 남는다. 묶음 도입 이전 기록의 종류별 점수 판단과 이미 확정한 점수는 유지한다.

`reason`은 LATE·EARLY_LEAVE·ABSENT 모두 필수·null 불가 JSON 문자열이다. 원문이 공백만이 아니고 **2~30 Unicode 코드포인트**여야 한다. UTF-16 길이나 UTF-8 바이트 길이가 아니므로 이모지 30개도 허용한다. trim/개행 정규화는 하지 않으며 앞뒤 공백·개행·특수문자도 원문 그대로 보존하고 길이에 포함한다. NUL·단독 surrogate 등 DB 저장 불가능한 Unicode 형식은 거절한다. 과거 null 사유 이력은 보존하며 DB migration은 없다.

사유 생략·null·빈값·공백만·1자/31자 이상·비문자열, type 누락/비문자열/지원하지 않는 값, malformed JSON은 `400 INVALID_ATTENDANCE_REPORT`와 고정 `message: "출결 보고 요청이 올바르지 않습니다."`를 반환하며 요청 원문을 응답하지 않는다. 숫자·boolean을 문자열로 자동 변환하지 않는다. OpenAPI의 reason은 required/nonnullable이며 minLength=2, maxLength=30이다. 기존 401/403/404/409 및 접수·감점 정책은 유지된다.


마감 후 가입한 현재 활동회원의 출결 행이 없거나 미정·미채점이면 어드민이 비어 있지 않은 운영진 지정으로 소급 등록할 수 있다. 소급 등록한 기록은 확정 통계에 반영되며 빈 선택으로 지울 수 없다. 소급 등록 전에는 해당 마감 세션을 그 회원의 확정 통계에 포함하지 않는다. 중복 마감은 기존 확정 점수를 유지한다. [소급 등록 인수 테스트](api/src/test/kotlin/backend/yappplus/attendance/AdminAttendanceOverrideAcceptanceTest.kt)

출석 지각은 시작 60초 후부터 발생한다. 지각·조퇴가 1분 이상 1시간 이하면 사전 보고 시 `-4`, 아니면 `-10`; 1시간 초과 3시간 이하면 각각 `-8`, `-14`다. 두 사건은 합산한다. 자동 판정에서 어느 하나라도 3시간을 초과하면 결석 감점 한 번만 적용한다. 결석은 시작 48시간 전까지 보고했으면 `-12`, 아니면 `-20`이다. 새 지각·조퇴 보고는 세션 시작 전까지만 접수하며, 감점 인정에는 기존처럼 실제 도착·퇴장보다 앞선 같은 종류의 보고가 필요하다. 결석 보고도 시작 전까지 접수할 수 있지만 48시간 기한 이후 제출은 일반 결석 감점으로 인정하지 않는다. 기존 보고와 확정 점수를 소급 변경하지 않는다. 사건이 없으면 제출한 보고만으로 감점하지 않는다. 미판단 상태의 예상 점수는 `null`이며 마감 시 확정 점수 `scoreDelta`를 저장한다. 운영진이 PRESENT로 정정하면 과거 실제 시각은 감사용으로 보존하고 감점 0점·출석 1회만 반영한다. 운영진이 LATE 또는 EARLY_LEAVE로 정정한 실제 사건이 3시간을 초과하면 저장 상태를 유지하고 3시간 구간 `-8`/`-14`를 적용한다. 운영진 LATE와 보존된 조퇴 사건은 각각 감점·횟수에 반영한다. `LATE_ONE_HOUR`로 정정한 상태도 실제 도착이 3시간을 초과하면 상태는 유지하고 3시간 구간 점수를 쓴다.

`GET /api/attendance-scores/me`는 사용자 `Authorization: Bearer <access-token>`으로 현재 기수의 활동회원(`PLAYER`) 본인만 조회한다. 요청 body·query·cookie는 없다. 성공 응답은 `200 application/json`이며 예시는 `{ "generationId": 12, "totalScore": 86, "attendanceCount": 3, "lateCount": 1, "absentCount": 0, "earlyLeaveCount": 1 }`이다. 총점은 100점에 삭제되지 않은 마감 세션의 확정 `scoreDelta`를 합산해 0점 하한을 적용한다. 레거시 `EXCUSED_ABSENCE`는 출석 1회, 최종 결석은 결석 1회만 센다. 지각과 조퇴가 함께 확정되면 출석·지각·조퇴를 각각 1회 센다. 현재 기수가 없으면 `404 CURRENT_GENERATION_NOT_FOUND`, 활동 기수가 중복되면 `409 ACTIVE_GENERATION_CONFLICT`, 현재 기수 PLAYER가 아니면 `403 ATTENDANCE_SCORE_NOT_ELIGIBLE`, 확정 기록·점수 또는 당시 자격의 무결성을 입증할 수 없으면 `500 ATTENDANCE_SCORE_INCONSISTENT`다. 인증 실패는 `401 AUTHENTICATION_FAILED`다. 내부 식별자와 DB 값은 오류 응답에 포함하지 않는다.

TEAM 사진 URL 발급과 최종 제출은 모두 **세션 시작 정각 이상, 종료 시각 미만**에 허용하며 출석 마감 후에는 거절된다. 시간창 밖은 `409 TEAM_PHOTO_UNAVAILABLE`이다. 업로드 URL을 시간창 안에 발급받았어도 최종 제출은 필수 잠금 이후의 DB 시각으로 다시 판정한다. 잠금 대기 중 종료 시각을 넘겼다면 사진·예약·출결 변경 없이 거절된다. 출결 사전 보고 접수 기한과 TEAM 참석자 명단·사진 조회에는 이 시간창을 적용하지 않는다.

TEAM 사진 API의 `sessionId`는 필수 path parameter다. TEAM 세션은 출석 코드를 발급하거나 코드로 인증하지 않는다. 로그인한 해당 기수 TEAM PLAYER만 업로드할 수 있다. 사진은 JPEG/PNG, 1바이트 이상 10MB 이하, SHA-256 체크섬이 필요하다. `POST .../presign` 요청은 `{ "filename": "team.png", "contentType": "image/png", "sizeBytes": 1234, "checksumSha256": "base64-encoded-32-byte-digest" }`이며 성공 `200` 응답은 `{ "imageKey", "uploadUrl", "signedHeaders", "expiresAt" }`이다. 반환된 PUT URL에는 `signedHeaders`를 그대로 넣어 업로드한다. 이 단계는 출석 처리하지 않는다. 새 PUT URL은 5분 동안 유효하다. 탈퇴 후 이미 발급된 URL로 S3 업로드에 성공해도 최종 제출은 거절된다. `POST .../team-attendance-photos`는 `{ "imageKey", "selectedMembershipIds": [1,2] }`를 받아 S3 객체의 형식·크기·체크섬·실제 바이트를 확인한 뒤 `201`과 `{ "photoId", "submittedAt", "status": "PENDING" }`를 반환한다. 선택에는 제출자 본인이 포함되어야 하며 같은 팀의 현재 PLAYER만 선택할 수 있다. 제출 시각은 최종 제출 DB 트랜잭션 시각이고, 선택된 팀원의 도착 시각으로 사용된다. 제출 당시 팀 전체 명단과 선택 여부를 보존한다.

팀·세션당 판단 대기 또는 승인 사진은 한 건이다. 판단 대기 사진은 새 사진으로 교체할 수 있고 거절 후 세션 진행 중 재제출할 수 있다. `GET /api/admin/generations/{generationId}/sessions/{sessionId}/team-attendance-photos`는 인증된 모든 어드민 계정이 `staffBearerAuth`로 접근할 수 있다. `200` 응답의 `items[]`에는 사진 ID·팀·제출자·제출 시각·상태·`readUrl` (탈퇴자의 이름은 `null`)과 `members[]`의 회원 ID·이름 (탈퇴자는 `null`)·선택 여부·현재 또는 예상 출결 상태·LATE/EARLY_LEAVE/ABSENT별 보고 여부와 사유가 들어간다. 사진은 제출 시각·사진 ID 내림차순이고 팀원은 `membershipId` 오름차순이며, 교체·거절된 사진도 기존처럼 포함한다. 사진이 없으면 `200 { "items": [] }`다. 보고는 회원별·정규화한 종류별 최신 제출 시각·ID 기준이며 기존 지각 종류는 LATE로 합친다. 보고의 사유가 null이어도 기록이 있으면 `reported=true`다. 6개월이 지난 사진은 `readUrl=null`이다. 미인증·사용자 토큰은 `401 STAFF_AUTHENTICATION_FAILED`, 세션 없음·기수 불일치는 `404 TEAM_PHOTO_NOT_FOUND`, DB 조회 실패는 `503 ATTENDANCE_UNAVAILABLE`, URL 발급 실패는 `503 TEAM_PHOTO_STORAGE_FAILED`다. 조회는 세션→사진→팀원·출결→최신 보고를 순차 배치로 처리하고 DB 연결을 반환한 뒤 기존 S3 URL을 발급한다. `POST .../{photoId}/decision`은 `{ "decision": "APPROVED|REJECTED", "reason": "선택" }`를 받아 `200`과 `{ "photoId", "status", "decidedAt" }`를 반환한다. 제출 시간창을 지켜 접수한 사진을 승인하면 사진 제출 시각을 보존하면서 선택된 팀원을 지각 없이 정상 출석(0점)으로 처리한다. 미선택 회원은 사진에 의한 정상 출석 대상이 아니며 운영진의 개인별 정정이 우선한다. REGULAR 출결 규칙과 기존에 확정된 점수는 유지한다. 판단 대기(`PENDING`) 사진은 운영진이 승인·반려해야 한다. 사진 파일 보관 기간이 지나도 판단 대기 기록은 마감을 막는다. 미심사 건수는 사진 목록의 `PENDING` 항목 수로 확인할 수 있다.

팀 사진 승인 시 사진에 참석자로 선택됐으며 해당 기수의 승인된 현재 `PLAYER`이고 최종 출결이 출석·지각·조퇴로 인정된 사용자에게 알림을 한 번 생성한다. 앱 알림 목록에는 `type=GENERAL`, `navigationTarget=HOME`, 해당 `sessionId`와 날짜가 포함된 본문이 내려간다. FCM 제목은 ‘팀 세션 출석이 확인됐어요’이며 실제 전송은 등록된 기기와 발송 환경에 따른다. 기기 미등록 또는 푸시 실패 시에도 목록에 표시된다.


운영진 출결 정정의 최종 선택과 고정 점수 계산은 위 어드민 출석 운영 계약을 적용한다. 출결 목록의 `scoreDelta`는 미마감 예상값과 마감 후 확정값을 구분하며, 기존 버전의 명시 구간 상태는 읽기 응답에 남는다.

### 사용자 앱 출석 이력 및 진행 요약

`GET /api/attendance-history?cursor={cursor}`는 `Authorization: Bearer <access-token>`이 필수이며 요청 body, cookie, 사용자 ID parameter는 없다. `cursor`는 선택 사항인 URL-safe 불투명 문자열이다. 성공하면 `200 OK`, `Content-Type: application/json`을 반환하며 전용 응답 header나 cookie는 없다. 기본 페이지 크기는 20건이고 `startsAt DESC, sessionId DESC` 순서다. `nextCursor`가 `null`이면 마지막 페이지다. cursor는 요청 사용자와 기수에 묶이며 형식·대상·세션 기준점이 맞지 않으면 `400 INVALID_ATTENDANCE_HISTORY_CURSOR`다. 페이지 사이에 세션 시작 또는 출결 정정이 발생할 수 있으므로 새로고침은 첫 페이지부터 시작한다.

`summary.totalSessionCount`는 현재 기수의 삭제되지 않은 REGULAR·TEAM 전체 세션 수이고 `startedSessionCount`는 그중 서버 조회 시각에 시작한 세션 수다. `items`에는 시작한 세션의 `{sessionId,sessionName,attendanceDetails,staffDecisionStatus}`를 담는다. `attendanceDetails`는 `PRESENT`, `ABSENT`, `UNEXCUSED_ABSENT`, `LATE_ONE_HOUR`, `LATE_THREE_HOUR`, `UNEXCUSED_LATE_ONE_HOUR`, `UNEXCUSED_LATE_THREE_HOUR`, `EARLY_LEAVE_ONE_HOUR`, `EARLY_LEAVE_THREE_HOUR`, `UNEXCUSED_EARLY_LEAVE_ONE_HOUR`, `UNEXCUSED_EARLY_LEAVE_THREE_HOUR`, `UNDECIDED`, `EXCUSED_ABSENCE` 중 하나 또는 지각·조퇴 조합을 배열로 반환한다. 운영진의 최종 수동 선택을 우선하고, 자동 판정은 출결 시각과 활성 사전 보고에 점수 정책을 적용한다. 기존 기록에 상세 판정 근거가 부족하면 `UNDECIDED`를 반환한다. REGULAR의 `staffDecisionStatus`는 `null`; TEAM은 최신 유효 사진에 따라 `NOT_SUBMITTED|NOT_SELECTED|PENDING|APPROVED|REJECTED`다. 사진, URL, 점수와 보고 사유는 반환하지 않는다.

현재 활성 기수가 없거나 해당 기수의 요청자 기수 소속이 `PLAYER`가 아니면 `200`으로 `{ "summary": { "totalSessionCount": 0, "startedSessionCount": 0 }, "items": [], "nextCursor": null }`을 반환한다. 과거 기수 출석은 포함하지 않는다. 활성 기수가 둘 이상이면 `409 ACTIVE_GENERATION_CONFLICT`, 토큰이 없거나 무효면 `401 AUTHENTICATION_FAILED`다. 오류 본문은 공통 `ErrorResponse` JSON이다.

TEAM 사진은 비공개 S3 객체다. 운영진 및 아래 사용자 조회의 제출 당시 명단 권한자에게만 짧은 만료 URL을 제공하고, URL은 업로드 후 6개월 만료 시각을 넘지 않는다. 그 시각부터 새 열람 URL은 반환되지 않으며 정기 정리 작업이 S3의 모든 객체 버전과 삭제 표시를 제거한다. 업로드 예약 만료·교체·거절된 객체도 정리 대상이다. 잘못된 사진은 `400 TEAM_PHOTO_INVALID`, 팀 PLAYER가 아니면 `403 TEAM_PHOTO_NOT_ELIGIBLE`, 세션·사진이 없으면 `404 TEAM_PHOTO_NOT_FOUND`, 제출 시간·판단 상태 충돌은 `409 TEAM_PHOTO_UNAVAILABLE`, 저장소 오류는 `503 TEAM_PHOTO_STORAGE_FAILED`다. 사용자 인증 실패는 `401 AUTHENTICATION_FAILED`, 운영진 인증 실패는 `401 STAFF_AUTHENTICATION_FAILED`다.

## 기수별 팀 세션 사진 모아보기

`GET /api/generations/{generationId}/team-attendance-photos`는 사용자 Bearer 토큰과 양의 정수 `generationId` path parameter를 요구한다. 기수 ID는 기수 목록의 ID다. 해당 기수는 한국 날짜 기준 활동 기간 내여야 하며, 가입 승인된 해당 기수의 `PLAYER`·`STAFF`만 접근할 수 있다. 요청 본문·query·cookie는 없다.

`200` 응답은 `{ "sessions": [{ "sessionId", "title", "startsAt", "photos": [{ "photoId", "teamId", "teamName", "approvedAt", "imageUrl", "imageUrlExpiresAt" }] }] }`이고 `Cache-Control: no-store`를 적용한다. 시작 시각이 조회 시각 이하인 미삭제 TEAM 세션을 시작 시각·세션 ID 내림차순으로 반환한다. 시작한 세션이 없으면 `sessions: []`, 세션에 운영진 최종 승인 사진이 없으면 세션 제목과 `photos: []`를 반환한다. 사진은 승인 시각·사진 ID 내림차순이며 승인 시각이 없는 기존 승인 행은 마지막으로 정렬한다. 심사 대기·반려·교체·자동 승인 사진과 승인 전 팀 자리표시는 반환하지 않는다. 시각은 ISO 8601 형식이고 `approvedAt`은 저장된 승인 시각이 없으면 null이다. 버전 고정 이미지 URL은 최대 5분이며 업로드 후 6개월 보관 만료나 삭제 시 URL과 만료 시각 모두 null이다.

잘못된 기수 ID 형식은 `400 INVALID_REQUEST`, 미인증은 `401 AUTHENTICATION_FAILED`, 가입 미승인은 `403 MEMBER_APPROVAL_REQUIRED`, 기수 소속·활동 기간 불충족 또는 없는 기수는 `403 TEAM_PHOTO_NOT_ELIGIBLE`이다. 승인 확인 오류는 `503 MEMBER_APPROVAL_CHECK_UNAVAILABLE`, 목록 조회 또는 이미지 URL 발급 오류는 `503 TEAM_PHOTO_STORAGE_FAILED`다.

## 사용자 TEAM 사진 참석자 선택 명단

`GET /api/sessions/{sessionId}/team-members` — 사용자 Bearer 인증, `sessionId` 필수, 요청 본문 없음. 응답은 `Cache-Control: no-store`다.

```json
{
  "teamId": 7,
  "teamName": "팀 이름",
  "members": [
    { "membershipId": 10, "name": "본인", "position": "SERVER", "isMe": true },
    { "membershipId": 11, "name": "팀원", "position": null, "isMe": false }
  ]
}
```

모든 필드는 필수이고 `position`만 nullable이다. 세션의 기수에 속한 현재 PLAYER이며 삭제되지 않은 팀에 소속된 사용자만 호출할 수 있다. 현재 같은 팀의 활성 PLAYER를 `membershipId ASC`로 반환한다. 다른 역할과 탈퇴·soft delete 팀원은 사진 선택 대상에서 제외하지만 기존 팀 소속 이력은 변경하지 않는다. `isMe`는 요청 사용자와 일치하는 본인 한 명만 true다. `membershipId`는 사용자 ID가 아닌 기수 소속 ID이며, 사진 제출의 `selectedMembershipIds`에 사용하고 본인도 포함해야 한다.

명단 조회에는 사진 제출 시간 제한을 적용하지 않는다. 팀 이동 후에는 새 팀 명단을 반환하며, 과거 사진의 제출 당시 스냅샷 조회와 다르다. 최종 사진 제출 시 서버가 현재 팀 소속과 선택 가능 명단을 다시 확인하므로 조회 후 팀이 바뀌면 기존 명단으로 제출이 거절될 수 있다.

- `200`: 팀 이름과 현재 선택 가능 명단.
- `401 AUTHENTICATION_FAILED`: 미인증·만료·폐기된 세션.
- `403 TEAM_PHOTO_NOT_ELIGIBLE`: 해당 기수 PLAYER 아님, 팀 없음 또는 삭제된 팀.
- `404 TEAM_PHOTO_NOT_FOUND`: 없거나 삭제된 세션.
- `409 TEAM_PHOTO_UNAVAILABLE`: TEAM이 아닌 세션.
- `503 TEAM_PHOTO_STORAGE_FAILED`: 조회 실패. 내부 DB 정보는 노출하지 않는다.

## 사용자 팀 출석 사진 조회

### 이번 주 팀 세션 인증 현황

`GET /api/sessions/current-week/team-attendance-photos`는 사용자 `Authorization: Bearer <access-token>`을 요구한다. 가입 승인된 대상 기수의 `PLAYER`와 `STAFF`만 조회할 수 있다. 요청 parameter/body는 없다.

현재 활동 기수에서 KST 기준 이번 주 일요일 00:00 이후부터 요청 시각까지 시작한 삭제되지 않은 TEAM 세션을 대상으로 한다. 진행 중 세션(시작 ≤ 현재 < 종료)을 시작 시각·ID 내림차순으로 우선 선택하며, 없으면 종료 시각·시작 시각·ID 내림차순으로 종료 세션을 선택한다. 집계 대상 세션은 홈 카드와 다를 수 있다.

`200` 응답은 `Cache-Control: no-store`와 함께 `sessionId`, `sessionName`, `approvedTeamCount`, `totalTeamCount`, `teams[]`를 반환한다. 해당 기수의 삭제되지 않은 전체 팀을 ID 오름차순으로 반환하며 각 팀은 `teamId`, `teamName`, `approved`, `uploaderPosition`을 포함한다. 승인 완료 팀만 집계하고, 제출자의 해당 기수 소속에서 직군을 읽는다. 미승인 또는 직군 미등록이면 `uploaderPosition: null`이다. 팀이 없으면 두 집계는 0이며 `teams: []`다.

오류는 `401 AUTHENTICATION_FAILED`, `403 MEMBER_APPROVAL_REQUIRED` 또는 `TEAM_PHOTO_PROGRESS_NOT_ELIGIBLE`, `404 TEAM_PHOTO_NOT_FOUND`(활동 기수 또는 대상 TEAM 세션 없음), `409 ACTIVE_GENERATION_CONFLICT`, `503 MEMBER_APPROVAL_CHECK_UNAVAILABLE` 또는 `ATTENDANCE_UNAVAILABLE`이다. (HOME-01, HOME-03, MEM-02, MEM-05)

### 본인 팀 사진 상세

`GET /api/sessions/{sessionId}/team-attendance-photos` — 사용자 Bearer 인증, `sessionId` 필수, 요청 본문 없음. 응답은 `Cache-Control: no-store`다.

```json
{
  "photo": {
    "photoId": 10,
    "teamId": 7,
    "teamName": "팀 이름",
    "status": "PENDING",
    "rejectionReason": null,
    "imageUrl": "<private-presigned-url>",
    "imageUrlExpiresAt": "2026-11-23T02:05:00Z",
    "uploadedAt": "2026-11-23T01:59:00Z",
    "uploadedTime": "10:59",
    "submittedAt": "2026-11-23T02:00:00Z",
    "uploader": { "userId": 1, "name": "제출자" },
    "selectedMemberCount": 4,
    "selectedMe": true
  }
}
```

해당 세션 기수의 현재 PLAYER이며 사진 제출 당시 전체 팀원 스냅샷에 포함된 사용자만 조회한다. 참석 미선택자도 허용하며 팀 이동 후에도 스냅샷 권한을 유지한다. 신규 합류자에게 과거 사진 권한을 부여하지 않는다. 팀별 최신 제출을 먼저 선정한 뒤 권한을 확인하므로, 최신 명단에 없으면 이전 사진으로 돌아가지 않는다. 여러 과거 팀의 사진에 권한이 있으면 그중 가장 최근 제출 한 건을 반환한다. `REPLACED`는 제외하며 `PENDING`, `APPROVED`, `REJECTED`는 조회 가능하다. UI는 `PENDING`일 때 확인 중 화면을 표시한다. `photo.selectedMe`는 반환된 사진에 본인이 참석자로 선택됐는지를 나타내며, 반려 안내는 `REJECTED`이면서 `selectedMe=true`일 때 표시한다. 업로드 URL 발급·S3 PUT만으로는 사진이 제출된 것이 아니다.

`rejectionReason`은 사진이 `REJECTED`이고 운영진이 반려 사유를 저장했을 때만 그 문자열이다. `PENDING`·`APPROVED`에서는 DB에 기존 사유가 남아 있어도 `null`이고, 사유를 저장하지 않은 기존 `REJECTED` 사진도 `null`이다. 사진 객체가 있으면 이 필드는 항상 존재한다. `uploadedAt`은 실제 S3 업로드 시각, `uploadedTime`은 이를 한국 시간 `HH:mm`으로 표시한 값이다. `submittedAt`은 최종 제출 시각으로 선택된 팀원의 공통 출석 시각이며 실제 업로드 시각과 다를 수 있다. `selectedMemberCount`는 제출 당시 선택 인원이고 현재 팀원 수가 아니다. `uploader.userId`와 `name`은 업로드 주체이며 탈퇴 비식별화된 이름은 null이다. 모든 예시 필드는 항상 존재하며 `imageUrl`·`imageUrlExpiresAt`은 nullable이다. 버전 고정 URL은 최대 5분이며 업로드 후 6개월을 넘지 않는다. 기한 경과·객체 삭제 후에는 메타데이터를 보존하고 두 URL 필드는 null이다. 기존 발급 URL은 만료까지 접근될 수 있으며 만료 후 재조회하여 새 URL을 받는다.

- `200`: 조회 성공 또는 본인 팀 미제출 `{ "photo": null }`. 현재 팀이 미제출이면 다른 팀의 제출 여부와 무관하다.
- `401 AUTHENTICATION_FAILED`: 미인증·만료·탈퇴로 폐기된 세션.
- `403 TEAM_PHOTO_NOT_ELIGIBLE`: 해당 기수 PLAYER 아님, 팀 없음, 최신 제출 명단에 없음.
- `404 TEAM_PHOTO_NOT_FOUND`: 없거나 삭제된 세션.
- `409 TEAM_PHOTO_UNAVAILABLE`: TEAM이 아닌 세션.
- `503 TEAM_PHOTO_STORAGE_FAILED`: DB 조회 또는 URL 발급 실패. 내부 예외는 노출하지 않는다.

## 팀 세션 주차별 인증 사진 상세 피드

[HOME-03](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/attendance.md#home-03-팀-세션-사진-출석-원문-4-3) · [MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/members.md#mem-05-기능별-권한대상-원문-1-5)

`GET /api/sessions/{sessionId}/team-attendance-photos/feed`는 사용자 Bearer 인증과 정수 `sessionId`를 요구한다. 요청 본문·쿼리·쿠키는 없다. 가입 승인된 현재 활동 기수의 PLAYER·STAFF가 해당 기수에서 이미 시작한 TEAM 세션을 조회한다. `200` 응답은 `Cache-Control: no-store`와 `{sessionId, sessionTitle, items}`를 반환한다.

각 항목은 `photoId, teamId, teamName, uploader, uploadedAt, uploadedTime, attendedCount, teamMemberCount, imageUrl, imageUrlExpiresAt`을 제공한다. `uploader`는 `{userId, name, position}`이며 탈퇴한 업로더는 null이다. 이름·직군이 없으면 해당 필드는 null이다. `uploadedAt`은 ISO 8601 시각, `uploadedTime`은 Asia/Seoul 기준 `MM.dd HH:mm`이다. 업로드 시각과 사진 ID의 내림차순으로 어드민에서 최종 승인한 사진만 반환한다. 승인 사진이 없으면 `items: []`다. YAP-255에서 확정한 상세 피드에는 승인 전 팀의 자리표시가 없다.

`teamMemberCount`는 사진 제출 당시 팀 명단 인원이다. `attendedCount`는 그 명단의 동일 세션 출결에 운영진 정정을 우선 적용해 출석·지각·조퇴를 센 값이다. 결석·출석 인정 결석·미정 및 출결 기록이 없는 팀원은 제외한다. 버전 고정 이미지 링크는 최대 5분이며 사진 업로드 후 6개월을 넘지 않는다. 보관 만료·삭제 시 메타데이터를 보존하고 `imageUrl`과 `imageUrlExpiresAt`은 null이다.

| HTTP | 오류 코드 | 조건 |
| --- | --- | --- |
| 400 | `TEAM_PHOTO_INVALID` | 세션 ID 형식 오류 |
| 401 | `AUTHENTICATION_FAILED` | 앱 사용자 인증 실패 |
| 403 | `MEMBER_APPROVAL_REQUIRED`, `TEAM_PHOTO_NOT_ELIGIBLE` | 가입 미승인 또는 기수 소속·역할 불충족 |
| 404 | `TEAM_PHOTO_NOT_FOUND` | 세션 없음·삭제·시작 전 또는 현재 활동 기수 범위 밖 |
| 409 | `TEAM_PHOTO_UNAVAILABLE` | TEAM 세션이 아님 |
| 503 | `MEMBER_APPROVAL_CHECK_UNAVAILABLE`, `TEAM_PHOTO_STORAGE_FAILED` | 가입 승인 확인, DB 조회 또는 URL 발급 실패 |

## 사용자 앱 이번 주 세션

`GET /api/sessions/current-week`

`Authorization: Bearer <access-token>`이 필요하다. 서버는 `Asia/Seoul` 기준 오늘이 활동 기간에 포함되는 기수를 현재 활동 기수로 결정한다. 로그인 사용자가 과거 기수 OB이거나 현재 기수 소속이 없더라도 현재 활동 기수의 세션 정보는 조회할 수 있다.

요일과 무관하게 현재 활동 기수의 삭제되지 않은 REGULAR·TEAM 중 아래 순서로 한 세션을 선택한다. 모든 시간 비교는 요청당 한 번 읽은 서버 시각을 사용한다.

1. 시작 날짜에 관계없이 현재 진행 중(`시작 <= 현재 < 종료`)이면 시작 시각·ID 내림차순.
2. 오늘 진행 중 세션이 없으면 오늘 예정 세션을 시작 시각·ID 오름차순.
3. 오늘 세션이 모두 종료됐으면 종료 시각·시작 시각·ID 내림차순.
4. 오늘 시작한 세션이 없으면 날짜·주에 제한 없이 가장 가까운 미래 세션을 시작 시각·ID 오름차순. 미래 세션도 없으면 `session: null`.

오늘의 범위는 KST 자정 이상 다음 날 자정 미만이며 이전 날짜에 시작한 세션도 지금 진행 중이면 후보에 포함한다. 홈 응답의 date는 시작 날짜이고 endDate는 종료 날짜다. 오늘 종료 세션이 있으면 다음 날 세션보다 우선한다. 후보가 여러 개여도 위 정렬로 한 건을 선택한다. `weekStartDate`·`weekEndDate`는 현재 KST 달력 주(일요일~토요일)의 메타데이터이며, 선택 세션은 다음 주 이후일 수 있다. 토요일 중복 생성 제한과 실제 출석·보고 가능 시간은 별도 정책으로 유지한다.

```json
{
  "weekStartDate": "2026-10-18",
  "weekEndDate": "2026-10-24",
  "session": {
    "sessionId": 42,
    "type": "REGULAR",
    "name": "유저 플로우 리뷰",
    "date": "2026-10-24",
    "startTime": "14:00:00",
    "endTime": "18:00:00",
    "location": "DMC 첨단산업센터",
    "roadAddress": "서울특별시 마포구 월드컵북로 396",
    "latitude": 37.5823741,
    "longitude": 126.8864512,
    "detailAddress": "2층",
    "attendanceStatus": "NOT_OPEN",
    "attendanceDisplayStatus": "UNDECIDED",
    "canSubmitTeamPhoto": false
  }
}
```

오늘 시작한 세션도 가까운 미래 세션도 없으면 다음처럼 `session: null`을 반환한다.

세션이 있으면 `session.type`은 필수이며 null이 아닌 `REGULAR`(정규) 또는 `TEAM`(팀)을 반환한다. 저장된 세션 유형을 그대로 전달하므로 클라이언트는 이 값으로 화면을 구분한다. 세션이 없으면 `session: null`을 유지한다.

`session.endTime`은 필수 종료 시각이며 REGULAR·TEAM 모두 저장된 종료 시각을 한국 시간(`Asia/Seoul`)으로 변환한다. `startTime`과 같은 시간 문자열 형식(예: `18:00:00`)을 사용한다.

세션 객체의 `location`은 기존 장소명 문자열이다. `roadAddress`, `latitude`, `longitude`, `detailAddress`는 항상 응답에 존재하며 기존 REGULAR의 미등록 값과 TEAM 세션에서는 null이다. 좌표는 저장된 소수점 7자리 값이다.

```json
{
  "weekStartDate": "2026-10-18",
  "weekEndDate": "2026-10-24",
  "session": null
}
```

`attendanceStatus`는 현재 기수 자격 → 운영진의 최종 인정·결석·레거시 `EXCUSED_ABSENCE` 상태 → 해당 세션의 본인 현재 체크인 기록 → TEAM 사진 심사 결과 → 서버 시각 순서로 판정한다. `CHECKED_IN`은 출석 인증 완료를 뜻하며 정상 출석·지각·결석·점수 판정과는 다르다. 별도 `checkedInAt` 응답 필드는 추가하지 않는다.

| 값 | 의미 |
| --- | --- |
| `NOT_ELIGIBLE` | 현재 활동 기수의 `PLAYER`가 아니므로 출석 자격이 없음 |
| `NOT_OPEN` | 운영진이 결석 또는 레거시 `EXCUSED_ABSENCE`로 확정했거나, 미인증 상태에서 출석 시간이 아니거나 출석이 마감된 경우 |
| `AVAILABLE` | 현재 기수 `PLAYER`이며 미인증·미마감 상태이며 REGULAR는 시작 20분 전부터, TEAM은 시작 정각부터 종료 직전까지 |
| `CHECKED_IN` | 현재 기수 `PLAYER`가 운영진의 출석·지각·조퇴 인정을 받았거나 현재 `checked_in_at`이 있음. 운영진 결석·레거시 `EXCUSED_ABSENCE`는 제외하고 종료 후에도 유지 |
| `PENDING_APPROVAL` | TEAM의 유효한 최신 사진이 검토 중인 제출 당시 팀원. 참석 선택 여부와 관계없이 종료 후에도 유지 |
| `ABSENT` | TEAM 승인 사진의 제출 당시 팀원이지만 참석 미선택. 운영진 문의 안내 |
| `REJECTED` | TEAM 최신 반려 사진에서 참석 선택. 상세 조회로 반려 사유 확인 |

TEAM 사진 상태는 팀별 최신 제출에서 본인이 제출 당시 팀원으로 포함된 가장 최근 사진으로 판단한다. 승인 사진 미선택으로 결석 처리된 팀원은 `ABSENT`이며 팀 이동 후 다른 사진으로 자동 정정되지 않는다, `REJECTED` 사진의 선택자는 `REJECTED`이며 종료 후에도 유지한다. 반려 사진의 미선택자는 기존 시간창에 따라 `AVAILABLE` 또는 `NOT_OPEN`을 받는다. 제출 후 새로 합류한 팀원에게 과거 사진의 개인 상태를 적용하지 않는다. 승인으로 체크인이 반영되면 `CHECKED_IN`이다. 개인 수동 정정과 현재 체크인이 사진 상태보다 우선한다. `session.canSubmitTeamPhoto`는 항상 boolean이며 TEAM의 현재 팀 소속 PLAYER가 진행 시간 내, 출석 미마감, 팀 승인 사진 없음 조건을 충족하면 true다. 승인 사진의 미선택자와 REGULAR는 false다.

`session.attendanceDisplayStatus`는 세션이 있을 때 항상 포함한다. 현재 활동 기수의 PLAYER에게는 본인 출석 이력과 같은 판정 기준을 적용하며 운영진의 최신 정정을 우선한다. 출석 자격이 없으면 null이다. (HOME-01, ATT-02, ATT-05, ATT-06)

| 값 | 의미 |
| --- | --- |
| `UNDECIDED` | 판정 전 |
| `PRESENT` | 출석 |
| `LATE` | 지각 |
| `EARLY_LEAVE` | 조퇴 |
| `LATE_AND_EARLY_LEAVE` | 지각과 조퇴 모두 해당 |
| `ABSENT` | 결석 |
| `EXCUSED_ABSENCE` | 레거시 공결 |

홈의 출석 동작은 `attendanceStatus`와 `canSubmitTeamPhoto`로 제어하고, 달력 배지와 판정 안내 문구는 `attendanceDisplayStatus`를 사용한다.

- `200 OK`: 세션 객체 또는 `session: null`
- `401 AUTHENTICATION_FAILED`: access token 없음, 형식 오류, 만료, 폐기 또는 알 수 없는 token
- `404 CURRENT_GENERATION_NOT_FOUND`: 현재 활동 기간에 해당하는 기수가 없음. 앱은 이를 장애가 아닌 `현재 활동 기간이 아니에요.` 안내 상태로 표시한다.
- `409 ACTIVE_GENERATION_CONFLICT`: 활동 기간이 겹치는 기수가 둘 이상 존재함

## 사용자 앱 전체 기수 목록

`GET /api/generations`

사용자 Bearer 토큰과 `APPROVED` 승인이 필요하다. 요청 body와 query parameter는 없다. 본인 소속 여부나 활동 기간과 관계없이 과거·현재·미래 기수를 기수 번호 내림차순으로 모두 반환한다. 정상 응답은 `200 {"generations":[{"generationId":7,"generationNumber":29,"generationName":"29기"}]}`이며, 기수가 없으면 `generations`는 빈 배열이다.

오류 응답은 `401 AUTHENTICATION_FAILED`, `403 MEMBER_APPROVAL_REQUIRED`, `503 MEMBER_APPROVAL_CHECK_UNAVAILABLE`, `500 GENERATION_QUERY_FAILED`이며 공통 `ErrorResponse` 형식을 사용한다.

## 사용자 앱 현재 기수 전체 세션 일정

`GET /api/generations/current/sessions`

`Authorization: Bearer <access-token>`이 필요하다. 사용자의 기수 소속과 무관하게 `Asia/Seoul` 기준 오늘이 활동 기간에 포함되는 현재 기수의 삭제되지 않은 모든 세션을 페이지네이션 없이 시작 시각·ID 오름차순으로 반환한다. `date`는 시작 날짜, `endDate`는 종료 날짜이며 둘 다 KST의 `yyyy-MM-dd`로 반환한다. 당일 일정이면 두 값이 같다.

```json
{
  "generationId": 29,
  "generationNumber": 29,
  "sessions": [
    {
      "sessionId": 42,
      "name": "기획 세션",
      "date": "2026-10-24",
      "endDate": "2026-10-24",
      "dayOfWeek": "SATURDAY",
      "location": "DMC 첨단산업센터",
      "roadAddress": "서울특별시 마포구 월드컵북로 396",
      "latitude": 37.5823741,
      "longitude": 126.8864512,
      "detailAddress": "2층",
      "startTime": "14:00:00",
      "endTime": "18:00:00",
      "type": "REGULAR"
    },
    {
      "sessionId": 43,
      "name": "팀 세션",
      "date": "2026-10-31",
      "endDate": "2026-10-31",
      "dayOfWeek": "SATURDAY",
      "location": null,
      "roadAddress": null,
      "latitude": null,
      "longitude": null,
      "detailAddress": null,
      "startTime": "13:00:00",
      "endTime": "18:00:00",
      "type": "TEAM"
    }
  ]
}
```

각 세션의 `location`은 기존 장소명 문자열이다. 새 네 필드는 항상 포함되며 기존 REGULAR의 미등록 값과 TEAM 세션에서는 null이다.

- `200 OK`: 현재 기수와 전체 세션 목록. 세션이 없으면 `sessions: []`
- `401 AUTHENTICATION_FAILED`: access token 없음 또는 무효
- `404 CURRENT_GENERATION_NOT_FOUND`: 현재 활동 기수가 없음. 앱은 `현재 활동 기간이 아니에요.` 안내 상태로 표시한다.
- `409 ACTIVE_GENERATION_CONFLICT`: 활동 기간이 겹치는 기수가 둘 이상 존재함

<a id="백오피스-공지-관리"></a>

## 어드민 공지 관리

공지 유형은 `SESSION`, `ASSIGNMENT`, `OPERATION`이며 작성 즉시 게시된다. 일반 공지는 `ALL_USERS`, `PLAYER`, `COMPLETED_MEMBER`, `OB` 중 한 그룹을 선택한다. 일반 공지의 `PLAYER` 그룹은 해당 공지 기수의 승인된 `PLAYER`와 앱 `STAFF`를 포함한다. 기존에 발행된 미삭제 `PLAYER` 공지는 마이그레이션 당시 같은 기수의 승인된 앱 `STAFF`를 수신자로 추가한다. 과거 알림은 생성하지 않는다. 과제 공지는 해당 기수의 선택된 직군에 속한 승인된 `PLAYER`와 직군에 관계없이 해당 기수의 승인된 앱 `STAFF`에게 노출된다. 기존에 발행된 미삭제 과제 공지에도 마이그레이션 당시의 해당 기수 승인 앱 `STAFF`를 수신자로 추가하며 과거 알림은 생성하지 않는다. 모든 공지 관리 API는 인증된 어드민 계정으로 호출할 수 있다.

### 이미지 업로드 URL

`POST /api/admin/generations/{generationId}/post-images/presign`

```json
{
  "filename": "notice.png",
  "contentType": "image/png",
  "sizeBytes": 102400,
  "checksumSha256": "base64-encoded-sha256="
}
```

응답은 `imageKey`, 5분 동안 유효한 `uploadUrl`, `expiresAt`, 그리고 PUT에 그대로 포함할 `signedHeaders`를 반환한다. JPEG/PNG만 허용하고 파일당 최대 크기는 10 MiB다. `Content-Length`는 서명하지 않으며 공지 귀속 시 S3의 실제 크기·MIME·SHA-256·magic bytes를 검증한다. 같은 key의 두 번째 업로드는 `If-None-Match: *`로 차단한다.

### 사용자 공지 목록

`GET /api/posts?type=ALL|SESSION|ASSIGNMENT|OPERATION&cursor={cursor}`

`Authorization: Bearer {accessToken}`이 필수다. `type`은 선택 사항이며 기본값은 `ALL`이다. `cursor`도 선택 사항이다. body, cookie, 추가 header는 없다. 응답은 `200 OK`이며 `Content-Type: application/json` 이외의 전용 응답 header나 cookie는 없다. 전체 기수에서 현재 열람 가능한 공지를 `publishedAt DESC, postId DESC`로 최대 20개 반환한다. `totalPostCount`는 cursor 이전까지 포함한 현재 필터의 열람 가능 전체 건수다. `items` 각 항목은 `postId`, `type`, `title`, 한국 날짜의 `createdDate`, nullable `daysUntilDeadline`을 포함한다. 과제는 마감일 0, 지난 경우 음수이며 다른 유형은 `null`이다. `nextCursor`가 `null`이면 다음 페이지가 없다. 빈 페이지도 `items: []`와 전체 건수를 반환한다.

`ALL_USERS`는 조회 당시 `APPROVED` 회원에게 허용하되 모든 기수 소속이 `WITHDRAWN`이면 차단한다. 기수 소속이 0건인 승인 회원은 허용한다. 다른 그룹·과제는 발행 당시 수신자 snapshot에 포함된 회원에게 허용하되 전역 탈퇴자는 차단한다. 같은 권한을 상세·읽음 처리에도 적용한다. 권한 변화 시 다음 요청부터 다시 평가되며 기존 cursor는 권한 집합 snapshot을 보장하지 않는다. 사용자 또는 필터를 바꾸면 첫 페이지부터 다시 조회한다.

오류: `400 INVALID_POST_REQUEST`(잘못된 type), `400 INVALID_POST_CURSOR`(cursor 형식·사용자·필터 불일치), `401 AUTHENTICATION_FAILED`(Bearer token 누락·만료·무효). 오류 응답은 공통 `ErrorResponse` JSON이다.

### 사용자 공지 상세

`GET /api/posts/{postId}`

`postId`는 필수 정수 path parameter다. `Authorization: Bearer {accessToken}`이 필수이며 query parameter, body, cookie, 추가 요청 header는 없다. 성공 시 `200 OK`, `Content-Type: application/json`을 반환하며 전용 응답 header와 cookie는 없다.

응답에는 `postId`, `type`(`SESSION`/`ASSIGNMENT`/`OPERATION`), `title`, 일반 TEXT 원문 `contentMarkdown`(기존 필드명 유지, Markdown/`post-image://` 해석 없음), 서울 날짜의 `createdDate`, `readCount`, 본인 읽음 여부 `read`, `assignment`, `images`를 포함한다. `ASSIGNMENT`의 `assignment`는 `deadlineDate`, 제출 대상 `positions`, 실제 `submissionUrl`, `submissionLinkText`를 모두 포함한다. 다른 유형은 `assignment: null`이다. `images`는 본문 최하단에 표시할 별도 첨부 이미지이며 본문을 파싱해서 배치하지 않는다. 첨부가 없으면 빈 배열이며 각 항목의 `imageKey`, `filename`, `contentType`, `sizeBytes`, `displayOrder`, `readUrl`, `readUrlExpiresAt`을 `displayOrder` 오름차순으로 반환한다. `readCount`는 현재 이 글을 열람할 수 있는 읽음 처리자만 센다. GET은 읽음 기록을 생성하거나 변경하지 않는다.

권한 판정은 목록과 같다. 공지 내용·제출 링크·이미지 URL은 권한 확인 뒤에만 반환한다. DB 단일 조회 시작 시점의 권한과 읽음 상태를 사용한다. 모든 기수 소속의 탈퇴가 커밋된 뒤 시작한 새 조회는 차단되어 새 이미지 URL을 발급하지 않는다. 이미 발급된 presigned 이미지 URL은 탈퇴 직후에도 남은 만료 시간(발급 시점부터 최대 5분) 동안 사용될 수 있다. `readUrlExpiresAt`은 그 만료 시각이다.

오류: `400 INVALID_POST_REQUEST`(정수가 아닌 postId), `401 AUTHENTICATION_FAILED`(Bearer token 누락·만료·무효), `404 POST_NOT_FOUND`(글이 없거나 현재 열람 권한 없음), `503 POST_IMAGE_STORAGE_FAILED`(이미지 URL 발급 실패). 오류 응답은 공통 `ErrorResponse` JSON이며 404에는 글 존재 여부를 노출하지 않는다.

### 사용자 공지 읽음 처리

`PUT /api/posts/{postId}/read`

`Authorization: Bearer {accessToken}`이 필수다. `postId`는 정수 path parameter이며 전체 기수에서 고유하다. query parameter, 요청 body, cookie와 추가 요청 header는 없다. 서버는 토큰의 사용자 ID로 현재 열람 권한을 판정한다. `GET /api/posts/{postId}`만 호출하면 읽음 처리되지 않는다.

현재 열람 권한이 있는 최초 요청과 반복 요청은 모두 `204 No Content`다. 응답 body, `Content-Type`, 전용 응답 header와 cookie는 없다. 최초 읽은 시각은 반복 요청으로 변경되지 않는다. 같은 사용자의 동시 요청도 읽음 기록을 한 건만 만든다. 이후 상세 GET의 `read`와 현재 권한자 `readCount`에서 결과를 확인할 수 있다.

오류: `400 INVALID_POST_REQUEST`(정수가 아닌 postId), `401 AUTHENTICATION_FAILED`(Bearer token 누락·만료·무효), `404 POST_NOT_FOUND`(글이 없거나 현재 열람 권한 없음). 오류 응답은 공통 `ErrorResponse` JSON이다. 기존 읽음 기록이 있어도 현재 권한을 잃은 요청은 404이며, 글 존재 여부를 노출하지 않는다. 읽음 취소 API는 없다.

### 공지 작성

`POST /api/admin/generations/{generationId}/posts`

`Idempotency-Key` header가 필수다. 일반 공지는 다음 형태다.

```json
{
  "type": "SESSION",
  "audience": { "type": "GROUP", "target": "ALL_USERS" },
  "title": "세션 안내",
  "contentMarkdown": "본문",
  "imageKeys": []
}
```

과제의 `audience.positions`는 `ALL`, `PM`, `DESIGN`, `ANDROID`, `IOS`, `WEB`, `MOBILE`, `SERVER`, `AI_NATIVE`를 받는다. `{"type":"POSITION","positions":["ALL"]}`, `{"type":"POSITION","positions":[]}`, `{"type":"POSITION"}`는 모두 전체 직군이다. `ALL`과 개별 직군을 함께 보내도 전체로 처리한다. 저장 및 운영진 목록·상세 응답은 `ALL` 대신 실제 직군 8개로 정규화하며, 명시적인 8개 선택도 같은 멱등 요청이다. 개별 직군과 전체 직군 모두 발행 당시 수신자를 확정한다. 승인된 PLAYER에는 선택된 직군을 적용하고, 같은 기수의 승인된 앱 STAFF는 선택된 직군과 관계없이 포함한다. `positions: null`, null 원소·숫자·객체·미지원 enum은 `400 INVALID_POST_REQUEST`다. `GROUP` 대상은 `positions`를 생략하거나 빈 배열로 보내며 `ALL`을 포함한 비어 있지 않은 배열은 허용하지 않는다.

과제 공지는 `audience`를 `{ "type": "POSITION", "positions": ["PM", "DESIGN"] }`으로 보내고 `assignment`에 `deadlineDate`, `submissionUrl`, `submissionLinkText`를 포함한다. 본문은 일반 TEXT이며 `contentMarkdown` 필드명은 호환을 위해 유지한다. `post-image://{imageKey}`를 포함한 문자열도 변환·참조 해석 없이 원문 그대로 저장한다. 이미지는 본문 참조 없이 `imageKeys`로 별도 첨부하고, 중복 없이 최대 20개를 받는다. `imageKeys` 요청 배열 순서대로 0부터 `displayOrder`를 저장하며 사용자·어드민 상세 `images`를 이 순서로 반환한다. 클라이언트는 TEXT 본문 최하단에 첨부 이미지를 순서대로 표시한다. 본문의 참조 문자열 유무·등장 순서는 첨부 목록과 관계없다. 성공 응답은 `201 Created`와 `postId`다.

같은 `Idempotency-Key`에 동일 TEXT 본문·동일 `imageKeys` 순서로 재요청하면 기존 공지 ID를 반환한다. 배열 순서만 바뀌어도 다른 요청이므로 `409 POST_IDEMPOTENCY_CONFLICT`다. 기존 서버는 본문 참조 첫 등장 순서를 fingerprint에 사용했으므로 과거 요청 배열과 본문 등장 순서가 달랐던 키의 재사용은 새 정책에서 409가 될 수 있다. 이 경우 새 의미의 요청에는 새 키를 사용한다. 기존 저장 fingerprint·본문·이미지 순서는 재작성하지 않는다. 이미지가 없거나 기존 배열과 본문 순서가 같았던 요청의 재생은 유지한다.


`ALL_USERS`는 현재 승인(`APPROVED`) 회원 중 모든 기수 소속이 `WITHDRAWN`인 경우를 제외한 일반 사용자를 포함한다. 기수 소속이 없는 승인 회원도 대상이다. 독립 어드민 계정은 제외한다. 발행 시 수신자와 표시용 기수·직군 snapshot을 감사 자료로 저장한다. 게시 후 승인된 회원은 과거 `ALL_USERS` 공지도 읽을 수 있다.

공지 최초 발행은 발행 당시 열람 가능한 사용자별 앱 푸시 작업과 사용자 알림 목록 기록도 같은 DB 트랜잭션에 저장한다. 목록 기록은 작성 `201` 직후 읽을 수 있으며 새 공지부터만 적용하고 과거 공지는 소급 등록하지 않는다. 푸시 제목은 발행 당시 공지 제목이고 FCM data의 `source=POST`, `postId`, `postPushDeliveryId`로 일반 알림과 구별한다. 앱에서 푸시를 선택하면 `GET /api/posts/{postId}` 상세로 이동한다. 작성의 `201`은 푸시 작업과 목록 기록 저장까지의 성공이며 FCM 수락·단말 표시를 보증하지 않는다. 발행 뒤 새로 승인된 `ALL_USERS` 열람자에게 과거 푸시·목록 알림을 소급 생성하지 않는다. 기기가 없거나 FCM이 실패해도 공지 작성 성공과 목록 기록은 유지된다. 공지 푸시는 운영진 일반 발송 이력에 포함되지 않는다. `NOTIFICATION_SEND_ENABLED=false`인 환경에서는 내구 작업과 목록 기록을 저장하되 발송하지 않으며, 활성화 후 미삭제 작업을 처리한다.

### 공지 목록·상세

`GET /api/admin/generations/{generationId}/posts?type=ALL|SESSION|ASSIGNMENT|OPERATION&cursor={cursor}`

목록 크기는 20으로 고정되고 `publishedAt DESC, postId DESC` 순서다. 응답은 현재 filter의 `totalPostCount`, `items`, `nextCursor`를 포함한다. 각 항목은 audience, 현재 열람 가능한 수신자/읽음 수, 과제인 경우 `deadlineDate`와 서울 날짜 기준 `daysUntilDeadline`을 포함한다.

`GET /api/admin/generations/{generationId}/posts/{postId}`

운영진 목록 `GET /api/admin/generations/{generationId}/posts`, 일반 상세 `GET /api/admin/generations/{generationId}/posts/{postId}`, 수정 `PATCH /api/admin/generations/{generationId}/posts/{postId}`에서 직접 변경한 공지 조회 경계의 DB 오류는 `503 POST_QUERY_UNAVAILABLE`(고정 메시지: `공지 조회를 일시적으로 처리할 수 없습니다.`) 또는 `500 POST_QUERY_FAILED`(고정 메시지: `공지 조회 처리 중 오류가 발생했습니다.`)로 반환한다. SQL·접속 정보·벤더 메시지는 응답하지 않고 자동 재시도나 `Retry-After` 헤더는 추가하지 않는다. 수정의 기존 `503 POST_IMAGE_STORAGE_FAILED`는 이미지 저장 확인 실패로 별개 유지된다. 정상 응답·필터·type 생략=ALL 및 조회 권한은 동일하다. 이는 공지 목록·복원·상세의 직접 변경 경계에 대한 계약이며 공통 기수 존재·전체 건수·수신자 조회 등 모든 DB 예외를 포괄한다는 뜻은 아니다. 각 쿼리는 순차 실행하며 목록·전체 건수가 단일 스냅샷이라는 보장은 추가하지 않는다. 공통 DB 설정은 `spring.jpa.open-in-view=false`를 사용한다. HTTP 요청의 화면 렌더링 단계까지 JPA 연결을 보유하지 않는다. JPA 데이터의 응답 변환은 해당 저장소 트랜잭션 경계에서 완료한다. 이는 API 응답 형식이나 연결 풀 크기 변경이 아니다.

일반 상세는 제목·일반 TEXT 원문(contentMarkdown)·유형·audience·시각·현재 열람 가능한 수신자/읽음 수·과제 정보와 이미지 metadata/단기 read URL을 반환한다. 개별 수신자 정보는 포함하지 않는다.

### 수신자·읽음 현황

`GET /api/admin/generations/{generationId}/posts/{postId}/recipients?cursor={cursor}`

목록 크기는 20이다. 첫 요청의 `asOf`를 cursor에 고정하고 `readAt ASC NULLS LAST, userId ASC`로 정렬한다. `asOf` 이후 읽음은 같은 cursor 세션에서는 미읽음으로 유지한다. 수신 자격은 요청할 때마다 다시 평가하므로 승인·탈퇴가 발생하면 첫 페이지부터 재조회해야 하며 이전 cursor의 연속성은 보장하지 않는다. 응답은 `asOf`, 전체 `recipientCount`, 해당 시점 `readCount`, 수신자의 이름·기수·nullable 직군·읽음 여부/시각, `nextCursor`를 포함한다.

`ALL_USERS`의 수신자 이름은 현재 `users.name`, 기수와 직군은 현재 가장 높은 기수 번호와 기수 소속 ID 순으로 선택한 최신 기수 소속의 값이다. 기수 소속이 없으면 기수와 직군은 `null`이다. 다른 그룹·과제는 발행 당시 snapshot 값을 사용하되 전역 탈퇴자는 현재 수신자 목록과 집계에서 제외한다. 과거 snapshot과 읽음 행은 감사 기록으로 보존한다.

각 수신자 항목의 `read`는 생략되지 않는 Boolean 필드다. 읽지 않았으면 `false`이며, 읽은 시각 `readAt`은 `null`일 수 있다.

### 공지 수정

`PATCH /api/admin/generations/{generationId}/posts/{postId}`

```json
{
  "title": "수정 제목",
  "contentMarkdown": "수정 본문",
  "imageKeys": ["existing-key", "new-key"]
}
```

수정 본문도 일반 TEXT 원문이며 이미지 참조를 넣을 필요가 없다. `imageKeys` 전체 배열을 새 순서로 전달하면 하단 첨부의 `displayOrder`를 그 순서로 다시 저장한다. 제외된 이미지는 기존 해제·정리 정책을 따르고 기존 첨부와 새 첨부의 소유자·업로드 상태·실제 파일 검증은 유지한다. 기존 공지 본문과 저장된 이미지 순서는 소급 변경하지 않는다.


제목·본문·이미지만 수정한다. 제거한 이미지는 즉시 상세에서 제외하고 `DETACHED` 전환 시각으로부터 7일 뒤 정리 대상으로 만든다. `ATTACHED` 이미지는 자동 만료하지 않는다. 정리 작업 실행 주기는 삭제 기준이 아니며 각 객체의 `cleanupAfter`가 지난 미연결 객체만 삭제한다.
공지를 수정해도 앱 푸시를 다시 보내지 않으며 이미 저장된 푸시 제목도 바꾸지 않는다.

### 공지 삭제

`DELETE /api/admin/generations/{generationId}/posts/{postId}`

어드민 Bearer 인증이 필수다. `generationId`와 `postId`는 양의 정수 path parameter다. 요청 body, query parameter, cookie 및 추가 header는 없다. 게시 시점과 무관하게 삭제할 수 있다.

존재하는 공지와 이미 삭제된 공지를 삭제하면 모두 `204 No Content`이며 응답 body와 `Content-Type`은 없다. `204`는 DB 논리 삭제 완료를 뜻한다. 과제 상세·발행 수신자·읽음·생성 이력은 내부 감사 기록으로 남지만 일반 API에서는 보이지 않는다. 복구 API는 없다.

삭제된 공지는 어드민·사용자 목록과 목록의 총건수에서 제외한다. 어드민·사용자 상세, 수신자 현황, 공지 수정, 사용자 읽음 처리는 `404 POST_NOT_FOUND`다. 삭제된 공지의 기존 `Idempotency-Key`로 작성 요청을 반복하면 `409 POST_IDEMPOTENCY_CONFLICT`이며 재노출·재생성하지 않는다.

삭제 시 아직 외부 호출을 시작하지 않은 공지 푸시와 실패 재시도는 중단한다. FCM에 이미 수락된 푸시는 회수하지 않는다. 외부 호출 진행 중이거나 마지막 삭제 확인 직후 삭제가 확정된 요청은 철회할 수 없어 삭제 후 수락될 수 있다. 이 경우 푸시에서 이동한 공지 상세는 `404 POST_NOT_FOUND`다.

첨부 이미지는 삭제 요청에서 S3 모든 버전 제거를 시도한다. S3 오류나 기존에 발급된 PUT URL의 늦은 완료로 남거나 재생성된 객체는 별도 정리 작업이 반복 확인한다. 따라서 `204`는 S3 물리 삭제 완료를 보증하지 않는다. 이미 발급된 GET URL은 S3 오류 중 최대 유효기간 동안 접근될 수 있다.

오류: `400 INVALID_POST_REQUEST`(잘못된 path 값), `401 STAFF_AUTHENTICATION_FAILED`(어드민 인증 실패), `404 GENERATION_NOT_FOUND`(기수 없음) 또는 `POST_NOT_FOUND`(해당 기수의 공지 없음). 오류 응답은 공통 `ErrorResponse` JSON이다.

### 공지 오류

| HTTP status | code | 의미 |
| --- | --- | --- |
| `400` | `INVALID_POST_REQUEST` | enum/audience/assignment/본문 요청 오류 |
| `400` | `INVALID_POST_CURSOR` | cursor 형식 또는 generation/post 불일치 |
| `400` | `INVALID_POST_IMAGE` | 이미지 개수·MIME·크기·checksum·signature·상태 오류 |
| `400` | `EMPTY_POST_AUDIENCE` | 발행 시점 수신자 0명 |
| `404` | `POST_NOT_FOUND` | 해당 기수 공지 없음 |
| `409` | `POST_IDEMPOTENCY_CONFLICT` | 같은 Idempotency-Key에 다른 payload 사용 또는 삭제된 공지의 키 재사용 |
| `409` | `POST_IMAGE_CONFLICT` | 이미지 key 소유권 또는 귀속 상태 충돌 |
| `503` | `POST_IMAGE_STORAGE_FAILED` | AWS S3 저장·검증 실패 |

<a id="백오피스-team-관리"></a>

## 어드민 팀 관리

팀은 한 기수에 속한다. 해당 기수에서 탈퇴하지 않은 소속을 팀원으로 배정할 수 있다. `Membership.position`을 팀원 직군으로 반환한다. 모든 팀 관리 API는 인증된 어드민 계정으로 호출할 수 있다. 팀 조회는 탈퇴자의 이름을 `탈퇴 사용자`로 익명화한다.

팀 목록과 팀원·후보는 페이지네이션 없이 ID 오름차순으로 반환한다. 후보 조회의 `assigned`는 생략 시 전체, `true` 시 활성 팀에 배정된 소속, `false` 시 팀 미배정 소속을 뜻한다. 다른 팀에 배정된 회원을 생성 또는 교체 요청에 포함하면 기존 팀에서 새 팀으로 원자적으로 이동한다.

<a id="team-생성"></a>

### 팀 생성

`POST /api/admin/generations/{generationId}/teams`

```json
{
  "name": "아끼모",
  "serviceName": "YAPP Plus",
  "members": [
    { "membershipId": 101, "expectedCurrentTeamId": null },
    { "membershipId": 102, "expectedCurrentTeamId": 7 }
  ]
}
```

생성 시 팀원은 최소 한 명이어야 하며, 같은 기수에서 탈퇴하지 않은 소속만 허용한다. 한 기수의 활성 팀끼리는 이름이 중복될 수 없다.

<a id="team-목록상세"></a>

### 팀 목록·상세

`GET /api/admin/generations/{generationId}/teams`

`GET /api/admin/generations/{generationId}/teams/{teamId}`

응답에는 `teamId`, `name`, nullable `serviceName`, `totalMemberCount`, `version`, 팀원별 `membershipId`, `name`, nullable `position`을 포함한다.

<a id="team-정보-수정"></a>

### 팀 정보 수정

`PUT /api/admin/generations/{generationId}/teams/{teamId}`

```json
{ "expectedVersion": 3, "name": "변경된 팀명", "serviceName": null }
```

<a id="team-팀원-전체-교체"></a>

### 팀원 전체 교체

`PUT /api/admin/generations/{generationId}/teams/{teamId}/members`

```json
{
  "expectedVersion": 3,
  "members": [
    { "membershipId": 101, "expectedCurrentTeamId": null },
    { "membershipId": 102, "expectedCurrentTeamId": 7 }
  ]
}
```

`members`는 빈 배열을 허용한다. 요청에서 빠진 기존의 탈퇴하지 않은 팀원은 미배정 상태가 되며 팀 자체는 빈 상태로 유지된다. 탈퇴자의 기존 팀 연결은 이력으로 남고, 탈퇴자를 새 배정 목록에 포함하면 `409 TEAM_MEMBER_INELIGIBLE`이다. `expectedVersion` 또는 선택 기수 소속의 `expectedCurrentTeamId`가 현재 상태와 다르면 `409`로 전체 요청을 롤백한다.

<a id="team-삭제"></a>

### 팀 삭제

`DELETE /api/admin/generations/{generationId}/teams/{teamId}`

version을 요구하지 않는다. 팀에는 삭제 표지를 남기고 탈퇴하지 않은 팀원은 미배정으로 바꾼다. 탈퇴자의 팀 연결은 이력으로 남는다. 삭제된 팀의 이름은 같은 기수에서 재사용할 수 있다.

<a id="team-member-후보"></a>

### 팀원 후보

`GET /api/admin/generations/{generationId}/team-member-candidates?assigned=false`

후보 응답은 `membershipId`, 이름, nullable `position`, `assigned`, nullable `currentTeam`을 포함한다. 삭제된 팀은 현재 소속으로 노출하지 않는다.

`userId`는 소모임 생성의 `leaderUserId`, `memberUserIds`에 사용하는 사용자 ID다. 팀 배정에는 기존 `membershipId`를 사용한다. `memberCategory`는 소모임의 `participationTarget.memberCategories`와 동일한 `PLAYER`, `ACTIVE_STAFF`, `FORMER_STAFF`, `OB`, `COMPLETED_MEMBER` 또는 null이다. 한국 시간 기준 활동 기수의 STAFF는 ACTIVE_STAFF, 종료 기수의 STAFF는 활동 기수에 STAFF 소속이 없을 때만 FORMER_STAFF다. 유예회원, 미래 기수 운영진, 현재도 운영진인 사람의 과거 운영진 소속은 null이다. [ADM-01·MEM-05·COM-03](https://github.com/YAPP-admin/yapp-plus-policy/tree/7884b7d915ec5ff8a4589a1aa2c339636c2ed173)

<a id="team-오류"></a>

### 팀 관리 오류

| HTTP status | code | 의미 |
| --- | --- | --- |
| `400` | `INVALID_TEAM_REQUEST` | 빈 팀명, 생성 시 빈 팀원, 중복 ID 등 요청 오류 |
| `404` | `TEAM_NOT_FOUND` | 기수, 팀 또는 기수 소속 없음 |
| `409` | `TEAM_NAME_CONFLICT` | 활성 팀 이름 중복 |
| `409` | `TEAM_MEMBER_INELIGIBLE` | 다른 기수, 탈퇴한 기수 소속 또는 삭제된 계정 |
| `409` | `TEAM_VERSION_CONFLICT` | 팀 버전 불일치 |
| `409` | `TEAM_ASSIGNMENT_STALE` | 후보 조회 후 팀 배정 변경 |

<a id="백오피스-기수-명단-일괄-등록"></a>

## 어드민 기수 명단 일괄 등록

`POST /api/admin/generations/{generationId}/roster-registrations`는 어드민 Bearer 토큰이 필요하며 명단 저장만 수행한다. 회원 가입 승인은 별도 API로 처리한다. 요청은 한 트랜잭션으로 처리하고 행 오류나 상태 충돌이 있으면 전체 요청을 반영하지 않는다.

```json
{
  "generationId": 29,
  "entries": [
    {
      "clientRowId": "row-1",
      "generationId": 29,
      "name": "홍길동",
      "phoneNumber": "010-1234-5678",
      "position": "SERVER",
      "role": "PLAYER"
    }
  ]
}
```

path·상위·각 행의 `generationId`는 같아야 한다. `entries`는 1~1,000행이며 `clientRowId`는 요청 안에서 고유한 1~100자 문자열이다. 이름은 trim 후 1~100자, 전화번호는 `010-1234-5678` 형식만 허용하며 서버가 E.164로 정규화한다. `position`은 `PM`, `DESIGN`, `ANDROID`, `IOS`, `WEB`, `MOBILE`, `SERVER`, `AI_NATIVE` 중 하나이며 필수다. 명단 `role`은 `PLAYER`, `OB`, `COMPLETED_MEMBER`, `DEFERRED`, `STAFF` 중 하나이며 필수다.

동일 기수·전화번호의 `AVAILABLE` 명단은 정정하거나 동일하면 `UNCHANGED`로 기록한다. `MATCHED` 또는 `CANCELLED`이면 전체 요청이 `409`로 실패한다. 성공 시 `201` 응답은 `registrationId`, `generationId`, `rows` 배열, `createdCount`, `updatedCount`, `unchangedCount`를 반환한다. 각 행에는 `clientRowId`, `rosterEntryId`, `action`(`CREATED`/`UPDATED`/`UNCHANGED`)이 있다. 배치와 모든 행의 before/after·처리자·시각이 이력에 남는다. 이력 조회·복구 API는 제공하지 않는다. 계정 탈퇴로 연결 명단이 비식별화되면 행 이력의 이름·전화번호도 같은 트랜잭션에서 비식별화된다.

오류: 잘못된 JSON 구조·path는 `400 INVALID_REQUEST`, 행별 필수값·형식·enum·중복·기수 불일치는 `422 ROSTER_VALIDATION_FAILED`다. 422 본문에는 `fieldErrors[]`의 `rowIndex`, `clientRowId`, `field`, `errorCode`가 포함된다. 없는 기수는 `404 GENERATION_NOT_FOUND`, 사용 불가 명단 또는 동시 삽입 충돌은 `409 ROSTER_CONFLICT`, 분류할 수 없는 저장 실패는 `500 ROSTER_PERSISTENCE_FAILED`다. 인증 실패는 `401 STAFF_AUTHENTICATION_FAILED`다.

<a id="백오피스-사용-가능한-기수-사전-명단-조회"></a>

## 어드민 사용 가능한 기수 사전 명단 조회

`GET /api/admin/generations/{generationId}/roster-entries?cursor={cursor}`는 `Authorization: Bearer <staff-access-token>`을 요구한다. 양의 정수 `generationId`는 필수 경로 값이고, `cursor`는 선택 query 값이다. 요청 body·cookie는 없다. 지정 기수의 `AVAILABLE` 항목만 반환하며 `MATCHED`·`CANCELLED` 항목이나 상태 필터는 제공하지 않는다. 승인 대기 회원 목록과 등록 배치 이력은 조회하지 않는다.

`200 application/json` 응답은 `{ "items": [{ "rosterEntryId": 1, "name": "예시 회원", "phoneNumber": "+821012345678", "generationId": 29, "position": "SERVER", "role": "PLAYER", "status": "AVAILABLE" }], "nextCursor": null }` 형태다. 항목에는 명단 ID·이름·E.164 전화번호·기수 ID·직군·역할·상태가 들어간다. 등록 요청의 전화번호 입력 형식과 응답 형식은 다르다. 신규 명단 역할은 `PLAYER|OB|COMPLETED_MEMBER|DEFERRED`이고, 기존 레거시 명단의 `position`과 `role`은 각각 `null`일 수 있다. 이름 또는 전화번호가 비식별화된 항목은 반환하지 않는다. 목록이 비어 있으면 `items: []`, `nextCursor: null`이다.

원래 등록 시각 `created_at` 내림차순, 같은 시각이면 명단 ID 내림차순으로 20개씩 반환한다. 21번째 항목이 있으면 `nextCursor`가 존재하며 그대로 다음 요청의 `cursor`로 전달한다. 커서는 버전·기수·등록 시각·명단 ID에 묶인 opaque 값으로, 다른 기수에 재사용할 수 없다. 정정은 원래 등록 시각을 바꾸지 않는다. 동일 데이터 집합에서는 페이지 간 중복·누락이 없다. 페이지 조회 사이에 명단이 매칭·취소되면 후속 조회에서 제외된다.

오류는 잘못된 기수 ID·커서(공백, 형식·버전·시간·ID 오류, 200자 초과, 타 기수 커서)에 `400 INVALID_ROSTER_LIST_REQUEST`, 인증 실패에 `401 STAFF_AUTHENTICATION_FAILED`, 없는 기수에 `404 GENERATION_NOT_FOUND`, 조회 저장소 장애에 `500 ROSTER_QUERY_FAILED`를 반환한다. 오류 본문은 공통 `{ "code", "message" }` 형식이다.

<a id="백오피스-회원-정보-조회정정"></a>

## 어드민 회원 정보 조회·정정

모든 엔드포인트는 `Authorization: Bearer <staff-access-token>`을 요구한다. 토큰 누락·만료는 `401 STAFF_AUTHENTICATION_FAILED`이다. `generationId`는 필수 경로 범위이며 수정할 수 없다. 해당 기수에 소속된 승인 회원 중 계정과 소속이 모두 미탈퇴인 회원만 조회한다.

| Method | Path | 기능 |
| --- | --- | --- |
| `GET` | `/api/admin/generations/{generationId}/members` | 회원 목록 및 필터 |
| `GET` | `/api/admin/generations/{generationId}/members/{memberId}` | 회원 상세 및 정정 이력 |
| `GET` | `/api/admin/generations/{generationId}/member-team-options` | 활성 팀 선택지 |
| `PUT` | `/api/admin/generations/{generationId}/members/{memberId}` | 현재 직군·상태 전체 대체 |

### 목록

`GET /api/admin/generations/{generationId}/members?name=홍길동&position=SERVER&teamId=3&cursor=...`

`name`은 완전 일치하며 `position`, `teamId`와 AND로 결합한다. 직군과 팀 필터는 선택 기수의 현재 활동회원(`PLAYER`)만 반환한다. 세 필터와 `cursor`는 생략할 수 있다. 가입 시각 내림차순, 같은 시각이면 회원 ID 내림차순으로 고정 20개를 반환하며 응답의 nullable `nextCursor`를 다음 요청에 사용한다. 필터나 기수가 바뀌면 기존 커서는 사용할 수 없다. 페이지 사이에 회원 상태나 팀이 변경되면 첫 페이지부터 새로 조회한다.

응답은 `{ "items": [ ... ], "nextCursor": null }`이다. 항목에는 `memberId`, `membershipId`, `name`, nullable `position`, `status`, `previousActivities` (`generationNumber`, `status`, nullable `position`), nullable `attendanceScore`, `signedUpDate` (`YYYY.MM.DD`), nullable `teamName`을 포함한다. `signedUpDate`는 계정 생성 시각을 서울 날짜로 변환한 값이다. 해당 기수에 PLAYER 이력이 있으면 확정된 출석 행의 점수를 기존 점수 정책으로 검증·합산하며, 이후 OB·수료·유예가 되어도 누적 점수를 유지한다. 행이 누락된 마감 회차는 상태 이력으로 당시 PLAYER 여부를 검증한다. 해당 기수에서 PLAYER였던 적이 없으면 `null`, PLAYER 이력은 있지만 확정 감점이 없으면 기본 100점이다. 취소된 회차는 합산하지 않는다.

### 상세

`GET /api/admin/generations/{generationId}/members/{memberId}`

목록 항목의 모든 필드에 `phoneNumber`, `revision`, `changes`를 더한다. `changes`는 `changedAt`·ID 내림차순이며 각 항목은 `field` (`POSITION` 또는 `STATUS`), nullable `before`, nullable `after`, `changedByStaffId`, `changedAt`을 포함한다. 전화번호와 이름은 탈퇴자에게 제공하지 않는다.

<a id="team-선택지"></a>

### 팀 선택지

`GET /api/admin/generations/{generationId}/member-team-options`

활성 팀을 ID 오름차순으로 반환한다. 각 항목은 `teamId`, `name`, `playerMemberCount`를 포함한다. `playerMemberCount`는 현재 활동회원(`PLAYER`) 수다. 활동회원이 0명인 팀도 반환한다. 팀 상세의 `totalMemberCount`는 탈퇴자의 보존된 연결을 포함할 수 있어 이 수와 다를 수 있다.

### 현재 정보 정정·새 기수 활동 추가

`PUT /api/admin/generations/{generationId}/members/{memberId}`

```json
{ "position": null, "status": "OB", "expectedRevision": 0 }
```

세 필드를 모두 전송해야 한다. `position`은 명시적 `null` 또는 직군 enum, `status`는 요청 전용 `AdminMemberUpdateStatus`의 `PLAYER`, `OB`, `COMPLETED_MEMBER`, `STAFF`, `DEFERRED` 중 하나다. `WITHDRAWN` 정정·복원은 지원하지 않는다. 응답은 수정 후 상세 정보이며, 변경된 필드만 이전·이후 값, 어드민 계정 ID와 시각으로 감사 이력에 기록한다. 상태가 변경되면 기존 상태 이력도 추가한다. 값이 모두 같으면 감사 이력과 revision은 그대로다. 상세의 `revision`과 `expectedRevision`이 다르면 `409`이며 아무 변경도 적용되지 않는다. 최초 `joinedAs`는 유지한다. 상세 응답에는 대상 `generationId`가 항상 포함된다.

이 PUT의 요청 상태와 표시 의미는 다음 다섯 값이다. 기존 기수 정정과 새 기수 소속 추가에 동일하게 적용한다.

| 요청 status | 표시 의미 |
| --- | --- |
| `PLAYER` | 활동회원 |
| `OB` | 정회원 |
| `COMPLETED_MEMBER` | 수료회원 |
| `STAFF` | 앱 운영진 |
| `DEFERRED` | 유예회원 |

`WITHDRAWN`과 잘못된 값·비문자열은 `400 INVALID_MEMBER_REQUEST`로 거절하며, 잘못된 상태 값의 메시지는 `status는 PLAYER, OB, COMPLETED_MEMBER, STAFF, DEFERRED 중 하나여야 합니다.`로 고정해 입력 원문·내부 enum 클래스명을 노출하지 않는다. 생략/null은 기존 필수 필드 오류 400이다. 검증 실패 시 이름·소속·감사·revision은 변경하지 않는다. 요청 스키마만 다섯 값으로 분리하며 기존 상세/공통 응답은 `WITHDRAWN`을 포함한 여섯 MembershipStatus와 기존 유예·탈퇴 이력을 보존한다. 명단 등록·가입 승인·내부 상태 정책은 바꾸지 않는다. 앱 소속 `STAFF`는 독립 관리자 어드민 계정의 로그인/권한과 연결하지 않는다.

선택 입력을 포함한 요청 예:

```json
{ "position": "SERVER", "status": "STAFF", "expectedRevision": 0, "targetGenerationId": 29, "name": "변경할 이름" }
```

- `targetGenerationId`: 생략·null·경로와 같은 ID이면 기존 소속 정정이다. 다른 양의 Long 정수면 기존 소속을 이동하지 않고 새 기수 소속을 추가한다. 소수·문자열·boolean·범위 초과는 400이며 없는 기수는 404다. 과거·현재·미래 기수 모두 지정할 수 있다.
- 순수 기수 추가는 원래 소속·팀·출결·점수·최초 승인·감사·revision을 바꾸지 않는다. 새 소속은 현재 시각에 등록되고 팀 미배정·revision 0이며 선택한 직군·상태를 갖는다. 이전 마감 세션을 소급 감점하지 않으며 새 PLAYER 점수는 100에서 시작한다. 회원 최초 승인 역할도 바꾸지 않고 별도 대상 기수 승인 이력을 남긴다. AVAILABLE 명단을 자동 소비하지 않는다.
- 이미 대상 소속이 있으면 WITHDRAWN도 포함해 `409 MEMBER_UPDATE_CONFLICT`다. 동일 요청 재전송도 409이며 덮어쓰기·복원은 없다. 추가 이력은 `GENERATION_ADDED`(이전 값 null, 이후 값 대상 기수 ID)로 기록된다. 응답 `memberId`는 동일하지만 `generationId`와 `membershipId`는 새 대상이며 revision은 0이다.
- `name`: 선택적 원문 문자열이다. 생략하면 유지하고 명시 null·비문자열·빈값·공백만·Kotlin length 100 초과는 `400 INVALID_MEMBER_REQUEST`다. 가입과 같은 UserName 검증을 사용하며 trim/별도 정규식을 추가하지 않는다. PostgreSQL UTF-8 text로 저장할 수 없는 NUL(U+0000)·단독 surrogate는 400이며 유효한 surrogate 쌍은 허용한다. 사용자 공통 이름이므로 모든 기수 목록·상세와 앱 프로필에 반영한다. 과거 발행/사진의 이름 snapshot은 재작성하지 않는다.
- 이름이 실제로 바뀌면 사용자 공통 감사 `NAME`을 한 번 저장하고 모든 기존 소속 revision을 각 1회 올린다. 같은 요청에서 position/status도 정정해도 해당 소속 revision은 합계 1회만 증가한다. 이름과 새 기수 추가를 함께 요청하면 원래 소속의 구조·역할·이력은 보존하되 공통 이름과 기존 소속 revision은 갱신되며 새 소속 revision은 0이다. 같은 이름만 다시 보내면 감사·revision을 추가하지 않는다.
- 다른 기수 화면에서 읽은 오래된 revision도 409로 거절한다. 이름/기수/승인/감사 변경은 한 트랜잭션이며 하나라도 실패하면 전체 롤백한다. 이름 감사는 모든 기수 상세의 `changes`에 함께 보이고, 실제 탈퇴 시 이전/이후 이름을 같은 트랜잭션에서 null로 비식별화하며 처리자·변경 시각 등 운영 메타데이터만 보존한다.

| HTTP status | code | 의미 |
| --- | --- | --- |
| `400` | `INVALID_MEMBER_REQUEST` | 잘못된 ID·필터·필수 수정 필드·값 |
| `400` | `INVALID_MEMBER_CURSOR` | 형식이 틀리거나 다른 기수·필터의 커서 |
| `401` | `STAFF_AUTHENTICATION_FAILED` | 어드민 토큰 누락·무효 |
| `404` | `GENERATION_NOT_FOUND` | 기수 없음 |
| `404` | `MEMBER_NOT_FOUND` | 선택 기수에 조회 가능한 회원 없음 |
| `409` | `MEMBER_UPDATE_CONFLICT` | 오래된 revision 또는 대상 기수 소속 중복(WITHDRAWN 포함) |
| `409` | `MEMBER_UPDATE_INELIGIBLE` | 탈퇴한 계정·기수 소속 |
| `500` | `ATTENDANCE_SCORE_INCONSISTENT` | 확정 출석 기록과 점수 불일치 |
| `503` | `MEMBER_DATA_UNAVAILABLE` | 회원 또는 출석 저장소 일시 오류 |

<a id="백오피스-멤버십-승인"></a>

## 어드민 회원 가입 심사

모든 승인 API는 `Authorization: Bearer <staff-access-token>` 헤더가 필요하다. 인증된 어드민 계정은 대상 기수와 무관하게 호출할 수 있으며, 토큰이 없거나 유효하지 않으면 `401 STAFF_AUTHENTICATION_FAILED`를 반환한다.

가입 완료 직후 현재 활동 기수의 `AVAILABLE` 명단과 이름·정규화 전화번호가 모두 일치하면 `Member`가 자동 승인된다. 그 외에는 `PENDING`으로 생성된다. 아래 목록에는 아직 승인되지 않은 회원만 반환된다. 목록은 검색 없이 가입 신청일 오름차순으로 조회하며 `nextCursor`가 있으면 다음 페이지를 요청한다.

### 가입 심사 목록

`GET /api/admin/membership-approvals?size=50&cursor={cursor}&reviewStatus=PENDING|REJECTED`

`reviewStatus`를 생략하면 자동 승인되지 않은 `PENDING`과 운영진이 거절한 `REJECTED`를 함께 조회한다. 선택 시 해당 상태만 조회한다. `APPROVED`와 탈퇴 계정은 항상 제외한다. 기본 `size`는 50이며 1~100을 허용한다. 가입 시각과 회원 ID 오름차순이다. 목록 항목의 상태는 `reviewStatus`로 구분하며 거절 사유는 기존 상세 API에서 확인한다.

```json
{
  "items": [
    {
      "memberId": 42,
      "userId": 100,
      "name": "홍길동",
      "phoneNumber": "+821012345678",
      "signedUpAt": "2026-10-14T10:30:00Z",
      "reviewStatus": "PENDING"
    }
  ],
  "nextCursor": "<opaque cursor>"
}
```

`nextCursor`는 그대로 다음 요청의 `cursor`에 전달한다. 기존 양의 정수 회원 ID cursor도 받지만 해당 행이 실제 삭제되어 없으면 `400 INVALID_MEMBER_REQUEST`다. 새 cursor는 행이 삭제되어도 계속 사용할 수 있으며, 다른 `reviewStatus` 필터에 재사용하거나 형식이 잘못된 경우에도 `400 INVALID_MEMBER_REQUEST`다. 페이지별로 현재 상태를 조회하므로 그 사이 승인·탈퇴로 조회 자격을 잃은 행은 다음 페이지에서 제외된다. 새로운 전체 결과가 필요하면 첫 페이지부터 다시 조회한다. 인증 실패는 `401 STAFF_AUTHENTICATION_FAILED`, 목록 저장소 조회 실패는 `500 MEMBER_APPROVAL_UNAVAILABLE`다.

### 상세 및 명단 후보

`GET /api/admin/membership-approvals/{memberId}`는 가입 신청 정보와 현재 심사 상태를 반환한다. `signedUpAt`은 가입 신청일이며 화면 표시는 `yyyy.MM.dd HH:mm`으로 처리한다.

직군은 개별 기수 소속의 속성이다. 상세 응답은 단일 `position` 또는 `generationIds` 대신 기수별 소속 목록을 반환한다.

```json
{
  "memberId": 42,
  "userId": 100,
  "name": "홍길동",
  "phoneNumber": "+821012345678",
  "accountDeleted": false,
  "signedUpAt": "2026-10-14T10:30:00Z",
  "reviewStatus": "APPROVED",
  "role": "PLAYER",
  "memberships": [
    {
      "generationId": 29,
      "joinedAs": "PLAYER",
      "status": "PLAYER",
      "position": "SERVER"
    }
  ],
  "rejectionReason": null
}
```

탈퇴한 계정은 상세 조회에서 `name`과 `phoneNumber`가 `null`, `accountDeleted`가 `true`다. 심사 대기 목록과 명단 후보에서는 제외되며 승인·거절 요청은 `409 MEMBER_CONFLICT`로 거절된다.

`GET /api/admin/membership-approvals/{memberId}/roster-candidates?generationId={generationId}`는 해당 기수의 사전 명단에서 이름과 전화번호가 모두 일치하는 `AVAILABLE` 후보를 반환한다. 매칭 후보에는 명단의 `generationId`, `position`, nullable `role`, 원본 전화번호를 포함한다. 레거시 명단은 `role`이 null일 수 있다.

### 승인

`POST /api/admin/membership-approvals/{memberId}/approve`

명단 승인 요청:

```json
{
  "approvalType": "ROSTER",
  "role": "PLAYER",
  "rosterEntryId": 3301
}
```

수동 승인 요청:

```json
{
  "approvalType": "MANUAL",
  "role": "OB",
  "position": null,
  "phoneNumber": null,
  "generationId": null
}
```

`role`은 `PLAYER`, `OB`, `COMPLETED_MEMBER`, `DEFERRED`, `STAFF` 중 하나이며 필수다. 독립 어드민 계정에는 앱 사용자 승인이나 기수 소속 생성을 적용하지 않는다. `position`은 선택이고 `PM`, `DESIGN`, `WEB`, `MOBILE`, `ANDROID`, `IOS`, `SERVER`, `AI_NATIVE`를 사용한다. `AI_NATIVE`의 화면 표기는 “AI NATIVE”다. 직군은 기수 소속 속성이므로 `position`을 지정할 때는 `generationId`도 필수다. 수동 승인에서 `OB`를 제외한 세 값은 `generationId`가 필수이고 `OB`는 기수를 모르는 경우 `generationId`와 `position`을 모두 null로 둘 수 있다. `phoneNumber`가 null이면 가입 시 입력한 기존 전화번호를 유지한다.

명단 승인 시 선택한 명단의 기수·직군(position)을 새 기수 소속에 반영하고 명단을 `MATCHED`로 기록한다. 어드민의 네 값 선택은 명단의 원래 `role`과 독립적이다. `PLAYER`/`OB`는 같은 이름의 최종 기수 소속 상태가 되고, `COMPLETED_MEMBER`/`DEFERRED`는 PLAYER로 가입한 뒤 같은 트랜잭션에서 해당 최종 상태로 전이하며 상태 이력을 남긴다. `Member.role`과 `Membership.joinedAs`는 진입 역할인 PLAYER/OB를 유지한다. 감사 이력에는 명단 원래 역할과 어드민 계정이 선택한 최종 상태를 별도 snapshot으로 남긴다. 전화번호 변경 요청이 있으면 사용자 계정에 반영한다. 승인 완료 시 가입 심사 상태가 `APPROVED`가 되고, 기수가 있으면 해당 기수의 기수 소속을 생성한다. 이미 같은 회원와 기수의 기수 소속이 있으면 `409 MEMBER_CONFLICT`다. 승인 당시 직군은 `member_review_histories`에 감사 snapshot으로도 남는다.

### 거절

`POST /api/admin/membership-approvals/{memberId}/reject`

```json
{ "reason": "사전 확인된 활동 대상자가 아닙니다." }
```

`reason`은 필수 JSON 문자열이다. 숫자·boolean·배열·객체는 문자열로 자동 변환하지 않는다. CRLF/CR을 LF로 통일하고 앞뒤 Unicode 공백을 제거한 **정규화 결과가 1~2,000 Unicode 코드포인트**여야 한다. UTF-16 길이·UTF-8 바이트 수·화면상 문자군 수 기준이 아니다. 내부 LF/TAB·특수문자·이모지는 허용하고 그 외 NUL을 포함한 C0/C1 제어문자는 앞뒤에 있어도 금지한다. 잘못된 단독 surrogate 등 유효하지 않은 Unicode 형식도 거절한다. 정규화 전 원문은 공백·CRLF 때문에 2,000자를 넘을 수 있으므로 OpenAPI의 원문 `maxLength` 제한은 두지 않고 정규화 후 제한을 설명한다.

성공 시 기존 `200 MemberDetailResponse`를 반환하며 `reviewStatus=REJECTED`, `rejectionReason`에는 정규화된 값이 들어간다. 회원 심사 기록과 감사 이력에 같은 사유를 저장해 상세 재조회에서도 제공하고 처리자·처리 시각을 보존한다. 요청은 path `memberId`와 어드민 Bearer 인증 외 별도 query/cookie가 없으며, 추가 응답 header/cookie는 없다. 재심사(REOPEN)는 현재 범위에 포함하지 않는다.

반려 사유 **입력 검증** 오류는 모두 `400 INVALID_MEMBER_REQUEST`이며 `message`는 다음과 같이 고정한다. 기존 비즈니스 오류와 상태·권한 분기는 유지한다.

| 입력 오류 | message |
| --- | --- |
| 누락·null·빈 값·공백만 | `반려 사유를 입력해 주세요.` |
| 정규화 후 2,000 코드포인트 초과 | `반려 사유는 2,000자 이하로 입력해 주세요.` |
| 문자열 외 타입 | `반려 사유는 문자열로 입력해 주세요.` |
| 금지 제어문자 | `반려 사유에 허용되지 않는 문자가 포함되어 있습니다.` |
| 잘못된 JSON·Unicode 형식 | `요청 형식을 확인해 주세요.` |

### 공통 오류

| HTTP status | code | 의미 |
| --- | --- | --- |
| `400` | `INVALID_MEMBER_REQUEST` | 승인 유형, 역할, 기수, 명단 후보 또는 거절 사유가 올바르지 않음 |
| `401` | `STAFF_AUTHENTICATION_FAILED` | 어드민 액세스 토큰이 없거나 유효하지 않음 |
| `404` | `MEMBER_NOT_FOUND` | 회원 또는 후보 명단을 찾을 수 없음 |
| `409` | `MEMBER_CONFLICT` | 이미 처리됨, 전화번호 중복 또는 기수 소속 중복 |

<a id="staff-인증"></a>

## 어드민 인증

### 로그인

`POST /api/admin/auth/sessions`

```json
{
  "loginId": "<staff-login-id>",
  "password": "<staff-password>"
}
```

```json
{
  "staff": {
    "id": 1,
    "displayName": "얍 운영진"
  },
  "accessToken": "<staff-access-token>"
}
```

로그인 아이디 존재 여부와 비밀번호 불일치는 모두 `401 STAFF_AUTHENTICATION_FAILED`로 동일하게 응답한다. 비밀번호는 비어 있을 수 없고 UTF-8 기준 72 bytes 이하여야 한다. 어드민 액세스 토큰에는 별도 만료 정책을 두지 않으며 로그아웃 또는 DBA 비밀번호 재설정으로 폐기한다.

### 로그아웃

`DELETE /api/admin/auth/sessions/current`

`Authorization: Bearer <staff-access-token>` 헤더가 필요하다. 성공하면 현재 토큰만 폐기하고 `204 No Content`를 반환한다.

어드민 계정 생성·비밀번호 재설정·삭제는 공개 API로 제공하지 않으며 DBA가 [어드민 계정 DB 운영 절차](docs/runbooks/staff-account-management.md)에 따라 수행한다.

## 어드민 전체 기수 선택 목록

`GET /api/admin/generations`

`Authorization: Bearer <staff-access-token>`이 필요하다. 어드민 계정은 기수 소속 제한 없이 **과거·현재·미래 전체 기수**를 조회한다. 기수 번호(`generationNumber`)·ID 내림차순으로 정렬하며, 생성일이나 활동 기간으로 필터링하지 않는다. 요청 body·query·cookie와 페이지네이션은 없다. 클라이언트는 첫 항목을 기본 기수로 선택하고 `generationId`를 세션·회원 등 다른 어드민 API에 전달한다.

```json
{
  "generations": [
    { "generationId": 42, "generationNumber": 29, "generationName": "29기" },
    { "generationId": 31, "generationNumber": 28, "generationName": "28기" }
  ]
}
```

`generations` 및 각 항목의 `generationId`·`generationNumber`·`generationName`은 모두 필수이며 null이 아니다. 등록된 기수가 없으면 `200`과 `{ "generations": [] }`를 반환한다. 별도 response header/cookie는 없다.

- `200 OK`: 전체 기수 목록
- `401 STAFF_AUTHENTICATION_FAILED`: 어드민 토큰 없음·무효 또는 일반 사용자 토큰 사용
- `500 GENERATION_QUERY_FAILED`: 기수 목록 저장소 조회 실패. 내부 원인은 응답에 포함하지 않는다.

### 어드민 기수 상세 조회

`GET /api/admin/generations/{generationId}`는 Staff Bearer 인증과 양의 정수 기수 ID를 요구한다. 과거·현재·미래 기수 모두 조회할 수 있다. [ADM-01·COM-03](https://github.com/YAPP-admin/yapp-plus-policy/tree/7884b7d915ec5ff8a4589a1aa2c339636c2ed173)

```json
{
  "generationId": 7,
  "generationNumber": 29,
  "generationName": "29기",
  "activityStartDate": "2026-11-14",
  "activityEndDate": "2026-12-12",
  "current": true
}
```

응답 필드는 모두 필수다. `current`는 한국 날짜가 활동 시작일과 종료일 사이에 있는지 나타내며 양 끝 날짜를 포함한다. 소모임 참여 대상에 현재 기수가 포함되면 `endDate`는 해당 `activityEndDate` 이하여야 한다.

잘못된 ID는 `400 INVALID_REQUEST`, 인증 실패는 `401 STAFF_AUTHENTICATION_FAILED`, 없는 기수는 `404 GENERATION_NOT_FOUND`, 저장소 오류는 `500 GENERATION_QUERY_FAILED`를 반환한다.

## 어드민 세션 관리

세션 관리 API는 `Authorization: Bearer <staff-access-token>` 헤더가 필요하다. 인증된 어드민 계정은 모든 기수의 조회·변경 API를 호출할 수 있다. 각 요청의 데이터 조회 범위는 path의 한 `generationId`로 제한된다.

### 세션 등록

`POST /api/admin/generations/{generationId}/sessions`

```json
{
  "name": "정기 세션",
  "location": "강남 모임 공간",
  "roadAddress": "서울특별시 강남구 테헤란로 123",
  "latitude": 37.5012346,
  "longitude": 127.0392457,
  "detailAddress": "3층",
  "startDate": "2026-10-17",
  "endDate": "2026-10-18",
  "startTime": "14:00",
  "endTime": "18:00",
  "type": "REGULAR"
}
```

날짜와 시간은 `Asia/Seoul` 기준이다. `startDate`와 `endDate`를 함께 보내야 하며, 기존 `date`만 보내면 시작·종료 날짜가 동일하다. 두 방식을 섞거나 종료 일시가 시작 일시 이하이면 `400 INVALID_SESSION_REQUEST`다. 운영진 목록의 `date`는 시작일 별칭으로 유지하고 `startDate`와 `endDate`를 함께 반환한다. `type`은 `REGULAR` 또는 `TEAM`이다. `REGULAR`은 기존 장소명 문자열 `location`과 `roadAddress`(도로명주소, 최대 255자), `latitude`(-90~90), `longitude`(-180~180)가 필수이고 `detailAddress`(최대 255자)는 선택이다. `TEAM`은 이 다섯 필드가 모두 null이거나 생략되어야 한다. 유효한 좌표 원값의 범위를 먼저 검사한 뒤 소수점 7자리로 HALF_UP 반올림하여 저장·응답한다. 서버는 주소·좌표의 실제 일치 여부나 사용자 현재 위치를 판정하지 않는다.

- `201 Created`: `{ "sessionId": 1 }`
- `400 INVALID_SESSION_REQUEST`: 이름·장소명·도로명주소·좌표 누락/범위·TEAM 장소 입력·기간·enum·날짜·시간 오류
- `401 STAFF_AUTHENTICATION_FAILED`: 어드민 액세스 토큰 없음 또는 무효
- `404 GENERATION_NOT_FOUND`: generation 없음
- `409 SESSION_DATE_CONFLICT`: 같은 기수에 같은 토요일의 삭제되지 않은 세션이 이미 존재함

### 세션 수정

`PUT /api/admin/generations/{generationId}/sessions/{sessionId}`

세션 등록과 동일한 JSON 본문 (`name`, `location`, `roadAddress`, `latitude`, `longitude`, `detailAddress`, `startDate`, `endDate`, `startTime`, `endTime`, `type`)으로 전체 덮어쓴다. 기존 REGULAR 세션도 수정할 때 도로명주소·좌표가 필수이며 서버가 기존 값을 추정하지 않는다. 날짜·시간은 `Asia/Seoul` 기준이다. 이름과 장소의 모든 속성은 출결 진행·마감 후에도 수정할 수 있다. 날짜·시작·종료 시각 또는 유형이 실제로 바뀌는 경우에만 출결 연관 자료를 검사한다. 실제 인증·운영진 정정·명찰 전달·점수 확정·보고 제출·TEAM 사진 최종 제출·출석 마감이 있으면 시각과 유형을 변경할 수 없다. 출석 코드만 발급되고 실제 인증은 없다면 시각은 변경할 수 있지만 유형은 변경할 수 없다. TEAM 사진 업로드 URL 예약만 있다면 시각과 유형을 변경할 수 있으며, 최종 사진 제출 때는 현재 세션을 다시 검사한다. 입력값이 현재 값과 같으면 수정 제한에 걸리지 않는다.

- `204 No Content`: 수정 성공. 응답 body 없음
- `400 INVALID_SESSION_REQUEST`: 생성과 동일한 입력 오류
- `401 STAFF_AUTHENTICATION_FAILED`: 어드민 액세스 토큰 없음 또는 무효
- `404 SESSION_NOT_FOUND`: 해당 기수의 삭제되지 않은 세션 없음
- `409 SESSION_UPDATE_CONFLICT`: 출결 자료나 마감 상태로 인해 요청한 시각·유형 변경 불가
- `409 SESSION_DATE_CONFLICT`: 같은 기수에 같은 토요일의 삭제되지 않은 세션이 이미 존재함

### 세션 목록

`GET /api/admin/generations/{generationId}/sessions?type=ALL`

`type`은 `ALL`, `REGULAR`, `TEAM` 중 하나이며 생략하면 `ALL`이다. 페이지네이션 없이 시작 일시 오름차순으로 반환한다.

```json
{
  "totalCount": 2,
  "allCount": 3,
  "regularCount": 2,
  "teamCount": 1,
  "sessions": [
    {
      "sessionId": 1,
      "name": "정기 세션",
      "location": "강남 모임 공간",
      "roadAddress": "서울특별시 강남구 테헤란로 123",
      "latitude": 37.5012346,
      "longitude": 127.0392457,
      "detailAddress": "3층",
      "date": "2026-10-17",
      "startTime": "14:00:00",
      "endTime": "18:00:00",
      "type": "REGULAR",
      "attendancePhase": "OPEN",
      "attendanceClosedAt": null,
      "attendanceSummary": {
        "status": "NOT_STARTED",
        "totalCount": 0,
        "presentCount": 0,
        "absentCount": 0,
        "undecidedCount": 0,
        "lateCount": 0,
        "reportCount": 0
      }
    }
  ]
}
```

`totalCount`는 현재 type 필터 결과이며, `allCount`, `regularCount`, `teamCount`는 해당 기수의 삭제되지 않은 세션 유형별 개수다. `REGULAR`과 `TEAM` 모두 출석 대상이며 `attendanceSummary.status`는 인원 집계와 독립적으로 판정한다. `REGULAR`은 출석 코드가 발급되면 `STARTED`, 아니면 `NOT_STARTED`다. `TEAM`은 현재 `UNDECIDED`가 아닌 실제 출결 판정이 하나라도 있으면 `STARTED`이며, 미정 행만 있거나 사진만 심사 중이면 `NOT_STARTED`다. 모든 count는 `NOT_STARTED`여도 실제 집계값을 반환한다. `TEAM`의 장소 필드 다섯 개는 모두 null이다. 기존 REGULAR 세션은 `location`을 유지하고 미등록된 신규 네 필드는 null이다. 장소 관련 네 응답 필드는 항상 존재하지만 null일 수 있다. 출석 요약은 항상 null이 아니며 count는 0 이상이다.

`attendanceSummary`의 모든 count는 필수 non-null 정수이며 빈 집계는 `0`이다.

| 필드 | 집계 기준 |
| --- | --- |
| `totalCount` | 저장된 전체 출결 기록 수 |
| `presentCount` | 현재 저장 상태 `PRESENT` 인원 |
| `absentCount` | 현재 저장 상태 `ABSENT` 인원 |
| `undecidedCount` | 현재 저장 상태 `UNDECIDED` 인원 |
| `lateCount` | 현재 저장 상태 `LATE_ONE_HOUR`·`LATE_THREE_HOUR` 인원 합계 |
| `reportCount` | 해당 기수·세션의 보고 제출 인원. 반복·다른 종류도 한 회원당 1명 |

정규 세션 코드 발급은 기존 출결 행과 운영진 수동 판정·시각을 보존하고, 발급 당시 PLAYER 중 아직 출결 행이 없는 사람만 추가한다. 따라서 코드 발급 전 수동 판정이 있어도 코드 발급을 진행할 수 있다.

`reportCount`는 출결 기록·출석 코드가 없어도 집계하며 결석 48시간 등 감점 인정기한을 검사하지 않는다. 감점 혜택이 없는 접수 이력도 포함한다. 보고 인원은 출결 상태와 중복될 수 있고 레거시 `EXCUSED_ABSENCE`·조퇴는 별도 count가 없으므로 각 항목의 합이 `totalCount`와 같다고 가정하지 않는다. 지각 인원도 기존 상태별 집계와 마찬가지로 저장 상태를 세며, 시각에 따른 점수 사건 통계를 재계산하지 않는다.

- `200 OK`: 목록 응답
- `401 STAFF_AUTHENTICATION_FAILED`: 어드민 액세스 토큰 없음 또는 무효
- `404 GENERATION_NOT_FOUND`: generation 없음
- `400 INVALID_SESSION_REQUEST`: 지원하지 않는 `type` query 값

`attendancePhase`와 `attendanceClosedAt`은 REGULAR/TEAM 모두 항상 존재한다. `attendancePhase`는 non-null `OPEN|CLOSED`이며 DB `attendance_closed_at`이 null이면 OPEN(미마감), 값이 있으면 CLOSED(마감)다. OPEN은 출석 인증 가능 시간이나 세션 진행 중이라는 의미가 아니다. `attendanceClosedAt`은 저장된 UTC ISO-8601 date-time을 그대로 반환하고, 미마감이면 null이다. 현재 시각이나 종료 시각에서 마감을 추정하지 않는다.

기존 마감 정책을 그대로 반영한다. 반복 마감 요청은 최초 마감 시각을 유지한다. 종료 전 마감 취소가 실제 성공하면 OPEN/null로 돌아가며 다시 마감하면 새 저장 시각을 반환한다. 종료 후 취소 요청은 기존 정책상 상태를 바꾸지 않아 CLOSED/기존 시각을 유지한다. `attendanceSummary.status`의 STARTED/NOT_STARTED는 출석 시작 판정이며 마감 여부와 독립적이다(예: 코드가 없는 빈 세션은 마감되어도 NOT_STARTED일 수 있음). 목록의 인증·type 필터·정렬·카운트·기존 오류 응답은 그대로다.

### 세션 삭제

`DELETE /api/admin/generations/{generationId}/sessions/{sessionId}`

출석 코드, 출석 레코드 또는 현행 사전보고(`attendance_report_submissions`)가 없는 세션만 soft delete할 수 있다. 출석 레코드 없이 현행 사전보고만 있어도 `409 SESSION_DELETE_CONFLICT`이며 보고와 세션을 보존한다. 삭제된 세션은 일반 목록과 신규 출결 동작에서 제외되며, 연결 데이터는 물리 삭제하지 않는다.

- `204 No Content`: 삭제 성공
- `401 STAFF_AUTHENTICATION_FAILED`: 어드민 액세스 토큰 없음 또는 무효
- `404 SESSION_NOT_FOUND`: 해당 기수의 삭제되지 않은 세션 없음
- `409 SESSION_DELETE_CONFLICT`: 출결 또는 보고가 연결된 세션

## 1. Kakao Native OIDC 인증

`POST /api/auth/oidc/kakao/native-authentications`

Android/iOS 클라이언트가 Kakao에서 받은 ID Token과 Kakao OIDC 요청에 사용한 원본 nonce를 서버로 전달한다.

### Request

```json
{
  "idToken": "<kakao-id-token>",
  "nonce": "<raw-nonce>"
}
```

| field | type | required | 설명 |
| --- | --- | --- | --- |
| `idToken` | string | yes | Kakao OIDC ID Token |
| `nonce` | string | yes | 클라이언트가 Kakao 요청에 사용한 원본 nonce |

### Response

- `200 OK`: `AuthenticationResponse`
  - 기존 사용자: `SIGNED_IN`
  - 신규 사용자: `SIGNUP_REQUIRED`
- `400 INVALID_REQUEST`: JSON 또는 요청 값 오류
- `401 AUTHENTICATION_FAILED`: ID Token/nonce 검증 실패 또는 credential 재사용

## 2. Apple Native OIDC 인증

`POST /api/auth/oidc/apple/native-authentications`

iOS 클라이언트가 Apple에서 받은 ID Token, authorization code와 원본 nonce를 전달한다. Android의 Apple 로그인은 이 endpoint 대신 browser/handoff 흐름을 사용한다.
Native 활성화에는 iOS Bundle ID와 Apple signing key, 계정 알림·철회 worker가 필요하다. Services ID와 browser redirect URI는 browser 로그인을 별도로 켤 때만 필요하다.

### Request

```json
{
  "idToken": "<apple-id-token>",
  "authorizationCode": "<apple-authorization-code>",
  "nonce": "<raw-nonce>"
}
```

| field | type | required | 설명 |
| --- | --- | --- | --- |
| `idToken` | string | yes | Apple OIDC ID Token |
| `authorizationCode` | string | yes | Apple authorization code |
| `nonce` | string | yes | 클라이언트가 Apple 요청에 사용한 원본 nonce |

### Response

- `200 OK`: `AuthenticationResponse`
- `400 INVALID_REQUEST`: JSON 또는 요청 값 오류
- `401 AUTHENTICATION_FAILED`: ID Token/code/nonce 검증 실패 또는 credential 재사용
- `503 APPLE_REVOKE_PENDING`: 동일 Apple 신원의 이전 토큰 철회 중. `Retry-After: 300`; 기다린 뒤 새 Apple 인증부터 다시 시작한다. 이전 code/ID Token은 재사용하지 않는다.
- `503 APPLE_UNAVAILABLE`: Apple 서명 키, 토큰 보관 또는 계정 상태 확인이 일시적으로 불가하다. 새 Apple 인증부터 다시 시작한다.

## Google Native OIDC 인증

`POST /api/auth/oidc/google/native-authentications`

Android/iOS 클라이언트는 Google 로그인에 사용할 원본 nonce를 생성하고, UTF-8 바이트의 SHA-256 소문자 16진수 해시값을 Google SDK에 전달한다. Google에서 받은 ID Token과 원본 nonce를 서버에 전달한다. 서버는 서명, issuer, Web Client ID audience, 만료, nonce 및 credential 재사용을 검증한다.

iOS 앱은 Google Auth Platform에 Bundle ID `org.yapp.yappplus`로 등록된 iOS OAuth 클라이언트의 ID를 `GIDClientID`에, 해당 클라이언트의 reversed client ID를 URL scheme에 설정한다. `GIDServerClientID`에는 백엔드가 검증하는 기존 Google Web Client ID를 설정한다. 원본 nonce를 서버에 보낼 수 있는 사용자 지정 nonce 기능은 GoogleSignIn iOS SDK 9.0.0 이상에서 지원한다. 실제 SDK 버전과 지원 iOS 버전은 iOS 담당자가 확정한다. iOS OAuth client secret이나 별도 iOS 백엔드 환경 변수는 사용하지 않는다.

```json
{
  "idToken": "<google-id-token>",
  "nonce": "<raw-nonce>"
}
```

| field | type | required | 설명 |
| --- | --- | --- | --- |
| `idToken` | string | yes | Web Client ID를 audience로 발급받은 Google ID Token |
| `nonce` | string | yes | Google 요청에 해시하여 전달한 nonce의 원본 |

- `200 OK`: `AuthenticationResponse` (`SIGNED_IN` 또는 `SIGNUP_REQUIRED`)
- `400 INVALID_REQUEST`: JSON 또는 요청 값 오류
- `401 AUTHENTICATION_FAILED`: ID Token/nonce 검증 실패 또는 credential 재사용

## 3. Kakao Web 로그인 시작

`GET /api/auth/oidc/kakao/authorization-requests`

서버가 state와 nonce를 생성·저장하고 Kakao authorization endpoint로 이동시킨다.

### Request

body와 query parameter가 없다.

### Response

- `302 Found`
  - `Location`: Kakao authorization URL
- `400 INVALID_REQUEST`: authorization 요청 생성 실패
- `401 AUTHENTICATION_FAILED`: OIDC 로그인이 비활성화됨

## 4. Apple Browser 로그인 시작

`GET /api/auth/oidc/apple/authorization-requests?client={client}`

Web 또는 Android browser flow를 시작한다.
`APPLE_BROWSER_LOGIN_ENABLED=false`가 기본값이다. Apple native 로그인만 활성화한 환경에서는 browser 시작과 callback을 `503 APPLE_UNAVAILABLE`로 거부한다. Browser를 켜려면 Apple 로그인·계정 알림·철회 worker가 활성화돼야 하고 실제 Services ID와 등록된 HTTPS redirect URI가 필요하다.

### Request

| query | type | required | values | 설명 |
| --- | --- | --- | --- | --- |
| `client` | string | yes | `WEB`, `ANDROID` | callback 완료 후 반환할 클라이언트 |

### Response

- `302 Found`
  - `Location`: Apple authorization URL
- `400 INVALID_REQUEST`: client enum 또는 authorization 요청 오류
- `401 AUTHENTICATION_FAILED`: OIDC 로그인이 비활성화됨
- `503 APPLE_UNAVAILABLE`: Apple browser 로그인이 비활성화됨. redirect나 cookie를 발급하지 않는다.

## 5. Kakao Web callback

`GET /api/auth/oidc/kakao/callback?code={code}&state={state}`

Kakao가 호출하는 callback이다. 클라이언트가 직접 credential을 만들어 호출하지 않는다.

### Request

| query | type | required | 설명 |
| --- | --- | --- | --- |
| `code` | string | yes | Kakao authorization code |
| `state` | string | yes | 로그인 시작 시 서버가 발급한 일회용 state |

### Response

- `302 Found`
  - 기존 사용자 `Location`: `{WEB_APP_ORIGIN}/auth/callback?result=SIGNED_IN`
  - 신규 사용자 `Location`: `{WEB_APP_ORIGIN}/auth/callback?result=SIGNUP_REQUIRED`
  - 기존 사용자: `Set-Cookie`로 남아 있는 registration cookie 만료 및 refresh cookie 발급
  - 신규 사용자: `Set-Cookie`로 registration cookie 발급
- `400 INVALID_REQUEST`: callback parameter 또는 결과 구성 오류
- `401 AUTHENTICATION_FAILED`: Provider code/token 검증 실패
- `401 AUTHENTICATION_STATE_INVALID`: state 만료 또는 재사용


## Google Web 로그인

`GET /api/auth/oidc/google/authorization-requests`는 요청 body·query 없이 호출한다. 서버는 state, nonce, PKCE를 저장하고 `302 Found`와 `Location: https://accounts.google.com/...`로 응답한다. 브라우저는 이 URL로 이동한다. `401 AUTHENTICATION_FAILED`는 OIDC 비활성화, `400 INVALID_REQUEST`는 authorization 요청 생성 실패다.

Google은 등록된 `GET /api/auth/oidc/google/callback?code={code}&state={state}`로 돌아온다. `code`와 `state`는 필수 query parameter다. 서버가 Google code를 교환하고 ID Token을 검증한 뒤 `302 Found`로 `{WEB_APP_ORIGIN}/auth/callback?result=SIGNED_IN` 또는 `?result=SIGNUP_REQUIRED`로 이동시킨다. 기존 사용자는 `Set-Cookie`로 남아 있는 registration cookie를 만료하고 HttpOnly refresh cookie를 받는다. 신규 사용자는 `Set-Cookie: yapp_registration_token=...; HttpOnly`를 받는다. callback 오류는 `400 INVALID_REQUEST`(parameter), `401 AUTHENTICATION_FAILED`(code/token), `401 AUTHENTICATION_STATE_INVALID`(state 만료·재사용)다. 클라이언트가 callback을 직접 호출하거나 client secret을 보유하지 않는다.

## 6. Apple Browser callback

`POST /api/auth/oidc/apple/callback`

Apple의 `form_post` callback이다. 최초 authorization 요청의 `client`에 따라 Web 또는 Android로 반환한다.

### Request

Content-Type은 Apple callback의 `application/x-www-form-urlencoded`다.

| form field | type | required | 설명 |
| --- | --- | --- | --- |
| `code` | string | yes | Apple authorization code |
| `id_token` | string | no | Apple form_post ID Token |
| `state` | string | yes | 로그인 시작 시 서버가 발급한 일회용 state |

### Response

- `302 Found`
  - Web: Kakao callback과 같은 결과 URL 및 HttpOnly cookie. 기존 사용자 `SIGNED_IN`이면 남아 있는 registration cookie를 만료하고 refresh cookie를 발급한다.
  - Android: `{ANDROID_AUTH_RETURN_URI}?handoffCode=<handoff-code>`
- `400 INVALID_REQUEST`: callback parameter 또는 반환 URI 구성 오류
- `401 AUTHENTICATION_FAILED`: Provider code/token 검증 실패
- `401 AUTHENTICATION_STATE_INVALID`: state 만료 또는 재사용
- `503 APPLE_REVOKE_PENDING`: 이전 Apple 토큰 철회 중. `Retry-After: 300`; 새 Apple authorization 요청부터 다시 시작한다.
- `503 APPLE_UNAVAILABLE`: Apple browser 로그인이 비활성화됐거나 서명 키·토큰 보관 경계가 일시적으로 불가하다. redirect나 cookie를 발급하지 않으며 새 Apple authorization 요청부터 다시 시작한다.

Android의 `handoffCode`는 Provider token이 아니며 `/api/auth/oidc/mobile-handoffs`에서 한 번만 소비한다.

## 7. Android OIDC handoff 소비

`POST /api/auth/oidc/mobile-handoffs`

### Request

```json
{
  "code": "<handoff-code>"
}
```

| field | type | required | 설명 |
| --- | --- | --- | --- |
| `code` | string | yes | Apple browser callback이 Android로 전달한 일회용 handoff code |

### Response

- `200 OK`: `AuthenticationResponse`
- `400 INVALID_REQUEST`: JSON 또는 요청 값 오류
- `401 AUTHENTICATION_STATE_INVALID`: handoff code 만료 또는 재사용
- `401 AUTHENTICATION_FAILED`: 검증된 발급 시각이 없는 이전 형식 Apple 인계 코드. 새 Apple 인증이 필요하다.
- `503 APPLE_REVOKE_PENDING`: 옛 Apple 토큰 철회 중. `Retry-After: 300`; 새 Apple browser authorization부터 다시 시작한다.
- `503 APPLE_UNAVAILABLE`: Apple browser 로그인이 비활성화됐거나 계정 상태 확인·credential 저장이 일시적으로 불가하다. 이미 발급된 Apple handoff code도 신규 사용자·세션 판정 전에 차단되며 새 Apple browser authorization부터 다시 시작한다.

<a id="8-user-가입-완료"></a>

## 8. 사용자 가입 완료

`POST /api/users`

OIDC 인증 후 발급된 registration token을 소비해 사용자와 로그인 세션을 한 트랜잭션에서 생성한다. 이 endpoint가 성공하면 회원가입 자체는 완료된다. 서버의 Asia/Seoul 날짜에 활동 중인 기수가 정확히 하나이고, 그 기수의 `AVAILABLE` 명단에서 이름(trim 비교)과 정규화된 E.164 전화번호가 모두 일치하며 명단의 직군·역할이 유효하면 `Member`를 자동 승인한다. 명단의 기수·직군과 `PLAYER`, `OB`, `COMPLETED_MEMBER`, `DEFERRED`, `STAFF` 최종 기수 소속 상태를 반영하고 명단을 `MATCHED`로 소비한다. 자동 승인에는 어드민 처리자가 없으며 별도 심사 출처·감사 이벤트를 기록한다. 자동 승인 결과와 토큰 소비·사용자 계정 및 가입 심사 기록·기수 소속·세션은 한 트랜잭션으로 확정된다.

현재 활동 기수가 없거나 둘 이상이면 기수를 추측하지 않고, 명단이 없거나 이름·전화번호가 불일치하거나 이미 `MATCHED`/`CANCELLED`이면 `PENDING`으로 가입한다. 명단 조회 후 새 명단이 등록된 기존 PENDING 계정은 소급 승인되지 않는다. 탈퇴 뒤 새 계정도 같은 명단 기준을 적용하며 과거 계정과 연결하지 않는다. 이후 어드민의 기존 명단·수동 승인/거절 API를 사용할 수 있다. 가입 요청에는 기수·직군·회원 상태 필드가 없다.

### Request — Native

```json
{
  "registrationToken": "<registration-token>",
  "name": "홍길동",
  "phoneNumber": "+821012345678"
}
```

### Request — Web

Web은 HttpOnly registration cookie를 사용하므로 body의 `registrationToken`을 생략할 수 있다.

```json
{
  "name": "홍길동",
  "phoneNumber": "+821012345678"
}
```

| field | type | required | 설명 |
| --- | --- | --- | --- |
| `registrationToken` | string | Native: yes, Web cookie: no | 일회용 가입 토큰 |
| `name` | string | yes | 사용자 이름 |
| `phoneNumber` | string | yes | E.164 형식 전화번호. SMS 인증은 현재 수행하지 않음 |

### Response

- `200 OK`: `SIGNED_IN` `AuthenticationResponse`
  - Native: refresh token을 body에 포함
  - Web: registration cookie 만료 + refresh cookie 발급, body의 refresh token은 `null`
- `400 INVALID_REQUEST`: 이름·전화번호 값 또는 JSON 오류. 필드를 특정할 수 있으면 아래 `fieldErrors`를 포함
- `401 AUTHENTICATION_FAILED`: registration token이 body/cookie 모두 없음
- `401 AUTHENTICATION_STATE_INVALID`: registration token 만료 또는 재사용. Apple의 이전 형식 가입 토큰에는 새 Apple 인증이 필요하다.
- `409 USER_ALREADY_EXISTS`: 전화번호 중복이면 `phoneNumber / ALREADY_EXISTS` field error 포함. OIDC identity 중복이면 `fieldErrors` 없음
- `500 USER_REGISTRATION_FAILED`: 가입 저장 또는 세션 저장·커밋 실패. 입력 오류 `400`과 구분한다.
- `503 APPLE_REVOKE_PENDING`: Apple 가입에 사용한 동일 신원의 이전 토큰 철회 중. `Retry-After: 300`; 새 Apple 인증부터 다시 시작한다.
- `503 APPLE_UNAVAILABLE`: Apple 계정 상태 확인 또는 credential 저장이 일시적으로 불가하다. 새 Apple 인증부터 다시 시작한다.

`fieldErrors`의 `field`는 `name` 또는 `phoneNumber`다. `code`는 `REQUIRED`, `INVALID_FORMAT`, `TOO_LONG`, `ALREADY_EXISTS` 중 하나다. 클라이언트는 `field`와 `code`로 입력 화면과 메시지를 결정하고 응답의 `message` 문자열을 파싱하지 않는다.

| 입력 | field | code |
| --- | --- | --- |
| 이름 누락·`null`·공백만 입력 | `name` | `REQUIRED` |
| 이름이 문자열이 아님 | `name` | `INVALID_FORMAT` |
| 이름 100자 초과 | `name` | `TOO_LONG` |
| 전화번호 누락·`null` | `phoneNumber` | `REQUIRED` |
| 전화번호가 문자열이 아니거나 E.164 위반 | `phoneNumber` | `INVALID_FORMAT` |
| 전화번호 중복 | `phoneNumber` | `ALREADY_EXISTS` |

이름과 전화번호가 모두 잘못되면 두 항목을 함께 반환한다. JSON 문법 오류처럼 필드를 특정할 수 없는 경우에는 `fieldErrors`가 없다. Native의 body token은 Web registration cookie보다 우선한다. 입력 오류, DB 중복, 세션 저장 실패로 가입 트랜잭션이 롤백되면 만료 전 동일 token으로 수정 또는 재시도할 수 있다. 실패한 Web 응답은 registration cookie를 만료시키거나 refresh cookie를 발급하지 않는다. 성공한 token은 다시 사용할 수 없으며, Web 성공 시 registration cookie를 만료시키고 refresh cookie를 발급한다. DB 커밋은 성공했지만 HTTP 응답만 유실됐거나 커밋 결과를 확인할 수 없다면, 소비된 token의 멱등 재사용을 기대하지 않고 새 OIDC 로그인을 시작한다. 기존 사용자로 확인되면 Native/Web/Android handoff의 `SIGNED_IN` 경로에서 새 세션을 받으며 Web callback은 남아 있는 registration cookie를 만료한다.

## Apple 계정 변경 알림

`POST /api/auth/oidc/apple/notifications`는 `APPLE_NOTIFICATION_ENABLED=true`에서만 등록되는 Apple 서버 간 알림 수신 경로다. 인증 header/cookie는 없으며 본문의 JWS 서명, Apple issuer, primary App ID audience, 발급 시각과 `jti`를 서버가 검증한다. `jti`와 계정 상태·세션 폐기는 한 DB 트랜잭션으로 기록한다. 탈퇴나 기수 소속 변경은 수행하지 않는다.

```json
{ "payload": "<apple-signed-notification-jws>" }
```

| field | type | required | 설명 |
| --- | --- | --- | --- |
| `payload` | string | yes | Apple이 전송한 서명된 JWS |

- `200 OK`: 새 알림, 중복 알림 또는 지난 알림을 처리했다. 응답 body/header/cookie 없음.
- `400 APPLE_NOTIFICATION_INVALID`: JSON/JWS가 잘못됐거나 서명·issuer·audience·시각 검증에 실패했다.
- `503 APPLE_NOTIFICATION_UNAVAILABLE`: Apple 공개키를 일시 조회할 수 없다. 같은 payload로 재시도한다.
- `500 APPLE_NOTIFICATION_FAILED`: 상태 저장에 실패했다. 같은 payload로 재시도한다.

`consent-revoked`는 YAPP 세션을 폐기하고 Apple 신원을 재인증 전까지 막는다. 이전 토큰 철회 완료 시각보다 지난 알림은 새 사용자 계정의 신원 연결에 적용하지 않는다. `account-deleted`는 같은 Apple 신원을 영구 차단한다. 알림은 사용자 또는 기수 소속을 삭제하지 않는다. Apple 응답 재전송 간격은 보장되지 않으므로 live 설정 전 실제 계정 순서 검증이 필요하다.

## 9. 세션 갱신

`POST /api/auth/session-renewals`

refresh token은 갱신할 때 회전한다. 이전 refresh token은 다시 사용할 수 없다.

### Request — Native

```json
{
  "refreshToken": "<refresh-token>"
}
```

### Request — Web

body 없이 HttpOnly refresh cookie를 전송한다.

| 입력 | required | 설명 |
| --- | --- | --- |
| body `refreshToken` | Native: yes | Native 앱이 저장한 refresh token |
| `yapp_refresh_token` cookie | Web: yes | 기본 이름이며 환경 설정으로 변경 가능 |

### Response

- `200 OK`: `SIGNED_IN`과 새 `SessionResponse`
  - Native: 회전된 refresh token을 body에 포함
  - Web: 회전된 refresh cookie를 발급하고 body의 refresh token은 `null`
- `400 INVALID_REQUEST`: JSON 오류
- `401 AUTHENTICATION_FAILED`: body/cookie에 refresh token이 없음
- `401 AUTHENTICATION_STATE_INVALID`: refresh token 만료, 폐기 또는 재사용

## 10. 현재 세션 로그아웃

`DELETE /api/auth/sessions/current`

### Request

- Native: 선택적으로 `{ "refreshToken": "<refresh-token>" }` body 전달
- Web: 선택적으로 HttpOnly refresh cookie 전달
- token이 없어도 멱등하게 완료한다.

### Response

- `204 No Content`: 세션 폐기 또는 이미 로그아웃된 상태
- `400 INVALID_REQUEST`: JSON 오류

Web refresh cookie가 존재하면 만료된 `Set-Cookie` header를 함께 반환한다.

## 11. 사용자 본인 프로필 조회

`GET /api/users/me`

`Authorization: Bearer <access-token>`으로 로그인 사용자의 본인 프로필을 조회한다. 다른 사용자 ID를 path·query·body로 입력받지 않는다. 요청 body·query·cookie 및 추가 요청 header는 없다. `200 application/json` 응답에는 아래 일곱 키가 항상 존재하며 추가 응답 header·cookie는 없다.

`userId`는 OpenAPI의 필수 필드이며 유효 기수 소속이 없어도 로그인 사용자의 ID를 반환한다.

```json
{
  "userId": 1,
  "name": "홍길동",
  "membershipStatus": "PLAYER",
  "generationId": 12,
  "generationNumber": 26,
  "position": "SERVER",
  "team": { "teamId": 3, "teamName": "프로필 팀" }
}
```

`userId`는 사용자 DB ID이고 `generationId`는 선택된 기수 DB ID, `generationNumber`는 표시 번호다. `membershipStatus`는 선택 기수의 `PLAYER`, `OB`, `COMPLETED_MEMBER`, `DEFERRED`, `STAFF` 중 하나이며 어드민 권한이나 가입 심사 역할과 다르다. `position`은 `PM`, `DESIGN`, `WEB`, `MOBILE`, `ANDROID`, `IOS`, `SERVER`, `AI_NATIVE` 또는 `null`이다. 레거시 소속에서 직군이 기록되지 않았다면 추정하지 않고 `null`을 반환한다.

유효한 기수 소속이 여러 개면 `Asia/Seoul` 현재 날짜가 활동 시작일과 종료일을 포함하는 소속을 우선한다. 해당 소속이 없으면 가장 높은 `generationNumber`의 소속을 선택하며 미래 기수도 후보에 포함한다. `WITHDRAWN` 소속은 선택하지 않는다. 가입 심사 기록이 있으면 승인된 소속만 표시하고, 심사 기록 없이 남아 있는 과거 기수 소속은 사용자 연결을 기준으로 표시한다. 승인 대기·반려 상태이거나 소속이 전혀 없는 유효 사용자는 `userId`, `name`을 받고 `membershipStatus`, `generationId`, `generationNumber`, `position` 및 `team`은 명시적인 `null`이다. `team`은 선택된 소속과 같은 기수의 비삭제 팀 정보이며 팀 미배정 시 `null`이다.

- `401 AUTHENTICATION_FAILED`: Bearer token 누락·무효·만료·폐기, 삭제된 계정 또는 모든 기수 소속이 `WITHDRAWN`인 사용자
- `409 ACTIVE_GENERATION_CONFLICT`: 한 사용자에게 현재 활동 기간의 유효 소속이 둘 이상인 데이터 충돌
- `503 USER_PROFILE_UNAVAILABLE`: 프로필 조회 저장소 장애

<a id="12-계정동아리-통합-탈퇴"></a>

## 12. 앱 탈퇴

아래 저장 처리는 앱에 저장된 기수 소속에 적용한다. [`MEM-04`](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/members.md#mem-04-탈퇴제적-원문-1-4) · [탈퇴 저장 및 인수 테스트](api/src/test/kotlin/backend/yappplus/auth/UserWithdrawalAcceptanceTest.kt)

`DELETE /api/users/me`

`Authorization: Bearer <access-token>`이 필요하다. 요청 본문은 없다. 현재 계정에 연결된 모든 기수 소속을 `WITHDRAWN`으로 바꾸고 모든 사용자 세션을 폐기하고 등록된 알림 기기를 삭제한다. Apple 계정은 자격 증명 폐기 작업을 등록한다. 이름, 전화번호, OIDC subject/email, 가입 신청 및 명단·공지 수신자·팀 사진 명단에 복제된 이름과 전화번호를 비식별화하며 사용자와 운영·출결·심사 이력의 연결 ID는 보존한다. 기수 소속이 없거나 가입 심사가 대기·반려 상태여도 탈퇴할 수 있다. Web refresh cookie가 있으면 만료된 `Set-Cookie`를 반환한다. Native 앱은 보관한 token을 삭제한다.

- `204 No Content`: 탈퇴 완료. 응답 본문 없음
- `401 AUTHENTICATION_FAILED`: access token 누락·만료·폐기, 또는 이미 탈퇴한 계정의 token
- `503 USER_WITHDRAWAL_FAILED`: 저장소 오류로 탈퇴가 완료되지 않음

재가입은 새 사용자와 새 승인 절차로 시작한다. 기존 이력은 새 계정에 연결하지 않는다. 이전에 발급된 presigned GET/PUT URL은 만료 시각까지 S3에서 철회할 수 없다. 새 URL의 유효 시간은 최대 5분이다. 배포 전에 발급된 15분 URL은 해당 URL의 만료 시각까지 사용할 수 있으나, 탈퇴 후 팀 사진 최종 제출은 거절된다.

`GET /api/admin/users/{userId}/retained-history?cursor=&size=20`

현행 사전보고 사유는 `ATTENDANCE_SUBMISSION`으로 제공한다. 구형 출결 보고 구조의 `ATTENDANCE_REPORT`·`ATTENDANCE_REPORT_CHANGE`·`ATTENDANCE_REPORT_HISTORY_ITEM`은 조회 원천에서 제외한다. 심사·회원 상태·출결·TEAM 사진 판단 등 다른 보존 이력과 응답 필드·정렬·페이지·인증 정책은 유지한다. 구형 테이블 자체의 삭제는 코드 참조 제거가 각 대상 환경에 배포된 뒤 별도 migration 단계로 진행한다. 이번 1차에서는 테이블을 유지한다.


인증된 모든 어드민 계정에게 `staffBearerAuth`로 보존된 자유 입력 사유를 제공한다. `userId`는 필수 path parameter, `cursor`는 직전 응답의 `nextCursor`, `size`는 1–100이다. `200` 응답은 `{ "items": [{ "sourceType", "sourceId", "occurredAt", "reason" }], "nextCursor": null }` 형식이다. 이력은 최신 시각부터 정렬하며 이름·전화번호·OIDC 식별자는 반환하지 않는다. 이력이 없으면 빈 배열을 반환한다. `400 INVALID_HISTORY_REQUEST`는 잘못된 cursor/size, `401 STAFF_AUTHENTICATION_FAILED`는 어드민 인증 실패, `404 USER_NOT_FOUND`는 존재하지 않는 사용자, `503 RETAINED_HISTORY_UNAVAILABLE`은 저장소 오류다. 보존된 팀 사진 원본은 기존 어드민 전용 팀 사진 조회 API의 `readUrl`로 열람한다.

## API 변경 체크리스트

API를 추가·수정·삭제하는 작업은 다음을 함께 확인한다.

1. Controller mapping과 HTTP DTO
2. Swagger `@Operation`, request/parameter, success/error `@ApiResponse`
3. 이 문서의 API 목록과 상세 request/response/error
4. 공유 DTO, 공통 exception mapping, cookie/header, redirect, enum 변경의 영향 API
5. Controller/acceptance test와 `/v3/api-docs` integration test
6. 클라이언트가 사용하는 field/status/error code의 하위 호환성

<a id="앱-기수-소속-staff-상태"></a>

### 활동 운영진

활동 운영진은 해당 기수의 `STAFF` 소속 상태를 가진다. 같은 기수에서 활동회원(`PLAYER`)이나 정회원 (OB) 상태를 동시에 가질 수 없다. 다른 기수의 기존 소속·팀·출결·점수는 보존한다. 독립 어드민 `Staff` 계정과 연결하지 않으며 활동 운영진의 사용자 토큰으로 `/api/admin/**`에 접근하면 `401 STAFF_AUTHENTICATION_FAILED`다.

명단 등록/조회, 수동·명단 승인 입력, 자동 승인, 회원 전체 목록·상세·정정, 프로필 응답에서 STAFF를 지원한다. 최초 STAFF 승인 시 `Member.role`, `Membership.joinedAs`, `Membership.status`를 STAFF로 저장한다. 기존 소속의 상태를 정정할 때 최초 joinedAs는 바꾸지 않으며 변경 이력만 추가한다. STAFF에서 기존 상태로 운영진 정정도 가능하나 탈퇴/복원은 기존 별도 흐름을 따른다. STAFF 자체는 PLAYER 출석·점수 대상이 아니며 기존 PLAYER 시기의 점수는 기존 보존 기준을 따른다. 직군·팀별 회원 필터의 PLAYER 한정, 출석 통계의 기존 4종 범위와 공지/알림 대상 그룹 선택지는 변경하지 않는다. ALL_USERS는 기존 승인·탈퇴 정책을 적용한다. STAFF 전용 관리자 기능이나 새 알림 그룹은 추가하지 않는다.

<a id="afterparty--기수-초대-및-참석-조사"></a>

## 뒤풀이 — 기수 초대 및 참석 조사

뒤풀이를 만들 때 지정한 기수에서 승인된 앱 회원 중 초대 대상을 확정한다. 활동 운영진(`STAFF`)은 독립 어드민 `Staff` 계정과 구분한다. 이후 신규 가입·역할/팀 변경으로 초대 대상을 추가·제거하지 않지만 `WITHDRAWN` 소속·soft delete 계정은 모든 열람·투표·집계에서 제외한다. 이름과 직군은 현재 사용자/해당 기수 소속 값이고, 팀 ID·팀 이름·그룹 역할은 생성 당시 값이다. 운영진 정정으로 응답이 입력된 경우에도 현재 응답이 있으면 참석자 명단을 조회할 수 있다. 운영진이 미응답으로 초기화하면 이 열람 권한은 다시 사라진다.

### 공통 계약

- 어드민 `/api/admin/**`: 독립 어드민 Bearer 인증. 앱 `/api/afterparties/**`: 사용자 Bearer 인증. 토큰 없음·무효는 각각 `401 STAFF_AUTHENTICATION_FAILED` / `401 AUTHENTICATION_FAILED`다. OPTIONS는 기존 CORS 정책을 따른다.
- 생성 본문: 필수 `title`, `content`, `startsAt`, `deadline`, `invitationRoles`.
- 수정 본문: 필수 `title`, `content`, `startsAt`, `deadline`. 생성과 같은 제목·내용·일시 규칙(미래 `deadline < startsAt`)을 적용한다. 초대 역할은 수정할 수 없다.
- 생성·수정 본문에서 선택 필드 `hyperlink`로 본문과 별도의 URL 하나를 받는다. 문자열의 앞뒤 공백을 제거한 뒤 최대 2,048자이며 호스트가 있는 절대 HTTP(S) URL이어야 한다. 생성에서 생략하거나 `null`이면 링크 없이 저장한다. 수정에서 생략하면 기존 링크를 유지하고, 문자열을 보내면 교체하며, `null`을 보내면 삭제한다.
- 제목은 앞뒤 공백 제거 후 **1~50 Unicode 코드포인트** 한 줄이며 제어문자·줄 구분자를 허용하지 않는다. 내용은 앞뒤 공백 제거 후 **1~2,000 코드포인트**이며 개행·탭·특수문자·이모지를 허용한다. NUL·잘못된 Unicode는 거절한다. 원본 문자열 길이가 아니라 정규화 후 길이를 검증하므로 OpenAPI 입력 문자열에 raw `maxLength`를 지정하지 않는다.
- `invitationRoles`는 `PLAYER`, `OB`, `COMPLETED_MEMBER`, `DEFERRED`, `STAFF` 중 하나 이상을 중복 없이 선택한다. 탈퇴 상태는 지정할 수 없다.
- 일시 입력은 offset 포함 ISO8601(`2030-11-30T18:00:00+09:00` 등), 연도 1~9999(UTC 변환 후에도 동일 범위), 소수 초는 마이크로초 이하를 버려 저장한다. 미래 `deadline < startsAt`이어야 한다. 요일은 입력하지 않는다.
- 응답 `startsAt`/`deadline`은 ISO8601 Instant 원본이며, `startsAtDisplay`/`deadlineDisplay`는 **KST `MM.dd [요일] HH:mm`**이다. 응답 시각은 `respondedAt`(nullable ISO8601)과 `respondedAtDisplay`(nullable KST `MM.dd HH:mm`)로 제공한다.
- 상태: `OPEN`(now < deadline), `CLOSED`(deadline <= now < startsAt), `ENDED`(startsAt <= now). ENDED는 실제 종료 시각이 아닌 뒤풀이 시작 시각 경과를 뜻한다.
- `counts`: `totalCount`, `respondedCount`, `attendingCount`, `notAttendingCount`, `unansweredCount`. 투표 완료 수는 참석+불참 합계다.
- 페이지 크기는 항상 **20**. `nextCursor=null`이면 마지막 페이지다. cursor는 버전·API·요청 주체·대상·필터에 연결되고 다른 조건으로 재사용할 수 없다. 잘못된 형식/범위/버전/필터의 cursor는 400이다. 별도 조회 스냅샷 테이블 없이 원본을 조회하므로 페이지 사이 응답·상태 변경/탈퇴 시 일부 중복·누락을 허용한다.
- 모든 실제 대상에 `afterpartyId`, `recipientId`, `userId`, `membershipId` 등 식별자를 포함한다.

### 어드민 API

| Method | Path | 요청/정상 응답 |
|---|---|---|
| GET | `/api/admin/generations/{generationId}/afterparties/recipient-count` | 필수 `roles` 복수 query. `200 {generationId, invitationRoles, recipientCount}`. 생성 직전 재계산되므로 미리보기 인원과 달라질 수 있다. |
| POST | `/api/admin/generations/{generationId}/afterparties` | 공통 생성 본문. `201` 생성된 기본 상세와 `Location: /api/admin/afterparties/{afterpartyId}`. |
| GET | `/api/admin/generations/{generationId}/afterparties` | `period=UPCOMING`(기본)/`PAST`, 선택 cursor. UPCOMING은 투표 마감 전(deadline>now), 시작 시각·ID 오름차순. PAST는 투표 마감 시각부터(deadline<=now), 시작 시각·ID 내림차순. `200 {items, nextCursor}`. |
| GET | `/api/admin/afterparties/{afterpartyId}` | `200` 기본 상세. |
| PATCH | `/api/admin/afterparties/{afterpartyId}` | 수정 본문. `200` 수정된 기본 상세. 저장된 뒤풀이 시작 시각부터 `409 AFTERPARTY_EDIT_CLOSED`. |
| GET | `/api/admin/afterparties/{afterpartyId}/team-responses` | `200 {afterpartyId, groups:[{groupId, kind, teamId, name, counts}]}`. |
| GET | `/api/admin/afterparties/{afterpartyId}/recipients` | `response=ALL`(기본)/`ATTENDING`/`NOT_ATTENDING`/`UNANSWERED`, 선택 cursor. `200 {afterpartyId, totalCount, items, nextCursor}`. totalCount는 필터와 무관한 전체 유효 초대 인원 수다. |
| PUT | `/api/admin/afterparties/{afterpartyId}/recipients/{recipientId}/response` | 필수 문자열 response=`UNANSWERED`/`ATTENDING`/`NOT_ATTENDING`. `200 {afterpartyId,recipientId,response,respondedAt}`. |

기본 상세/목록 항목: `afterpartyId`, `generationId`, `generationNumber`, `title`, `content`, `hyperlink`(링크가 없으면 `null`), `startsAt`, `startsAtDisplay`, `deadline`, `deadlineDisplay`, `invitationRoles`, `state`, `counts`.

팀별 집계는 대상이 존재하는 그룹만 반환한다. `kind=TEAM`은 `groupId=TEAM:{teamId}`와 생성 당시 팀 이름을 사용한다. 앱 STAFF는 팀과 무관하게 `kind=STAFF`, `groupId=STAFF`, `teamId=null`, `name=운영진`에 한 번만 집계한다. 나머지 팀 없는 대상은 `kind=UNASSIGNED`, `groupId=UNASSIGNED`, `teamId=null`, `name=미배정`이다. 그룹 합계는 전체 대상과 일치한다.

명단 항목: `recipientId`, `userId`, `membershipId`, `name`, `teamId`(nullable), `teamName`(nullable), `position`(nullable), `response`, `respondedAt`(nullable), `respondedAtDisplay`(nullable). 응답 시각 오름차순·recipientId 오름차순이고 미응답은 뒤에 ID순이다.

제목·소개 글·하이퍼링크·일정 수정은 행 잠금 이후 판단한 시각이 저장된 `startsAt` 이전일 때만 가능하다. 조사 기한이 지난 `CLOSED` 상태에서도 수정할 수 있으며, 새 `deadline`이 현재보다 뒤면 다시 `OPEN`이 되어 앱 투표가 가능하다. 초대 역할·초대 대상·응답과 응답 시각은 바꾸지 않는다. 앱 푸시·알림을 다시 보내지 않으며 수정자·수정 시각·이전 값 이력은 저장하지 않는다. 동시에 수정하면 마지막 저장 값이 적용된다.

운영진은 마감·시작 시각과 무관하게 응답을 언제든 수정한다. 실제 변경 시 표시 응답 시각을 수정 시각으로 갱신하고, UNANSWERED면 null로 초기화한다. 동일 값은 기존 시각·감사 이력을 유지한다. 변경 전후·운영진·시각은 내부 감사 이력에 원자적으로 남긴다. 앱과 운영진 간 특별한 우선순위 없이 최종 저장 응답이 적용된다.

### 앱 API

| Method | Path | 요청/정상 응답 |
|---|---|---|
| GET | `/api/afterparties` | `scope=INVITED`(기본)/`SETTLEMENT`, `filter=ALL`(기본)/`OPEN`/`CLOSED`, 선택 `cursor`. CLOSED에는 ENDED도 포함한다. 시작 시각·ID 내림차순 최대 20건. `200 {items,nextCursor}`. |
| GET | `/api/afterparties/{afterpartyId}` | `200` 상세 및 본인 응답. |
| GET | `/api/afterparties/{afterpartyId}/attendees` | 선택 cursor. 본인 현재 응답이 참석·불참 중 하나일 때만 가능. `200 {afterpartyId,attendingCount,items,nextCursor}`. |
| PUT | `/api/afterparties/{afterpartyId}/response` | 필수 문자열 response=`ATTENDING`/`NOT_ATTENDING`. `200 {afterpartyId,recipientId,response,respondedAt}`. |

`INVITED`는 본인이 참석 조사 대상인 뒤풀이를 조회한다. `SETTLEMENT`는 참석 조사 대상이나 응답 여부와 관계없이 본인이 조회할 수 있는 정산을 생성했거나 현재 송금 대상인 뒤풀이를 한 번씩 반환한다. 송금 완료도 포함하며 정산 대상에서 제외되거나 정산이 비활성화되면 해당 정산을 조회 조건에서 제외한다. 반환된 ID는 `GET /api/afterparties/{afterpartyId}/settlements`에 사용할 수 있다. 뒤풀이 상세·참석자 명단·투표에는 기존 초대 권한을 적용한다. 커서는 동일 사용자·범위·필터에서 사용하며 값이 잘못되거나 다른 범위의 커서를 보내면 `400 INVALID_AFTERPARTY_REQUEST`다.

목록 항목: `afterpartyId`, `title`, `startsAt`(세 필드 모두 OpenAPI 필수), `startsAtDisplay`, `deadline`, `deadlineDisplay`, `respondedCount`, `state`, 필수 `response`. 목록의 `response`는 로그인한 회원의 현재 응답이며, 참석 조사 대상이면 상세와 동일하게 `UNANSWERED`(미응답), `ATTENDING`(참석), `NOT_ATTENDING`(불참) 중 하나다. `scope=SETTLEMENT`에서 참석 조사 대상이 아닌 회원에게는 `response: null`을 반환한다. (COM-01, COM-02, MEM-05) 상세: `afterpartyId`, `title`, `content`, 동일 일정 필드, `state`, `response`, `attendingCount`(미응답이면 null). 목록과 상세의 필수 Boolean `settlementOpen`은 서버 시각이 투표 마감 시각(`deadline`)에 도달하면 `true`다. `scope=SETTLEMENT`에서도 같은 시간 기준을 사용하며, 신규 정산에 필요한 초대 등 사용자 권한은 별도로 확인한다. 투표 후 상세 화면의 참석자 목록은 `/attendees`로 이어서 조회한다.

참석자 항목: `recipientId`, `userId`, `membershipId`, `name`, `teamId`(nullable), `teamName`(nullable), `position`(nullable), **필수 Boolean `isMe`**. 참석으로 응답한 대상만 응답 시각·대상 ID 오름차순 20건이며 본인이 불참이어도 조회할 수 있다. 마감·종료 후에도 열람 가능하다.

앱 투표·변경은 잠금 획득 후 판단한 시각이 **deadline 직전일 때만** 가능하다. 정확히 deadline부터 같은 값의 재시도도 409다. 기한 전 같은 값은 기존 응답 시각 유지, 참석↔불참은 시각 갱신, 미응답 취소는 불가다. 운영진이 바꾼 응답도 사용자가 기한 전이라면 다시 변경할 수 있다.

앱 상세 응답에는 본문과 별도로 `hyperlink`도 포함된다. 링크가 없으면 `null`을 반환한다.

### 오류와 범위

| HTTP | code | 조건 |
|---|---|---|
| 400 | `INVALID_AFTERPARTY_REQUEST` | 필수/타입/ID/enum/문자/일시/커서/하이퍼링크 오류. 고정 메시지 `뒤풀이 요청이 올바르지 않습니다.` |
| 401 | 기존 인증 코드 | 유효한 사용자 또는 어드민 인증 없음. |
| 403 | `AFTERPARTY_RESPONSE_REQUIRED` | 초대됐지만 현재 미응답인 사용자의 참석자 명단 조회. |
| 404 | `GENERATION_NOT_FOUND` | 어드민 대상 수/생성/목록의 기수가 없음. |
| 404 | `AFTERPARTY_NOT_FOUND` | 글/대상 없음, 앱 초대 권한 없음, 탈퇴로 접근 권한 상실. |
| 409 | `AFTERPARTY_VOTING_CLOSED` | 앱 투표 마감. 운영진 수동 정정에는 적용하지 않음. |
| 409 | `AFTERPARTY_EDIT_CLOSED` | 뒤풀이 시작 시각 이후 수정. 고정 메시지 `시작한 뒤풀이는 수정할 수 없습니다.` |
| 503 | `AFTERPARTY_UNAVAILABLE` | 저장소 처리 실패. SQL·벤더 예외를 응답에 노출하지 않음. |

초대 범위 수정, 글 삭제, 푸시/앱 알림 생성은 이번 범위에 포함하지 않는다.

<a id="사용자-afterparty-정산"></a>

## 앱 모임 목록

`GET /api/gatherings`는 앱 사용자 Bearer 인증을 요구한다. [YAP-194의 결정](https://linear.app/yappplus/issue/YAP-194)과 [정책 PR #5의 COM-03·MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/pull/5)에 따라 비멤버를 포함한 승인·미탈퇴 사용자가 매 페이지를 조회할 수 있다.

| 쿼리 | 타입 | 필수 | 설명 |
| --- | --- | --- | --- |
| `filter` | string enum | 아니요 | `ALL`(기본)은 소모임과 아직 시작하지 않은 공개 번개를 합쳐 반환한다. `GATHERING`은 새로 개설한 소모임은 시작 전·활동 중·종료 상태를 모두 반환한다. 기존 모집형 데이터는 종전 필터를 따른다. `IMPROMPTU`는 아직 시작하지 않은 공개 번개를 반환한다. [YAP-195](https://linear.app/yappplus/issue/YAP-195) · [YAP-295](https://linear.app/yappplus/issue/YAP-295) · [YAP-296](https://linear.app/yappplus/issue/YAP-296) |
| `cursor` | string | 아니요 | 이전 응답의 `nextCursor`. 동일 사용자·필터에서 이어 쓸 수 있다. 생략하면 첫 페이지다. |
| `size` | integer | 아니요 | 번개 필터의 페이지 크기. 기본 20, 1~100. `ALL`과 `GATHERING`에서는 무시한다. |

`200` 응답은 필수 `items` 배열과 필수 nullable 문자열 `nextCursor`를 반환한다. 빈 목록은 `items: []`, 마지막 페이지는 `nextCursor: null`이다. 삭제된 항목은 제외한다.

`ALL`은 두 카드 유형을 합쳐 페이지당 최대 20건을 반환한다. 한국 시간 기준 소모임 활동 시작일과 번개 개최일을 내림차순으로 비교한다. 같은 날짜는 소모임이 먼저이고, 같은 유형 안에서는 ID 오름차순이다. 소모임의 기존 전체 조회 범위와 아래 번개 공개·날짜 조건을 적용한다. 이전 버전에서 발급받은 소모임 전용 `ALL` 커서는 기존 목록을 이어 조회한다. 혼합 목록은 새 첫 페이지부터 제공한다. [COM-03·COM-04](https://github.com/YAPP-admin/yapp-plus-policy/blob/e8db256dc43a0296d258f11f0728e9ef0f07464d/community.md)

`GATHERING`은 최대 20건이고, 모집 중이 먼저이며 각 모집 상태에서 마감 시각·유형·ID 오름차순이다. 모집 표시와 조회 대상의 생성 시각 상한은 첫 페이지 시각을 기준으로 한다. 노출 여부나 정렬에 쓰이는 날짜가 수정되면 순서나 반환 항목이 달라질 수 있다.

| 카드 필드 | 타입 및 값 |
| --- | --- |
| `type`, `id` | 각각 `GATHERING`과 양의 long. 두 값을 함께 카드 식별에 사용한다. |
| `title`, `subtitle` | 필수 문자열. |
| `thumbnailReference` | 대표 이미지의 절대 HTTPS URL 또는 기본 이미지 표시용 빈 문자열. 필수 문자열. |
| `status`, `startDate`, `endDate`, `openChatUrl` | 새 모임은 시작 전 `SCHEDULED`, 진행 중 `ACTIVE`, 종료 `ENDED`로 표시한다. 한국 시간 활동 날짜와 선택 링크를 제공한다. |
| `recruitmentStatus` | 필수 문자열 enum `RECRUITING`, `CLOSED`. `GATHERING`의 진행 중 항목은 `CLOSED`(마감)로 표시한다. |
| `recruitmentClosesAt` | 필수 ISO-8601 UTC 시각. 카드 날짜 표시의 기준이다. |
| `participantCount`, `capacity` | 현재 인원은 모임장을 포함한다. 새 모임의 정원은 null이다. |

목록과 참여자 조회에서 `thumbnailReference`에 같은 대표 이미지를 제공한다. 예시는 `https://images.example.com/gatherings/reading-club.jpg`다. 공개 HTTPS URL은 그대로 제공하고, 기존 `gathering/` 객체 키는 소모임 사진 버킷의 최대 5분 유효 S3 읽기 URL로 변환한다. 이미지 요청에는 별도 인증 헤더가 필요 없으며 URL을 가진 사용자는 유효기간 내 이미지를 읽을 수 있다. 만료되면 목록 또는 참여자 API를 다시 조회해 URL을 갱신한다. 각 조회에서 발급한 URL 문자열은 달라도 같은 객체를 가리킨다. 서명할 수 없거나 해석할 수 없는 참조는 빈 문자열을 반환한다. 빈 문자열 또는 이미지 다운로드 실패 시 앱은 기본 이미지를 표시한다.

오류는 공통 `ErrorResponse`를 반환한다. 잘못된 필터·커서는 `400 INVALID_GATHERING_REQUEST`, 토큰 없음·무효는 `401 AUTHENTICATION_FAILED`, 승인 필요는 `403 MEMBER_APPROVAL_REQUIRED`다. 승인 확인 실패는 `503 MEMBER_APPROVAL_CHECK_UNAVAILABLE`, 목록 저장소 장애는 유형에 따라 `503 GATHERING_UNAVAILABLE` 또는 `503 IMPROMPTU_UNAVAILABLE`이다. 허용 교차 출처 요청에는 기존 CORS 응답 헤더를 적용한다.

### 번개 필터와 대표 사진 재발급

`GET /api/gatherings?filter=IMPROMPTU`도 같은 Bearer 인증과 승인 규칙을 적용한다. `ALL`과 `IMPROMPTU` 모두 시작 시간이 있으면 시작 시각부터, 시간이 미정이면 개최일 다음 날 00:00(KST)부터 번개를 제외한다. 오늘 아직 시작하지 않은 번개와 시간이 미정인 오늘 번개를 포함한다. 방장 삭제, 방장 탈퇴·제적으로 인한 숨김, 어드민 숨김을 제외한다. 생성 시각 내림차순이고, 동률이면 모집 중 우선, 날짜·시간 오름차순(시간 미정은 마지막), ID 오름차순이다. 모집 상태는 첫 페이지 기준 시각이 실제 마감 시각(수동 마감이 있으면 수동, 그 외 예정 마감)에 도달했는지로 결정한다. 각 페이지에서 현재 노출 조건을 다시 확인한다. 일정·마감·노출이 변경되면 첫 페이지부터 새로 읽을 수 있다.

| 번개 카드 필드 | 타입 및 값 |
| --- | --- |
| `type`, `id` | `IMPROMPTU`, 양의 long |
| `thumbnailUrl` | 최대 5분 유효한 HTTPS URL, 발급 실패 시 null |
| `recruitmentStatus` | `RECRUITING` 또는 `CLOSED` |
| `title`, `body` | 문자열 |
| `startsDate`, `startsTime` | KST 날짜 `YYYY-MM-DD` 및 시각 `HH:mm`. 시간 미정은 null |
| `participantCount`, `capacity` | 방장을 포함한 취소하지 않은 참여 인원과 표시용 정원. 정원은 마감 여부에 영향을 주지 않는다. |

잘못된 `size`·필터·커서는 `400 INVALID_GATHERING_REQUEST`, 번개 조회 저장소 장애는 `503 IMPROMPTU_UNAVAILABLE`이다. 목록 요청 본문은 없다.

`GET /api/impromptus/{impromptuId}`와 `GET /api/impromptus/{id}/participants`는 가입 승인된 미탈퇴 회원이 날짜와 관계없이 공개 번개를 조회한다. 양의 long ID가 필요하며 요청 본문은 없다. 성공 응답은 `200`과 `Cache-Control: no-store`다.

* 상세는 `id`, `thumbnailUrl`(발급 장애 시 null), `recruitmentStatus`(`RECRUITING` 또는 `CLOSED`), `title`, `body`, `startsDate`(`YYYY-MM-DD`), `startsTime`(`HH:mm` 또는 null), `participantCount`, `capacity`, `recruitmentDeadlineAt`(예정 마감 ISO 8601), `manuallyClosedAt`(실제 수동 마감 ISO 8601 또는 null), `openChatUrl`을 제공한다. 링크는 현재 참여 중인 조회자에게만 제공하며 링크가 없으면 null이다. 모집 상태 판정에는 수동 마감 시각을 우선 적용한다.
* 명단은 `participantCount`, `capacity`, `participants`를 제공한다. 항목 필드는 `name`, `position`(nullable), `isHost`, `isMe`, `teamName`(nullable)이다. 방장 우선, 참여 시각과 사용자 ID 오름차순이다. 직군과 팀은 최신 유효 기수 소속에서 가져온다. 명단 및 각 번개 목록·상세 집계에서 참여 취소와 탈퇴·제적을 제외한다.

`GET /api/impromptus/{id}/thumbnail-image`도 같은 인증과 상세 공개 조건을 적용한다. 아래 오류 계약은 세 조회에 공통이다. 요청은 양의 long 경로 ID만 받는다. 성공 시 `200`, `Cache-Control: no-store`, `{ "url": "https://…", "expiresAt": "2027-01-01T03:05:00Z" }`를 반환한다. 만료된 사진 URL이 필요하면 재발급 API를 호출한다. URL을 가진 사용자는 만료까지 별도 인증 헤더 없이 사진을 읽을 수 있다.

| HTTP | code | 조건 |
| --- | --- | --- |
| 400 | `INVALID_IMPROMPTU_REQUEST` | 잘못된 ID |
| 401 | `AUTHENTICATION_FAILED` | 유효한 앱 인증 없음 또는 탈퇴 계정 |
| 403 | `MEMBER_APPROVAL_REQUIRED` | 가입 미승인 |
| 404 | `IMPROMPTU_NOT_FOUND` | 항목 없음 또는 현재 노출 조건 불충족 |
| 503 | `MEMBER_APPROVAL_CHECK_UNAVAILABLE`, `IMPROMPTU_UNAVAILABLE` | 승인 확인, 저장소 또는 사진 URL 발급 장애 |

[YAP-295 확정 기획](https://linear.app/yappplus/issue/YAP-295) · [COM-04·MEM-04·MEM-05 정책 기준](https://github.com/YAPP-admin/yapp-plus-policy/tree/bc023640ac9166c60af80e3f6f7956c2412e77ea)

## 어드민 소모임 대표 이미지 업로드

`POST /api/admin/gatherings/thumbnail-images/presign`은 Staff Bearer 인증을 요구하며 소모임 ID 없이 호출한다. [COM-03·ADM-01](https://github.com/YAPP-admin/yapp-plus-policy/tree/7884b7d915ec5ff8a4589a1aa2c339636c2ed173)

공지 이미지와 동일하게 `filename` (1~255자), `contentType` (image/jpeg 또는 image/png), `sizeBytes` (1~10,485,760바이트), `checksumSha256` (SHA-256의 표준 Base64)을 JSON으로 전달한다. `200`은 `imageKey`, `uploadUrl`, `signedHeaders`, `expiresAt`을 반환한다. 키는 `gathering/thumbnails/`로 시작한다.

5분 이내에 `uploadUrl`로 원본 파일을 PUT한다. 서명된 헤더를 전달하고 브라우저에서는 Content-Length를 자동 설정한다. 성공 후 `imageKey`를 소모임 생성·수정 요청의 `thumbnailReference`로 보낸다. 업로드 URL 자체는 저장하지 않는다. 기존 HTTPS 참조도 유지한다. 발급은 업로드 완료 확인을 보장하지 않는다.

오류는 `400 INVALID_GATHERING_REQUEST`, `401 STAFF_AUTHENTICATION_FAILED`, `503 GATHERING_PHOTO_UNAVAILABLE`이다.

## 어드민 소모임 생성·수정과 멤버 관리

두 API는 `Authorization: Bearer <staffAccessToken>`을 요구한다. 쿼리 파라미터, 쿠키와 별도 성공 헤더는 없다. [YAP-217](https://linear.app/yappplus/issue/YAP-217) · [COM-03·MEM-01·MEM-04·MEM-05·ADM-01](https://github.com/YAPP-admin/yapp-plus-policy/pull/5)

`POST /api/admin/gatherings`의 `Content-Type`은 `application/json`이다. 소개와 오픈채팅 URL은 선택이다.

| 필드 | 타입 | 의미 |
| --- | --- | --- |
| `leaderUserId` | 양의 int64 | 가입 승인·미탈퇴 모임장. 대상 기수와 회원 분류는 면제된다. |
| `title`, `thumbnailReference` | string | 필수. 제목은 최대 30자, 대표 이미지 한 장 필수 |
| `description`, `openChatUrl` | string 또는 null | 선택. 기존 부제는 소개로 사용 |
| `startDate`, `endDate` | date | 한국 시간 기준 시작일과 종료일. 현재 기수가 참여 대상이면 종료일은 기수 종료일 이하여야 한다. |
| `memberUserIds` | int64[] | 모임장을 제외한 최초 멤버 ID 한 명 이상. 중복 불가. |
| `participationTarget.generationIds` | int64[] | 등록된 양의 기수 ID. 중복 없이 하나 이상 지정한다. |
| `participationTarget.memberCategories` | string[] | `PLAYER`, `ACTIVE_STAFF`, `FORMER_STAFF`, `OB`, `COMPLETED_MEMBER` 중 중복 없이 하나 이상 지정한다. |

`201 Created`는 `gatheringId`와 저장한 `participationTarget`을 반환한다. 모임장과 최초 명단을 함께 저장한다. 개설 기수는 등록일의 활동 기수다. 참여 대상 기수는 멤버 자격에 적용한다.

### 소모임 수정과 멤버 제외

`PUT /api/admin/gatherings/{gatheringId}`는 생성 요청에서 `participationTarget`을 제외한 기본 정보와 명단을 교체한다. 기존 참여 대상에 따라 새 멤버의 자격을 검사한다. 활동 시작 후 시작일 변경은 거절한다. 모임장 교체는 명단과 함께 처리한다.

`DELETE /api/admin/gatherings/{gatheringId}/members/{userId}`는 모임장을 제외한 멤버를 제외한다. 모임장 포함 2명 미만이 되거나 종료 후 변경하면 `409 GATHERING_MEMBERSHIP_CLOSED`다. 기존 인증 글과 주차별 결과는 유지한다. 두 요청 모두 성공 시 204다.

### 어드민 소모임 종료와 삭제

COM-03·ADM-01에 따라 Staff Bearer 인증과 양의 모임 ID가 필요하다. `POST /api/admin/gatherings/{gatheringId}/end`는 활동 중인 모임을 즉시 종료하며 이미 종료된 경우에도 204다. 모집 중·반려 또는 활동 시작 시각과 동일한 시각에는 `409 GATHERING_NOT_ACTIVE`다. `DELETE /api/admin/gatherings/{gatheringId}`는 인증 글 작성 이력이 없을 때만 삭제 표시하고 204를 반환한다. 삭제한 인증 글도 작성 이력에 포함하며 이력이 있으면 `409 GATHERING_DELETE_CONFLICT`다. 두 API 모두 본문 없이 호출한다. ID 오류는 400, 인증 오류는 401, 삭제되었거나 없는 모임은 404, 저장소 장애는 503이다.

### 어드민 소모임 멤버 목록

`GET /api/admin/gatherings/{gatheringId}/members`는 독립 어드민 Staff Bearer 인증과 양의 int64 모임 ID를 요구한다. COM-03·MEM-05·ADM-01 기준으로 삭제되지 않은 모임의 명단을 페이지 구분 없이 조회한다. 탈퇴·제적 계정을 제외하고 모임장 우선, 가입 시각·사용자 ID 오름차순으로 정렬한다.

`200` 응답은 `{ gatheringId, members: [{ userId, name, role, generationId, generationNumber, membershipStatus, position }] }`이다. `role`은 `LEADER` 또는 `MEMBER`다. 소속은 WITHDRAWN을 제외한 가장 높은 번호의 기수 기준이며 소속이 없으면 기수 ID·번호·상태·직군은 null이다. 앱 참여자 응답에는 사용자 ID를 추가하지 않는다.

오류는 `400 INVALID_GATHERING_REQUEST`, `401 STAFF_AUTHENTICATION_FAILED`, `404 GATHERING_NOT_FOUND`, `503 GATHERING_UNAVAILABLE`이다.

### 어드민 소모임 멤버 추가

`PUT /api/admin/gatherings/{gatheringId}/members/{userId}`의 경로 ID는 양의 int64이고 요청 본문은 없다. 시작 전 또는 활동 중인 소모임에 정원 제한 없이 가입 승인·미탈퇴 회원을 추가한다. 지정된 기수와 분류가 한 기수 소속에서 모두 일치해야 한다. 활동 운영진은 한국 시간 기준 활동 중인 기수의 `STAFF`다. 이전 운영진은 활동이 끝난 기수의 `STAFF` 중 활동 중인 기수에 `STAFF` 소속이 없는 회원이다. 미설정 소모임에는 모든 정상 회원을 추가할 수 있다. 모임장이나 기존 모임멤버에게 같은 요청을 보내도 참여 관계를 유지한다. 성공 시 본문 없이 `204 No Content`를 반환한다.

| HTTP | 코드 | 조건 |
| --- | --- | --- |
| 400 | `INVALID_GATHERING_REQUEST` | 잘못된 본문, 경로 ID, 기수, 분류, 활동 날짜 또는 최초 명단 |
| 401 | `STAFF_AUTHENTICATION_FAILED` | Staff 인증 실패 |
| 404 | `GATHERING_NOT_FOUND` | 멤버 추가 대상 소모임이 없거나 삭제됨 |
| 409 | `GATHERING_MEMBERSHIP_CLOSED` | 반려·종료 상태에서 새 멤버 추가 |
| 422 | `GATHERING_PARTICIPANT_INELIGIBLE` | 모임장 또는 새 멤버가 승인·미탈퇴 조건을 충족하지 않거나 새 멤버가 참여 대상 밖에 있음 |
| 503 | `GATHERING_UNAVAILABLE` | 저장 또는 조회 실패 |


## 어드민 소모임 목록 조회

`GET /api/admin/gatherings`는 `Authorization: Bearer <staffAccessToken>`이 있는 모든 Staff 계정에 열려 있다. 선택 기수는 개설 기수와 비교한다. 개설 기수를 확정할 수 없는 기존 모임은 모든 기수의 목록과 탭별 집계에 포함한다. [ADM-01](https://github.com/YAPP-admin/yapp-plus-policy/blob/96f7493a983cb276987106d34b5ffc80da568be6/admin.md#adm-01-공통-미반영-원문-10-0) · [COM-03·MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/pull/5) · [YAP-207](https://linear.app/yappplus/issue/YAP-207)

| Query | 타입 | 의미 |
| --- | --- | --- |
| `generationId` | 양의 정수, 필수 | 사이드바에서 선택한 기수 ID |
| `tab` | enum, 선택 | `OPERATING`(기본값) 또는 `ENDED` |
| `query` | 문자열, 선택 | 소모임 이름 또는 모임장 이름의 부분 문자열. 앞뒤 공백을 제거하고 대소문자를 무시하며 최대 100자. 목록과 두 탭의 건수에 같은 조건을 적용한다. |
| `cursor` | 문자열, 선택 | 같은 기수·탭·검색어의 이전 응답 `nextCursor`. 최대 256자 |

`200`은 `items`, `operatingCount`, `endedCount`, `nextCursor`를 반환한다. 두 집계는 같은 기수와 이름 검색을 적용한 각 탭의 전체 건수다. 빈 결과의 `items`는 빈 배열이며 마지막 페이지의 `nextCursor`는 null이다. 정상 응답은 추가 헤더나 쿠키를 요구하지 않는다.

각 행은 `id`, `title`, nullable `leaderName`, `participantCount`, `capacity`, `status`, UTC `createdAt`, UTC `recruitmentClosesAt`를 반환한다. 현재 인원과 정원에는 모임장을 포함한다. 페이지는 최대 20건이며 상태 판정 기준 시각은 첫 페이지에서 정한다.

각 행에 `openingGenerationId`, `startDate`, `endDate`, `description`, `openChatUrl`, `thumbnailReference`를 추가한다. 개설 기수 미상은 null이다.

어드민 목록의 `items[].thumbnailUrl`은 이미지 표시용 HTTPS 주소다. 공개 URL은 그대로 반환하고 `gathering/` 키는 5분짜리 조회 URL로 변환한다. 만료 시 목록을 다시 조회한다. 참조가 없거나 지원하지 않는 값 또는 서명 실패 시 null이다. 수정 요청에는 원래의 `thumbnailReference`를 사용한다. [COM-03·ADM-01](https://github.com/YAPP-admin/yapp-plus-policy/tree/7884b7d915ec5ff8a4589a1aa2c339636c2ed173)

각 행의 `participationTarget`은 인증 현황과 동일한 기수·회원 분류 객체이며 두 축이 모두 미설정이면 null이다. `currentWeekStatus`는 활동 중인 모임의 한국 시간 기준 이번 주에 삭제되지 않은 인증 글이 있으면 `COMPLETED`, 없으면 `IN_PROGRESS`다. 시작 전·기존 모집 중·반려·종료 시 null이다. 목록의 기준 시각을 사용한다.

`OPERATING`에는 `ACTIVE`와 `SCHEDULED`를 반환한다. 기존 모집형 모임은 `RECRUITING`으로 표시한다. `ENDED`에는 `ENDED`, `REJECTED`를 반환한다. 각 정렬 그룹은 생성 시각·ID 내림차순이다. 기존 모집형 모임은 모집 마감 정각에 모임장 밖의 참여자가 없으면 `REJECTED`다. 삭제된 행은 조회하지 않는다.

- `400 INVALID_GATHERING_REQUEST`는 기수 ID 누락·형식 오류, 알 수 없는 탭, 길이를 초과한 검색어 또는 잘못된 커서에 반환한다.
- `401 STAFF_AUTHENTICATION_FAILED`는 Staff 인증이 없거나 유효하지 않을 때 반환한다. 앱 토큰도 이 오류에 해당한다.
- `503 GATHERING_UNAVAILABLE`는 저장소 조회에 실패했을 때 반환한다.

## 앱 소모임 활동 인증 조회

`GET /api/gatherings/{gatheringId}/activity`는 활동 중이거나 종료된 소모임의 주차 요약과 인증 글 목록을 반환한다. 앱 사용자 Bearer 인증이 필요하며 소모임 비멤버를 포함한 승인·미탈퇴 사용자가 열람할 수 있다. [YAP-197](https://linear.app/yappplus/issue/YAP-197) · [정책 PR #5의 COM-03·MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/pull/5)

| 입력 | 타입 | 필수 | 설명 |
| --- | --- | --- | --- |
| 경로 `gatheringId` | int64 | 예 | 양의 소모임 ID |
| 쿼리 `cursor` | string | 아니요 | 1–512자. 같은 사용자·소모임의 이전 응답 `nextCursor`. 생략하면 첫 페이지다. |

`200` 응답 필드는 아래와 같다. 모든 필드가 응답에 포함된다.

| 필드 | 타입 및 의미 |
| --- | --- |
| `weeks` | `{week: int, completed: boolean}` 배열. 한국 시간 기준 1주차부터 현재 주차 또는 실제 마지막 활동 주차까지 오름차순으로 제공한다. 삭제되지 않은 글이 주차에 하나 이상 있으면 `completed: true`다. |
| `canWrite` | boolean. 활동 중인 모임장·모임멤버만 `true`다. |
| `items` | 인증 글 배열. 선택한 인증 주차·실제 작성 시각·글 ID 내림차순으로 최대 20건을 제공한다. 글이 없으면 빈 배열이다. |
| `nextCursor` | nullable string. 이어 읽을 글이 없으면 `null`이다. |

글 항목에는 `id`, `authorId`(int64), `week`(양의 정수), `createdAt`(ISO-8601 UTC 시각), `authorName`(이름이 삭제된 계정이면 null), `body`(생략 시 null), `photoPreviewReferences`(등록 순서대로 앞의 최대 3장 문자열 참조), `photoPreviewUrls`(같은 순서의 5분 유효 서명 읽기 URL 배열), `photoCount`(전체 사진 개수), `likeCount`, `commentCount`(int64), `likedByMe`(boolean)가 포함된다. 삭제된 글과 댓글은 목록과 집계에서 제외한다. 이전 주차를 선택해 늦게 쓴 글은 선택한 주차에 표시된다. 주차 요약, 작성 가능 여부 및 집계는 각 요청 시점의 상태를 반영한다.

사진 URL은 목록을 요청할 때마다 발급한다. 각 URL은 같은 인덱스의 사진 참조에 대응하며, 미리보기로 제공할 사진이 없으면 빈 배열이다.

```json
{
  "weeks": [{"week": 1, "completed": true}],
  "canWrite": false,
  "items": [{
    "id": 123,
    "authorId": 42,
    "week": 1,
    "createdAt": "2026-12-19T08:00:00Z",
    "authorName": "김얍",
    "body": null,
    "photoPreviewReferences": ["activity/1.jpg"],
    "photoPreviewUrls": ["https://photos.example.com/activity/1.jpg?X-Amz-Expires=300&X-Amz-Signature=example"],
    "photoCount": 1,
    "likeCount": 0,
    "commentCount": 0,
    "likedByMe": false
  }],
  "nextCursor": null
}
```

| HTTP | 오류 코드 | 조건 |
| --- | --- | --- |
| 400 | `INVALID_GATHERING_REQUEST` | 잘못된 ID 또는 커서 |
| 401 | `AUTHENTICATION_FAILED` | 사용자 토큰 없음·무효 |
| 403 | `MEMBER_APPROVAL_REQUIRED` | 가입 승인 필요 |
| 404 | `GATHERING_NOT_FOUND` | 없거나 삭제된 소모임 |
| 409 | `GATHERING_ACTIVITY_NOT_STARTED` | 시작 전·기존 모집 중·반려 상태인 소모임 |
| 503 | `MEMBER_APPROVAL_CHECK_UNAVAILABLE` | 승인 확인 실패 |
| 503 | `GATHERING_UNAVAILABLE` | 소모임 저장소 장애 |
| 503 | `GATHERING_PHOTO_UNAVAILABLE` | 사진 읽기 URL 발급 실패 |

오류는 공통 `ErrorResponse`를 반환한다. 허용 교차 출처 요청에는 기존 CORS 응답 헤더를 적용한다.

## 어드민 소모임 지정 주차 인증 상세

어드민 주차별 인증 글 목록은 `GET /api/admin/gatherings/{gatheringId}/certification-status/{weekNumber}/posts`로 조회한다. 아래 상세 API와 같은 Staff 인증·주차 범위·오류 조건을 적용한다. 삭제되지 않은 인증 글을 작성 시각·ID 오름차순 20건씩 반환한다. 응답은 `{ items, nextCursor }`이며 각 항목은 아래 `representativePost`와 같은 형식이다. 마지막 페이지의 `nextCursor`는 null이다. 다음 조회는 같은 모임과 주차의 `nextCursor`를 쿼리 `cursor`에 전달한다. 잘못된 커서는 `400 INVALID_GATHERING_REQUEST`다.

`GET /api/admin/gatherings/{gatheringId}/certification-status/{weekNumber}`는 진행 중이거나 종료된 소모임 한 곳의 활동 주차 상세를 반환한다. `Authorization: Bearer <staffAccessToken>`이 필요하며 모든 백오피스 Staff가 사이드바의 선택 기수와 관계없이 조회할 수 있다. `gatheringId`는 양의 long, `weekNumber`는 `1`~`14` 정수다. 추가 요청 헤더, 본문, 쿼리, 쿠키 또는 추가 정상 응답 헤더·쿠키는 없다. [YAP-209 기획 결정](https://linear.app/yappplus/issue/YAP-209#comment-a342b042-4e29-4b90-952a-c075337863d3) · [COM-03·MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/pull/5)

`200` JSON은 `gatheringId`, `title`, `weekNumber`, `startsAt`(포함), `endsAt`(미포함), `status`, `representativePost`를 반환한다. 시각은 UTC ISO 8601이고 주차 경계는 한국 시간 기준이다. 1주차는 모집 마감 시각에 시작하고 다음 주차부터 월요일 0시에 시작한다. 유효 글이 있으면 `COMPLETED`, 글이 없는 현재 주차는 `IN_PROGRESS`, 글이 없는 지난 주차는 `NOT_CERTIFIED`이며 글이 없는 경우 `representativePost`는 `null`이다.

종료된 모임은 마지막 활동 주까지만 조회할 수 있으며 마지막 주의 종료 시각은 실제 종료 시각을 넘지 않는다. 글이 없는 마지막 주는 `NOT_CERTIFIED`다.

`representativePost`는 삭제되지 않은 글 중 작성 시각·ID가 가장 빠른 한 건이다. `id`, `authorName`, `createdAt`, `body`, `photoUrls`, `likeCount`, `commentCount`, `comments`를 포함한다. 선택 본문과 표시할 수 없는 작성자 이름은 `null`이며, 탈퇴가 확인된 글·댓글 작성자는 `탈퇴 사용자`로 표시한다. `photoUrls`는 등록 순서의 5분 유효 읽기 URL이며 첫 사진이 대표 사진이다. `commentCount`는 삭제되지 않은 전체 댓글 수다. `comments`는 그중 작성 시각·ID 내림차순 최대 20개이며 각 항목에 `id`, `authorName`, `body`를 제공한다. 댓글이 없으면 빈 배열이다.

| 상태 | 오류 코드 | 조건 |
| --- | --- | --- |
| `400` | `INVALID_GATHERING_REQUEST` | 경로 형식 또는 범위 오류, 미래 주차 |
| `401` | `STAFF_AUTHENTICATION_FAILED` | 유효한 Staff Bearer 토큰 없음 |
| `404` | `GATHERING_NOT_FOUND` | 존재하지 않거나 삭제된 소모임 |
| `409` | `GATHERING_NOT_ACTIVE` | 시작 전·기존 모집 중·반려 상태 |
| `503` | `GATHERING_UNAVAILABLE`, `GATHERING_PHOTO_UNAVAILABLE` | 조회 저장소 또는 사진 URL 발급 장애 |

## 앱 소모임 활동 인증 글 상세

`GET /api/gatherings/{gatheringId}/posts/{postId}`는 활동 중이거나 종료된 모임의 인증 글 한 건을 반환한다. 앱 사용자 Bearer 인증이 필요하며 비멤버를 포함한 승인·미탈퇴 사용자가 열람할 수 있다. 두 경로 ID는 양의 정수다. 추가 요청 헤더, 쿼리, 본문 또는 쿠키와 추가 정상 응답 헤더 또는 쿠키는 없다. [YAP-199](https://linear.app/yappplus/issue/YAP-199) · [COM-03·MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/pull/5) · [MEM-04](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/members.md#mem-04-탈퇴제적-원문-1-4)

`200` JSON 응답은 `id`, `week`(1 이상), `createdAt`(UTC), `authorId`, `authorName`, `authorProfileImageUrl`, `body`, `photoUrls`, `photoReferences`, `likeCount`, `commentCount`, `likedByMe`를 반환한다. 탈퇴 작성자는 `authorId=null`, `authorName="탈퇴 사용자"`로 표시하고 글을 보존한다. `authorProfileImageUrl=null`이면 앱 기본 이미지를 사용한다. 본문 생략 시 `body=null`이다. `photoUrls`는 등록 순서의 전체 사진에 대한 5분 유효 읽기 URL이다. `photoReferences`는 같은 순서의 전체 사진 참조다. 댓글·좋아요 수와 요청자의 좋아요 여부는 활동 목록과 같은 기준으로 계산한다. 댓글 목록은 별도로 요청한다.

| 상태 | 오류 코드와 조건 |
| --- | --- |
| 400 | `INVALID_GATHERING_REQUEST` · 잘못된 경로 ID |
| 401 | `AUTHENTICATION_FAILED` · 사용자 인증 실패 |
| 403 | `MEMBER_APPROVAL_REQUIRED` · 승인 회원 아님 |
| 404 | `GATHERING_POST_NOT_FOUND` · 누락·삭제·다른 모임 소속의 글 또는 열람 불가 모임 |
| 503 | `GATHERING_UNAVAILABLE`, `MEMBER_APPROVAL_CHECK_UNAVAILABLE`, `GATHERING_PHOTO_UNAVAILABLE` · 조회, 승인 확인 또는 사진 URL 발급 실패 |

## 앱 소모임 활동 인증 글 작성

[YAP-258](https://linear.app/yappplus/issue/YAP-258) · [COM-03](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/community.md#com-03-소모임-미반영-원문-9-3) · [MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/members.md#mem-05-기능별-권한대상-원문-1-5)

앱 사용자 Bearer 인증, 양의 int64 `gatheringId`, `Content-Type: application/json`이 필요하다. 쿼리와 쿠키는 사용하지 않는다. 승인·미탈퇴 상태인 현재 모임장 또는 모임멤버가 활동 중인 모임에서 예약하고 작성할 수 있다.

1. `POST /api/gatherings/{gatheringId}/post-photo-uploads`로 사진 한 장을 예약한다. 예를 들어 PNG 파일이라면 `{"contentType":"image/png","sizeBytes":2048,"checksumSha256":"<파일 SHA-256 다이제스트의 Base64>"}`를 보낸다. JPEG·PNG만 허용하며 크기는 1~10,485,760바이트다. `201` JSON은 `reference`, `uploadUrl`, `uploadHeaders`(문자열 맵), `uploadExpiresAt`, `reservationExpiresAt`을 반환한다. 별도 정상 응답 헤더는 없다.
2. 발급 후 5분 이내에 `uploadUrl`로 지정된 `uploadHeaders`와 원본 파일을 PUT한다. 각 사진에 대해 이 과정을 반복한다. 예약은 1시간 유효하다.
3. `POST /api/gatherings/{gatheringId}/posts`로 `{"weekNumber":1,"body":"이번 주 활동 기록","photoReferences":["<예약 응답의 reference>"]}`를 보낸다. `weekNumber`(int32, 필수)는 1 이상의 현재 또는 지난 활동 주차다. `body`(string, 선택)는 확장 자소 클러스터 기준 최대 500자로, 생략하거나 null이면 본문 없이 저장한다. `photoReferences`(string[], 필수)는 해당 소모임에서 요청자가 작성용으로 예약하고 업로드한 미사용 참조 1~10개다. 중복 참조는 거절하고 배열 순서대로 저장한다. 첫 사진을 대표로 사용한다.

작성 성공은 `201 Created`이며 `Location: /api/gatherings/{gatheringId}/posts/{postId}`와 상세 조회와 같은 JSON(`id`, `week`, `createdAt`, `authorId`, `authorName`, `authorProfileImageUrl`, `body`, `photoUrls`, `photoReferences`, `likeCount`, `commentCount`, `likedByMe`)을 반환한다. 초기 집계는 `0`, `0`, `false`다. 작성자는 인증 주체이며 이미 완료된 주차에도 새 글을 작성할 수 있다. 작성 응답을 받지 못하면 활동 목록을 새로고침해 게시 여부를 확인한다. 글 저장이 완료된 예약은 다시 사용할 수 없다.

| 상태 | 코드 | 조건 |
| --- | --- | --- |
| 400 | `INVALID_GATHERING_REQUEST` | 잘못된 경로 ID·JSON·입력값 또는 중복 참조 |
| 400 | `INVALID_GATHERING_PHOTO_UPLOAD` | 유효한 작성용 예약이 아니거나 파일 미업로드·검증 실패. 작성 요청에 해당한다. |
| 401 | `AUTHENTICATION_FAILED` | 토큰 누락 또는 무효 |
| 403 | `MEMBER_APPROVAL_REQUIRED` | 승인된 회원이 아님 |
| 403 | `GATHERING_POST_CREATE_FORBIDDEN` | 현재 모임에 참여하지 않음 |
| 404 | `GATHERING_NOT_FOUND` | 모임이 없거나 삭제됨 |
| 409 | `GATHERING_POST_CREATE_CLOSED` | 활동 시작 전·반려·종료 |
| 409 | `GATHERING_POST_FUTURE_WEEK` | 미래 주차. 작성 요청에 해당한다. |
| 415 | — | 지원하지 않는 요청 Content-Type |
| 503 | `MEMBER_APPROVAL_CHECK_UNAVAILABLE` | 승인 조회 장애 |
| 503 | `GATHERING_UNAVAILABLE` | 소모임 저장소 장애 |
| 503 | `GATHERING_PHOTO_UNAVAILABLE` | 사진 저장소 또는 URL 발급 장애 |

## 앱 소모임 활동 인증 글 수정

[YAP-204](https://linear.app/yappplus/issue/YAP-204) · [COM-03](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/community.md#com-03-소모임-미반영-원문-9-3) · [MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/members.md#mem-05-승인-회원-접근-범위)

두 API 모두 앱 사용자 Bearer 인증, 양의 `int64` 경로 ID `gatheringId`와 `postId`, `Content-Type: application/json`을 요구한다. 쿼리와 쿠키는 사용하지 않는다. 승인·미탈퇴 상태이며 활동 중인 모임에 현재 참여하는 작성자만 요청할 수 있다.

### 사진 업로드 예약

`POST /api/gatherings/{gatheringId}/posts/{postId}/photo-uploads`는 요청당 사진 한 장을 예약한다.

| 필드 | 타입 | 필수 | 설명 |
| --- | --- | --- | --- |
| `contentType` | string | 예 | `image/jpeg` 또는 `image/png` |
| `sizeBytes` | int64 | 예 | 1–10,485,760바이트 |
| `checksumSha256` | string | 예 | 파일 SHA-256 다이제스트의 표준 Base64 인코딩 |

`201` JSON 응답은 `reference`, `uploadUrl`, `uploadHeaders`(문자열 맵), `uploadExpiresAt`, `reservationExpiresAt`을 반환한다. 별도 정상 응답 헤더는 없다. 앱은 발급 후 5분 이내에 `uploadUrl`에 지정된 헤더와 원본 파일을 `PUT`한다. 예약은 생성 후 1시간 유효하다. 성공한 파일 PUT의 `reference`를 아래 글 수정 요청에 포함하면 서버가 파일 형식·크기·체크섬·파일 서명과 예약 대상을 확인한다.

### 글 수정

`PUT /api/gatherings/{gatheringId}/posts/{postId}`는 주차와 본문, 최종 사진 목록을 한 번에 반영한다.

| 필드 | 타입 | 필수 | 설명 |
| --- | --- | --- | --- |
| `weekNumber` | int32 | 예 | 양의 정수. 수정 시점 기준 현재 또는 지난 활동 주차 |
| `body` | string | 아니요 | 확장 자소 클러스터 기준 최대 500자. 생략하거나 null이면 본문을 지운다. |
| `photoReferences` | string[] | 예 | 1–10개. 이 글의 기존 참조와 이 글에 예약한 본인 소유의 완료된 신규 업로드를 최종 순서로 보낸다. 첫 사진을 대표로 사용한다. |

성공 응답은 `204`이며 본문과 별도 헤더는 없다. 글 ID·작성자·최초 작성 시각·댓글·좋아요는 유지된다. 이전 주차에 유효한 글이 남지 않으면 미인증으로 표시된다. 실패하면 이전 글을 보존한다.

| 상태 | 코드 | 조건 |
| --- | --- | --- |
| 400 | `INVALID_GATHERING_REQUEST` | 잘못된 경로 ID, JSON 또는 입력값 |
| 400 | `INVALID_GATHERING_PHOTO_UPLOAD` | 현재 글에서 사용할 수 없는 사진 참조, 만료된 예약, 파일 미업로드 또는 파일 검증 실패. 수정 요청에 해당한다. |
| 401 | `AUTHENTICATION_FAILED` | 토큰 누락 또는 무효 |
| 403 | `MEMBER_APPROVAL_REQUIRED` | 승인된 회원이 아님 |
| 403 | `GATHERING_POST_EDIT_FORBIDDEN` | 작성자가 아니거나 현재 모임에 참여하고 있지 않음 |
| 404 | `GATHERING_POST_NOT_FOUND` | 글 또는 모임이 없거나 삭제됨. 글이 다른 모임에 속한 경우 포함. |
| 409 | `GATHERING_POST_EDIT_CLOSED` | 활동 시작 전, 반려 또는 종료 |
| 409 | `GATHERING_POST_FUTURE_WEEK` | 미래 주차. 수정 요청에 해당한다. |
| 415 | — | 지원하지 않는 요청 Content-Type |
| 503 | `MEMBER_APPROVAL_CHECK_UNAVAILABLE` | 승인 조회 장애 |
| 503 | `GATHERING_UNAVAILABLE` | 소모임 저장소 장애 |
| 503 | `GATHERING_PHOTO_UNAVAILABLE` | 사진 저장소 장애 |

오류 응답은 공통 `ErrorResponse` 형식을 사용한다. 허용 교차 출처 요청에는 공통 CORS 응답 헤더를 적용한다.

## 소모임 활동 인증 글에 댓글 작성

`POST /api/gatherings/{gatheringId}/posts/{postId}/comments`는 활동 중이거나 종료된 소모임의 열람 가능한 글에 댓글을 등록한다. 앱 사용자 Bearer 인증이 필요하다. 작성자는 인증 주체로 설정하며, 승인·미탈퇴 사용자라면 소모임 비멤버도 작성할 수 있다. 같은 사용자가 동일한 본문을 여러 번 보내면 각각 댓글로 등록한다. [YAP-202](https://linear.app/yappplus/issue/YAP-202) · [COM-03](https://github.com/YAPP-admin/yapp-plus-policy/blob/2bda39a8fe94d298f893656cdab54b08f97f8d9c/gathering.md) · [MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/blob/96f7493a983cb276987106d34b5ffc80da568be6/members.md#mem-05-기능별-권한대상-원문-1-5)

경로의 `gatheringId`와 `postId`는 양의 정수다. `Content-Type: application/json` 요청의 필수 `body`는 공백뿐인 값과 NUL을 제외한 일반 텍스트다. 화면에 보이는 글자(Unicode 확장 자소 클러스터) 기준 최대 200자이며 입력한 본문을 그대로 저장한다.

성공하면 `201 Created`로 `comment`와 `commentCount`를 반환한다. `comment`는 댓글 목록의 항목과 같은 구조다. 새 댓글의 `edited`는 `false`, `editedAt`은 `null`이며 `canDelete`는 `true`이며 `canEdit`은 활동 중에만 `true`다. `commentCount`는 해당 글의 삭제되지 않은 댓글 수로, 새 댓글을 포함한다.

| 상태 | 오류 코드 | 조건 |
| --- | --- | --- |
| 400 | `INVALID_GATHERING_REQUEST` | 잘못된 경로 ID, JSON 또는 본문 규칙 위반 |
| 401 | `AUTHENTICATION_FAILED` | 유효한 앱 사용자 인증 없음 |
| 403 | `MEMBER_APPROVAL_REQUIRED` | 승인·미탈퇴 조건 미충족 |
| 404 | `GATHERING_POST_NOT_FOUND` | 대상 없음, 경로 소속 불일치, 삭제된 모임·글 또는 열람할 수 없는 글 |
| 415 | — | 요청 Content-Type이 `application/json`이 아님 |
| 503 | `GATHERING_UNAVAILABLE`, `MEMBER_APPROVAL_CHECK_UNAVAILABLE` | 댓글 저장 또는 회원 승인 확인 실패 |

## 앱 소모임 활동 인증 글 삭제

`DELETE /api/gatherings/{gatheringId}/posts/{postId}`는 승인·미탈퇴 상태의 앱 사용자 Bearer 인증과 양의 정수 경로 ID를 요구한다. 활동 중인 소모임의 모임장 또는 모임멤버가 본인의 글을 삭제할 수 있다. 요청 본문·쿼리·추가 헤더·쿠키는 없다. 성공하면 본문·추가 헤더·쿠키 없이 `204 No Content`를 반환한다. [YAP-205](https://linear.app/yappplus/issue/YAP-205) · [COM-03·MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/pull/5)

삭제된 글과 그 사진·댓글·좋아요는 글 조회에서 제외한다. 활동 목록을 다시 읽으면 같은 주차에 글이 남아 있는 동안 인증 완료가 유지되며, 마지막 글을 지우면 미인증으로 돌아간다.

| 상태 | 오류 코드 | 조건 |
| --- | --- | --- |
| 400 | `INVALID_GATHERING_REQUEST` | 경로 ID가 양의 long이 아님 |
| 401 | `AUTHENTICATION_FAILED` | 토큰이 없거나 유효하지 않음 |
| 403 | `MEMBER_APPROVAL_REQUIRED`, `GATHERING_POST_DELETE_FORBIDDEN` | 승인된 계정이 아니거나 작성자·현재 참여 조건을 충족하지 않음 |
| 404 | `GATHERING_POST_NOT_FOUND` | 해당 모임의 글을 찾을 수 없음. 다른 모임의 글이나 삭제된 글에 대한 재요청도 포함 |
| 409 | `GATHERING_POST_DELETE_CLOSED` | 모임이 활동 중이 아님. 종료 시각 정각부터 적용 |
| 503 | `GATHERING_UNAVAILABLE`, `MEMBER_APPROVAL_CHECK_UNAVAILABLE` | 소모임 저장소 또는 승인 상태 조회를 사용할 수 없음 |

## 소모임 활동 인증 글의 본인 댓글 수정

`PATCH /api/gatherings/{gatheringId}/posts/{postId}/comments/{commentId}`는 앱 사용자 Bearer 인증과 `Content-Type: application/json`을 요구한다. 경로의 세 ID는 모두 양의 int64다. 승인·미탈퇴인 댓글 작성자가 활동 중인 소모임에서 호출할 수 있으며 소모임 소속은 필요하지 않다. [정책 PR #5의 COM-03·MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/pull/5) · [YAP-203](https://linear.app/yappplus/issue/YAP-203)

요청 본문은 필수 문자열 필드 `body`를 받는다. 본문 전체가 공백일 수 없으며 확장 자소 클러스터 기준 최대 200자다. 가족 이모지나 결합 문자처럼 화면에서 한 글자로 보이는 시퀀스를 1자로 센다. [YAP-202](https://linear.app/yappplus/issue/YAP-202)

`200 OK` JSON 응답은 댓글 `id`(int64), 수정한 `body`(문자열), 최초 `createdAt`(UTC date-time), `edited`(boolean, true), 마지막 `editedAt`(UTC date-time)을 반환한다. 기존 작성자, 글 소속, 댓글 수와 최초 작성 시각·ID 기준 목록 순서를 유지한다. 허용된 교차 출처에는 공통 CORS 응답 헤더를 적용한다.

| HTTP | 오류 코드 | 조건 |
| --- | --- | --- |
| 400 | `INVALID_GATHERING_REQUEST` | 잘못된 경로 ID, JSON, 본문 값 또는 길이 |
| 401 | `AUTHENTICATION_FAILED` | 토큰 없음 또는 무효 |
| 403 | `MEMBER_APPROVAL_REQUIRED` | 승인·미탈퇴 조건 미충족 |
| 403 | `GATHERING_COMMENT_AUTHOR_REQUIRED` | 댓글 작성자만 수정 가능 |
| 404 | `GATHERING_COMMENT_NOT_FOUND` | 없는 대상, 소속이 다른 글·댓글, 삭제된 대상 또는 아직 볼 수 없는 주차의 글 |
| 409 | `GATHERING_COMMENT_EDIT_CLOSED` | 모집 중·반려·종료로 수정할 수 없는 소모임 |
| 415 | — | 지원하지 않는 요청 Content-Type |
| 503 | `MEMBER_APPROVAL_CHECK_UNAVAILABLE` | 회원 승인 확인 장애 |
| 503 | `GATHERING_UNAVAILABLE` | 소모임 저장소 장애 |

## 어드민 소모임 주차별 인증 현황

`GET /api/admin/gatherings/{gatheringId}/certification-status`는 활동 중이거나 종료된 소모임 한 곳의 주차별 인증 현황을 반환한다. 모든 백오피스 Staff가 `Authorization: Bearer <staffAccessToken>`으로 접근하며, 사이드바 기수 선택은 이 조회에 적용하지 않는다. `gatheringId`는 양의 int64다. 쿼리와 요청 본문은 없다. [YAP-208](https://linear.app/yappplus/issue/YAP-208) · [YAP-207 권한 결정](https://linear.app/yappplus/issue/YAP-207#comment-1148664c-0c9d-4bc8-b046-9eb5c91ee4e6) · [COM-03](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/community.md#com-03-소모임-미반영-원문-9-3) · [MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/members.md#mem-05-기능별-권한대상-원문-1-5) · [ADM-01](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/admin.md#adm-01-공통-미반영-원문-10-0)

`participationTarget`은 지정한 대상 기수 `generations: [{ generationId, generationNumber }]`와 `memberCategories`를 반환한다. 기수는 번호 내림차순이다. 각 축의 빈 배열은 해당 축 전체를 뜻한다. 두 축이 미설정인 소모임은 `null`이며 모든 기수의 가입 승인·미탈퇴 회원이 대상이다. [YAP-217](https://linear.app/yappplus/issue/YAP-217)

성공 시 `200 OK`로 JSON을 반환한다. 시각은 ISO 8601 UTC이며 기간의 종료 시각은 배타적이다. 허용된 교차 출처에는 기존 CORS 응답 헤더를 적용한다.

| 응답 필드 | 타입 | 설명 |
| --- | --- | --- |
| `gatheringId`, `title` | int64, string | 소모임 ID와 이름 |
| `activityStartedAt`, `activityEndsAt` | date-time | 시작일 0시부터 종료일 다음 날 0시 직전까지. 조기 종료 시 실제 종료 시각을 사용한다. |
| `leaderName`, `participantCount` | string 또는 null, int32 | 모임장 이름과 모임장을 포함한 멤버 수 |
| `completedWeekCount`, `countedWeekCount` | int32 | 완료한 주차 수와 집계 대상 주차 수. 지난 주차는 모두 분모에 포함하고 이번 주는 인증을 마친 경우 두 값에 포함한다. 첫 주에 인증이 없으면 각각 0이다. 종료된 모임은 마지막 주도 집계에 포함한다. |
| `currentWeekStatus` | enum | `COMPLETED` 또는 `IN_PROGRESS`. 종료된 모임은 마지막 활동 주의 `COMPLETED` 또는 `NOT_CERTIFIED` |
| `weeks[]` | 배열 | 진행 중이면 이번 주부터, 종료된 경우 마지막 활동 주부터 1주차까지 내림차순 |
| `weeks[].week`, `weeks[].startsAt`, `weeks[].endsAt` | int32, date-time, date-time | 주차 번호(1 이상)와 실제 기간. 1주차는 시작일 0시에 시작한다. 기존 모임은 모집 마감 시각을 유지한다. 이후 주차는 한국 시간 월요일 0시에 전환한다. |
| `weeks[].status` | enum | 유효한 인증 글이 있으면 `COMPLETED`, 글이 없는 이번 주는 `IN_PROGRESS`, 글이 없는 지난 주차는 `NOT_CERTIFIED` |
| `weeks[].post` | 객체 또는 null | 삭제되지 않은 글 중 작성 시각과 ID 순으로 가장 먼저 등록된 글의 `id`(int64), `authorName`(string 또는 null), `createdAt`(date-time). 해당 주차에 글이 없으면 null이다. |

| 상태 | 오류 코드 | 조건 |
| --- | --- | --- |
| 400 | `INVALID_GATHERING_REQUEST` | ID가 양의 int64가 아님 |
| 401 | `STAFF_AUTHENTICATION_FAILED` | 유효한 Staff 인증이 없음 |
| 404 | `GATHERING_NOT_FOUND` | 소모임이 없거나 삭제됨 |
| 409 | `GATHERING_NOT_ACTIVE` | 시작 전·기존 모집 중·반려 |
| 503 | `GATHERING_UNAVAILABLE` | 소모임 저장소 장애 |

## 앱 소모임 참여자 조회

`GET /api/gatherings/{gatheringId}/participants`는 양의 long 소모임 ID와 앱 사용자 Bearer 인증을 요구한다. [정책 PR #5의 COM-03·MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/pull/5)와 [YAP-196](https://linear.app/yappplus/issue/YAP-196)의 결정에 따라 승인·미탈퇴 사용자가 소속 여부와 관계없이 조회한다.

| 200 필드 | 계약 |
| --- | --- |
| `id`, `title`, `subtitle` | 소모임 ID와 상세 화면 헤더 |
| `thumbnailReference` | 필수 문자열. 앱 모임 목록과 동일한 대표 이미지 HTTPS URL 계약을 적용한다. |
| `participantCount`, `capacity` | 표시하는 현재 인원과 모임장을 포함한 정원 |
| `participants[]` | 참여자 전원. 모임장 우선, 합류 시각 오름차순, 시각이 같으면 사용자 ID 오름차순 |
| `participants[].name`, `participants[].role` | 이름과 역할 (`LEADER`, `MEMBER`) |
| `participants[].generationNumber`, `participants[].position` | 최신 유효 소속의 기수와 직군. 소속이 없으면 둘 다 `null`이며, 소속에 직군이 미지정이면 직군만 `null` |

`position` 값은 `PM`, `DESIGN`, `ANDROID`, `IOS`, `WEB`, `MOBILE`, `SERVER`, `AI_NATIVE`다.

모임장은 한 번만 반환한다. [MEM-04](https://github.com/YAPP-admin/yapp-plus-policy/blob/96f7493a983cb276987106d34b5ffc80da568be6/members.md)의 탈퇴·제적 계정은 목록과 현재 인원에서 제외한다. 빈자리는 `capacity`와 `participantCount`로 표시한다. 아바타는 앱에서 직군에 따라 표시할 예정이다.

오류는 공통 `ErrorResponse`를 반환한다. 잘못된 ID는 `400 INVALID_GATHERING_REQUEST`, 토큰 없음·무효는 `401 AUTHENTICATION_FAILED`, 승인 필요는 `403 MEMBER_APPROVAL_REQUIRED`, 없거나 삭제된 소모임은 `404 GATHERING_NOT_FOUND`다. 승인 확인 실패는 `503 MEMBER_APPROVAL_CHECK_UNAVAILABLE`, 조회 저장소 장애는 `503 GATHERING_UNAVAILABLE`이다. 허용 교차 출처 요청에는 기존 CORS 응답 헤더를 적용한다.

## 앱 소모임 활동 인증 글 댓글 목록 조회

`GET /api/gatherings/{gatheringId}/posts/{postId}/comments`는 앱 사용자 Bearer 인증을 요구한다. 소모임 비멤버를 포함한 승인·미탈퇴 사용자가 활동 중이거나 종료된 소모임의 공개 인증 글을 조회한다. [YAP-201](https://linear.app/yappplus/issue/YAP-201) · [COM-03·MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/pull/5) · [MEM-04](https://github.com/YAPP-admin/yapp-plus-policy/blob/96f7493a983cb276987106d34b5ffc80da568be6/members.md)

| 요청 위치와 이름 | 형식 | 필수 | 계약 |
| --- | --- | --- | --- |
| 경로 `gatheringId`, `postId` | int64 | 예 | 양의 소모임 ID와 해당 소모임에 속한 인증 글 ID |
| 쿼리 `cursor` | string | 아니요 | 이전 응답의 `nextCursor` 그대로 전달. 첫 페이지는 생략 |

요청 본문은 없다. 삭제된 댓글을 제외하고 한 페이지에 최대 20건을 반환한다. 최초 작성 시각 내림차순이며 같은 시각에는 댓글 ID 내림차순이다. 수정해도 정렬 위치는 유지된다. 다음 페이지는 커서보다 오래된 댓글부터 이어진다. 페이지 중간에 위쪽에 추가된 댓글은 첫 페이지를 다시 조회하면 보인다. 커서가 가리키는 댓글이 삭제돼도 다음 페이지를 조회할 수 있다.

| 200 필드 | 계약 |
| --- | --- |
| `items[]` | 댓글 배열. 댓글이 없으면 `[]` |
| `items[].id` | 댓글 ID (int64) |
| `items[].authorId`, `items[].authorName`, `items[].authorProfileImageUrl` | 작성자 ID (int64 또는 `null`), 표시 이름 (string), 프로필 URL (string 또는 `null`). URL이 `null`이면 앱 기본 이미지. 탈퇴 작성자는 이름을 `탈퇴 사용자`로 표시하고 ID와 URL은 `null` |
| `items[].body`, `items[].createdAt` | 본문 (string)과 최초 작성 시각 (ISO 8601 UTC). 탈퇴 작성자의 본문도 보존 |
| `items[].edited`, `items[].editedAt` | 수정 여부 (boolean) 및 마지막 수정 시각 (UTC date-time). 미수정 댓글은 각각 `false`, `null`. 정렬과 커서는 최초 `createdAt`과 ID를 사용한다. [YAP-203](https://linear.app/yappplus/issue/YAP-203) |
| `items[].canEdit`, `items[].canDelete` | 각각 수정·삭제 가능 여부 (boolean). 본인 댓글의 삭제는 종료 후에도 `true`이며 수정은 활동 중에만 `true` |
| `nextCursor` | 다음 페이지가 있으면 string, 마지막 페이지나 빈 목록이면 `null` |

응답 필드는 항상 포함한다. 글 상세 및 활동 목록의 댓글 수는 같은 글의 삭제되지 않은 댓글 수이며, 탈퇴 작성자의 댓글도 포함한다.

| HTTP | 오류 코드 | 조건 |
| --- | --- | --- |
| 400 | `INVALID_GATHERING_REQUEST` | 잘못된 ID·커서 또는 다른 글의 커서 |
| 401 | `AUTHENTICATION_FAILED` | 사용자 토큰 없음·무효 |
| 403 | `MEMBER_APPROVAL_REQUIRED` | 가입 승인 필요 |
| 404 | `GATHERING_POST_NOT_FOUND` | 없거나 삭제된 글·소모임, 소모임과 글 불일치 또는 아직 활동이 시작되지 않은 소모임 |
| 503 | `MEMBER_APPROVAL_CHECK_UNAVAILABLE` | 승인 확인 실패 |
| 503 | `GATHERING_UNAVAILABLE` | 조회 저장소 장애 |

오류는 공통 `ErrorResponse`를 반환한다. 허용 교차 출처 요청에는 기존 CORS 응답 헤더를 적용한다.

## 사용자 정산

모든 경로는 사용자 Bearer 인증이 필요하다. 실제 계좌이체는 수행하지 않는다. 뒤풀이에 초대된 승인·미탈퇴 회원은 `UNANSWERED`, `ATTENDING`, `NOT_ATTENDING` 모두 투표 마감 시각(`deadline`)부터 신규 정산 후보 조회, 증빙 사진 업로드 예약 및 첨부, 정산 생성이 가능하다. 정산을 생성해도 기존 참석 응답은 유지된다. 마감 전 신규 정산 요청은 `409 SETTLEMENT_VOTING_OPEN`이다. 운영진이 마감을 연장하면 새 마감 시각까지 신규 정산이 닫힌다. `settlementId`를 지정한 후보 조회와 사진 업로드 예약 등 기존 정산 수정 기능은 작성자 전용이며 투표 마감 시각과 무관하다. 다른 사용자에게 계좌가 노출되지 않도록 정산자 또는 유효한 고정 정산 대상자만 조회한다. 뒤풀이 참석 응답을 나중에 변경해도 기존 정산 권한은 유지된다. 탈퇴·정산 대상 제거 후에는 접근할 수 없다.

| Method | Path | 정상 응답 | 내용 |
|---|---|---|---|
| GET | `/api/afterparties/{afterpartyId}/settlement-participants` | 200 | 본인을 제외한 승인·미탈퇴 회원 후보(타 기수·미초대 포함). 기존 정산자 관리 시 `settlementId` 선택. `cursor` 생략 시 userId 오름차순 전체 후보와 `nextCursor: null` 반환. 기존 `cursor` 전달 시 레거시 참석자 목록의 다음 20건 |
| POST | `/api/afterparties/{afterpartyId}/settlement-images/presign` | 200 | `filename`, `contentType`, `sizeBytes`, `checksumSha256`, 선택 `settlementId`. 사진 업로드 예약 |
| POST | `/api/afterparties/{afterpartyId}/settlements` | 201 + Location | 정산 생성 및 대상별 앱 알림 기록 |
| GET | `/api/afterparties/{afterpartyId}/settlements` | 200 | 본인 관여 정산을 생성 시각/ID 내림차순으로 반환. 기본 20건, 선택 `cursor` 또는 `all=true`로 전체 조회 |
| GET | `/api/afterparties/{afterpartyId}/settlements/{settlementId}` | 200 | 계좌와 첨부 사진을 포함한 상세. `statusChangedAt`은 로그인한 송금 대상자의 현재 송금 상태 시각(ISO-8601 UTC)이며 정산자는 null. `PAID`일 때만 송금 완료 날짜로 표시한다. |
| GET | `/api/afterparties/{afterpartyId}/settlements/{settlementId}/edit` | 200 | 정산자 전용 전체 수정 원본 및 revision |
| PUT | `/api/afterparties/{afterpartyId}/settlements/{settlementId}` | 200 | 정산자 전용 전체 덮어쓰기 |
| PUT | `/api/afterparties/{afterpartyId}/settlements/{settlementId}/payment` | 200 | 대상자 본인만 `paymentStatus=PAID/UNPAID` 표시 |
| GET | `/api/afterparties/{afterpartyId}/settlements/{settlementId}/summary` | 200 | 정산자 전용 수금 요약 |
| GET | `/api/afterparties/{afterpartyId}/settlements/{settlementId}/recipients` | 200 | 정산자 전용 `paymentStatus` 필수 PAID/UNPAID 명단, cursor 선택·20건·대상 ID 오름차순 |

정산 후보 `items[].generationIds`는 탈퇴하지 않은 전체 소속의 기수 ID 배열이다. 중복 없이 기수 ID 오름차순이며, 예를 들어 `"generationIds": [5, 7]`은 `GET /api/generations`의 ID 5와 7에서 모두 이 후보를 표시할 수 있다는 뜻이다. 후보는 기존처럼 사용자당 한 행이고 대표 `membershipId`·직군·팀 필드는 유지한다. 전체 조회, `settlementId` 지정 조회, 기존 커서 조회에 동일하게 제공한다. 송금 상태 명단 응답에는 적용하지 않는다.

생성 본문은 `bank`, `accountNumber`, `accountHolder`, `totalAmount`, `perPersonAmount`, `imageIds`가 필수다. 대상은 승인·미탈퇴 회원의 `recipientUserIds` 또는 기존 초대 대상의 `recipientIds` 중 하나로 지정한다. PUT은 여기에 `expectedRevision`(0 이상의 int64)도 필수다. `recipientIds`는 뒤풀이 초대 대상 ID이며 중복/본인 선택은 금지한다. 새 대상은 승인·미탈퇴 상태를 검사한다. 초대 여부와 참석 응답은 대상 검증에 사용하지 않는다. 미초대 대상이 있는 정산을 수정할 때는 `recipientUserIds`를 사용한다. `imageIds`는 0~5개 업로드 예약 ID로 순서를 보존한다. 금액은 각각 양의 int64 원 단위 정수이며 입력된 두 값을 독립적으로 저장한다. 서버 분할 계산과 총액 일치 검증은 없다. `perPersonAmount × 유효 대상 수`가 int64 범위를 넘으면 400이다.

계좌번호는 앞자리 0이 보존되는 문자열이다. trim 후 1~50자의 숫자·하이픈만 허용하며 숫자를 하나 이상 포함해야 한다. JSON 숫자형은 거절한다. 예금주는 trim 후 1~100 Unicode 코드포인트이며 NUL·잘못된 Unicode는 거절한다. 은행은 다음 24개 enum이다.

`HANA`, `KB_KOOKMIN`, `IBK`, `NH`, `KYONGNAM`, `KWANGJU`, `BUSAN`, `KDB`, `SUHYUP`, `SHINHAN`, `WOORI`, `JEONBUK`, `JEJU`, `KAKAO`, `K_BANK`, `TOSS`, `IM_BANK`, `SC_FIRST`, `CITI`, `MG`, `FORESTRY`, `CREDIT_UNION`, `POST_OFFICE`, `SAVINGS`.

정산 목록의 `settlementId`와 `creatorUserId`, 정산자 수금 요약의 `debtorCount`와 `paidCount`는 OpenAPI 필수 필드다. 목록 항목과 상세 응답의 `myAmount`도 필수이며, 성공 응답에 항상 원 단위 정수로 포함된다. 정산자는 `0`, 송금 대상자는 `perPersonAmount`를 받는다. `myAmount`가 빠져 있거나 `null`이면 응답 계약 위반이다.

목록 item은 `settlementId`, `afterpartyId`, `creatorUserId`, `creatorName`, `isMe`, `participantCount`, `myAmount`, `paymentStatus`, `bank`, `accountNumber`, `accountHolder`다. 정산자 본인은 myAmount=0, paymentStatus와 목록 계좌 필드는 null이다. 나머지 대상자는 인당 금액·본인의 송금 상태·계좌가 제공된다. `participantCount`는 정산자+탈퇴하지 않은 유효 대상자 수다. 응답은 `items`, nullable `nextCursor`를 가진다.

목록에서 선택 boolean query `all`의 기본값은 `false`다. `GET /api/afterparties/{afterpartyId}/settlements?all=true`는 본인이 정산자이거나 유효한 송금 대상인 정산을 한 번에 반환한다. `nextCursor`는 항상 `null`이며 결과가 없으면 `items: []`다. `all=true`와 `cursor`를 함께 보내거나 `all`의 형식이 잘못되면 `400 INVALID_SETTLEMENT_REQUEST`다. `all`을 생략하거나 `false`로 보내면 기존처럼 최대 20건을 반환하고 다음 페이지가 있을 때만 `nextCursor`를 제공한다. 요청 본문과 전용 응답 헤더는 없다.

상세/수정 원본에는 목록 식별 정보와 `totalAmount`, `perPersonAmount`, 계좌, `participantCount`, `debtorCount`, `paidCount`, `myAmount`, nullable `paymentStatus`, `recipientUserIds`(전체 정산 대상 사용자 ID), `recipientIds`(초대 명단에 연결된 대상 ID). 두 필드는 정산자에게만 제공하고 대상자에게는 빈 배열을 반환한다, `photos`, `revision`, `createdAt`이 포함된다. 수금 요약은 `settlementId`, `expectedReceivableAmount`(인당 금액×유효 debtorCount), `perPersonAmount`, `debtorCount`, `paidCount`다. raw totalAmount와 expectedReceivableAmount는 일치하지 않아도 된다. 명단 응답은 `afterpartyId`, nullable `settlementId`, `items`, nullable `nextCursor`이며 각 인원은 `recipientId`, `userId`, `membershipId`, `name`, `isMe`(로그인 사용자와 비교, 후보는 본인 제외이므로 false), nullable `teamId`, nullable `teamName`, nullable `position`, nullable `paymentStatus`, nullable `statusChangedAt`을 제공한다. 후보 목록에서는 납부 상태와 변경 시각이 null이고, 정산 송금 상태 명단에서는 본인 표시 상태와 시각을 반환한다.

현재 PAID인 유효 대상자가 한 명이라도 있으면 실제 금액·대상·은행·계좌·예금주 변경은 409다. 사진만 변경할 수 있다. 전원이 UNPAID로 돌아오면 다시 금융 수정이 가능하다. 완전히 동일한 PUT은 revision/수정 시각을 유지한다. 변경된 PUT은 revision을 증가시킨다. 본인이 같은 송금 상태로 다시 요청하면 기존 표시 시각을 유지한다. 대상 제거/재추가 시 내부 대상 ID와 감사 기록은 보존하고 UNPAID 상태와 24시간 미송금 알림 기한을 새로 시작한다. 표시 시각은 UTC ISO-8601, 화면 날짜는 클라이언트에서 KST로 변환한다. 원본 테이블 커서 조회이므로 페이지 이동 중 변경에 따른 중복·누락은 허용된다.

사진은 JPEG/PNG·파일당 최대 10MB이며 Base64 SHA-256 체크섬과 실제 헤더/크기/시그니처를 검증한다. presign 응답은 `imageId`, `uploadUrl`, `signedHeaders`, `expiresAt`이다. 클라이언트는 모든 signedHeaders를 유지해 PUT해야 한다. URL은 최대 5분이며 예약이 만료되면 첨부할 수 없다. 상세의 photo는 `imageId`, nullable `readUrl`, nullable `expiresAt`(서명 URL 만료), nullable `retentionExpiresAt`(원본 보관 만료)이다. 최초 첨부 등록부터 UTC 달력상 6개월 보관하며 만료 직전 남은 유효 시간이 1초 미만이면 URL은 null이다. 제거/만료 시 새 조회를 즉시 막고 S3의 모든 버전·삭제 마커를 재시도 정리한다. 이미 발급된 GET은 최대 5분 유효할 수 있다. 사진 삭제 이후에도 정산 금액 기록은 유지된다. 수정 중 사진이 정리되어 404가 발생하면 edit을 새로 조회해 현재 imageIds로 다시 요청한다.

받을 돈의 정산 현황에서는 정산 상세의 `photos`를 사용한다. 미송금, 일부 송금 완료, 전체 송금 완료 상태에 동일하게 적용되며 사진은 저장된 첨부 순으로 반환한다. 첨부 사진이 없으면 `photos: []`다. `expiresAt`이 지난 경우 정산 상세를 다시 호출하면 보관 기한 안에서 새 URL을 받을 수 있다. 보관 기한이 지났거나 남은 시간이 1초 미만이면 정리 작업 전에도 `readUrl`과 `expiresAt`이 모두 `null`이며, 정리된 사진은 배열에서 빠진다.

정산 요청과 매 24시간 미송금 알림은 일반 알림 목록에도 `type=SETTLEMENT`, `navigationTarget=SETTLEMENT`, `settlementId`, `afterpartyId`, `title`, `settlementKind=CREATED/REMINDER`로 기록한다. 대상자에게만 앱 푸시를 보내며 기기/푸시 성공과 무관하게 목록에 남는다. 최초 정산 요청은 생성 시 발송 대기열에 등록하며, 대상자가 발송 전에 PAID로 변경해도 발송 대상에 포함된다. `PAID`는 미송금 알림을 멈추고 `UNPAID` 복귀는 복귀 시각+24시간부터 다시 시작한다. 장애 후 밀린 미송금 알림을 한꺼번에 발송하지 않는다. 금융 수정은 대기 작업의 금액을 최신 값으로 교체한다. 정산자 탈퇴 시 정산 접근·발송을 중단하고 계좌 암호문과 복사된 이름 문구를 비식별화한다. 대상자 탈퇴는 그 대상만 제외하고 다른 인원의 금액은 재계산하지 않는다.

공통 오류는 `ErrorResponse` 형식이다. 400 `INVALID_SETTLEMENT_REQUEST`(잘못된 enum/타입/금액/이미지/예약 만료/커서), 401 `AUTHENTICATION_FAILED`, 403 `SETTLEMENT_FORBIDDEN`(참여자의 정산자 전용 기능·본인 아닌 납부), 404 `SETTLEMENT_NOT_FOUND`(없는/접근 불가/제거·탈퇴·비활성 대상), 409 `SETTLEMENT_VOTING_OPEN`(마감 전 신규 정산), `SETTLEMENT_REVISION_CONFLICT` 또는 `SETTLEMENT_FINANCIAL_EDIT_LOCKED`, 503 `SETTLEMENT_UNAVAILABLE`(DB/S3/계좌 암호화 서비스 실패)다. KMS가 설정되지 않아도 서버 전체 시작을 막지 않으며 정산 요청만 503으로 응답한다. API는 기존 사용자 Bearer 방식만 사용하며 추가 cookie/header는 없다.


| 정산 은행 enum | 표시명 | 정산 은행 enum | 표시명 |
|---|---|---|---|
| HANA | 하나 | KB_KOOKMIN | KB국민 |
| IBK | 기업 | NH | 농협 |
| KYONGNAM | 경남 | KWANGJU | 광주 |
| BUSAN | 부산 | KDB | 산업 |
| SUHYUP | 수협 | SHINHAN | 신한 |
| WOORI | 우리 | JEONBUK | 전북 |
| JEJU | 제주 | KAKAO | 카카오뱅크 |
| K_BANK | 케이뱅크 | TOSS | 토스뱅크 |
| IM_BANK | 아이엠뱅크(구 대구) | SC_FIRST | SC제일 |
| CITI | 한국씨티 | MG | 새마을 |
| FORESTRY | 산림조합 | CREDIT_UNION | 신협 |
| POST_OFFICE | 우체국 | SAVINGS | 저축 |

정산 생성·수정의 `recipientUserIds`에는 후보의 `userId`를 전달한다. 후보의 `recipientId`는 기존 뒤풀이 초대 대상 ID이며 미초대 후보는 null이다. 송금 상태 명단의 `recipientId`는 정산 대상 행 ID이므로 이 두 식별자를 서로 대체해 보내면 안 된다. 본인의 송금 상태 응답은 `settlementId`, `recipientId`(정산 대상), `paymentStatus`, `statusChangedAt`이다.


## FCM 푸시 전용 스냅샷과 목록 이동 계약

신규 작업은 푸시 제목·본문·목적지를 전용 스냅샷으로 저장하며 기존 앱 목록의 `content`와 정산 `title`은 유지한다. 공지 목록 고정문구는 `새 공지가 올라왔어요. 게시판을 확인해 주세요.`다. FCM `notification.title/body`는 다음과 같다.

| 종류 | 제목 | 본문 | navigationTarget |
| --- | --- | --- | --- |
| 운영진 일반 | 운영진 알림 | 운영진 입력 원문 | NOTIFICATION_LIST |
| SESSION 공지 | 새 세션 공지가 올라왔어요 | 발행 당시 공지 제목 | POST_DETAIL |
| OPERATION 공지 | 새 공지가 올라왔어요. | 발행 당시 공지 제목 | POST_DETAIL |
| ASSIGNMENT | 새 과제가 올라왔어요 | 발행 당시 제목 · yyyy.MM.dd까지 | POST_DETAIL |
| 정규 전날 | 내일 세션이 있어요 | yyyy.MM.dd(요일) HH:mm · 장소명 | SESSION_SCHEDULE |
| 정규 시작 10분 후 | 오늘 세션 출석이 아직 확인되지 않았어요. | 세션 이름 · 출석을 인증해 주세요. | HOME |
| 종료 10분 전 | 10분 뒤 출석이 마감돼요 | 세션 이름 · 아직 출석 전이에요 | HOME |
| TEAM 사진 승인 | 팀 세션 출석이 확인됐어요 | M월 d일(E) 팀 세션 | HOME |
| 정산 요청 | 정산자님이 정산을 요청했어요 | 뒤풀이 제목 · 인당금액원 | SETTLEMENT |
| 미송금 | 보내지 않은 정산이 있어요 | 뒤풀이 제목 · 정산자님에게 인당금액원 | SETTLEMENT |

날짜·요일·시각은 Asia/Seoul이다. TEAM 사진의 운영진 승인 시 출석으로 인정된 선택 대상에게 사용자별 목록 기록과 푸시 작업을 생성한다. 목록과 푸시는 동일 목적지·ID를 사용한다. 기존 `notificationId`, `source`, `postId`, `postPushDeliveryId`, `sessionId`, `reminderKind`, `settlementId`, `afterpartyId`, `settlementKind`는 보존하고 해당되는 ID만 문자열 data로 보낸다. 신규 일반 알림의 source는 GENERAL이다. HOME/NOTIFICATION_LIST는 추가 목적지 ID가 필요 없다. 세션 리마인드에는 sessionId, POST_DETAIL에는 postId, SETTLEMENT에는 settlementId와 afterpartyId가 포함된다. 팀 사진 승인 푸시는 `source=GENERAL`, `navigationTarget=HOME`, `notificationId`를 보내며, 해당 세션 ID는 앱 알림 목록 응답에 포함된다. AFTERPARTY_DETAIL은 후속 기능을 위한 enum이며 이번에 초대 이벤트는 생성하지 않는다.

기존 NULL 스냅샷 작업은 기존 제목·본문·data 및 목록 목적지를 유지한다. 기존 일반·공지 목록의 navigationTarget은 null, 기존 세션은 SESSION_SCHEDULE, 정산은 SETTLEMENT다. 기존 예약은 단순 배포·반복 worker 실행·NULL 차이만으로 새 payload로 변환하지 않는다. 실제 일정이 달라져 기존 정책상 재계획되는 미확정 작업만 새 스냅샷을 저장한다. 수신자 확정·완료 작업을 되살리거나 과거 이벤트를 재발송하지 않는다. 공지 수정은 발행 당시 푸시 문구를 바꾸지 않으며 삭제는 기존대로 남은 발송만 취소한다.

FCM에 보내는 notification/data와 플랫폼별 실 payload는 UTF-8 4096바이트 이하로 검사하며 토큰·HTTP envelope는 예산에 합산하지 않는다. 초과는 외부 호출 없이 해당 delivery를 영구 실패시키고 다음 기기를 처리하며 목록은 보존한다. 공통 제목·본문과 APNs override는 일치하고 기존 Android TTL/APNs expiration은 유지한다. FCM 수락과 실제 단말 표시는 구분한다.

`PUT|DELETE /api/users/me/notification-devices/{installationId}`만 APPROVED·PENDING에 허용한다. REJECTED·회원 심사 기록 없음은 `403 MEMBER_APPROVAL_REQUIRED`, 승인 조회 장애는 `503 MEMBER_APPROVAL_CHECK_UNAVAILABLE`, 무효·만료·폐기·삭제 계정 세션은 기존 `401 AUTHENTICATION_FAILED`다. 다른 앱 업무의 APPROVED 조건과 기기/FID/token 소유권·충돌·로그아웃/탈퇴 해제 정책을 유지한다. 별도 요청·응답 필드는 추가하지 않는다.

V50은 nullable 전용 컬럼만 추가하며 기존 행을 backfill하지 않는다. 기존 source CHECK 및 title/content와 공지·정산 원본은 보존한다. 장애 복구는 컬럼 삭제가 아닌 호환 가능한 forward fix로 진행한다. 기존 Lambda/코드도 추가 컬럼을 무시할 수 있으며 발송 설정·자격증명은 이 변경에서 수정하지 않는다.


### 새 알림 유형을 위한 구버전 worker 호환 게이트

worker는 현재 지원하는 GENERAL(종류 없음), SESSION_REMINDER(DAY_BEFORE_REGULAR/BEFORE_ATTENDANCE_END/AFTER_REGULAR_START), SETTLEMENT(CREATED/REMINDER), TEAM_PHOTO_APPROVAL과 지원 역할·직군·목적지만 처리한다. 미지원 source·kind·navigationTarget은 일반 알림으로 확대 해석하거나 실패·취소·완료로 만들지 않고 다음 버전에 남겨 둔다. 수신자 확정·claim·기기 없음 정리·결과 저장·최종 집계·세션 예약 취소·정산 갱신에도 같은 지원 경계를 적용한다. 사용자 목록은 미지원 행만 숨기고 지원 기록은 정상 조회한다. 이는 탈퇴 개인정보 비식별화·세션/기기 폐기 같은 정당한 보안 정리를 막는 정책이 아니다.

후속 새 source/kind 이벤트를 활성화하기 전에 **dev·prod 각 환경에 이 공통 호환 기반을 먼저 배포한 사실을 확인**해야 한다. dev 적용 확인만으로 prod에서 두 단계 변경을 한 번에 활성화하지 않는다. 이번 V50은 production 허용 source/kind를 확장하지 않는다. 미래 스키마를 가정하는 CHECK 확장은 격리 Testcontainers fixture에서만 수행한다.

운영 전환 순서는 [FCM payload rolling 전환 runbook](docs/runbooks/fcm-payload-rolling-transition.md)을 따른다.

## 앱 최소 지원 빌드

`GET /api/app-versions/minimum?platform=android`

로그인 전에 호출할 수 있는 공개 읽기 API다. 필수 쿼리 `platform`은 `android` 또는 `ios`이며 요청 본문은 없다. 모든 응답에 `Cache-Control: no-store`를 반환한다.

- `200`: `{"platform":"android","minimumBuildVersion":100}`. `minimumBuildVersion`은 0 이상의 정수이고, 0이면 강제 업데이트를 적용하지 않는다.
- `400 INVALID_APP_PLATFORM`: 플랫폼 누락 또는 미지원.
- `503 APP_VERSION_POLICY_UNAVAILABLE`: 정책 행 누락 또는 조회 실패.

앱은 설치 빌드가 응답의 최소 빌드보다 낮을 때만 업데이트를 요구한다. 조회 실패의 경우 앱 진입을 허용하고 다음 앱 시작 시 재시도한다. 스토어 주소는 앱이 관리한다. 운영자는 앱 판정 기능이 배포되고 대상 빌드가 스토어에서 제공되는 것을 확인한 뒤 플랫폼별 최소값을 조정한다.

### 소모임 활동 인증 글의 본인 댓글 삭제

`DELETE /api/gatherings/{gatheringId}/posts/{postId}/comments/{commentId}`는 활동 중이거나 종료된 소모임에서 승인·미탈퇴 작성자가 본인 댓글을 삭제한다. 승인·미탈퇴한 비멤버도 본인이 작성한 댓글을 삭제할 수 있다. 앱 사용자 Bearer 인증과 양의 정수 ID 세 개가 필요하다. 요청 본문과 쿼리 파라미터는 없다. [YAP-206](https://linear.app/yappplus/issue/YAP-206) · [COM-03·MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/blob/2bda39a8fe94d298f893656cdab54b08f97f8d9c/gathering.md#com-03-소모임-미반영-원문-9-3)

성공 응답은 본문이 없는 `204 No Content`다. 같은 권한과 활동 상태에서 재시도해도 `204`를 반환하고 최초 삭제 시각을 유지한다. 삭제된 댓글은 이후 댓글 목록과 활동 인증 글의 유효 댓글 수에서 제외된다. 인증 글, 사진, 좋아요와 주차 인증 상태는 유지된다.

| 상태 | 오류 코드와 조건 |
| --- | --- |
| `400` | `INVALID_GATHERING_REQUEST` (ID 형식이 잘못됐거나 양수가 아님) |
| `401` | `AUTHENTICATION_FAILED` (인증 실패) |
| `403` | `MEMBER_APPROVAL_REQUIRED` (승인·미탈퇴 조건 미충족), `GATHERING_COMMENT_AUTHOR_REQUIRED` (댓글 작성자가 아님) |
| `404` | `GATHERING_COMMENT_NOT_FOUND` (경로 소속 불일치, 대상 없음, 상위 모임·글이 삭제됐거나 글이 열람 범위 밖임) |
| `409` | `GATHERING_COMMENT_DELETE_CLOSED` (활동 시작 전 또는 반려 상태) |
| `503` | `GATHERING_UNAVAILABLE`, `MEMBER_APPROVAL_CHECK_UNAVAILABLE` (모임 저장소 또는 회원 승인 조회 실패) |

### 소모임 인증 글 좋아요 추가·취소

`PUT /api/gatherings/{gatheringId}/posts/{postId}/likes/me`는 본인 좋아요를 추가하고 `DELETE`는 취소한다. 앱 사용자 Bearer 인증이 필요하다. 승인·미탈퇴 사용자는 활동 중이거나 종료된 소모임의 열람 가능한 글에 좋아요를 누르거나 취소할 수 있다. 비멤버도 같은 권한을 갖는다. [YAP-200](https://linear.app/yappplus/issue/YAP-200) · [COM-03·MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/pull/5)

두 경로 변수는 양의 정수 ID다. 요청 본문과 쿼리 파라미터는 없다. 성공 응답은 `200 OK`이며 `likedByMe`(boolean)와 `likeCount`(int64)를 반환한다. 같은 요청을 반복해도 좋아요 행은 한 건만 추가되거나 삭제된다. 응답 집계는 이번 요청을 적용한 시점의 값이며 이후 요청으로 달라질 수 있다.

| HTTP | 오류 코드 | 조건 |
| --- | --- | --- |
| 400 | `INVALID_GATHERING_REQUEST` | 경로 ID가 양의 정수가 아님 |
| 401 | `AUTHENTICATION_FAILED` | 인증 정보가 없거나 유효하지 않음 |
| 403 | `MEMBER_APPROVAL_REQUIRED` | 승인된 유효 계정이 필요함 |
| 404 | `GATHERING_NOT_FOUND` | 모임이나 글이 없거나 삭제됨, 글이 다른 모임 소속이거나 열람 가능한 주차 밖에 있음 |
| 409 | `GATHERING_POST_LIKES_CLOSED` | 모집 중 또는 반려 상태라 변경할 수 없음 |
| 503 | `MEMBER_APPROVAL_CHECK_UNAVAILABLE`, `GATHERING_UNAVAILABLE` | 승인 조회 또는 저장소 사용 실패 |


## 앱 번개 생성

[COM-04·MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/tree/bc023640ac9166c60af80e3f6f7956c2412e77ea) · [YAP-294](https://linear.app/yappplus/issue/YAP-294)

두 요청 모두 앱 Bearer 인증과 가입 승인 상태를 요구한다. 기수와 회원 분류는 확인하지 않는다.

### 대표 사진 업로드 예약

`POST /api/impromptus/thumbnail-images/presign`

JSON 필수 필드는 `contentType` (JPEG `image/jpeg` 또는 PNG `image/png`), `sizeBytes` (정수, 1~10,485,760), `checksumSha256` (파일 SHA-256의 표준 Base64 인코딩)이다. `200`은 `reference`, `uploadUrl`, `uploadHeaders`, `uploadExpiresAt`, `reservationExpiresAt`을 반환한다. 만료 시각은 ISO 8601이다. 앱은 5분 이내에 서명 헤더와 원본 파일로 PUT한 뒤 발급 받은 참조를 1시간 이내에 생성 요청에 사용한다.

### 번개 생성 요청

`POST /api/impromptus`

| JSON 필드 | 조건 |
| --- | --- |
| `title`, `body` | 필수 문자열. 공백만 입력할 수 없으며 각각 최대 30자, 300자다. |
| `thumbnailReference` | 본인이 예약하고 PUT을 완료한 미사용 대표 사진 참조 한 건. |
| `startsDate`, `recruitmentDeadlineDate` | 필수 날짜. `YYYY-MM-DD`. |
| `startsTime` | 선택 시간. `HH:mm` 또는 null. |
| `recruitmentDeadlineTime` | 필수 시간. `HH:mm`. 마감은 서버 현재 시각보다 미래이며, 시작 시각 이하 또는 시작 시간 미정 시 번개 날짜의 다음 날 00:00 미만이어야 한다. 모든 입력 시각은 한국 시간이다. |
| `capacity` | 필수 정수, 2~30명. |
| `openChatUrl` | 선택 문자열. 공백·null·생략은 미입력으로 저장한다. 도메인 제한과 스킴 자동 보정은 없다. |

성공 시 `201`과 `{"id": 1}` 형태를 반환한다. 방장은 생성과 동시에 참여자로 등록된다. 인증 사용자 ID가 방장 ID가 된다. 별도의 응답 헤더는 없다.

두 API의 오류는 `400 INVALID_IMPROMPTU_REQUEST` (입력 오류), `400 INVALID_IMPROMPTU_PHOTO` (사진 규격·예약 또는 업로드 확인 실패), `401 AUTHENTICATION_FAILED`, `403 MEMBER_APPROVAL_REQUIRED`, `415` (지원하지 않는 Content-Type), `503 MEMBER_APPROVAL_CHECK_UNAVAILABLE` 및 `503 IMPROMPTU_UNAVAILABLE` (저장소 오류)이다.

### 번개 참여

`POST /api/impromptus/{id}/participants`는 양의 정수 ID를 받고 Bearer 토큰의 승인·미탈퇴 회원을 참여자로 등록한다. 요청 본문은 없으며 성공 시 `204 No Content`를 반환한다. 정원을 채운 뒤에도 모집 중이면 참여할 수 있다. 취소한 회원도 모집 중에는 다시 참여할 수 있다. 오늘 열리는 번개에도 시작 및 모집 마감 전까지 참여할 수 있다. [YAP-298](https://linear.app/yappplus/issue/YAP-298) · [COM-04·MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/commit/c84b7c8e3f5d2a63dbf75ce3981b0beea52e9009)

| HTTP | 오류 코드 | 조건 |
| --- | --- | --- |
| 400 | `INVALID_IMPROMPTU_REQUEST` | 잘못된 번개 ID |
| 401 | `AUTHENTICATION_FAILED` | 유효한 사용자 인증 없음 |
| 403 | `MEMBER_APPROVAL_REQUIRED` | 가입 승인 필요 |
| 404 | `IMPROMPTU_NOT_FOUND` | 존재하지 않거나 삭제·숨김·방장 자격 상실로 비공개인 번개 |
| 409 | `IMPROMPTU_ALREADY_PARTICIPATING` | 공개 번개에 이미 참여 중. 자동 등록된 방장도 포함한다. |
| 409 | `IMPROMPTU_RECRUITMENT_CLOSED` | 수동 또는 예정 마감 시각에 도달했거나 지난 번개. 메시지는 ‘모집이 마감됐어요’다. |
| 503 | `IMPROMPTU_UNAVAILABLE`, `MEMBER_APPROVAL_CHECK_UNAVAILABLE` | 참여 저장 또는 가입 승인 확인 실패 |

### 번개 수정 요청

`PUT /api/impromptus/{impromptuId}` — [YAP-300](https://linear.app/yappplus/issue/YAP-300) · [COM-04·MEM-05·NOTI-02](https://github.com/YAPP-admin/yapp-plus-policy/tree/c84b7c8e3f5d2a63dbf75ce3981b0beea52e9009)

앱 Bearer 인증을 사용한다. 경로 ID는 양의 long이다. 승인된 미탈퇴 방장이 위 생성 요청과 같은 필드로 편집 항목의 최종 값을 보낸다. `startsTime`과 `openChatUrl`에 null을 보내거나 생략하면 기존 값을 지운다.

| `thumbnailReference` 값 | 동작 |
| --- | --- |
| 생략 또는 `null` | 저장 시점의 대표 사진을 유지한다. 사진을 다시 업로드할 필요가 없다. |
| 본인이 예약하고 업로드를 마친 새 사진 참조 | 업로드를 검증한 뒤 대표 사진을 교체한다. |
| 현재 사진 참조 | 기존 대표 사진을 유지한다. |
| 빈 문자열 또는 공백만 있는 문자열 | `400 INVALID_IMPROMPTU_REQUEST`를 반환한다. |

모집 중에는 모든 필드를 수정할 수 있다. 자동·수동 마감 후 시작 전까지는 이름·내용·대표 사진·오픈카톡 링크만 변경할 수 있다. 잠긴 필드는 기존 값 그대로 보낸다. 시작 시각부터 수정할 수 없다. 시작 시간이 없으면 해당 날짜 다음 날 00:00(KST)가 기준이다. 성공 시 본문 없는 `204`를 반환하며 별도 응답 헤더는 없다.

오류는 `400 INVALID_IMPROMPTU_REQUEST` 또는 `INVALID_IMPROMPTU_PHOTO`, `401 AUTHENTICATION_FAILED`, `403 MEMBER_APPROVAL_REQUIRED` 또는 `IMPROMPTU_HOST_REQUIRED`, `404 IMPROMPTU_NOT_FOUND`(삭제·숨김 포함), `409 IMPROMPTU_EDIT_CONFLICT`(잠긴 필드 변경, 시작 이후, 동시 사진 변경), `415`, `503 MEMBER_APPROVAL_CHECK_UNAVAILABLE` 또는 `IMPROMPTU_UNAVAILABLE`이다.

날짜 또는 시작 시간이 실제로 바뀌면 유효한 기존 참여자에게 일정 변경 알림을 보낸다. `GET /api/users/me/notifications`에서 `type=IMPROMPTU_SCHEDULE`, `navigationTarget=IMPROMPTU_DETAIL`, `impromptuId`(long)를 반환한다. 다른 유형은 `impromptuId`를 null로 반환하거나 생략한다. 푸시 data에는 `source=IMPROMPTU_SCHEDULE`, `navigationTarget=IMPROMPTU_DETAIL`, `impromptuId`(문자열)가 포함된다. 푸시와 알림함의 제목은 ‘번개 일정이 바뀌었어요’이고 본문은 ‘[번개 이름] · [YYYY-MM-DD] [HH:mm]’이다. 시간이 미정이면 `시간 미정`을 표시한다.


### 번개 수동 모집 마감 요청

`PUT /api/impromptus/{impromptuId}/recruitment/close`는 앱 Bearer 인증과 양의 long 경로 ID를 요구한다. 요청 본문은 없다. 승인된 미탈퇴 방장이 예정 마감 시각 전에 호출하면 실제 마감 시각을 기록하고 본문 없는 `204`를 반환한다. 별도 응답 헤더는 없다. 예정 마감 전 같은 방장의 재요청도 `204`를 반환하며 최초 수동 마감 시각을 보존한다. 예정 마감 시각과 기존 참여는 유지된다. 앱은 상세를 다시 조회하고 `manuallyClosedAt`이 있으면 해당 시각을, 없으면 `recruitmentDeadlineAt`을 표시한다. [YAP-302](https://linear.app/yappplus/issue/YAP-302) · [COM-04·MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/tree/c84b7c8e3f5d2a63dbf75ce3981b0beea52e9009)

| 상태 | 오류 코드 및 조건 |
| --- | --- |
| `400` | `INVALID_IMPROMPTU_REQUEST`는 경로 ID가 양의 long이 아닐 때 반환한다. |
| `401` | `AUTHENTICATION_FAILED`는 앱 인증에 실패했을 때 반환한다. |
| `403` | `MEMBER_APPROVAL_REQUIRED`는 회원 자격 미충족, `IMPROMPTU_HOST_REQUIRED`는 공개 번개에 대한 비방장 요청에 반환한다. |
| `404` | `IMPROMPTU_NOT_FOUND`는 없거나 삭제·숨김 상태인 번개에 반환한다. |
| `409` | `IMPROMPTU_RECRUITMENT_CLOSED`는 예정 마감 정각부터 반환한다. |
| `503` | `MEMBER_APPROVAL_CHECK_UNAVAILABLE` 또는 `IMPROMPTU_UNAVAILABLE`을 반환한다. |

### 번개 추가 모집

`PUT /api/impromptus/{impromptuId}/recruitment/reopen`은 앱 Bearer 인증, 양의 long 경로 ID, JSON 요청 본문을 요구한다. 가입 승인된 미탈퇴 방장이 자동 또는 방장·어드민 수동 마감된 공개 번개를 시작 전에 다시 연다. 시작 시간이 미정이면 개최일 다음 날 00:00(KST) 전까지 가능하다. [YAP-303](https://linear.app/yappplus/issue/YAP-303) · [COM-04·MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/commit/c84b7c8e3f5d2a63dbf75ce3981b0beea52e9009)

| 필수 필드 | 값 |
| --- | --- |
| `recruitmentDeadlineDate` | 한국 시간 날짜 `YYYY-MM-DD` |
| `recruitmentDeadlineTime` | 한국 시간 시각 `HH:mm`. 날짜와 합친 시각은 서버 현재 시각보다 미래여야 한다. 시작 시간이 있으면 시작 시각 이하, 미정이면 개최일 다음 날 00:00 미만이다. |
| `capacity` | 2~30의 JSON 정수. 현재 참여 인원보다 낮게 지정할 수 있다. |

성공은 별도 헤더와 본문 없는 `204`다. 예정 마감과 정원이 바뀌고 상세 응답의 `manuallyClosedAt`이 null로 돌아간다. 기존 참여와 취소 기록은 유지된다. 목록과 상세는 새 마감 직전까지 `RECRUITING`을, 마감 정각부터 `CLOSED`를 반환한다.

| HTTP | 오류 코드와 조건 |
| --- | --- |
| 400 | `INVALID_IMPROMPTU_REQUEST` (ID, 필수 입력, 새 마감 또는 정원 오류) |
| 401 | `AUTHENTICATION_FAILED` |
| 403 | `MEMBER_APPROVAL_REQUIRED` 또는 `IMPROMPTU_HOST_REQUIRED` |
| 404 | `IMPROMPTU_NOT_FOUND` (없는 번개, 삭제, 숨김) |
| 409 | `IMPROMPTU_REOPEN_CONFLICT` (이미 모집 중이거나 번개가 시작됨) |
| 415 | 지원하지 않는 요청 Content-Type |
| 503 | `IMPROMPTU_UNAVAILABLE` 또는 `MEMBER_APPROVAL_CHECK_UNAVAILABLE` |

### 번개 삭제 요청

`DELETE /api/impromptus/{impromptuId}`는 앱 Bearer 인증과 양의 long 경로 ID를 요구한다. 요청 본문은 없다. 앱은 생성자인 방장이 삭제를 확정했을 때 호출한다. 승인된 미탈퇴 방장은 모집 중·마감·지난 번개를 삭제할 수 있다. 성공과 동일 방장의 재요청은 모두 본문 없는 `204`를 반환하며 별도 응답 헤더는 없다. 최초 삭제 시각과 참여·후기·후기 반응 및 사진 참조를 보존한다. 참여자 알림 없이 앱에서 즉시 숨기며, 앱에서 복구할 수 없다. [YAP-301](https://linear.app/yappplus/issue/YAP-301) · [COM-04·MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/tree/c84b7c8e3f5d2a63dbf75ce3981b0beea52e9009)

| 상태 | 오류 코드 및 조건 |
| --- | --- |
| `400` | `INVALID_IMPROMPTU_REQUEST`는 경로 ID가 양의 long이 아닐 때 반환한다. |
| `401` | `AUTHENTICATION_FAILED`는 앱 인증에 실패했을 때 반환한다. |
| `403` | `MEMBER_APPROVAL_REQUIRED`는 승인 회원 요건을 충족하지 않을 때, `IMPROMPTU_HOST_REQUIRED`는 공개 상태의 번개를 비방장이 삭제하려 할 때 반환한다. |
| `404` | `IMPROMPTU_NOT_FOUND`는 없는 번개, 어드민이 숨긴 번개, 방장 자격 상실로 숨겨진 번개, 삭제된 번개에 대한 비방장 요청에 반환한다. |
| `503` | 저장소 오류 시 `MEMBER_APPROVAL_CHECK_UNAVAILABLE` 또는 `IMPROMPTU_UNAVAILABLE`을 반환한다. |

### 번개 참여 취소

`DELETE /api/impromptus/{impromptuId}/participants/me`는 앱 Bearer 인증과 양의 long 경로 ID를 요구한다. 요청 본문은 없다. 승인된 미탈퇴 회원은 모집 마감과 번개 시작 전까지 본인의 현재 참여를 취소할 수 있다. 예정 마감 또는 수동 마감 시각부터 취소를 차단하며, 시작 시간이 미정이면 KST 기준 번개 날짜의 다음 날 00:00이 시작 경계다. 성공은 별도 응답 헤더와 본문 없는 `204`다. 취소 후에는 참여 인원에서 빠지고 해당 번개에 작성한 본인 기록이 삭제된다. 재참여해도 삭제된 기록은 복구되지 않는다. [YAP-299](https://linear.app/yappplus/issue/YAP-299) · [COM-04·MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/tree/c84b7c8e3f5d2a63dbf75ce3981b0beea52e9009)

| 상태 | 오류 코드 및 조건 |
| --- | --- |
| `400` | `INVALID_IMPROMPTU_REQUEST`는 경로 ID가 양의 long이 아닐 때 반환한다. |
| `401` | `AUTHENTICATION_FAILED`는 앱 인증에 실패했을 때 반환한다. |
| `403` | `MEMBER_APPROVAL_REQUIRED`는 승인·미탈퇴 요건을 충족하지 않을 때, `IMPROMPTU_HOST_CANNOT_CANCEL`은 방장이 자신의 참여를 취소하려 할 때 반환한다. |
| `404` | `IMPROMPTU_NOT_FOUND`는 없는 번개, 삭제된 번개, 어드민이 숨긴 번개, 방장 자격 상실로 숨겨진 번개 또는 방장이 탈퇴한 번개에 반환한다. |
| `409` | `IMPROMPTU_CANCELLATION_CONFLICT`는 모집 마감 또는 시작 시각에 도달했거나 활성 참여가 없을 때 반환한다. 이미 취소한 요청을 다시 보낸 경우도 포함한다. |
| `503` | 저장소 오류 시 `MEMBER_APPROVAL_CHECK_UNAVAILABLE` 또는 `IMPROMPTU_UNAVAILABLE`을 반환한다. |

### 번개 기록 목록 조회

`GET /api/impromptus/{impromptuId}/records`는 앱 Bearer 인증과 양의 long ID를 요구한다. 승인된 미탈퇴 회원은 번개 참여·모집 상태·일정과 관계없이 공개 번개의 기록을 조회할 수 있다. 요청 본문과 페이지 매개변수는 없다. 성공은 `200`, `Cache-Control: no-store`와 JSON 배열이다. 기록이 없으면 `[]`를 반환한다.

* 항목은 `recordId`(long), `authorUserId`(long 또는 null), `authorName`, `createdAt`(ISO 8601 UTC), `body`, `photos`를 포함한다. 작성 시각과 ID 오름차순으로 정렬한다. 저장된 본문이 없으면 빈 문자열이다.
* 일반 참여자가 탈퇴·제적되어도 기존 기록의 본문과 사진은 보존한다. 응답의 작성자 ID는 null, 이름은 ‘탈퇴 사용자’다. 참여 취소로 삭제된 기록은 반환하지 않는다.
* 사진은 저장 순서대로 `url`과 `expiresAt`을 반환한다. 서명 URL은 최대 5분 유효하며 만료되면 목록을 다시 조회한다.
* 잘못된 ID는 `400 INVALID_IMPROMPTU_REQUEST`, 미인증은 `401 AUTHENTICATION_FAILED`, 승인 요건 미충족은 `403 MEMBER_APPROVAL_REQUIRED`다. 존재하지 않거나 삭제·어드민 숨김·방장 자격 상실 상태인 번개는 `404 IMPROMPTU_NOT_FOUND`다. 저장소나 읽기 URL 발급 장애는 `503 IMPROMPTU_UNAVAILABLE`, 승인 확인 장애는 `503 MEMBER_APPROVAL_CHECK_UNAVAILABLE`이다.

[YAP-304](https://linear.app/yappplus/issue/YAP-304) · [COM-04·MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/commit/c84b7c8e3f5d2a63dbf75ce3981b0beea52e9009)

### 번개 기록 등록

앱 Bearer 인증과 양의 long `impromptuId`가 필요하다. 승인된 미탈퇴 회원이며 공개 번개에 현재 참여 중인 경우 사용할 수 있다. 방장을 포함하며 번개 일정과 모집 상태에 관계없이 쓸 수 있다. [YAP-305](https://linear.app/yappplus/issue/YAP-305) · [COM-04·MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/commit/c84b7c8e3f5d2a63dbf75ce3981b0beea52e9009)

1. 사진마다 `POST /api/impromptus/{impromptuId}/record-photos/presign`에 `contentType`, `sizeBytes`, `checksumSha256`을 전달한다. JPEG(`image/jpeg`) 또는 PNG(`image/png`), 1~10,485,760바이트, SHA-256 표준 Base64만 지원한다. `200` 응답은 `reference`, `uploadUrl`, `uploadHeaders`, `uploadExpiresAt`, `reservationExpiresAt`을 반환한다. 서명 헤더를 포함해 5분 이내에 PUT한다. 예약은 본인과 해당 번개에 귀속되며 1시간 동안 유효하다.
2. `POST /api/impromptus/{impromptuId}/records`에 사진 참조 1~10개를 화면에 표시할 순서대로 `photoReferences` 배열에 전달한다. 첫 항목은 기록의 대표 사진이며 서로 다른 참조여야 한다. `body`는 선택이며 Unicode 코드 포인트 500자까지 허용한다. 생략·null·공백 본문은 null로 저장한다. 성공 응답은 `201`과 기록 ID인 `{"id": 1}`이다. 두 API 모두 JSON 요청을 사용하며 별도 정상 응답 헤더는 없다.

| HTTP | 오류 |
| --- | --- |
| `400` | 잘못된 ID·JSON·본문·사진 참조 배열은 `INVALID_IMPROMPTU_REQUEST`. 사진 사양 오류 또는 미업로드·만료·다른 사용자나 번개의 예약·이미 사용된 예약은 `INVALID_IMPROMPTU_PHOTO`. |
| `401` | `AUTHENTICATION_FAILED` |
| `403` | `MEMBER_APPROVAL_REQUIRED` 또는 `IMPROMPTU_PARTICIPANT_REQUIRED` |
| `404` | 없는 번개, 삭제·숨김 또는 방장 탈퇴로 공개되지 않는 번개는 `IMPROMPTU_NOT_FOUND`. |
| `415` | 지원하지 않는 요청 Content-Type |
| `503` | `IMPROMPTU_UNAVAILABLE` 또는 `MEMBER_APPROVAL_CHECK_UNAVAILABLE` |

### 어드민 번개 숨김과 해제

#### 어드민 번개 목록

`GET /api/admin/impromptus`는 `Authorization: Bearer <staffAccessToken>`을 요구하며 전 기수를 조회한다. 쿼리 파라미터는 `tab`(`ONGOING` 기본, `PAST`, `HIDDEN`), `size`(기본 20, 1~100), 선택 `cursor`(최대 256자)다. 후속 요청은 같은 탭의 `nextCursor`를 사용한다.

운영진이 숨긴 번개는 숨김 탭에 표시한다. 방장 탈퇴·제적만으로 앱에서 숨긴 번개는 어드민에서 일정에 맞는 탭에 표시한다. 방장이 삭제한 번개는 모든 탭에서 제외한다. 시작 시각부터 지난 번개이며, 시각 미정이면 한국 시간 기준 다음 날 00:00부터 지난 번개다. 모든 탭은 날짜 내림차순, 같은 날짜에서 시각 내림차순(미정은 마지막), 동률은 ID 내림차순이다. 후속 페이지는 동일한 기준 시각으로 일정·마감을 판정하고 최신 숨김 상태를 반영한다.

`200` 응답은 `items`와 `nextCursor`(마지막 페이지는 `null`)를 반환한다. 항목 필드는 `id`(int64), `title`, `status`(`RECRUITING` 또는 `CLOSED`), `host`(`id` int64, `name`, `generation` 기수 번호, `position` 직군), `startsDate`(`YYYY-MM-DD`), `startsTime`(`HH:mm`, 미정이면 `null`), `participantCount`, `capacity`다. 개설자의 비식별화된 이름과 유효 소속이 없는 기수·직군은 `null`이다. 참여 수는 탈퇴·제적 여부와 관계없이 개설자 1명을 포함한다. 일반 참여자는 취소·탈퇴·제적된 경우 제외하며 정원 초과도 집계한다. 모집 마감은 수동 마감 시각 또는 예정 마감 시각에 적용한다.

잘못된 탭·크기·커서는 `400 INVALID_IMPROMPTU_REQUEST`, 어드민 인증 실패는 `401 STAFF_AUTHENTICATION_FAILED`, 조회 장애는 `503 IMPROMPTU_UNAVAILABLE`이다. [YAP-306](https://linear.app/yappplus/issue/YAP-306)

#### 어드민 번개 숨김과 해제

`PUT /api/admin/impromptus/{impromptuId}/hide`는 `Authorization: Bearer <staffAccessToken>`, 양의 int64 경로 ID, JSON 본문 `{"reason":"홍보·광고성 내용"}`을 받는다. 프리셋 또는 직접 입력 사유의 앞뒤 공백을 제거한 뒤 유니코드 문자 1~300자를 요구한다. 최초 숨김 시각과 사유를 한 번 기록하며 재요청 시 기존 기록을 보존한다.

`DELETE /api/admin/impromptus/{impromptuId}/hide`는 같은 인증과 경로 ID를 요구하고 요청 본문은 없다. 숨김 시각과 사유를 함께 지우며 이미 해제된 번개에도 성공한다. 모집 상태, 참여·후기 데이터는 보존한다. 방장 삭제 번개는 처리 대상에서 제외하며, 방장 탈퇴·제적 번개는 처리할 수 있다. 해제 후에도 앱에서 방장 자격과 날짜 등 기존 공개 조건을 적용한다. 알림은 발송하지 않는다. [YAP-308](https://linear.app/yappplus/issue/YAP-308) · [COM-04·ADM-01](https://github.com/YAPP-admin/yapp-plus-policy/tree/c84b7c8e3f5d2a63dbf75ce3981b0beea52e9009)

| 상태 | 계약 |
| --- | --- |
| `204` | 숨김 또는 해제 완료. 응답 본문과 별도 응답 헤더 없음 |
| `400` | `INVALID_IMPROMPTU_REQUEST`. ID 또는 사유 오류 |
| `401` | `STAFF_AUTHENTICATION_FAILED`. Staff 인증 실패 |
| `404` | `IMPROMPTU_NOT_FOUND`. 없는 번개 또는 방장이 삭제한 번개 |
| `503` | `IMPROMPTU_UNAVAILABLE`. 저장소 장애 |

### 어드민 번개 상세 조회

`GET /api/admin/impromptus/{impromptuId}`는 Staff Bearer 인증과 양의 int64 번개 ID를 요구한다. 기수 필터, 요청 본문, 별도 응답 헤더는 없다. 운영진이 숨기거나 개설자 탈퇴·제적으로 앱에서 숨겨진 번개도 조회한다. 개설자가 삭제한 번개는 조회 대상에서 제외한다. [YAP-307](https://linear.app/yappplus/issue/YAP-307) · [COM-04·ADM-01](https://github.com/YAPP-admin/yapp-plus-policy/commit/c84b7c8e3f5d2a63dbf75ce3981b0beea52e9009)

| `200` JSON 필드 | 값 |
| --- | --- |
| `id`, `title`, `body` | 번개 ID, 제목, 본문 |
| `status` | `RECRUITING`, `CLOSED`. 수동 마감 기록이 있으면 수동 마감 시각부터, 없으면 예정 마감 시각부터 마감이다. |
| `participantCount`, `capacity` | 반환된 명단의 인원과 참고 정원. 정원을 초과해도 모집 상태를 바꾸지 않는다. |
| `host` | `id`, `name`, `position`, `generation`. 비식별화된 이름은 null이다. 탈퇴 상태가 아닌 기수 소속 중 가장 높은 기수에서 직군과 기수 번호를 가져오고, 해당 소속이 없거나 계정이 탈퇴했으면 두 값은 null이다. |
| `startsDate`, `startsTime` | KST 날짜 `YYYY-MM-DD`, 시간 `HH:mm`. 시간이 미정이면 null이다. |
| `openChatUrl` | 저장된 링크 또는 빈 문자열 |
| `adminHiddenAt`, `adminHiddenReason`, `hostIneligible` | 운영진 숨김 시각(ISO 8601)과 사유 또는 각각 null, 개설자 자격 상실 여부 |
| `participants` | `name`, `joinedAt`(ISO 8601), `isHost` 배열. 개설자가 첫 행이며 이름이 비식별화된 경우 null, 참여 시각은 번개 생성 시각이다. 일반 참여자는 현재 유효한 참여만 최근 참여 시각과 사용자 ID 오름차순으로 반환한다. |

| HTTP | 오류 코드 | 조건 |
| --- | --- | --- |
| 400 | `INVALID_IMPROMPTU_REQUEST` | 잘못된 ID |
| 401 | `STAFF_AUTHENTICATION_FAILED` | Staff 인증 실패 |
| 404 | `IMPROMPTU_NOT_FOUND` | 없거나 개설자가 삭제한 번개 |
| 503 | `IMPROMPTU_UNAVAILABLE` | 조회 저장소 장애 |
