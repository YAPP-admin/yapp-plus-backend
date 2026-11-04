# AWS deployment foundation

This directory defines the AWS deployment foundation for YAPP Plus. AWS SAM and
CloudFormation are the source of truth. Do not create equivalent Lambda, API
Gateway, S3, IAM, or log resources manually in the console.

## Architecture

- `bootstrap.yaml` is the account-level CloudFormation IaC. It creates the
  GitHub OIDC provider, versioned artifact bucket, permissions boundary, artifact
  publisher role, and environment-scoped deployment/execution roles.
- `dev-activation-bootstrap.yaml` adds a separate dev permissions boundary,
  Apple key and empty Secret metadata, and narrow permissions on the existing
  dev CloudFormation execution role. It does not update the shared bootstrap
  boundary or any prod role.
- `template.yaml` is the environment-level SAM/CloudFormation IaC. The
  `yappplus-dev` and `yappplus-prod` stacks each own a Java 21 Lambda, HTTP API,
  log groups, execution role, and private versioned image bucket.
- Each image bucket uses AES-256 encryption, bucket-owner enforcement, full
  public-access blocking, versioning, incomplete upload cleanup, and noncurrent
  version expiration.
- The matching Lambda receives `POST_IMAGE_BUCKET` and `POST_IMAGE_REGION` and
  has object-level `GetObject`, `PutObject`, and `DeleteObject` access only to
  that environment's image bucket.
- TEAM 출석 사진은 같은 비공개 버전 관리 버킷의 `attendance/team/` 키에 저장한다.
  운영진 열람 URL은 기록된 S3 버전에 고정하고 업로드 후 6개월 만료 시각을 넘지 않는다.
  별도 cleanup Lambda를 EventBridge Scheduler가 매시간 호출해 만료된 키의 모든
  버전과 삭제 표시를 삭제한다. 24시간 넘게 남은 객체는 CloudWatch 경보 대상이다.
- A ZIP is built once per workflow run. Its SHA-256 is part of its artifact key,
  and deployment uses an exact S3 `VersionId` plus Lambda `CodeSha256`.
- Each manual deployment passes the public GitHub run ID and attempt as
  `DeploymentRevision`. The API Lambda configuration and version descriptions
  both include it, so a configuration-only deployment publishes a fresh
  immutable version and advances the `live` alias even with the same ZIP.
  The revision contains no credential or configuration-value digest.
  Manual CloudFormation operations must supply a new public revision for each
  deployment, including retries and rollbacks; do not reuse the previous
  parameter value with `UsePreviousValue`.
- Lambda startup never applies database migrations.

The image and artifact buckets use retain policies so deleting a stack does not
delete stored data. Noncurrent image versions expire after 30 days and
noncurrent artifact versions after 90 days. Incomplete multipart uploads expire
after 7 days.

## Branch-to-environment contract

| Git ref | GitHub environment | CloudFormation stack |
| --- | --- | --- |
| `refs/heads/dev` | `dev` | `yappplus-dev` |
| `refs/heads/main` | `prod` | `yappplus-prod` |

Pushes and manual dispatches are accepted only from these two branch refs. The
workflow validates the ref, environment stack name, artifact digest, and exact
artifact version before changing an application stack. Concurrency is serialized
per environment and an in-progress deployment is never cancelled automatically.

The publisher role trusts only the explicit `dev` and `main` ref subjects. The
deployment roles trust only their matching GitHub environment subjects. Do not
replace these conditions with branch wildcards.

## Database gate

Every deployment runs a branch-specific Flyway job before the application stack
can change.

- `dev` runs `migrate-dev` with only the `dev` environment credentials.
- `main` runs `migrate-prod` with only the `prod` environment credentials.
- Each job validates the existing history, applies pending forward-only
  migrations, validates again, and requires zero pending migrations.
- A failed migration prevents the matching CloudFormation application
  deployment. The other environment's migration and deployment jobs stay
  skipped because their branch guards do not match.

`scripts/flyway/migrate.sh` derives the direct-session endpoint by changing the
validated transaction-pooler port in `DB_JDBC_URL` from `6543` to `5432`. The
derived URL is masked before Flyway starts. Credentials remain in GitHub
environment secrets.

