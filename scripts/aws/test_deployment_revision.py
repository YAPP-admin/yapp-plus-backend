import re
import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]


class DeploymentRevisionContractTest(unittest.TestCase):
    def test_template_requires_public_revision_for_function_and_version(self):
        template = (ROOT / "infrastructure/aws/template.yaml").read_text()
        parameter = template.split("  DeploymentRevision:\n", 1)[1].split("\n  LambdaPermissionsBoundaryArn:", 1)[0]
        function = template.split("  ApplicationFunction:\n", 1)[1].split("\n  ApplicationVersion:", 1)[0]
        version = template.split("  ApplicationVersion:\n", 1)[1].split("\n  ApplicationAlias:", 1)[0]
        self.assertIn("Type: String", parameter)
        self.assertNotIn("Default:", parameter)
        self.assertIn("MaxLength: 64", parameter)
        self.assertIn('AllowedPattern: "^[A-Za-z0-9._-]+$"', parameter)
        self.assertIn("${DeploymentRevision}", function)
        self.assertIn("${DeploymentRevision}", version)
        self.assertIn("CodeSha256: !Ref ArtifactCodeSha256", version)
        self.assertIn("${ArtifactDigest}", version)
        self.assertNotIn("${CorsAllowedOrigins}", version)
        self.assertNotIn("${WebAppOrigin}", version)

    def test_both_manual_deploy_jobs_pass_unique_run_attempt(self):
        workflow = (ROOT / ".github/workflows/deploy.yml").read_text()
        dev = workflow.split("  deploy-dev:\n", 1)[1].split("\n  deploy-prod:", 1)[0]
        prod = workflow.split("  deploy-prod:\n", 1)[1]
        expected = 'DeploymentRevision="${GITHUB_RUN_ID}-${GITHUB_RUN_ATTEMPT}"'
        self.assertEqual(dev.count(expected), 1)
        self.assertEqual(prod.count(expected), 1)
        for job in (dev, prod):
            self.assertRegex(job, re.compile(r'ArtifactCodeSha256="\$\{ARTIFACT_CODE_SHA256\}"'))

    def test_dev_key_sync_runs_after_artifact_verification_before_deploy(self):
        workflow = (ROOT / ".github/workflows/deploy.yml").read_text()
        dev = workflow.split("  deploy-dev:\n", 1)[1].split("\n  deploy-prod:", 1)[0]
        verify = dev.index("- name: Reverify the exact artifact version")
        sync = dev.index("- name: Sync dev Apple signing key to runtime Secret")
        deploy = dev.index("- name: Deploy the dev stack")
        self.assertLess(verify, sync)
        self.assertLess(sync, deploy)
        self.assertEqual(dev.count("APPLE_PRIVATE_KEY_P8: ${{ secrets.APPLE_PRIVATE_KEY_P8 }}"), 1)
        prod = workflow.split("  deploy-prod:\n", 1)[1]
        self.assertLess(prod.index("Reverify the exact artifact version"), prod.index("Sync production Apple signing key"))
        self.assertLess(prod.index("Sync production Apple signing key"), prod.index("Deploy the production stack"))
        self.assertEqual(prod.count("APPLE_PRIVATE_KEY_P8: ${{ secrets.APPLE_PRIVATE_KEY_P8 }}"), 1)
        for job in (dev, prod):
            job_env = job.split("    env:\n", 1)[1].split("    steps:\n", 1)[0]
            self.assertNotRegex(job_env, r"(?m)^\s+APPLE_PRIVATE_KEY_P8:")
            self.assertNotRegex(job_env, r"(?m)^\s+NOTIFICATION_FIREBASE_SERVICE_ACCOUNT_JSON:")


if __name__ == "__main__":
    unittest.main()
