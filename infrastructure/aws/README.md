# AWS deployment foundation

This directory defines the AWS deployment foundation for YAPP Plus. AWS SAM and
CloudFormation are the source of truth. Do not create equivalent Lambda, API
Gateway, S3, IAM, or log resources manually in the console.

## Architecture

- One bootstrap stack creates the GitHub OIDC provider, artifact bucket,
  permissions boundary, and separate publisher/dev/prod deployment roles.
- `yappplus-dev` and `yappplus-prod` are independent application stacks.
- Each application stack owns one Java 21 Lambda, one HTTP API, log groups, and
  one private versioned image bucket.
- A ZIP is built once. Its SHA-256 is part of its S3 key, and every deployment
  uses an exact S3 `VersionId` plus Lambda `CodeSha256`.
- Production never rebuilds. It can only consume the exact artifact recorded by
  a successful dev verification marker.
- Flyway runs as a separate pre-deployment command. Lambda startup never applies
  migrations concurrently.
- The initial application stacks set `EnablePublicApi=false`. In that state no
  API route, Lambda integration, or API Gateway invoke permission exists.

The image buckets and artifact bucket are retained if a stack is deleted.
Noncurrent image versions expire after 30 days and noncurrent artifact versions
after 90 days. Incomplete multipart uploads expire after 7 days.

## Deployment gates

The deploy workflow requires `ENABLE_PUBLIC_API=true` after the initial private
deployment has succeeded. A dev deployment writes its deterministic verification
marker only after the API Gateway endpoint returns the expected smoke response.
Production can consume only the exact artifact tuple recorded in that marker.

The Lambda execution policy currently permits only CloudWatch log writes. Its
permissions boundary allows future object access to the environment-specific
image bucket, but the role will not receive that access until image handling is
implemented.

## Deployment sequence

1. Validate both templates locally.
2. With an approved AWS Identity Center administrator session, review and
   execute a change set for `bootstrap.yaml` once. Supply
   `GitHubOidcSubjectPrefix` from the repository OIDC customization API; never
   hard-code the immutable organization/repository identifiers.
3. Copy the bootstrap stack outputs into GitHub Actions variables and secrets.
4. Create and restrict the GitHub `dev` and `prod` environments.
5. As a one-time bootstrap gate, deploy dev with `EnablePublicApi=false`, run
   forward-only Flyway through the session pooler, and invoke the Lambda directly
   to verify Spring startup, schema validation, and database connectivity.
6. After that private gate passes, set `ENABLE_PUBLIC_API=true` in both GitHub
   environments. Each merge to `main` then builds and tests one ZIP, uploads it
   through OIDC, reruns Flyway, deploys dev, and performs the public HTTP smoke.
7. A successful dev public smoke writes
   `verification/dev/<commit-sha>.json` without any secret or URL values.
8. Manually dispatch production with that full commit SHA. Production reads the
   marker, verifies the exact ZIP bytes, and promotes that version without a
   rebuild.

The first MVP should still pass through dev once. It may be promoted immediately
after a focused dev smoke test; keeping the same path avoids an untested special
production procedure.

## GitHub configuration contract

Repository-level settings used by the publisher job:

| Scope | Kind | Name | Source |
| --- | --- | --- | --- |
| Repository | Variable | `AWS_REGION` | Chosen AWS region |
| Repository | Secret | `AWS_ARTIFACT_BUCKET_NAME` | Bootstrap stack output |
| Repository | Secret | `AWS_ARTIFACT_PUBLISHER_ROLE_ARN` | Bootstrap stack output |

Settings required in each of the `dev` and `prod` GitHub environments:

| Kind | Name | Value source |
| --- | --- | --- |
| Variable | `STACK_NAME` | `yappplus-dev` or `yappplus-prod` |
| Variable | `ENABLE_PUBLIC_API` | `true` after the initial private deployment |
| Secret | `AWS_ARTIFACT_BUCKET_NAME` | Bootstrap stack output |
| Secret | `AWS_DEPLOY_ROLE_ARN` | Matching bootstrap role output |
| Secret | `AWS_CLOUDFORMATION_EXECUTION_ROLE_ARN` | Matching bootstrap role output |
| Secret | `LAMBDA_PERMISSIONS_BOUNDARY_ARN` | Bootstrap stack output |
| Secret | `DB_JDBC_URL` | Supabase transaction pooler JDBC URL for this environment |
| Secret | `DB_USERNAME` | Supabase transaction pooler user for this environment |
| Secret | `DB_PASSWORD` | Supabase database password for this environment |

Restrict both environments to the `main` branch. Configure a required reviewer
for `prod` if the private-repository GitHub plan exposes that protection. If it
does not, the manual `workflow_dispatch` and exact commit/marker checks remain
mandatory but are not equivalent to independent approval.

Never put Supabase credentials, role ARNs, bucket names, account identifiers,
hostnames, deployed URLs, tokens, or operational output in repository files,
workflow artifacts, verification markers, or logs.

## IAM notes

The GitHub jobs use OIDC; no long-lived AWS access key is required. Artifact
publishing, dev deployment, and prod deployment use separate roles. CloudFormation
uses separate environment-scoped execution roles. API Gateway management must
use `Resource: "*"` because API Gateway management actions do not consistently
support resource-level IAM scoping; all other practical resources are restricted
by name and environment.

Neither GitHub deployment role can delete a stack. The artifact publisher cannot
delete objects. The production role cannot write artifacts or dev verification
markers.

## Migration safety

`scripts/flyway/migrate.sh` runs before each environment deployment and stops the
deployment if Flyway validation or migration fails. It derives the session
pooler endpoint by changing the validated transaction-pooler port in
`DB_JDBC_URL` from `6543` to `5432`; host, database, user, and password remain
the same. No separate Flyway connection secret is required.

A successful database migration cannot be rolled back automatically if the
subsequent application deployment fails. Every migration must therefore be
forward-only and compatible with both the currently deployed application and
the new application. Use expand/contract changes: add nullable columns or new
tables first, deploy compatible code, backfill separately, and remove old schema
only in a later release. Never edit an already-applied versioned migration.