The existing V11, V12, and V16 migrations contain incompatible rename/removal
operations. Treat their first application as a one-time cutover: inspect the
target database, create a recovery point if it contains data, and run migration
plus application deployment in the same approved window. Production may perform
this baseline cutover only while its database is confirmed empty.

## Deployment sequence

1. Validate `bootstrap.yaml` and `template.yaml`.
2. Review and apply a bootstrap change set. Supply the existing
   `GitHubOidcSubjectPrefix` parameter without exposing immutable account or
   repository identifiers.
   TEAM 사진 정리 기능은 새 IAM 권한 경계와 CloudFormation 실행 권한이 필요하므로
   환경 스택보다 bootstrap 변경을 먼저 적용해야 한다.
3. Copy bootstrap outputs to the repository/environment secrets described below.
4. Restrict the `dev` GitHub environment to the `dev` branch and `prod` to the
   `main` branch. Configure a required reviewer for `prod` when available.
5. Push to `dev` without deploying. When a dev deployment is explicitly
   requested, open GitHub Actions > Deploy > Run workflow, select the `dev`
   branch under "Use workflow from", verify the intended branch and commit,
   then run it. The workflow publishes the immutable artifact, runs the dev
   Flyway job, and deploys only after migration verification succeeds. The
   `main` branch has a different manual-run input form; do not select it for
   this dev deployment procedure.
6. Verify the dev API and perform a STAFF-authenticated image presign/upload/
   inspect/download/cleanup smoke test. TEAM 사진의 제출·승인·마감, 운영진 전용
   버전 고정 URL과 별도 cleanup schedule/overdue alarm도 확인한다.
7. Merge the approved revision to `main`. The same workflow runs the isolated
   production Flyway job before the production application deployment.
8. Verify the production API and repeat the authorized image smoke test.

## GitHub configuration contract

Repository-level publisher settings:

| Scope | Kind | Name | Source |
| --- | --- | --- | --- |
| Repository | Variable | `AWS_REGION` | Chosen AWS region |
| Repository | Secret | `AWS_ARTIFACT_BUCKET_NAME` | Bootstrap output |
| Repository | Secret | `AWS_ARTIFACT_PUBLISHER_ROLE_ARN` | Bootstrap output |

Settings required in both `dev` and `prod` environments:

| Kind | Name | Source |
| --- | --- | --- |
| Variable | `STACK_NAME` | `yappplus-dev` or `yappplus-prod` |
| Variable | `ENABLE_PUBLIC_API` | `true` after the private bootstrap gate |
| Secret | `AWS_ARTIFACT_BUCKET_NAME` | Bootstrap output |
| Secret | `AWS_DEPLOY_ROLE_ARN` | Matching bootstrap role output |
| Secret | `AWS_CLOUDFORMATION_EXECUTION_ROLE_ARN` | Matching bootstrap output |
| Secret | `LAMBDA_PERMISSIONS_BOUNDARY_ARN` | Shared bootstrap output; dev uses the separate dev activation boundary output when Apple is enabled |
| Secret | `DB_JDBC_URL` | Environment transaction-pooler JDBC URL |
| Secret | `DB_USERNAME` | Environment database user |
| Secret | `DB_PASSWORD` | Environment database password |

Never record secret values, account identifiers, role ARNs, bucket names,
database hosts, tokens, or deployed private URLs in the repository, task notes,
workflow artifacts, or logs.

## Browser CORS and deferred external authentication

Set `CORS_ALLOWED_ORIGINS` as a GitHub Environment variable in both `dev` and
`prod`. The deployment job reads it in its validation step, verifies the exact
environment-specific CSV below, and exports it through `GITHUB_ENV` for the
application stack. A missing or different value fails validation. The stack uses that single parameter for both the Lambda
`CORS_ALLOWED_ORIGINS` environment variable and the private image bucket CORS
rule.

| Environment | Allowed browser origins |
| --- | --- |
| `dev` | `http://localhost:3000` through `http://localhost:3004`, `https://yapp-plus-web.vercel.app`, `https://yapp-plus-admin.vercel.app` |
| `prod` | `https://yapp-plus-web.vercel.app`, `https://yapp-plus-admin.vercel.app` |

