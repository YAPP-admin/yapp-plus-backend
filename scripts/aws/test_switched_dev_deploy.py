import os
import subprocess
import sys
import unittest
from pathlib import Path

from validate_switched_dev_deploy import validate, validate_database_target


CONFIG = {
    "AWS_REGION": "ap-northeast-2",
    "STACK_NAME": "yappplus-prod",
    "PHYSICAL_ENVIRONMENT": "prod",
    "DEPLOYMENT_ENVIRONMENT": "dev",
    "CORS_ALLOWED_ORIGINS": (
        "https://yapp-plus-admin-dev.yappplus-official.workers.dev,"
        "https://yapp-plus-web-dev.yappplus-official.workers.dev"
    ),
    "WEB_APP_ORIGIN": "https://yapp-plus-web-dev.yappplus-official.workers.dev",
    "APPLE_IOS_CLIENT_ID": "org.yapp.yappplus.dev",
    "DEV_GOOGLE_WEB_CLIENT_ID": "development.apps.googleusercontent.com",
    "LIVE_GOOGLE_WEB_CLIENT_ID": "live.apps.googleusercontent.com",
    "DEV_GOOGLE_WEB_CLIENT_SECRET": "test-development-secret",
    "DEV_API_ORIGIN": "https://dev-api.example.test",
    "LIVE_API_ORIGIN": "https://live-api.example.test",
    "GOOGLE_REDIRECT_URI": "https://dev-api.example.test/api/auth/oidc/google/callback",
    "DEV_DB_PROJECT_REF": "a" * 20,
    "LIVE_DB_PROJECT_REF": "b" * 20,
    "DB_USERNAME": "postgres." + "a" * 20,
    "DB_JDBC_URL": "jdbc:postgresql://aws-0-ap-northeast-2.pooler.supabase.com:6543/postgres?sslmode=require",
}


