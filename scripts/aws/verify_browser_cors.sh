#!/usr/bin/env bash
set -euo pipefail

: "${AWS_REGION:?AWS_REGION is required}"
: "${STACK_NAME:?STACK_NAME is required}"
: "${CORS_ALLOWED_ORIGINS:?CORS_ALLOWED_ORIGINS is required}"

case "${API_DOCS_VISIBILITY:-public}" in
  public|private) ;;
  *) echo 'API_DOCS_VISIBILITY must be public or private.' >&2; exit 1 ;;
esac

api_id="$(aws cloudformation describe-stacks \
  --stack-name "${STACK_NAME}" \
  --query 'Stacks[0].Outputs[?OutputKey==`HttpApiId`].OutputValue | [0]' \
  --output text)"
image_bucket="$(aws cloudformation describe-stacks \
  --stack-name "${STACK_NAME}" \
  --query 'Stacks[0].Outputs[?OutputKey==`ImageBucketName`].OutputValue | [0]' \
  --output text)"

test -n "${api_id}"
test "${api_id}" != "None"
test -n "${image_bucket}"
test "${image_bucket}" != "None"

api_base_url="https://${api_id}.execute-api.${AWS_REGION}.amazonaws.com"
s3_probe_url="https://${image_bucket}.s3.${AWS_REGION}.amazonaws.com/cors-preflight-probe"

if [ "${GITHUB_ACTIONS:-false}" = "true" ]; then
  echo "::add-mask::${api_id}"
  echo "::add-mask::${image_bucket}"
  echo "::add-mask::${api_base_url}"
  echo "::add-mask::${s3_probe_url}"
fi

headers_file="$(mktemp)"
trap 'rm -f "${headers_file}"' EXIT

if [ "${API_DOCS_VISIBILITY:-public}" = "public" ]; then
  smoke_status=""
  for attempt in 1 2 3 4 5; do
    smoke_status="$(curl --silent --output /dev/null --write-out '%{http_code}' "${api_base_url}/v3/api-docs" || true)"
    if [ "${smoke_status}" = "200" ]; then
      break
    fi
    sleep 5
  done
  test "${smoke_status}" = "200"

  swagger_asset_dir="$(mktemp -d)"
  trap 'rm -f "${headers_file}" "${swagger_asset_dir}/index.html" "${swagger_asset_dir}/swagger-ui-bundle.js" "${swagger_asset_dir}/swagger-ui-standalone-preset.js"; rmdir "${swagger_asset_dir}"' EXIT

  for filename in swagger-ui-bundle.js swagger-ui-standalone-preset.js; do
    swagger_asset_file="${swagger_asset_dir}/${filename}"
    swagger_asset_valid=false
    for attempt in 1 2 3 4 5 6 7 8 9 10 11 12; do
      if [ "$(curl --fail --silent --show-error \
        --output "${swagger_asset_file}" \
        --dump-header "${headers_file}" \
        --write-out '%{http_code}' \
        --header 'If-Modified-Since: Fri, 1 Feb 1980 00:00:00 GMT' \
        --header 'If-None-Match: old-swagger-asset' \
        "${api_base_url}/swagger-ui/${filename}" || true)" = "200" ] &&
        grep --fixed-strings --ignore-case --quiet 'cache-control: no-store' "${headers_file}" &&
        node --check "${swagger_asset_file}" >/dev/null 2>&1; then
        swagger_asset_valid=true
        break
      fi
      if [ "${attempt}" -lt 12 ]; then
        sleep 5
      fi
    done
    if [ "${swagger_asset_valid}" != true ]; then
      echo "Swagger UI JavaScript is invalid: ${filename}" >&2
      exit 1
    fi
  done

  curl --fail --silent --show-error \
    --output "${swagger_asset_dir}/index.html" \
    "${api_base_url}/swagger-ui/index.html"
  grep --fixed-strings --quiet 'swagger-ui-bundle.js?v=binary-encoding-1' "${swagger_asset_dir}/index.html"
  grep --fixed-strings --quiet 'swagger-ui-standalone-preset.js?v=binary-encoding-1' "${swagger_asset_dir}/index.html"
else
  smoke_status=""
  for attempt in 1 2 3 4 5; do
    smoke_status="$(curl --silent --output /dev/null --write-out '%{http_code}' \
      "${api_base_url}/api/sessions/current-week" || true)"
    if [ "${smoke_status}" = "401" ]; then
      break
    fi
    sleep 5
  done
  test "${smoke_status}" = "401"
  for docs_path in /v3/api-docs /v3/api-docs.yaml /swagger-ui.html /swagger-ui/index.html; do
    status="$(curl --silent --output /dev/null --write-out '%{http_code}' "${api_base_url}${docs_path}" || true)"
    case "${status}" in
      401|403|404) ;;
      *) echo 'Expected documentation to be unavailable to an unauthenticated request.' >&2; exit 1 ;;
    esac
  done
fi

verify_allowed_preflight() {
  local url="$1"
  local origin="$2"
  local method="$3"
  local requested_headers="$4"
  local require_credentials="$5"
  local status

  status="$(curl --silent --output /dev/null --dump-header "${headers_file}" --write-out '%{http_code}' \
    --request OPTIONS \
    --header "Origin: ${origin}" \
    --header "Access-Control-Request-Method: ${method}" \
    --header "Access-Control-Request-Headers: ${requested_headers}" \
    "${url}" || true)"

  test "${status}" = "200"
  grep --fixed-strings --ignore-case --quiet "access-control-allow-origin: ${origin}" "${headers_file}"
  grep --fixed-strings --ignore-case --quiet "access-control-allow-methods:" "${headers_file}"
  grep --fixed-strings --ignore-case --quiet "access-control-allow-headers:" "${headers_file}"
  if [ "${require_credentials}" = "true" ]; then
    grep --fixed-strings --ignore-case --quiet "access-control-allow-credentials: true" "${headers_file}"
  fi
}

verify_rejected_preflight() {
  local url="$1"
  local origin="$2"
  local method="$3"
  local requested_headers="$4"
  local status

  status="$(curl --silent --output /dev/null --dump-header "${headers_file}" --write-out '%{http_code}' \
    --request OPTIONS \
    --header "Origin: ${origin}" \
    --header "Access-Control-Request-Method: ${method}" \
    --header "Access-Control-Request-Headers: ${requested_headers}" \
    "${url}" || true)"

  test "${status}" != "200"
  if grep --ignore-case --quiet '^access-control-allow-origin:' "${headers_file}"; then
    return 1
  fi
}

IFS=',' read -r -a allowed_origins <<< "${CORS_ALLOWED_ORIGINS}"
for origin in "${allowed_origins[@]}"; do
  verify_allowed_preflight \
    "${api_base_url}/api/sessions/current-week" \
    "${origin}" \
    GET \
    "authorization,content-type" \
    true
  verify_allowed_preflight \
    "${s3_probe_url}" \
    "${origin}" \
    PUT \
    "content-type,x-amz-checksum-sha256,if-none-match" \
    false
done

blocked_origin="http://localhost:3005"
verify_rejected_preflight \
  "${api_base_url}/api/sessions/current-week" \
  "${blocked_origin}" \
  GET \
  "authorization,content-type"
verify_rejected_preflight \
  "${s3_probe_url}" \
  "${blocked_origin}" \
  PUT \
  "content-type,x-amz-checksum-sha256,if-none-match"

echo "API documentation policy and browser API/S3 CORS verification passed for ${#allowed_origins[@]} exact origin(s)."