Origins omit the trailing slash and do not allow wildcard or preview domains.
The workflow checks and CloudFormation parameter constraint use the same exact
CSV values; adding origins requires updating those guards as well as the Environment
variable. Environment edits take effect in API/S3 CORS only after a deployment
with this workflow/template. Production first requires normal `dev` to `main`
promotion; editing an Environment variable does not promote or deploy code.

The S3 rule allows browser `PUT` and `GET` operations and only the request
headers required by the presigned upload contract: `Content-Type`,
`x-amz-checksum-sha256`, and `If-None-Match`. CORS does not make the bucket
public; bucket policies, public-access blocking, object permissions, and
presigned signatures continue to apply.

Every environment deployment verifies the public API, an allowed API/S3
preflight, and a rejected API/S3 preflight. The CORS value is also included in
the published Lambda version description so a configuration-only change creates
a new immutable version before the `live` alias moves.

OIDC is enabled in the Lambda environment. The deploy jobs require one shared
repository variable `GOOGLE_WEB_CLIENT_ID`, one shared repository secret
`GOOGLE_WEB_CLIENT_SECRET`, and an environment variable `GOOGLE_REDIRECT_URI`
and `WEB_APP_ORIGIN` in each of the `dev` and `prod` GitHub environments. The
web app origin is the absolute browser origin used after the OAuth callback;
it must have no path or trailing slash. Register both exact HTTPS
redirect URIs on the same Google Web OAuth client. The Google secret is only
used by the backend for the browser authorization code exchange; native apps
receive the Web Client ID and their platform OAuth client ID, never the secret.
The Google Auth Platform audience must include test users while the app is in
Testing; public login requires a published app with completed branding.
Kakao/Apple credentials must still be supplied for their respective flows.
Browser cookie behavior from localhost also depends on `SameSite`, `Secure`,
and browser third-party-cookie policy.

## Apple lifecycle preparation

The deploy workflow passes Apple parameters to CloudFormation. Apple login,
browser login, notification, and revoke worker flags default to `false`; its dev
and prod validation steps reject incomplete lifecycle and secret-reference
combinations when enabled. Current GitHub environment settings remain inactive.
Enabling the feature requires a separately approved environment change and real
Apple account verification.

For each environment, configure `APPLE_IOS_CLIENT_ID`, `APPLE_TEAM_ID`, and
`APPLE_KEY_ID` as GitHub environment variables. Configure
`APPLE_PRIVATE_KEY_SECRET_ARN` and
`APPLE_CREDENTIAL_KMS_KEY_ARN` as environment secrets. For dev, store the `.p8`
source as the encrypted `APPLE_PRIVATE_KEY_P8` secret in the GitHub **dev**
Environment. The manual dev deploy job copies it to the exact dev Secrets
Manager runtime Secret when an Apple flag is enabled; the application reads
only that Secret ARN. The key content is never a CloudFormation parameter,
Lambda environment value, or deploy artifact. Production key management is a
separate procedure. The KMS key must permit the
API Lambda to generate data keys and the revoke Lambda to decrypt them.

The iOS native flow uses the Bundle ID and does not require a Services ID or
browser redirect URI. Keep `ENABLE_APPLE_BROWSER_LOGIN=false` for native-only
dev activation; `APPLE_SERVICE_ID` and `APPLE_REDIRECT_URI` may be empty. Browser
activation requires a separately configured Services ID and registered HTTPS
redirect URI, then `ENABLE_APPLE_BROWSER_LOGIN=true`.

After the Apple Console primary App ID and server-to-server notification URL are
configured, run real-account tests for
login, `consent-revoked`, `account-deleted`, delayed notification ordering,
token revocation, and recovery. Confirm the one-minute revoke schedule and
privacy cleanup, IAM permissions, alarms, and retry backlog in the target
environment before setting `ENABLE_APPLE_REVOKE_WORKER`,
`ENABLE_APPLE_NOTIFICATIONS`, and `ENABLE_APPLE_LOGIN` to `true` together.
The existing deployment approval and manual trigger remain in force. No Apple
credentials or account identifiers belong in this repository.

