from pathlib import Path
import json
import subprocess
from tempfile import TemporaryDirectory
from textwrap import dedent
import unittest

ROOT = Path(__file__).resolve().parents[2]


class ManualOperatingReleaseTest(unittest.TestCase):
    def test_manual_main_release_has_hard_dependency_on_operating_migration(self):
        workflow = (ROOT / ".github/workflows/deploy.yml").read_text()
        migrate, deploy = workflow.split("  migrate-operating:\n", 1)[1].split("  deploy-operating:\n", 1)
        deploy = deploy.split("  deploy-development:\n", 1)[0]
        for job in (migrate, deploy):
            self.assertIn("github.event_name == 'workflow_dispatch' && github.ref == 'refs/heads/main'", job)
            self.assertNotIn("always()", job)
        self.assertIn("needs: [build, publish]", migrate)
        self.assertIn("runs-on: ubuntu-latest", migrate)
        self.assertIn("ref: ${{ needs.build.outputs.commit_sha }}", migrate)
        self.assertIn("needs: [build, publish, migrate-operating]", deploy)
        self.assertNotIn("FLYWAY_PASSWORD", deploy)
        self.assertIn("    environment: prod\n", deploy)
        self.assertIn("role-to-assume: ${{ vars.AWS_OPERATING_DEPLOY_ROLE_ARN }}", deploy)

    def test_operator_passes_configured_cors_and_allows_only_bucket_cors_change(self):
        workflow = (ROOT / ".github/workflows/deploy.yml").read_text()
        deploy = workflow.split("  deploy-operating:\n", 1)[1].split("  deploy-development:\n", 1)[0]
        self.assertIn("CORS_ALLOWED_ORIGINS: ${{ vars.CORS_ALLOWED_ORIGINS }}", deploy)
        script = (ROOT / "scripts/aws/deploy_operating_release.sh").read_text()
        arguments = script.split('jq --arg cors ', 1)[1]
        parameters = arguments.split("'", 2)[1]
        result = subprocess.run(
            ["jq", "--arg", "cors", "fixture-allowed-origins", *[
                argument for name in ("key", "version", "digest", "code_sha", "revision")
                for argument in ("--arg", name, "fixture")
            ], parameters],
            text=True, capture_output=True, check=True,
            input=json.dumps({"Parameters": [{"ParameterKey": "CorsAllowedOrigins"}, {"ParameterKey": "Environment"}]}),
        )
        self.assertEqual(json.loads(result.stdout), [
            {"ParameterKey": "CorsAllowedOrigins", "ParameterValue": "fixture-allowed-origins"},
            {"ParameterKey": "Environment", "UsePreviousValue": True},
        ])
        guard = script.rsplit("jq -e '", 1)[1].split("'", 1)[0]
        version = {"LogicalResourceId": "ApplicationVersion", "Action": "Modify", "Replacement": "True"}
        bucket = {"LogicalResourceId": "ImageBucket", "ResourceType": "AWS::S3::Bucket",
                  "Action": "Modify", "Replacement": "False"}
        for property_name in ("CorsConfiguration", "PublicAccessBlockConfiguration"):
            result = subprocess.run(["jq", "-e", guard], text=True, capture_output=True,
                                    input=json.dumps([version, {**bucket, "Details": [{
                                        "Target": {"Attribute": "Properties", "Name": property_name},
                                    }]}]))
            self.assertEqual(result.returncode == 0, property_name == "CorsConfiguration")

    def test_migration_uses_prod_environment_and_tls(self):
        workflow = (ROOT / ".github/workflows/deploy.yml").read_text().split("  migrate-operating:\n", 1)[1].split("  deploy-operating:\n", 1)[0]
        self.assertNotIn("deployment: false", workflow)
        self.assertIn("name: prod", workflow)
        self.assertIn("sslmode=verify-full", workflow)
        self.assertIn(":infra:flywayMigrate", workflow)
        self.assertNotIn("id-token: write", workflow)

    def test_migration_converts_app_credentials_and_rejects_invalid_connections(self):
        workflow = (ROOT / ".github/workflows/deploy.yml").read_text().split("  migrate-operating:\n", 1)[1].split("  deploy-operating:\n", 1)[0]
        step = workflow.split("Apply and validate operating Flyway migrations", 1)[1]
        for key in ("DB_JDBC_URL", "DB_USERNAME", "DB_PASSWORD"):
            self.assertIn(f"secrets.{key}", step)
        command = dedent(step.split("run: |", 1)[1].lstrip("\n"))
        with TemporaryDirectory() as directory:
            gradle = Path(directory) / "gradlew"
            gradle.write_text(
                '#!/bin/bash\nprintf "%s\\n" "$FLYWAY_JDBC_URL" "$FLYWAY_USERNAME" "$FLYWAY_PASSWORD" "$*"\n'
            )
            gradle.chmod(0o700)
            pooler = "jdbc:postgresql://aws-0-ap-northeast-2.pooler.supabase.com"
            env = {"DB_USERNAME": "fixture-user", "DB_PASSWORD": "fixture-password", "RUNNER_TEMP": directory}
            for suffix in (":6543/postgres", ":6543/postgres?sslmode=require"):
                result = subprocess.run(
                    ["bash", "-c", command], cwd=directory,
                    env={**env, "DB_JDBC_URL": pooler + suffix}, capture_output=True, check=True, text=True,
                )
                self.assertEqual(result.stdout.splitlines()[1:], [
                    f"{pooler}:5432/postgres?sslmode=verify-full&sslrootcert={directory}/yappplus-operating-db-ca.crt",
                    "fixture-user", "fixture-password", "--no-daemon --no-configuration-cache :infra:flywayMigrate",
                ])
            for bad_value in ("", pooler + ":6543/postgres#invalid", pooler + "/postgres"):
                result = subprocess.run(
                    ["bash", "-c", command], cwd=directory,
                    env={**env, "DB_JDBC_URL": bad_value}, capture_output=True, check=False, text=True,
                )
                self.assertNotEqual(result.returncode, 0)
                self.assertNotIn(":infra:flywayMigrate", result.stdout)

    def test_script_rejects_wrong_ref_event_and_region_before_aws(self):
        for key, bad in (
            ("GITHUB_REF", "refs/heads/dev"),
            ("GITHUB_EVENT_NAME", "push"),
            ("AWS_REGION", "eu-west-1"),
        ):
            env = {"GITHUB_REF": "refs/heads/main", "GITHUB_EVENT_NAME": "workflow_dispatch",
                   "AWS_REGION": "ap-northeast-2", key: bad}
            for action in ("prepare", "apply"):
                result = subprocess.run(
                    ["bash", str(ROOT / "scripts/aws/deploy_operating_release.sh"), action],
                    env=env, capture_output=True, check=False,
                )
                self.assertEqual(result.returncode, 1)
                self.assertFalse(result.stderr)
