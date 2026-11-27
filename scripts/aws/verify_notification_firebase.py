#!/usr/bin/env python3
"""Read-only verification of an approved Firebase runtime Secret before deploy."""

import json
import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path


class SyncError(Exception):
    """An intentionally sanitized operator-facing failure."""


def _child_env():
    child = os.environ.copy()
    child.pop("NOTIFICATION_FIREBASE_SERVICE_ACCOUNT_JSON", None)
    return child


class AwsCli:
    def call(self, *args):
        try:
            result = subprocess.run(
                ["aws", "secretsmanager", *args, "--output", "json"],
                capture_output=True, text=True, check=False, timeout=30,
                env=_child_env(),
            )
            if result.returncode:
                raise SyncError("AWS_COMMAND_FAILED")
            return json.loads(result.stdout)
        except (OSError, subprocess.TimeoutExpired, ValueError):
            raise SyncError("AWS_COMMAND_FAILED") from None


def _unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise SyncError("INVALID_SERVICE_ACCOUNT")
        result[key] = value
    return result


def _service_account(value, expected_project):
    if not value or not value.strip():
        raise SyncError("MISSING_SERVICE_ACCOUNT")
    try:
        data = json.loads(value, object_pairs_hook=_unique_object)
    except (ValueError, TypeError):
        raise SyncError("INVALID_SERVICE_ACCOUNT") from None
    if not isinstance(data, dict) or data.get("type") != "service_account":
        raise SyncError("INVALID_SERVICE_ACCOUNT")
    if data.get("project_id") != expected_project:
        raise SyncError("FIREBASE_PROJECT_MISMATCH")
    email = data.get("client_email")
    if not isinstance(email, str) or not re.fullmatch(
        rf"[A-Za-z0-9._-]+@{re.escape(expected_project)}\.iam\.gserviceaccount\.com", email
    ):
        raise SyncError("INVALID_SERVICE_ACCOUNT")
    if not isinstance(data.get("private_key_id"), str) or not re.fullmatch(
        r"[A-Za-z0-9_-]{10,128}", data["private_key_id"]
    ):
        raise SyncError("INVALID_SERVICE_ACCOUNT")
    private_key = data.get("private_key")
    if not isinstance(private_key, str) or not private_key.startswith("-----BEGIN PRIVATE KEY-----\n"):
        raise SyncError("INVALID_SERVICE_ACCOUNT")
    if data.get("token_uri") != "https://oauth2.googleapis.com/token":
        raise SyncError("INVALID_SERVICE_ACCOUNT")
    canonical = json.dumps(data, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
    try:
        return canonical, private_key.encode("ascii")
    except UnicodeEncodeError:
        raise SyncError("INVALID_SERVICE_ACCOUNT") from None


def _validate_rsa_key(path):
    try:
        result = subprocess.run(
            ["openssl", "rsa", "-in", str(path), "-check", "-noout"],
            capture_output=True, text=True, check=False, timeout=10, env=_child_env(),
        )
        detail = subprocess.run(
            ["openssl", "pkey", "-in", str(path), "-noout", "-text_pub"],
            capture_output=True, text=True, check=False, timeout=10, env=_child_env(),
        )
    except (OSError, subprocess.TimeoutExpired):
        raise SyncError("INVALID_RSA_KEY") from None
    bits = re.search(r"Public-Key: \((\d+) bit", detail.stdout)
    if result.returncode or detail.returncode or not bits or int(bits.group(1)) < 2048:
        raise SyncError("INVALID_RSA_KEY")


def _context(env):
    environment = env.get("NOTIFICATION_ENVIRONMENT", "")
    if environment not in ("dev", "prod") or env.get("STACK_NAME") != f"yappplus-{environment}":
        raise SyncError("INVALID_ENVIRONMENT_CONTEXT")
    expected_ref = "refs/heads/dev" if environment == "dev" else "refs/heads/main"
    if env.get("GITHUB_REF") and env["GITHUB_REF"] != expected_ref:
        raise SyncError("INVALID_ENVIRONMENT_CONTEXT")
    region = env.get("AWS_REGION", "")
    project = env.get("NOTIFICATION_EXPECTED_FIREBASE_PROJECT_ID", "")
    arn = env.get("NOTIFICATION_FIREBASE_SECRET_ARN", "")
    pattern = (r"arn:(aws|aws-us-gov|aws-cn):secretsmanager:([a-z0-9-]+):([0-9]{12}):"
               rf"secret:yappplus-{environment}-notification-firebase-[A-Za-z0-9]{{6}}")
    match = re.fullmatch(pattern, arn)
    if not match or match.group(2) != region or not project or not re.fullmatch(
        r"[a-z][a-z0-9-]{4,61}[a-z0-9]", project
    ):
        raise SyncError("INVALID_SECRET_TARGET")
    return environment, region, project, arn


def _describe(aws, environment, region, arn):
    data = aws.call("describe-secret", "--secret-id", arn, "--region", region)
    if not isinstance(data, dict) or data.get("ARN") != arn or data.get("Name") != f"yappplus-{environment}-notification-firebase":
        raise SyncError("INVALID_SECRET_TARGET")
    tags = {tag.get("Key"): tag.get("Value") for tag in data.get("Tags", []) if isinstance(tag, dict)}
    if tags.get("Project") != "yappplus" or tags.get("Environment") != environment:
        raise SyncError("INVALID_SECRET_TARGET")
    # This activation supports the AWS managed Secrets Manager key only in prod.
    # A customer-managed key needs a separately reviewed decrypt/key-policy path.
    if environment == "prod" and data.get("KmsKeyId"):
        raise SyncError("UNSUPPORTED_PRODUCTION_FIREBASE_SECRET_KMS")
    versions = data.get("VersionIdsToStages", {})
    if not isinstance(versions, dict):
        raise SyncError("INVALID_SECRET_METADATA")
    current = [version for version, stages in versions.items() if isinstance(stages, list) and "AWSCURRENT" in stages]
    if len(current) > 1:
        raise SyncError("INVALID_SECRET_METADATA")
    return current[0] if current else None


def sync(env, aws=None):
    environment, region, project, arn = _context(env)
    canonical, key = _service_account(env.get("NOTIFICATION_FIREBASE_SERVICE_ACCOUNT_JSON"), project)
    aws = aws or AwsCli()
    with tempfile.TemporaryDirectory(prefix="firebase-secret-sync-") as temp_dir:
        directory = Path(temp_dir)
        directory.chmod(0o700)
        key_path = directory / "key.pem"
        descriptor = os.open(key_path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(descriptor, "wb") as output:
            output.write(key)
        _validate_rsa_key(key_path)
        current = _describe(aws, environment, region, arn)
        if not current:
            raise SyncError("MISSING_CURRENT_SECRET")
        existing = aws.call("get-secret-value", "--secret-id", arn, "--version-stage", "AWSCURRENT", "--region", region)
        if not isinstance(existing, dict) or not isinstance(existing.get("SecretString"), str):
            raise SyncError("INVALID_EXISTING_SECRET")
        try:
            prior, _ = _service_account(existing["SecretString"], project)
        except SyncError:
            raise SyncError("INVALID_EXISTING_SECRET") from None
        if prior != canonical:
            raise SyncError("EXISTING_SECRET_MISMATCH")
        return "verified"


def main():
    try:
        sync(os.environ)
    except SyncError as exc:
        print(f"Firebase Secret verification rejected ({exc})", file=sys.stderr)
        return 1
    except Exception:
        print("Firebase Secret verification rejected (UNEXPECTED_FAILURE)", file=sys.stderr)
        return 1
    print("Firebase Secret verification complete")
    return 0


if __name__ == "__main__":
    sys.exit(main())