### Dev-only activation bootstrap

The separate `dev-activation-bootstrap.yaml` stack prepares dev Apple
credential resources and the permissions needed for the first post-image
deletion worker deployment. It creates a rotated KMS key and alias, Secret
metadata with no value, a dev-only Lambda permissions boundary, and a
supplemental inline policy on the existing dev CloudFormation execution role.
It also attaches a narrowly scoped publishing policy to the existing
`yappplus-dev-deploy` role: DescribeSecret, PutSecretValue, and
UpdateSecretVersionStage on the one dev Apple signing key Secret. The deploy
role cannot read the stored key value.
The key, alias, Secret, and boundary are retained if the stack is deleted.
The parent `bootstrap.yaml`, its shared boundary, and prod roles stay as they
are. Do not use the shared boundary's updated source file as a substitute for
checking the live parent stack.

Before creating this stack, compare the deployed parent bootstrap and dev
application templates with their source. Confirm that the existing dev role
still has its separate S3 CORS, SAM transform, Lambda read, and log discovery
permissions. Review a **CREATE change set** for this new stack: it must add
only the dev key, alias, empty Secret metadata, dev boundary, the dev role
supplemental policy, and the dev signing key publishing policy. For an update
to an already-created activation stack, only the publishing policy is added.
It must not delete or replace resources or change the
parent or prod stacks. Review the named IAM capability and retain behavior.
Apply only after the dev-specific approval for that exact change set.

The three outputs are references, not credential values. Keep the previous
dev boundary reference in the restricted operations record. After the new
stack is applied, put the approved `.p8` source in the encrypted
`APPLE_PRIVATE_KEY_P8` **dev GitHub Environment Secret** and place the new
boundary, KMS key, and runtime Secret ARN references in the same dev
Environment. Do not put the private key in a variable, repository secret,
workflow output, command argument, CloudFormation parameter, artifact, issue,
log, or this file. The dev sync step runs only when Apple login, notification,
or revoke worker is enabled. It verifies the dev branch/stack, Secret
name/region/tags, and EC P-256 key before any write. It uses the canonical
key digest as the version token: an unchanged key causes no write, a changed
key creates a new version, and restoring an earlier key promotes that version
back to `AWSCURRENT`. It uses a mode-0600 temporary file in a mode-0700
directory and removes both after success or failure. Review and approve the
actual credential transfer before running the enabled dev workflow. Confirm
the KMS key policy and API/worker role permissions before enabling Apple.

The app template accepts only the shared `yappplus-lambda-boundary` or the
`yappplus-dev-activation-lambda-boundary` policy ARN. A dev deployment with
all Apple flags off may use either boundary, preserving the existing shared
configuration. Enabling Apple login, notifications, or the revoke worker in
dev requires the dev activation boundary. The prod workflow accepts only the
shared boundary. Do not copy the dev boundary reference into prod settings.

Next create and inspect a **separate dev application-stack change set** using
the exact artifact tuple and the new dev boundary reference. Verify that the
existing API and TEAM photo permissions still intersect with the new boundary;
the post-image deletion role, schedule, and alarms are dev-only. With Apple
flags off, the Apple worker is absent. With the approved worker flag on, verify
the Apple worker role and schedule, while login and notification remain gated
until their own setup and live verification are complete. Keep prod deployment
disabled for this procedure.

If a change set is wrong, discard it before execution. If the new stack is
already applied, switch Apple login and notification off while preserving
needed revoke/privacy cleanup. Restore the old dev boundary reference only
after checking that the current dev Lambda inline policies fit it. Do not
delete the retained key or Secret as a rollback, edit applied Flyway versions,
or deploy the parent bootstrap template to undo this stack. Revert application
code using a reviewed immutable artifact tuple or a forward fix.

## Rollback and recovery

Before production deployment, record the current stack's artifact key, S3 object
version, artifact digest, and code SHA from CloudFormation parameters in a secure
operations record. If only application code must be rolled back, redeploy that
previous immutable artifact tuple through an approved CloudFormation operation.
Do not change the Lambda alias manually because it creates stack drift.

