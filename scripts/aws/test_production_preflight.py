import contextlib
import io
import unittest
from pathlib import Path
from unittest.mock import patch

import validate_production_deploy as module

ROOT = Path(__file__).resolve().parents[2]


class ProductionPreflightTest(unittest.TestCase):
    def setUp(self):
        self.env = {
            "GITHUB_REF": "refs/heads/main", "STACK_NAME": "yappplus-prod",
            "AWS_REGION": "ap-northeast-2", "ENABLE_PUBLIC_API": "true",
            "ARTIFACT_BUCKET": "test-artifacts",
            "AWS_DEPLOY_ROLE_ARN": "arn:aws:iam::123456789012:role/yappplus-prod-deploy",
            "AWS_CLOUDFORMATION_EXECUTION_ROLE_ARN": "arn:aws:iam::123456789012:role/yappplus-prod-cloudformation-execution",
            "LAMBDA_PERMISSIONS_BOUNDARY_ARN": "arn:aws:iam::123456789012:policy/yappplus-lambda-boundary",
            "DB_JDBC_URL": "jdbc:postgresql://example.test:6543/postgres?sslmode=require",
            "DB_USERNAME": "test-user", "DB_PASSWORD": "test-password",
            "GOOGLE_WEB_CLIENT_ID": "test-client", "GOOGLE_WEB_CLIENT_SECRET": "test-secret",
            "GOOGLE_REDIRECT_URI": "https://api.example.test/api/auth/oidc/google/callback",
            "WEB_APP_ORIGIN": "https://app.example.test",
            "CONFIGURED_CORS_ALLOWED_ORIGINS": module.PROD_ORIGINS,
            "NOTIFICATION_KMS_KEY_ARN": "arn:aws:kms:ap-northeast-2:123456789012:key/test-key",
        }

    def test_valid_disabled_features_and_snapstart_opt_in(self):
        module.validate(self.env)
        module.validate({**self.env, "ENABLE_API_SNAPSTART": "true"})

    def test_each_missing_required_setting_blocks_before_migration(self):
        for key in module.REQUIRED:
            with self.subTest(key=key), self.assertRaises(module.ValidationError):
                module.validate({**self.env, key: ""})

    def test_wrong_branch_stack_account_or_flag_is_rejected(self):
        for change in [
            {"GITHUB_REF": "refs/heads/dev"}, {"STACK_NAME": "yappplus-dev"},
            {"AWS_REGION": "us-east-1"}, {"ENABLE_API_SNAPSTART": "yes"},
            {"ENABLE_PUBLIC_API": "false"},
            {"AWS_CLOUDFORMATION_EXECUTION_ROLE_ARN": "arn:aws:iam::000000000000:role/yappplus-prod-cloudformation-execution"},
            {"NOTIFICATION_KMS_KEY_ARN": "arn:aws:kms:ap-northeast-2:000000000000:key/test-key"},
        ]:
            with self.subTest(change=list(change)), self.assertRaises(module.ValidationError):
                module.validate({**self.env, **change})

    def test_production_cors_accepts_both_domains_and_exactly_five_localhost_ports(self):
        module.validate({**self.env, "CONFIGURED_CORS_ALLOWED_ORIGINS": module.PROD_ORIGINS_WITH_LOCALHOST})

    def test_invalid_web_or_callback_or_cors_is_rejected(self):
        for change in [
            {"WEB_APP_ORIGIN": "http://localhost:3000"},
            {"WEB_APP_ORIGIN": "https://app.example.test/path"},
            {"WEB_APP_ORIGIN": "https://user:pass@app.example.test"},
            {"GOOGLE_REDIRECT_URI": "https://api.example.test/wrong"},
            {"CONFIGURED_CORS_ALLOWED_ORIGINS": "http://localhost:3000"},
            {"CONFIGURED_CORS_ALLOWED_ORIGINS": module.PROD_ORIGINS_WITH_LOCALHOST.replace(":3004", ":3005")},
            {"CONFIGURED_CORS_ALLOWED_ORIGINS": module.PROD_ORIGINS_WITH_LOCALHOST + ",*"},
        ]:
            with self.subTest(change=list(change)), self.assertRaises(module.ValidationError):
                module.validate({**self.env, **change})

    def test_apple_native_requires_lifecycle_and_keys_but_not_browser(self):
        with self.assertRaises(module.ValidationError):
            module.validate({**self.env, "ENABLE_APPLE_LOGIN": "true"})
        apple = {**self.env, "ENABLE_APPLE_LOGIN": "true", "ENABLE_APPLE_NOTIFICATIONS": "true",
                 "ENABLE_APPLE_REVOKE_WORKER": "true", "APPLE_SIGNING_SOURCE_CONFIGURED": "true", "APPLE_IOS_CLIENT_ID": "org.example.app",
                 "APPLE_TEAM_ID": "TESTTEAM", "APPLE_KEY_ID": "TESTKEY",
                 "APPLE_PRIVATE_KEY_SECRET_ARN": "arn:aws:secretsmanager:ap-northeast-2:123456789012:secret:yappplus-prod-apple-private-key-ABC123",
                 "APPLE_CREDENTIAL_KMS_KEY_ARN": "arn:aws:kms:ap-northeast-2:123456789012:key/apple-key",
                 "LAMBDA_PERMISSIONS_BOUNDARY_ARN": "arn:aws:iam::123456789012:policy/yappplus-prod-activation-lambda-boundary"}
        module.validate(apple)
        for key in ["APPLE_PRIVATE_KEY_SECRET_ARN", "APPLE_CREDENTIAL_KMS_KEY_ARN"]:
            with self.assertRaises(module.ValidationError):
                module.validate({**apple, key: ""})

        with self.assertRaisesRegex(module.ValidationError, "INVALID_PRODUCTION_APPLE_SECRET"):
            module.validate({**apple, "APPLE_PRIVATE_KEY_SECRET_ARN": apple["APPLE_PRIVATE_KEY_SECRET_ARN"].replace("-prod-", "-dev-")})

    def test_prod_send_requires_activation_boundary_and_complete_prod_references(self):
        enabled = {**self.env, "ENABLE_NOTIFICATION_SEND": "true"}
        with self.assertRaisesRegex(module.ValidationError, "PRODUCTION_ACTIVATION_BOUNDARY_REQUIRED"):
            module.validate(enabled)
        enabled.update({
            "LAMBDA_PERMISSIONS_BOUNDARY_ARN": "arn:aws:iam::123456789012:policy/yappplus-prod-activation-lambda-boundary",
            "NOTIFICATION_EXPECTED_FIREBASE_PROJECT_ID": "yappplus-prod",
            "NOTIFICATION_FIREBASE_SOURCE_CONFIGURED": "true",
            "NOTIFICATION_HMAC_SECRET_ARN": "arn:aws:secretsmanager:ap-northeast-2:123456789012:secret:yappplus-prod-notification-hmac-ABC123",
            "NOTIFICATION_FIREBASE_SECRET_ARN": "arn:aws:secretsmanager:ap-northeast-2:123456789012:secret:yappplus-prod-notification-firebase-ABC123",
        })
        module.validate(enabled)
        for change in [{"NOTIFICATION_DEV_ALLOW_ALL_RECIPIENTS": "true"},
                       {"NOTIFICATION_EXPECTED_FIREBASE_PROJECT_ID": "yappplus-dev"},
                       {"NOTIFICATION_HMAC_SECRET_ARN": ""}]:
            with self.assertRaises(module.ValidationError):
                module.validate({**enabled, **change})

    def test_failure_output_never_echoes_credentials(self):
        out = io.StringIO()
        with patch.dict(module.os.environ, {**self.env, "WEB_APP_ORIGIN": ""}, clear=True), contextlib.redirect_stderr(out):
            self.assertEqual(module.main(), 1)
        self.assertIn("MISSING_WEB_APP_ORIGIN", out.getvalue())
        for key in ["DB_PASSWORD", "DB_JDBC_URL", "GOOGLE_WEB_CLIENT_SECRET"]:
            self.assertNotIn(self.env[key], out.getvalue())

    def test_preflight_uses_prod_settings_and_is_hard_dependency(self):
        workflow = (ROOT / ".github/workflows/deploy.yml").read_text()
        pre = workflow.split("  preflight-prod:\n", 1)[1].split("  migrate-prod:\n", 1)[0]
        migrate = workflow.split("  migrate-prod:\n", 1)[1].split("  deploy-prod:\n", 1)[0]
        deploy = workflow.split("  deploy-prod:\n", 1)[1]
        self.assertIn("name: prod", pre)
        legacy_condition = (
            "if: github.ref == 'refs/heads/main' && "
            "(vars.PRODUCTION_DEPLOYMENT_MODE == '' || vars.PRODUCTION_DEPLOYMENT_MODE == 'legacy')"
        )
        for job in (pre, migrate, deploy):
            self.assertIn(legacy_condition, job)
        build_and_publish = workflow.split("  migrate-dev:\n", 1)[0]
        self.assertIn("if: github.ref == 'refs/heads/main' ||", build_and_publish)
        self.assertNotIn("PRODUCTION_DEPLOYMENT_MODE", build_and_publish.split("  publish:\n", 1)[1])
        needs = migrate.split("    needs:\n", 1)[1].split("    runs-on:", 1)[0]
        self.assertIn("- preflight-prod", needs)
        self.assertNotIn("always()", migrate)
        self.assertIn("python3 scripts/aws/validate_production_deploy.py", pre)
        self.assertIn("python3 scripts/aws/validate_production_deploy.py", deploy)
        for key in module.REQUIRED + module.FLAGS + ("CONFIGURED_CORS_ALLOWED_ORIGINS",):
            self.assertRegex(pre, r"(?m)^      " + key + r": \$\{\{")
        # All deploy config references (including conditional Apple/FCM values)
        # must also reach preflight; artifact identity is checked by publish.
        config = deploy.split("    env:\n", 1)[1].split("    steps:\n", 1)[0]
        for line in config.splitlines():
            if line.strip() and not any(key in line for key in ("ARTIFACT_KEY:", "ARTIFACT_VERSION:", "ARTIFACT_DIGEST:", "ARTIFACT_CODE_SHA256:")):
                self.assertIn(line, pre)


if __name__ == "__main__":
    unittest.main()
