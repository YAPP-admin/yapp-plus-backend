"""Verify a downloaded, version-pinned release artifact before operator deployment."""

import argparse
import base64
import hashlib
import re
from pathlib import Path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("zip", type=Path, help="ZIP downloaded from the specified S3 object version")
    parser.add_argument("--commit", required=True)
    parser.add_argument("--object-key", required=True)
    parser.add_argument("--object-version", required=True)
    parser.add_argument("--sha256", required=True)
    parser.add_argument("--lambda-code-sha256", required=True)
    release = parser.parse_args()

    if not re.fullmatch(r"[0-9a-f]{40}", release.commit) or not re.fullmatch(r"[0-9a-f]{64}", release.sha256):
        parser.error("The release commit and SHA-256 must be full lowercase hexadecimal values.")
    if release.object_version.strip().lower() in ("", "none", "null"):
        parser.error("The release must identify a specific versioned S3 object.")
    expected_key = f"artifacts/{release.commit}/{release.sha256}/yappplus-lambda.zip"
    if release.object_key != expected_key:
        parser.error("The S3 object key does not match the release commit and SHA-256.")

    digest = hashlib.sha256()
    try:
        with release.zip.open("rb") as artifact:
            for block in iter(lambda: artifact.read(1024 * 1024), b""):
                digest.update(block)
    except OSError:
        parser.exit(1, "Could not read the downloaded release artifact.\n")

    if digest.hexdigest() != release.sha256:
        parser.exit(1, "The downloaded file does not match the release SHA-256.\n")
    if base64.b64encode(digest.digest()).decode("ascii") != release.lambda_code_sha256:
        parser.exit(1, "The downloaded file does not match the Lambda code SHA-256.\n")

    print("Release artifact checksums match the release record.")


if __name__ == "__main__":
    main()
