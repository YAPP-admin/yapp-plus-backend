#!/usr/bin/env python3
"""Copy the approved Environment Apple signing key into its matching runtime Secret."""

import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path


SECRET_NAME = "yappplus-dev-apple-private-key"
SECRET_ARN = re.compile(
    r"^arn:(?:aws|aws-us-gov|aws-cn):secretsmanager:([a-z0-9-]+):[0-9]{12}:"
    r"secret:yappplus-(dev|prod)-apple-private-key-[A-Za-z0-9]{6}$"
)


class SyncError(Exception):
    """An intentionally sanitized operator-facing failure."""


def _child_env():
    child = os.environ.copy()
    child.pop("APPLE_PRIVATE_KEY_P8", None)
    return child


class AwsCli:
    def call(self, *args):
        try:
            result = subprocess.run(
                ["aws", "secretsmanager", *args, "--output", "json"],
                capture_output=True,
                text=True,
                check=False,
                timeout=30,
                env=_child_env(),
            )
            if result.returncode:
                raise SyncError("AWS_COMMAND_FAILED")
            return json.loads(result.stdout)
        except (OSError, subprocess.TimeoutExpired, ValueError):
            raise SyncError("AWS_COMMAND_FAILED") from None


def _source_key(value):
    if not value or not value.strip():
        raise SyncError("MISSING_SOURCE_KEY")
    normalized = value.replace("\r\n", "\n").replace("\r", "\n").strip() + "\n"
    if not re.fullmatch(
        r"-----BEGIN PRIVATE KEY-----\n(?:[A-Za-z0-9+/=]+\n)+-----END PRIVATE KEY-----\n",
        normalized,
    ):
        raise SyncError("INVALID_SOURCE_KEY")
    return normalized.encode("ascii")


def _validate_private_key(path):
    try:
        result = subprocess.run(
            ["openssl", "pkey", "-in", str(path), "-noout", "-text_pub", "-passin", "pass:"],
            capture_output=True,
            text=True,
            check=False,
            timeout=10,
            env=_child_env(),
        )
    except (OSError, subprocess.TimeoutExpired):
        raise SyncError("INVALID_SOURCE_KEY") from None
    if result.returncode or "ASN1 OID: prime256v1" not in result.stdout:
        raise SyncError("INVALID_SOURCE_KEY")


def _context(env):
    targets = {("refs/heads/dev", "yappplus-dev"): "dev",
               ("refs/heads/main", "yappplus-prod"): "prod"}
    environment = targets.get((env.get("GITHUB_REF"), env.get("STACK_NAME")))
    if environment is None:
        raise SyncError("INVALID_ENVIRONMENT_CONTEXT")
    region = env.get("AWS_REGION", "")
    arn = env.get("APPLE_PRIVATE_KEY_SECRET_ARN", "")
    match = SECRET_ARN.fullmatch(arn)
    if not region or not match or match.group(1) != region or match.group(2) != environment:
        raise SyncError("INVALID_SECRET_TARGET")
    return arn, region


def _describe(aws, arn, region):
    data = aws.call("describe-secret", "--secret-id", arn, "--region", region)
    if not isinstance(data, dict) or data.get("ARN") != arn or data.get("Name") != arn.split(":secret:", 1)[1].rsplit("-", 1)[0]:
        raise SyncError("INVALID_SECRET_TARGET")
    tags = {tag.get("Key"): tag.get("Value") for tag in data.get("Tags", []) if isinstance(tag, dict)}
    if tags.get("Project") != "yappplus" or tags.get("Environment") != SECRET_ARN.fullmatch(arn).group(2):
        raise SyncError("INVALID_SECRET_TARGET")
    versions = data.get("VersionIdsToStages", {})
    if not isinstance(versions, dict):
        raise SyncError("INVALID_SECRET_METADATA")
    currents = [version for version, stages in versions.items() if "AWSCURRENT" in stages]
    if len(currents) > 1:
        raise SyncError("INVALID_SECRET_METADATA")
    return versions, currents[0] if currents else None


def sync(env, aws=None):
    arn, region = _context(env)
    key = _source_key(env.get("APPLE_PRIVATE_KEY_P8"))
    token = hashlib.sha256(key).hexdigest()
    aws = aws or AwsCli()
    with tempfile.TemporaryDirectory(prefix="apple-key-sync-") as temp_dir:
        directory = Path(temp_dir)
        directory.chmod(0o700)
        path = directory / "key.p8"
        descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(descriptor, "wb") as output:
            output.write(key)
        _validate_private_key(path)
        versions, current = _describe(aws, arn, region)
        if current == token:
            return "unchanged"
        if token in versions:
            args = [
                "update-secret-version-stage", "--secret-id", arn,
                "--version-stage", "AWSCURRENT", "--move-to-version-id", token,
            ]
            if current:
                args.extend(["--remove-from-version-id", current])
            aws.call(*args, "--region", region)
            outcome = "promoted"
        else:
            aws.call(
                "put-secret-value", "--secret-id", arn,
                "--client-request-token", token,
                "--secret-string", f"file://{path}", "--region", region,
            )
            outcome = "published"
        _, verified_current = _describe(aws, arn, region)
        if verified_current != token:
            raise SyncError("SECRET_VERSION_NOT_CURRENT")
        return outcome


def main():
    try:
        sync(os.environ)
    except SyncError as exc:
        print(f"Apple signing key sync failed ({exc})", file=sys.stderr)
        return 1
    except Exception:
        print("Apple signing key sync failed (UNEXPECTED_FAILURE)", file=sys.stderr)
        return 1
    print("Apple signing key sync complete")
    return 0


if __name__ == "__main__":
    sys.exit(main())
