import base64
import hashlib
import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]


class DeploymentRevisionContractTest(unittest.TestCase):
    def test_operator_verifies_release_bytes_and_rejects_inconsistent_metadata(self):
        artifact_bytes = b"release artifact contents"
        digest = hashlib.sha256(artifact_bytes)
        commit = "a" * 40
        key = f"artifacts/{commit}/{digest.hexdigest()}/yappplus-lambda.zip"
        with tempfile.TemporaryDirectory() as tmp:
            artifact = Path(tmp) / "release.zip"
            artifact.write_bytes(artifact_bytes)
            options = {
                "--commit": commit,
                "--object-key": key,
                "--object-version": "version-123",
                "--sha256": digest.hexdigest(),
                "--lambda-code-sha256": base64.b64encode(digest.digest()).decode("ascii"),
            }
            script = ROOT / "scripts/aws/verify_release_artifact.py"
            for changes, exit_code, message in (
                ({}, 0, "checksums match"),
                ({"--commit": "b" * 40}, 2, "object key does not match"),
                ({"--object-version": "null"}, 2, "specific versioned S3 object"),
                ({"--lambda-code-sha256": "incorrect"}, 1, "Lambda code SHA-256"),
                (
                    {
                        "--object-key": key.replace(digest.hexdigest(), "b" * 64),
                        "--sha256": "b" * 64,
                    },
                    1,
                    "does not match the release SHA-256",
                ),
            ):
                with self.subTest(changes=changes):
                    argv = [part for item in (options | changes).items() for part in item]
                    result = subprocess.run(
                        [sys.executable, str(script), str(artifact), *argv],
                        capture_output=True,
                        text=True,
                    )
                    self.assertEqual(result.returncode, exit_code)
                    self.assertIn(message, result.stdout + result.stderr)

    def test_switched_development_requires_exact_browser_origins_and_apple_app_id(self):
        template = (ROOT / "infrastructure/aws/template.yaml").read_text()
        workers = (
            "https://yapp-plus-admin-dev.yappplus-official.workers.dev,"
            "https://yapp-plus-web-dev.yappplus-official.workers.dev"
        )
        allowed_pattern = re.search(r"  CorsAllowedOrigins:\n    Type: String\n    AllowedPattern: '([^']+)'", template)
        self.assertIsNotNone(allowed_pattern)
        self.assertIsNotNone(re.fullmatch(allowed_pattern.group(1), workers))
        self.assertIsNone(re.fullmatch(allowed_pattern.group(1), workers + "/"))
        self.assertIsNone(re.fullmatch(allowed_pattern.group(1), workers + ",https://example.com"))

        rules = template.split("Rules:\n", 1)[1].split("  AppleLoginNeedsLifecycle:", 1)[0]
        switched_target = "!And [!Equals [!Ref Environment, prod], !Equals [!Ref DeploymentEnvironment, dev]]"
        self.assertIn(f"RuleCondition: {switched_target}", rules)
        dev_cors = workers + ",http://localhost:3000,http://localhost:3001,http://localhost:3002,http://localhost:3003,http://localhost:3004"
        self.assertIsNotNone(re.fullmatch(allowed_pattern.group(1), dev_cors))
        expected_origins = f'!Or [!Equals [!Ref CorsAllowedOrigins, "{workers}"], !Equals [!Ref CorsAllowedOrigins, "{dev_cors}"]]'
        self.assertIn(f"Assert: {expected_origins}", rules)
        self.assertIn("Assert: !Equals [!Ref AppleIosClientId, org.yapp.yappplus.dev]", rules)
        self.assertIn(f"RuleCondition: {expected_origins}", rules)
        self.assertIn(f"Assert: {switched_target}", rules)
        self.assertIn('AllowedOrigins: !Split [",", !Ref CorsAllowedOrigins]', template)
        self.assertIn("CORS_ALLOWED_ORIGINS: !Ref CorsAllowedOrigins", template)

    def test_runtime_environment_overrides_policy_without_renaming_the_image_bucket(self):
        template = (ROOT / "infrastructure/aws/template.yaml").read_text()
        self.assertIn('  DeploymentEnvironment:\n    Type: String\n    Default: ""', template)
        self.assertIn('HasDeploymentEnvironment: !Not [!Equals [!Ref DeploymentEnvironment, ""]]', template)
        self.assertIn('BucketName: !Sub "yappplus-${Environment}-images-${AWS::AccountId}-${AWS::Region}"', template)
        self.assertIn('- Key: Environment\n          Value: !Ref Environment', template)
        runtime = '!If [HasDeploymentEnvironment, !Ref DeploymentEnvironment, !Ref Environment]'
        self.assertIn(f"ENVIRONMENT: {runtime}", template)
        self.assertIn(f"- Name: Environment\n          Value: {runtime}", template)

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

    def test_main_release_summary_uses_the_verified_artifact(self):
        workflow = (ROOT / ".github/workflows/deploy.yml").read_text()
        publish = workflow.split("  publish:\n", 1)[1].split("\n  migrate-dev:", 1)[0]
        verify, summary = publish.split("- name: Record verified release artifact for the operator", 1)

        self.assertIn('--version-id "${artifact_version}"', verify)
        self.assertIn('test "${verified_digest}" = "${ARTIFACT_DIGEST}"', verify)
        self.assertIn("if: github.ref == 'refs/heads/main'", summary)
        self.assertIn("RELEASE_COMMIT: ${{ needs.build.outputs.commit_sha }}", summary)
        self.assertIn("RELEASE_OBJECT_KEY: ${{ needs.build.outputs.artifact_key }}", summary)
        self.assertIn("RELEASE_OBJECT_VERSION: ${{ steps.publish.outputs.artifact_version }}", summary)
        self.assertIn("RELEASE_SHA256: ${{ needs.build.outputs.artifact_digest }}", summary)
        self.assertIn("RELEASE_LAMBDA_CODE_SHA256: ${{ needs.build.outputs.artifact_code_sha256 }}", summary)
        self.assertIn('>> "${GITHUB_STEP_SUMMARY}"', summary)
        self.assertNotIn("secrets.", summary)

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
