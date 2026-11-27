import hashlib
import importlib.util
import os
import stat
import subprocess
import unittest
from unittest.mock import patch
from pathlib import Path


MODULE_PATH = Path(__file__).with_name("sync_apple_signing_key.py")
spec = importlib.util.spec_from_file_location("sync_apple_signing_key", MODULE_PATH)
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)

ARN = "arn:aws:secretsmanager:ap-northeast-2:000000000000:secret:yappplus-dev-apple-private-key-Ab1234"


def generated_key(curve="P-256"):
    return subprocess.run(
        ["openssl", "genpkey", "-algorithm", "EC", "-pkeyopt", f"ec_paramgen_curve:{curve}"],
        check=True, capture_output=True, text=True,
    ).stdout


def environment(key):
    return {
        "STACK_NAME": "yappplus-dev",
        "GITHUB_REF": "refs/heads/dev",
        "AWS_REGION": "ap-northeast-2",
        "APPLE_PRIVATE_KEY_SECRET_ARN": ARN,
        "APPLE_PRIVATE_KEY_P8": key,
    }


class FakeAws:
    def __init__(self):
        self.versions = {}
        self.calls = []
        self.name = module.SECRET_NAME
        self.arn = ARN
        self.tags = {"Project": "yappplus", "Environment": "dev"}
        self.fail_action = None
        self.private_path = None
        self.private_modes = None

    def call(self, *args):
        action = args[0]
        self.calls.append(args)
        if action == self.fail_action:
            raise module.SyncError("AWS_COMMAND_FAILED")
        if action == "describe-secret":
            return {
                "ARN": self.arn,
                "Name": self.name,
                "Tags": [{"Key": key, "Value": value} for key, value in self.tags.items()],
                "VersionIdsToStages": self.versions.copy(),
            }
        if action == "put-secret-value":
            token = args[args.index("--client-request-token") + 1]
            self.private_path = args[args.index("--secret-string") + 1].removeprefix("file://")
            path = Path(self.private_path)
            self.private_modes = (stat.S_IMODE(path.stat().st_mode), stat.S_IMODE(path.parent.stat().st_mode))
            self.versions = {version: ["AWSPREVIOUS"] if "AWSCURRENT" in stages else stages
                             for version, stages in self.versions.items()}
            self.versions[token] = ["AWSCURRENT"]
            return {"VersionId": token}
        if action == "update-secret-version-stage":
            desired = args[args.index("--move-to-version-id") + 1]
            if "--remove-from-version-id" in args:
                previous = args[args.index("--remove-from-version-id") + 1]
                self.versions[previous] = ["AWSPREVIOUS"]
            self.versions[desired] = ["AWSCURRENT"]
            return {}
        raise AssertionError("unexpected fake AWS action")


class AppleSigningKeySyncTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.first = generated_key()
        cls.second = generated_key()

    def test_new_key_and_repeat_are_idempotent(self):
        aws = FakeAws()
        self.assertEqual(module.sync(environment(self.first), aws), "published")
        self.assertEqual(module.sync(environment(self.first), aws), "unchanged")
        self.assertEqual([call[0] for call in aws.calls].count("put-secret-value"), 1)
        self.assertFalse(Path(aws.private_path).exists())
        self.assertEqual(aws.private_modes, (0o600, 0o700))
        token = hashlib.sha256(module._source_key(self.first)).hexdigest()
        self.assertEqual(aws.versions[token], ["AWSCURRENT"])

    def test_prod_publish_and_repeat_are_isolated_and_idempotent(self):
        env = environment(self.first) | {"STACK_NAME": "yappplus-prod", "GITHUB_REF": "refs/heads/main",
                                         "APPLE_PRIVATE_KEY_SECRET_ARN": ARN.replace("-dev-", "-prod-")}
        aws = FakeAws()
        aws.name = "yappplus-prod-apple-private-key"
        aws.arn = env["APPLE_PRIVATE_KEY_SECRET_ARN"]
        aws.tags["Environment"] = "prod"
        self.assertEqual(module.sync(env, aws), "published")
        self.assertEqual(module.sync(env, aws), "unchanged")
        self.assertEqual(aws.private_modes, (0o600, 0o700))
        self.assertFalse(Path(aws.private_path).exists())
        with self.assertRaises(module.SyncError):
            module.sync(env | {"APPLE_PRIVATE_KEY_SECRET_ARN": ARN}, aws)

    def test_new_key_then_rollback_promotes_old_version(self):
        aws = FakeAws()
        module.sync(environment(self.first), aws)
        module.sync(environment(self.second), aws)
        self.assertEqual(module.sync(environment(self.first), aws), "promoted")
        self.assertEqual([call[0] for call in aws.calls].count("put-secret-value"), 2)
        promotion = [call for call in aws.calls if call[0] == "update-secret-version-stage"]
        self.assertEqual(len(promotion), 1)
        self.assertIn("--remove-from-version-id", promotion[0])

    def test_invalid_context_target_tags_or_key_reject_without_write(self):
        for change in (
            {"STACK_NAME": "yappplus-prod"},
            {"GITHUB_REF": "refs/heads/main"},
            {"AWS_REGION": "us-east-1"},
            {"APPLE_PRIVATE_KEY_SECRET_ARN": ARN.replace("yappplus-dev", "yappplus-prod")},
            {"APPLE_PRIVATE_KEY_P8": ""},
            {"APPLE_PRIVATE_KEY_P8": generated_key("P-384")},
        ):
            with self.subTest(change=list(change)):
                aws = FakeAws()
                env = environment(self.first) | change
                with self.assertRaises(module.SyncError):
                    module.sync(env, aws)
                self.assertFalse(any(call[0] in ("put-secret-value", "update-secret-version-stage") for call in aws.calls))
        aws = FakeAws()
        aws.tags["Environment"] = "prod"
        with self.assertRaises(module.SyncError):
            module.sync(environment(self.first), aws)
        self.assertFalse(any(call[0] == "put-secret-value" for call in aws.calls))

    def test_aws_failure_does_not_leave_private_file(self):
        aws = FakeAws()
        aws.fail_action = "put-secret-value"
        original = aws.call

        def failing_call(*args):
            if args[0] == "put-secret-value":
                aws.private_path = args[args.index("--secret-string") + 1].removeprefix("file://")
            return original(*args)

        aws.call = failing_call
        with self.assertRaisesRegex(module.SyncError, "AWS_COMMAND_FAILED"):
            module.sync(environment(self.first), aws)
        self.assertFalse(Path(aws.private_path).exists())

    def test_cli_failure_does_not_surface_provider_output(self):
        failure = subprocess.CompletedProcess(
            args=["aws"], returncode=1, stdout="private-response", stderr="private-error",
        )
        with patch.object(module.subprocess, "run", return_value=failure):
            with self.assertRaisesRegex(module.SyncError, "^AWS_COMMAND_FAILED$") as error:
                module.AwsCli().call("describe-secret", "--secret-id", ARN)
        self.assertNotIn("private", str(error.exception))

    def test_child_processes_do_not_inherit_source_key(self):
        success = subprocess.CompletedProcess(args=["openssl"], returncode=0, stdout="ASN1 OID: prime256v1", stderr="")
        with patch.dict(os.environ, {"APPLE_PRIVATE_KEY_P8": self.first}):
            with patch.object(module.subprocess, "run", return_value=success) as run:
                module._validate_private_key(Path("unused-test-key"))
                self.assertNotIn("APPLE_PRIVATE_KEY_P8", run.call_args.kwargs["env"])
            success.stdout = "{}"
            with patch.object(module.subprocess, "run", return_value=success) as run:
                module.AwsCli().call("describe-secret", "--secret-id", ARN)
                self.assertNotIn("APPLE_PRIVATE_KEY_P8", run.call_args.kwargs["env"])


if __name__ == "__main__":
    unittest.main()
