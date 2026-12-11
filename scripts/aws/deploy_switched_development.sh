#!/usr/bin/env bash
set -euo pipefail

test "${GITHUB_REF}" = refs/heads/dev
test "${STACK_NAME}" = yappplus-prod
test "${AWS_REGION}" = ap-northeast-2
[[ "${AWS_CLOUDFORMATION_EXECUTION_ROLE_ARN}" =~ ^arn:aws:iam::[0-9]{12}:role/yappplus-prod-cloudformation-execution$ ]]

pause_dispatch="${PAUSE_NOTIFICATION_DISPATCH:-true}"
if [[ "$pause_dispatch" != true && "$pause_dispatch" != false ]]; then
  echo '::error::PAUSE_NOTIFICATION_DISPATCH must be true or false.'
  exit 1
fi

workers_cors="https://yapp-plus-admin-dev.yappplus-official.workers.dev,https://yapp-plus-web-dev.yappplus-official.workers.dev"
localhost_cors="$workers_cors,http://localhost:3000,http://localhost:3001,http://localhost:3002,http://localhost:3003,http://localhost:3004"
case "$CORS_ALLOWED_ORIGINS" in
  "$workers_cors"|"$localhost_cors") ;;
  *) echo '::error::Invalid development CORS origins.'; exit 1 ;;
esac

work_dir="$(mktemp -d)"
trap 'rm -rf "${work_dir}"' EXIT

aws cloudformation describe-stacks --stack-name "${STACK_NAME}" --query 'Stacks[0]' --output json > "${work_dir}/stack.json"
jq -e --arg dev_origin "${DEV_API_ORIGIN}" --arg prod_origin "${LIVE_API_ORIGIN}" \
  --arg role "${AWS_CLOUDFORMATION_EXECUTION_ROLE_ARN}" --arg workers_cors "$workers_cors" --arg localhost_cors "$localhost_cors" \
  --arg web "${WEB_APP_ORIGIN}" --arg apple "${APPLE_IOS_CLIENT_ID}" '
    ($dev_origin != $prod_origin) and
    .StackName == "yappplus-prod" and .RoleARN == $role and
    (.Outputs | any(.OutputKey == "HttpApiId" and
      ("https://" + .OutputValue + ".execute-api.ap-northeast-2.amazonaws.com") == $dev_origin)) and
    (.Parameters | map({key: .ParameterKey, value: .ParameterValue}) | from_entries |
      .Environment == "prod" and .DeploymentEnvironment == "dev" and
      (.CorsAllowedOrigins == $workers_cors or .CorsAllowedOrigins == $localhost_cors) and .WebAppOrigin == $web and .AppleIosClientId == $apple and
      .GoogleRedirectUri == ($dev_origin + "/api/auth/oidc/google/callback"))
  ' "${work_dir}/stack.json" > /dev/null

notification_overrides="$(jq -n --arg pause "$pause_dispatch" '{PauseNotificationDispatch: $pause}')"
if [[ "$pause_dispatch" == false ]]; then
  if ! jq -e '
    (.Parameters | map({key: .ParameterKey, value: .ParameterValue}) | from_entries |
      .NotificationExpectedFirebaseProjectId == "yappplus-prod" and
      ([.NotificationKmsKeyArn, .NotificationHmacSecretArn, .NotificationFirebaseSecretArn] |
        all(type == "string" and length > 0)))
  ' "${work_dir}/stack.json" > /dev/null; then
    echo '::error::The development stack requires its existing Firebase, KMS and HMAC configuration before enabling dispatch.'
    exit 1
  fi

  notification_overrides="$(jq -n '
    {PauseNotificationDispatch: "false", EnableNotificationSend: "true",
     NotificationDevAllowAllRecipients: "true", NotificationDevAllowlistSecretArn: ""}
  ')"
fi

aws s3api get-object --bucket "${ARTIFACT_BUCKET}" --key "${ARTIFACT_KEY}" \
  --version-id "${ARTIFACT_VERSION}" "${work_dir}/artifact.zip" > /dev/null
python3 scripts/aws/verify_release_artifact.py "${work_dir}/artifact.zip" \
  --commit "${GITHUB_SHA}" --object-key "${ARTIFACT_KEY}" --object-version "${ARTIFACT_VERSION}" \
  --sha256 "${ARTIFACT_DIGEST}" --lambda-code-sha256 "${ARTIFACT_CODE_SHA256}"

jq --arg cors "$CORS_ALLOWED_ORIGINS" --argjson notifications "$notification_overrides" --arg bucket "${ARTIFACT_BUCKET}" --arg key "${ARTIFACT_KEY}" --arg version "${ARTIFACT_VERSION}" \
  --arg digest "${ARTIFACT_DIGEST}" --arg code_sha "${ARTIFACT_CODE_SHA256}" \
  --arg revision "${GITHUB_RUN_ID}-${GITHUB_RUN_ATTEMPT}" '
  {CorsAllowedOrigins: $cors, ArtifactBucketName: $bucket, ArtifactKey: $key, ArtifactObjectVersion: $version,
   ArtifactDigest: $digest, ArtifactCodeSha256: $code_sha, DeploymentRevision: $revision} + $notifications as $release |
  .Parameters | map(.ParameterKey as $name |
    if $release[$name] then {ParameterKey: $name, ParameterValue: $release[$name]}
    else {ParameterKey: $name, UsePreviousValue: true} end)
  ' "${work_dir}/stack.json" > "${work_dir}/parameters.json"

change_set="development-${GITHUB_RUN_ID}-${GITHUB_RUN_ATTEMPT}"
aws cloudformation create-change-set --stack-name "${STACK_NAME}" --change-set-name "${change_set}" \
  --change-set-type UPDATE --template-body file://infrastructure/aws/template.yaml \
  --role-arn "${AWS_CLOUDFORMATION_EXECUTION_ROLE_ARN}" \
  --capabilities CAPABILITY_NAMED_IAM CAPABILITY_AUTO_EXPAND \
  --parameters "file://${work_dir}/parameters.json" > /dev/null
aws cloudformation wait change-set-create-complete --stack-name "${STACK_NAME}" --change-set-name "${change_set}"

aws cloudformation describe-change-set --stack-name "${STACK_NAME}" --change-set-name "${change_set}" \
  --query 'Changes[].ResourceChange' --output json > "${work_dir}/changes.json"
jq -e '
  any(.[]; .LogicalResourceId == "ApplicationVersion" and .Action == "Modify" and .Replacement == "True") and
  all(.[]; .Action == "Modify" and
    (.Replacement == "False" or (.LogicalResourceId == "ApplicationVersion" and .Replacement == "True")))
' "${work_dir}/changes.json" > /dev/null

aws cloudformation execute-change-set --stack-name "${STACK_NAME}" --change-set-name "${change_set}"
aws cloudformation wait stack-update-complete --stack-name "${STACK_NAME}"