Database migrations are never rolled back. If a migration succeeds and the new
application deployment fails, keep the retained S3 data and database intact,
then deploy a forward-compatible fix. Already-applied versioned migrations must
never be edited. Stack deletion is not a rollback mechanism.

## Verification

- `./gradlew test :api:bootJar :api:lambdaZip :api:verifyLambdaZip`
- `bash -n scripts/flyway/migrate.sh`
- YAML parsing and `aws cloudformation validate-template` for both templates
- `/v3/api-docs` must return HTTP 200 after each environment deployment
- STAFF-authenticated S3 end-to-end smoke after CORS and external authentication
  are separately configured

# 알림 발송 준비

공지 최초 발행의 앱 푸시는 같은 notification dispatch Lambda/Scheduler와 `EnableNotificationSend` 게이트를 사용한다. 비활성화 상태에서는 공지 작성과 영속 푸시 작업 기록은 성공하지만 FCM을 호출하지 않아 대기 작업이 누적된다. 활성화하면 삭제되지 않은 대기 작업부터 처리한다. 공지 작업을 각 호출에서 일반 알림보다 먼저 처리하고 양쪽을 번갈아 실행한다. 공지 새 발송은 Lambda 남은 시간이 120초를 넘을 때만 시작해 일반 알림 처리 예산을 남긴다. 전체 남은 시간이 60초 이하이면 새 배치를 시작하지 않는다. 외부 호출 한 건이 오래 걸리면 일반 배치가 실행되지 않을 수 있고 다음 주기에서 재시도한다. `PostPushOverdue`, `PostPushFinalFailures`, `PostPushSafetyBlocked`, `PostPushDispatchErrors`를 별도 지표·경보로 본다. 공지 배치 DB 오류가 발생해도 일반 배치를 실행한 뒤 Lambda 오류로 전파해 로그·경보에서 추적한다. 공지 삭제 시 아직 시작하지 않은 푸시·재시도는 중단하지만 이미 시작된 FCM 호출은 철회할 수 없다.

알림 발송은 `EnableNotificationSend=false`가 기본값이다. Firebase dev 프로젝트와 서비스 계정, Secrets Manager 비밀, KMS 키가 준비되고 별도 배포 승인을 받은 뒤에만 활성화한다. 활성화할 때 `NotificationKmsKeyArn`, `NotificationHmacSecretArn`, 선택적인 `NotificationPreviousHmacSecretArn`, `NotificationFirebaseSecretArn`을 함께 전달한다. dev 활성화에는 `NotificationDevAllowlistSecretArn`과 `NotificationExpectedFirebaseProjectId`도 필수이며, allowlist Secret에는 승인된 테스트 User ID를 쉼표로 구분해 저장한다. 허용 목록 밖 수신자가 한 명이라도 있거나 서비스 계정의 프로젝트 ID가 다르면 최초 수신자 확정 및 재시도 포함 각 기기 전송 직전에 작업을 실패 처리하고 안전 경보를 발생시킨다. 서비스 계정 JSON과 HMAC 키의 실제 값은 CloudFormation 매개변수나 Lambda 환경 변수에 넣지 않는다. HMAC Secret은 Base64로 인코딩한 32바이트 키이며 Firebase Secret은 서버용 서비스 계정 JSON이다. 알림 관련 Secret 이름은 `yappplus-<environment>-notification-` 접두사를 사용해야 permissions boundary가 허용한다. KMS key policy도 API·dispatch Lambda 역할에 데이터 키 생성과 복호화를 허용해야 한다.

활성화된 환경에는 1분 주기 Scheduler, 별도 dispatch Lambda, 실패 호출용 SQS DLQ 및 지연·DLQ 경보가 생성된다. 현재 GitHub 배포 workflow는 알림 매개변수를 전달하지 않으므로 기본 비활성 상태를 유지한다. 실제 dev 활성화 작업에는 환경별 비밀·키 생성과 workflow 매개변수 연결, CloudFormation 권한 검증, FCM 실기기 전송 확인이 추가로 필요하다. FCM 응답 수락은 단말 표시 확인이 아니다.
