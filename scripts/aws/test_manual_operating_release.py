from pathlib import Path
import subprocess
import unittest

ROOT = Path(__file__).resolve().parents[2]


class ManualOperatingReleaseTest(unittest.TestCase):
    def test_manual_main_release_has_hard_dependency_on_reusable_migration(self):
        workflow = (ROOT / ".github/workflows/deploy.yml").read_text()
        migrate, deploy = workflow.split("  migrate-operating:\n", 1)[1].split("  deploy-operating:\n", 1)
        deploy = deploy.split("  deploy-development:\n", 1)[0]
        for job in (migrate, deploy):
            self.assertIn("github.event_name == 'workflow_dispatch' && github.ref == 'refs/heads/main'", job)
            self.assertNotIn("always()", job)
        self.assertIn("uses: ./.github/workflows/migrate-operating.yml", migrate)
        self.assertIn("needs: [build, publish, migrate-operating]", deploy)
        self.assertNotIn("FLYWAY_PASSWORD", deploy)

    def test_migration_uses_separate_environment_and_tls(self):
        workflow = (ROOT / ".github/workflows/migrate-operating.yml").read_text()
        self.assertIn("workflow_call:", workflow)
        self.assertIn("name: production-database", workflow)
        self.assertIn("sslmode=verify-full", workflow)
        self.assertIn(":infra:flywayMigrate", workflow)
        self.assertNotIn("id-token: write", workflow)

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
