# FCM payload와 worker 전환

이 문서는 #181/#182의 공통 payload 전환과 후속 새 알림 유형 활성화의 순서를 정한다. 배포·실발송 승인은 별도로 확인한다. 이번 변경은 기존 GENERAL, SESSION_REMINDER 3종, SETTLEMENT CREATED/REMINDER 및 POST 발행 경로만 다루며 새 업무 이벤트를 활성화하지 않는다.

## 적용 전

- 통합 순서는 출결 정정 V49 다음 payload snapshot V50이다. 실제 통합 브랜치의 migration 번호와 적용 이력을 확인한다. 이미 적용된 versioned SQL은 수정하지 않는다.
- V50은 nullable push 전용 컬럼과 완결성 CHECK만 추가한다. 기존 title/content/source, 기존 NULL snapshot, 큐 상태와 수신 기록을 backfill하거나 다시 생성하지 않는다. `push_title`은 유효한 최대 100자 이름과 제목 접미사를 보관할 수 있도록 200자다.
- 전체 테스트, 실제 OpenAPI, `bootJar`, `lambdaZip`, `verifyLambdaZip`를 검증한 동일 artifact를 사용한다. payload 계산은 현재 Firebase Admin SDK 9.11.0의 기본 Jackson2 직렬화기와 일치한다.
- 기존 send-enable, Firebase 프로젝트, KMS/HMAC/Firebase Secret, 수신자 허용 설정과 Scheduler 설정을 유지한다. 비밀 원문이나 토큰을 확인·기록하지 않는다.
- 클라이언트에 새 `navigationTarget` 계약을 전달한다. 신규 GENERAL은 NOTIFICATION_LIST, 신규 POST는 POST_DETAIL, 신규 출석 요청은 HOME이며 기존 식별자 키와 기존 목록 content는 유지한다.

## 배포와 전환 확인

1. 대상 환경의 Flyway 적용 이력에서 V49→V50 성공을 확인한다. 추가 컬럼과 CHECK만 변경됐고 기존 작업 상태가 보존됐는지 확인한다.
2. API Lambda의 artifact/CodeSha와 게시 버전을 대조하고 `live` alias가 의도한 새 버전을 가리키는지 확인한다. SnapStart를 사용하는 환경에서는 해당 버전의 준비 상태도 확인한다.
3. **API alias 확인만으로 worker 전환을 판단하지 않는다.** 현재 `NotificationDispatchSchedule`은 `rate(1 minute)`이며 `NotificationDispatchFunction`의 **버전 한정 없는 ARN (`$LATEST`)**을 호출한다. worker 함수의 CodeSha와 `LastUpdateStatus=Successful`을 별도로 확인한다.
worker가 send-disabled 조건으로 생성되지 않은 환경에서는 검증을 위해 임의로 켜지 않는다. 비활성·미생성 사실을 확인해 worker 확인 항목을 N/A로 기록하고, 나중에 활성화할 때 해당 공통 기반을 포함한 artifact의 CodeSha·갱신 완료를 확인한 뒤 새 publisher를 허용한다.

4. worker timeout은 240초다. 코드 갱신 전에 시작한 호출은 이전 코드로 끝날 수 있으므로 갱신 완료 후 최소 240초와 운영 여유를 확보하고 기존 호출 종료를 확인한다. Scheduler의 재시도 정책은 최대 event age 3600초·재시도 2회이며, 큐를 비우거나 과거 작업을 일괄 취소·재발송하지 않는다.
5. 새 worker의 정상 실행, dispatch 오류·미처리 지연·DLQ 지표를 확인한다. SQL/인증/역직렬화 오류가 없는지 확인하되 토큰·본문·개인정보를 로그에 복사하지 않는다. 일반 API 정상 응답과 OpenAPI의 목적지 enum·PENDING 기기 관리 설명도 확인한다.
6. 신규 알림 QA는 전환 확인 뒤 승인된 테스트 계정과 앱으로 수행한다. 서버 저장 성공, FCM 수락, 실제 단말 표시를 서로 구분한다. 배포 확인을 위해 임의 알림을 생성하거나 CHECK를 완화하지 않는다.

## 새 source·kind 활성화 게이트

구 worker는 지원하는 source/kind/역할/직군/목적지만 처리하고 미지원 행을 그대로 둔다. 이 기반이 없는 구 worker는 미래 source를 GENERAL로 해석하거나 미래 kind를 취소할 수 있으므로, 이 공통 기반이 아직 배포되지 않은 환경에서 본 기반과 후속 #183~#186의 새 source/kind 확장을 같은 배포에 묶지 않는다.

| 환경 | 이 공통 기반 배포·worker 전환 확인 | 후속 신규 source/kind 활성화 |
| --- | --- | --- |
| dev | 해당 환경의 코드·V50·API alias·worker `$LATEST`·기존 호출 종료를 확인 | 확인 후 별도 승인된 후속 변경 적용 |
| prod | prod 자체의 동일 확인 필요. dev 완료로 대체 불가 | prod 기반 배포와 전환 확인 후에만 적용 |

이번 공통 배포에는 신규 source/kind 허용 schema가 없다. 기초 배포 확인을 마치기 전 후속 이벤트 생성이나 CHECK 확장을 활성화하지 않는다. 정당한 탈퇴 개인정보 비식별화·세션/기기 폐기는 미지원 행 보존과 별개로 계속 수행한다.

## 복구

- 기존 큐·수신자·시도 이력을 삭제하거나 완료 상태를 되돌리지 않는다. 이미 수락된 푸시는 회수할 수 없다.
- 추가 컬럼을 제거하는 rollback 대신 호환 가능한 forward fix를 우선한다. 코드 복구가 필요하면 대상 artifact와 worker 전환을 다시 검증한다.
- 후속 새 유형이 이미 활성화됐다면 이 공통 지원 경계보다 이전 코드로 단순 복귀하지 않는다. 새 publisher 활성화를 멈추고 호환 worker를 유지하는 별도 복구 절차를 검토한다.

근거: `infrastructure/aws/template.yaml`의 API alias, NotificationDispatchFunction/NotificationDispatchSchedule, V50 migration, 각 notification/post persistence adapter 및 `FcmSenderAdapter`.
