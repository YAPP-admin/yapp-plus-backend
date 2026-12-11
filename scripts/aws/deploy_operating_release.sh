#!/usr/bin/env bash
set -euo pipefail

test "${GITHUB_REF}" = refs/heads/main
test "${GITHUB_EVENT_NAME}" = workflow_dispatch
test "${AWS_REGION}" = ap-northeast-2

stack=yappplus-dev
change_set="production-${GITHUB_RUN_ID}-${GITHUB_RUN_ATTEMPT}"
if [[ "${1:-}" == apply ]]; then
  aws cloudformation execute-change-set --stack-name "$stack" --change-set-name "$change_set"
  aws cloudformation wait stack-update-complete --stack-name "$stack"
  version="$(aws lambda get-alias --function-name yappplus-dev-lambda --name live --query FunctionVersion --output text)"
  digest="$(aws lambda get-function-configuration --function-name yappplus-dev-lambda --qualifier "$version" --query CodeSha256 --output text)"
  test "$digest" = "${ARTIFACT_CODE_SHA256}"
  exit
fi
test "${1:-}" = prepare
: "${CORS_ALLOWED_ORIGINS:?Set CORS_ALLOWED_ORIGINS in the prod GitHub Environment.}"
PYTHONPATH=scripts/aws python3 -c '
from os import environ
from validate_production_deploy import ValidationError, validate_cors
try:
    validate_cors(environ["CORS_ALLOWED_ORIGINS"])
except ValidationError as error:
    raise SystemExit(str(error)) from None
'

work_dir="$(mktemp -d)"
trap 'rm -rf "$work_dir"' EXIT
aws cloudformation describe-stacks --stack-name "$stack" --query 'Stacks[0]' > "$work_dir/stack.json"
jq -e --arg bucket "${ARTIFACT_BUCKET}" '
    .StackName == "yappplus-dev" and
    (.Outputs | any(.OutputKey == "HttpApiId" and .OutputValue == "44nk4mnqi7")) and
    (.Parameters | map({key: .ParameterKey, value: .ParameterValue}) | from_entries |
      .Environment == "dev" and .DeploymentEnvironment == "prod" and .ArtifactBucketName == $bucket)
' "$work_dir/stack.json" > /dev/null

aws s3api get-object --bucket "${ARTIFACT_BUCKET}" --key "${ARTIFACT_KEY}" \
  --version-id "${ARTIFACT_VERSION}" "$work_dir/artifact.zip" > /dev/null
python3 scripts/aws/verify_release_artifact.py "$work_dir/artifact.zip" \
  --commit "${GITHUB_SHA}" --object-key "${ARTIFACT_KEY}" --object-version "${ARTIFACT_VERSION}" \
  --sha256 "${ARTIFACT_DIGEST}" --lambda-code-sha256 "${ARTIFACT_CODE_SHA256}"

jq --arg cors "${CORS_ALLOWED_ORIGINS}" --arg key "${ARTIFACT_KEY}" --arg version "${ARTIFACT_VERSION}" \
  --arg digest "${ARTIFACT_DIGEST}" --arg code_sha "${ARTIFACT_CODE_SHA256}" --arg revision "$change_set" '
  {CorsAllowedOrigins: $cors, ArtifactKey: $key, ArtifactObjectVersion: $version, ArtifactDigest: $digest,
   ArtifactCodeSha256: $code_sha, DeploymentRevision: $revision} as $release |
  .Parameters | map(.ParameterKey as $name |
    if $release[$name] then {ParameterKey: $name, ParameterValue: $release[$name]}
    else {ParameterKey: $name, UsePreviousValue: true} end)
' "$work_dir/stack.json" > "$work_dir/parameters.json"

aws cloudformation create-change-set --stack-name "$stack" --change-set-name "$change_set" \
  --change-set-type UPDATE --use-previous-template --capabilities CAPABILITY_NAMED_IAM CAPABILITY_AUTO_EXPAND \
  --parameters "file://$work_dir/parameters.json" > /dev/null
aws cloudformation wait change-set-create-complete --stack-name "$stack" --change-set-name "$change_set"
aws cloudformation describe-change-set --stack-name "$stack" --change-set-name "$change_set" \
  --query 'Changes[].ResourceChange' --output json > "$work_dir/changes.json"
jq -e '
  any(.[]; .LogicalResourceId == "ApplicationVersion" and .Replacement == "True") and
  all(.[]; .Action == "Modify" and
    (if .LogicalResourceId == "ApplicationVersion" then .Replacement == "True"
    elif .LogicalResourceId == "ImageBucket" then
      .ResourceType == "AWS::S3::Bucket" and .Replacement == "False" and
      ((.Details | length) > 0) and
      all(.Details[]; .Target.Attribute == "Properties" and .Target.Name == "CorsConfiguration")
    else .Replacement == "False" and
      (.ResourceType == "AWS::Lambda::Function" or .LogicalResourceId == "ApplicationAlias" or
        ((.ResourceType == "AWS::IAM::Role" or .ResourceType == "AWS::Scheduler::Schedule") and
          ((.Details | length) > 0) and all(.Details[]; .Evaluation == "Dynamic" and .ChangeSource == "ResourceAttribute")))
    end))
' "$work_dir/changes.json" > /dev/null