class SwitchedDevDeployTest(unittest.TestCase):
    def test_switched_workflow_checks_database_before_migration_and_uses_new_environment(self):
        workflow = (Path(__file__).resolve().parents[2] / ".github/workflows/deploy.yml").read_text()
        migrate = workflow.split("  migrate-dev:\n", 1)[1].split("  preflight-prod:\n", 1)[0]
        self.assertIn("name: development", migrate)
        self.assertNotIn("  deploy-dev:\n", workflow)
        self.assertNotRegex(workflow, r"(?m)^\s+(?:name|environment): dev$")
        self.assertLess(migrate.index("--database-only"), migrate.index("run: ./scripts/flyway/migrate.sh"))
        new_deploy = workflow.split("  deploy-development:\n", 1)[1]
        self.assertIn("if: github.ref == 'refs/heads/dev'", new_deploy)
        self.assertIn("environment: development", new_deploy)
        self.assertIn("needs: [build, publish, migrate-dev]", new_deploy)
        self.assertIn("scripts/aws/deploy_switched_development.sh", new_deploy)
        self.assertIn("vars.PAUSE_NOTIFICATION_DISPATCH || 'true'", new_deploy)
        script = Path(__file__).with_name("deploy_switched_development.sh").read_text()
        self.assertIn('NotificationDevAllowAllRecipients: "true", NotificationDevAllowlistSecretArn: ""', script)
        self.assertNotIn("NOTIFICATION_DEV_ALLOWLIST_SECRET_ARN", new_deploy)
        self.assertNotIn("PAUSE_NOTIFICATION_DISPATCH:", workflow.split("  deploy-operating:\n", 1)[1].split("  deploy-development:\n", 1)[0])

    def test_rejects_invalid_dispatch_flag_before_aws(self):
        script = Path(__file__).with_name("deploy_switched_development.sh")
        result = subprocess.run(
            ["bash", str(script)], env=os.environ | CONFIG | {
                "GITHUB_REF": "refs/heads/dev",
                "AWS_CLOUDFORMATION_EXECUTION_ROLE_ARN": "arn:aws:iam::123456789012:role/yappplus-prod-cloudformation-execution",
                "PAUSE_NOTIFICATION_DISPATCH": "invalid",
            }, capture_output=True, text=True,
        )
        self.assertEqual(result.returncode, 1)
        self.assertIn("PAUSE_NOTIFICATION_DISPATCH must be true or false", result.stdout)

    def test_rejects_live_database_credentials_at_the_development_gate(self):
        development = "a" * 20
        live = "b" * 20
        config = {
            "DEV_DB_PROJECT_REF": development,
            "LIVE_DB_PROJECT_REF": live,
            "DB_USERNAME": "postgres." + development,
            "DB_JDBC_URL": "jdbc:postgresql://aws-0-ap-northeast-2.pooler.supabase.com:6543/postgres?sslmode=require",
        }
        validate_database_target(config)
        for overrides, error in (
            ({"DB_USERNAME": "postgres." + live}, "INVALID_DEV_DATABASE_TARGET"),
            ({"DEV_DB_PROJECT_REF": live}, "INVALID_DEV_DATABASE_PROJECT_REFS"),
            ({"DB_JDBC_URL": config["DB_JDBC_URL"].replace(":6543", ":5432")}, "INVALID_DEV_DATABASE_TARGET"),
        ):
            with self.subTest(overrides=overrides), self.assertRaisesRegex(ValueError, error):
                validate_database_target(config | overrides)

    def test_accepts_the_switched_target_with_its_registered_callback(self):
        validate(CONFIG)

    def test_switched_dev_allows_selected_audiences_and_prod_keeps_its_recipient_guard(self):
        validate(CONFIG | {"NOTIFICATION_DEV_ALLOW_ALL_RECIPIENTS": "true"})
        root = Path(__file__).resolve().parents[2]
        template = (root / "infrastructure/aws/template.yaml").read_text()
        switched_rule = template.split("  SwitchedDevelopmentConfiguration:\n", 1)[1].split("  WorkersOriginsRequireSwitchedDevelopment:\n", 1)[0]
        self.assertNotIn("NotificationDevAllowAllRecipients", switched_rule)
        self.assertIn('!And [!Equals [!Ref NotificationDevAllowAllRecipients, "true"], !Equals [!Ref NotificationDevAllowlistSecretArn, ""]]', template)
        self.assertIn('Dev all-recipient mode is forbidden in production.', template)

    def test_accepts_an_existing_shared_client_with_the_development_callback(self):
        validate(CONFIG | {"DEV_GOOGLE_WEB_CLIENT_ID": CONFIG["LIVE_GOOGLE_WEB_CLIENT_ID"]})

    def test_rejects_invalid_target_and_nonmatching_worker_or_apple_inputs(self):
        for key, value, error in (
            ("AWS_REGION", "us-east-1", "INVALID_SWITCHED_DEV_TARGET"),
            ("STACK_NAME", "yappplus-dev", "INVALID_SWITCHED_DEV_TARGET"),
            ("PHYSICAL_ENVIRONMENT", "dev", "INVALID_SWITCHED_DEV_TARGET"),
            ("DEPLOYMENT_ENVIRONMENT", "prod", "INVALID_SWITCHED_DEV_TARGET"),
            ("CORS_ALLOWED_ORIGINS", CONFIG["CORS_ALLOWED_ORIGINS"] + "/", "INVALID_SWITCHED_DEV_CORS"),
            ("CORS_ALLOWED_ORIGINS", CONFIG["CORS_ALLOWED_ORIGINS"].split(",")[0], "INVALID_SWITCHED_DEV_CORS"),
            ("WEB_APP_ORIGIN", "https://web.example.test", "INVALID_SWITCHED_DEV_WEB_ORIGIN"),
            ("APPLE_IOS_CLIENT_ID", "org.yapp.yappplus", "INVALID_SWITCHED_DEV_APPLE_APP_ID"),
            ("NOTIFICATION_DEV_ALLOW_ALL_RECIPIENTS", "invalid", "INVALID_SWITCHED_DEV_NOTIFICATION_RECIPIENTS"),
        ):
            with self.subTest(key=key), self.assertRaisesRegex(ValueError, error):
                validate(CONFIG | {key: value})

    def test_rejects_invalid_oauth_inputs_and_ambiguous_callbacks(self):
        for key, value, error in (
            ("DEV_GOOGLE_WEB_CLIENT_ID", "unknown", "INVALID_GOOGLE_WEB_CLIENT_ID"),
            ("DEV_GOOGLE_WEB_CLIENT_SECRET", "", "MISSING_DEV_GOOGLE_WEB_CLIENT_SECRET"),
            ("DEV_API_ORIGIN", CONFIG["LIVE_API_ORIGIN"], "SHARED_DEV_AND_LIVE_API_ORIGIN"),
            ("DEV_API_ORIGIN", "https://user@dev-api.example.test", "INVALID_DEV_API_ORIGIN"),
            ("DEV_API_ORIGIN", "https://dev-api.example.test/", "INVALID_DEV_API_ORIGIN"),
            ("GOOGLE_REDIRECT_URI", CONFIG["GOOGLE_REDIRECT_URI"] + "?state=wrong", "INVALID_SWITCHED_DEV_GOOGLE_CALLBACK"),
            ("GOOGLE_REDIRECT_URI", CONFIG["GOOGLE_REDIRECT_URI"].replace("dev-api", "live-api"),
             "INVALID_SWITCHED_DEV_GOOGLE_CALLBACK"),
        ):
            with self.subTest(key=key, value=value), self.assertRaisesRegex(ValueError, error):
                validate(CONFIG | {"GOOGLE_WEB_CLIENT_SECRET": "legacy-shared-secret", key: value})

    def test_cli_rejects_invalid_configuration_without_printing_values(self):
        script = Path(__file__).with_name("validate_switched_dev_deploy.py")
        result = subprocess.run(
            [sys.executable, str(script)],
            env=os.environ | CONFIG | {"GOOGLE_REDIRECT_URI": "rejected-value"},
            capture_output=True,
            text=True,
        )
        self.assertEqual(result.returncode, 1)
        self.assertIn("INVALID_SWITCHED_DEV_GOOGLE_CALLBACK", result.stderr)
        self.assertNotIn("rejected-value", result.stdout + result.stderr)
        self.assertNotIn(CONFIG["DEV_GOOGLE_WEB_CLIENT_SECRET"], result.stdout + result.stderr)


if __name__ == "__main__":
    unittest.main()
