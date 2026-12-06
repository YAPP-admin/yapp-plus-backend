import importlib.util
import json
import os
import subprocess
import unittest
from pathlib import Path
from unittest.mock import patch


HERE = Path(__file__).parent


def load(name):
    spec = importlib.util.spec_from_file_location(name, HERE / f"{name}.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


validate_module = load("validate_notification_deploy")
verify_module = load("verify_notification_firebase")
ROLE = "arn:aws:iam::000000000000:role/yappplus-dev-deploy"
FIREBASE = "arn:aws:secretsmanager:ap-northeast-2:000000000000:secret:yappplus-dev-notification-firebase-Ab1234"
HMAC = "arn:aws:secretsmanager:ap-northeast-2:000000000000:secret:yappplus-dev-notification-hmac-Ab1234"
ALLOWLIST = "arn:aws:secretsmanager:ap-northeast-2:000000000000:secret:yappplus-dev-notification-allowlist-Ab1234"
KMS = "arn:aws:kms:ap-northeast-2:000000000000:key/00000000-0000-0000-0000-000000000000"


def configuration(**overrides):
    return {
        "GITHUB_REF": "refs/heads/dev", "STACK_NAME": "yappplus-dev", "AWS_REGION": "ap-northeast-2",
        "AWS_DEPLOY_ROLE_ARN": ROLE, "ENABLE_NOTIFICATION_SEND": "true",
        "NOTIFICATION_DEV_ALLOW_ALL_RECIPIENTS": "true",
        "NOTIFICATION_EXPECTED_FIREBASE_PROJECT_ID": "example-dev-project",
        "NOTIFICATION_KMS_KEY_ARN": KMS, "NOTIFICATION_HMAC_SECRET_ARN": HMAC,
        "NOTIFICATION_FIREBASE_SECRET_ARN": FIREBASE, "NOTIFICATION_DEV_ALLOWLIST_SECRET_ARN": "",
    } | overrides


def service_account(key, project="example-dev-project"):
    return json.dumps({
        "type": "service_account", "project_id": project,
        "client_email": f"firebase-adminsdk@example-{ 'dev' if project == 'example-dev-project' else 'prod' }-project.iam.gserviceaccount.com",
        "private_key_id": "examplekeyid123456", "private_key": key,
        "token_uri": "https://oauth2.googleapis.com/token",
    }, sort_keys=True, separators=(",", ":"))


class FakeAws:
    def __init__(self, value, environment="dev"):
        self.value = value
        self.environment = environment
        self.calls = []

    def call(self, *args):
        self.calls.append(args[0])
        if args[0] == "describe-secret":
            return {
                "ARN": FIREBASE,
                "Name": "yappplus-dev-notification-firebase",
                "Tags": [{"Key": "Project", "Value": "yappplus"},
                         {"Key": "Environment", "Value": self.environment}],
                "VersionIdsToStages": {"version-1": ["AWSCURRENT"]} if self.value else {},
            }
        if args[0] == "get-secret-value":
            return {"SecretString": self.value}
        raise AssertionError("read-only verifier attempted a write")


class NotificationDeploymentTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.rsa = subprocess.run(["openssl", "genpkey", "-algorithm", "RSA", "-pkeyopt", "rsa_keygen_bits:2048"],
                                 check=True, capture_output=True, text=True).stdout
        cls.ec = subprocess.run(["openssl", "genpkey", "-algorithm", "EC", "-pkeyopt", "ec_paramgen_curve:P-256"],
                                check=True, capture_output=True, text=True).stdout

    def test_active_dev_all_recipients_requires_complete_same_environment_references(self):
        validate_module.validate(configuration())
        for change in (
            {"NOTIFICATION_KMS_KEY_ARN": ""}, {"NOTIFICATION_HMAC_SECRET_ARN": ""},
            {"NOTIFICATION_FIREBASE_SECRET_ARN": ""}, {"NOTIFICATION_EXPECTED_FIREBASE_PROJECT_ID": ""},
            {"NOTIFICATION_FIREBASE_SECRET_ARN": FIREBASE.replace("yappplus-dev", "yappplus-prod")},
            {"NOTIFICATION_HMAC_SECRET_ARN": HMAC.replace("000000000000", "111111111111")},
            {"NOTIFICATION_HMAC_SECRET_ARN": FIREBASE},
            {"NOTIFICATION_DEV_ALLOW_ALL_RECIPIENTS": "false", "NOTIFICATION_DEV_ALLOWLIST_SECRET_ARN": HMAC},
            {"AWS_REGION": "us-east-1"}, {"NOTIFICATION_DEV_ALLOW_ALL_RECIPIENTS": "invalid"},
            {"NOTIFICATION_DEV_ALLOWLIST_SECRET_ARN": ALLOWLIST},
        ):
            with self.subTest(change=list(change)):
                with self.assertRaises(validate_module.ValidationError):
                    validate_module.validate(configuration(**change))

    def test_default_dev_mode_requires_allowlist_and_prod_needs_prod_references(self):
        with self.assertRaises(validate_module.ValidationError):
            validate_module.validate(configuration(NOTIFICATION_DEV_ALLOW_ALL_RECIPIENTS="false"))
        validate_module.validate(configuration(
            NOTIFICATION_DEV_ALLOW_ALL_RECIPIENTS="false",
            NOTIFICATION_DEV_ALLOWLIST_SECRET_ARN=ALLOWLIST,
        ))
        prod = configuration(GITHUB_REF="refs/heads/main", STACK_NAME="yappplus-prod",
                             AWS_DEPLOY_ROLE_ARN=ROLE.replace("dev", "prod"),
                             ENABLE_NOTIFICATION_SEND="false", NOTIFICATION_DEV_ALLOW_ALL_RECIPIENTS="false",
                             NOTIFICATION_KMS_KEY_ARN="", NOTIFICATION_HMAC_SECRET_ARN="",
                             NOTIFICATION_FIREBASE_SECRET_ARN="")
        validate_module.validate(prod)
        with self.assertRaises(validate_module.ValidationError):
            validate_module.validate(prod | {"ENABLE_NOTIFICATION_SEND": "true"})
        with self.assertRaises(validate_module.ValidationError):
            validate_module.validate(prod | {"NOTIFICATION_DEV_ALLOW_ALL_RECIPIENTS": "true"})

    def test_active_prod_uses_prod_project_without_dev_recipient_gate(self):
        prod = configuration(GITHUB_REF="refs/heads/main", STACK_NAME="yappplus-prod",
                             AWS_DEPLOY_ROLE_ARN=ROLE.replace("dev", "prod"),
                             NOTIFICATION_DEV_ALLOW_ALL_RECIPIENTS="false",
                             NOTIFICATION_EXPECTED_FIREBASE_PROJECT_ID="yappplus-prod",
                             NOTIFICATION_HMAC_SECRET_ARN=HMAC.replace("-dev-", "-prod-"),
                             NOTIFICATION_FIREBASE_SECRET_ARN=FIREBASE.replace("-dev-", "-prod-"))
        validate_module.validate(prod)
        for change in [{"NOTIFICATION_EXPECTED_FIREBASE_PROJECT_ID": "yappplus-dev"},
                       {"NOTIFICATION_DEV_ALLOWLIST_SECRET_ARN": ALLOWLIST},
                       {"NOTIFICATION_FIREBASE_SECRET_ARN": FIREBASE}]:
            with self.assertRaises(validate_module.ValidationError):
                validate_module.validate(prod | change)

    def test_existing_prod_firebase_is_read_only_and_custom_kms_is_rejected(self):
        source = service_account(self.rsa, "example-prod-project")
        arn = FIREBASE.replace("-dev-", "-prod-")
        env = configuration(NOTIFICATION_ENVIRONMENT="prod", STACK_NAME="yappplus-prod",
                            GITHUB_REF="refs/heads/main", NOTIFICATION_EXPECTED_FIREBASE_PROJECT_ID="example-prod-project",
                            NOTIFICATION_FIREBASE_SECRET_ARN=arn, NOTIFICATION_FIREBASE_SERVICE_ACCOUNT_JSON=source)
        class ProdAws(FakeAws):
            cmk = None
            def call(self, *args):
                result = super().call(*args)
                if args[0] == "describe-secret":
                    result.update(ARN=arn, Name="yappplus-prod-notification-firebase")
                    if self.cmk: result["KmsKeyId"] = self.cmk
                return result
        aws = ProdAws(source, "prod")
        self.assertEqual(verify_module.sync(env, aws), "verified")
        self.assertEqual(aws.calls, ["describe-secret", "get-secret-value"])
        aws.cmk = "different-customer-key"
        with self.assertRaisesRegex(verify_module.SyncError, "UNSUPPORTED_PRODUCTION_FIREBASE_SECRET_KMS"):
            verify_module.sync(env, aws)

    def test_existing_firebase_secret_must_match_without_any_write(self):
        source = service_account(self.rsa)
        aws = FakeAws(source)
        result = verify_module.sync(configuration(NOTIFICATION_ENVIRONMENT="dev",
                                                   NOTIFICATION_FIREBASE_SERVICE_ACCOUNT_JSON=source), aws)
        self.assertEqual(result, "verified")
        self.assertEqual(aws.calls, ["describe-secret", "get-secret-value"])

    def test_wrong_project_tags_key_or_existing_value_rejects(self):
        source = service_account(self.rsa)
        cases = (
            (configuration(NOTIFICATION_ENVIRONMENT="dev", NOTIFICATION_FIREBASE_SERVICE_ACCOUNT_JSON=source), FakeAws(None)),
            (configuration(NOTIFICATION_ENVIRONMENT="dev", NOTIFICATION_FIREBASE_SERVICE_ACCOUNT_JSON=source), FakeAws(source, "prod")),
            (configuration(NOTIFICATION_ENVIRONMENT="dev", NOTIFICATION_FIREBASE_SERVICE_ACCOUNT_JSON=source), FakeAws(service_account(self.rsa, "example-prod-project"))),
            (configuration(NOTIFICATION_ENVIRONMENT="dev", NOTIFICATION_EXPECTED_FIREBASE_PROJECT_ID="example-prod-project",
                           NOTIFICATION_FIREBASE_SERVICE_ACCOUNT_JSON=source), FakeAws(source)),
            (configuration(NOTIFICATION_ENVIRONMENT="prod", NOTIFICATION_FIREBASE_SERVICE_ACCOUNT_JSON=source), FakeAws(source)),
            (configuration(NOTIFICATION_ENVIRONMENT="dev", GITHUB_REF="refs/heads/main",
                           NOTIFICATION_FIREBASE_SERVICE_ACCOUNT_JSON=source), FakeAws(source)),
            (configuration(NOTIFICATION_ENVIRONMENT="dev", NOTIFICATION_FIREBASE_SECRET_ARN=FIREBASE.replace("yappplus-dev", "yappplus-prod"),
                           NOTIFICATION_FIREBASE_SERVICE_ACCOUNT_JSON=source), FakeAws(source)),
            (configuration(NOTIFICATION_ENVIRONMENT="dev", NOTIFICATION_FIREBASE_SERVICE_ACCOUNT_JSON=service_account(self.ec)), FakeAws(source)),
            (configuration(NOTIFICATION_ENVIRONMENT="dev", NOTIFICATION_FIREBASE_SERVICE_ACCOUNT_JSON=service_account(self.rsa) + "x"), FakeAws(source)),
        )
        for env, aws in cases:
            with self.subTest(case=len(aws.calls), environment=env["NOTIFICATION_ENVIRONMENT"]):
                with self.assertRaises(verify_module.SyncError):
                    verify_module.sync(env, aws)
                self.assertFalse(any(action.startswith(("put", "update", "create")) for action in aws.calls))

    def test_aws_cli_failure_never_surfaces_secret_or_child_environment(self):
        failure = subprocess.CompletedProcess(["aws"], 1, stdout="private-response", stderr="private-error")
        with patch.dict(os.environ, {"NOTIFICATION_FIREBASE_SERVICE_ACCOUNT_JSON": "private-json"}):
            with patch.object(verify_module.subprocess, "run", return_value=failure) as run:
                with self.assertRaisesRegex(verify_module.SyncError, "^AWS_COMMAND_FAILED$"):
                    verify_module.AwsCli().call("describe-secret", "--secret-id", FIREBASE)
                self.assertNotIn("NOTIFICATION_FIREBASE_SERVICE_ACCOUNT_JSON", run.call_args.kwargs["env"])

    def test_workflow_verifies_dev_secret_after_artifact_and_before_stack(self):
        workflow = (HERE.parent.parent / ".github/workflows/deploy.yml").read_text()
        dev = workflow.split("  deploy-dev:\n", 1)[1].split("\n  deploy-prod:", 1)[0]
        prod = workflow.split("  deploy-prod:\n", 1)[1]
        self.assertLess(dev.index("- name: Reverify the exact artifact version"),
                        dev.index("- name: Verify dev Firebase runtime Secret"))
        self.assertLess(dev.index("- name: Verify dev Firebase runtime Secret"),
                        dev.index("- name: Deploy the dev stack"))
        self.assertIn("if: ${{ env.ENABLE_NOTIFICATION_SEND == 'true' }}", dev)
        self.assertIn("NOTIFICATION_FIREBASE_SERVICE_ACCOUNT_JSON: ${{ secrets.NOTIFICATION_FIREBASE_SERVICE_ACCOUNT_JSON }}", dev)
        self.assertIn("NOTIFICATION_FIREBASE_SERVICE_ACCOUNT_JSON: ${{ secrets.NOTIFICATION_FIREBASE_SERVICE_ACCOUNT_JSON }}", prod)
        self.assertIn("NOTIFICATION_ENVIRONMENT: prod", prod)
        self.assertLess(prod.index("Verify production Firebase runtime Secret"), prod.index("Deploy the production stack"))
        self.assertNotIn("Verify dev Firebase runtime Secret", prod)
        self.assertIn("python3 scripts/aws/validate_notification_deploy.py", dev)
        self.assertIn("python3 scripts/aws/validate_production_deploy.py", prod)
        for job in (dev, prod):
            for parameter in ("EnableNotificationSend", "NotificationKmsKeyArn", "NotificationHmacSecretArn",
                              "NotificationPreviousHmacSecretArn", "NotificationFirebaseSecretArn",
                              "NotificationDevAllowlistSecretArn", "NotificationDevAllowAllRecipients",
                              "NotificationExpectedFirebaseProjectId"):
                self.assertEqual(job.count(parameter + '="${'), 1)

    def test_template_passes_recipient_gate_to_both_lambdas(self):
        template = (HERE.parent.parent / "infrastructure/aws/template.yaml").read_text()
        self.assertEqual(template.count("NOTIFICATION_DEV_ALLOW_ALL_RECIPIENTS: !Ref NotificationDevAllowAllRecipients"), 2)
        self.assertIn("NotificationDevRecipientGate:", template)
        self.assertIn("NotificationProdRecipientIsolation:", template)

    def test_paused_delivery_keeps_queue_logs_and_schedule(self):
        template = (HERE.parent.parent / "infrastructure/aws/template.yaml").read_text()
        schedule = template.split("  NotificationDispatchSchedule:\n", 1)[1].split("\n\n", 1)[0]
        self.assertIn("State: !If [NotificationDeliveryActive, ENABLED, DISABLED]", schedule)
        self.assertEqual(template.count('NOTIFICATION_SEND_ENABLED: !If [NotificationDeliveryActive, "true", "false"]'), 2)
        for name in ("NotificationDispatchDeadLetterQueue", "NotificationDispatchLogGroup", "NotificationDispatchSchedule"):
            section = template.split(f"  {name}:\n", 1)[1].split("\n\n", 1)[0]
            self.assertIn("Condition: NotificationSendEnabled", section)

    def test_template_restricts_switched_notification_targets(self):
        template = (HERE.parent.parent / "infrastructure/aws/template.yaml").read_text()
        switched_dev = template.split("  SwitchedDevelopmentConfiguration:\n", 1)[1].split(
            "  WorkersOriginsRequireSwitchedDevelopment:", 1
        )[0]
        self.assertNotIn('!Equals [!Ref NotificationDevAllowAllRecipients, "false"]', switched_dev)
        production = template.split("  NotificationProdRecipientIsolation:\n", 1)[1].split("\nConditions:", 1)[0]
        self.assertIn(
            "- !Equals [!Ref Environment, dev]\n"
            "            - !Equals [!Ref DeploymentEnvironment, prod]\n"
            "            - !Equals [!Ref NotificationExpectedFirebaseProjectId, yappplus-dev]",
            production,
        )
        self.assertIn(
            "- !Equals [!Ref Environment, prod]\n"
            "            - !Equals [!Ref NotificationExpectedFirebaseProjectId, yappplus-prod]",
            production,
        )


if __name__ == "__main__":
    unittest.main()
