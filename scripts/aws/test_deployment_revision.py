import base64
import hashlib
import os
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

    def test_ci_check_requires_api_and_infrastructure_success(self):
        workflow = (ROOT / ".github/workflows/ci.yml").read_text()
        check = workflow.split("  test-and-package:\n", 1)[1]
        self.assertIn("needs: [api-and-unit-tests, infra-tests]", check)
        self.assertIn("if: ${{ always() }}", check)
        self.assertIn("API_AND_UNIT_RESULT: ${{ needs.api-and-unit-tests.result }}", check)
        self.assertIn("INFRA_RESULT: ${{ needs.infra-tests.result }}", check)
        gate = check.split("        run: |\n", 1)[1]
        for api_result, infra_result in (
            ("success", "success"),
            ("failure", "success"),
            ("success", "failure"),
            ("skipped", "success"),
            ("success", "skipped"),
            ("success", "cancelled"),
        ):
            with self.subTest(api_result=api_result, infra_result=infra_result):
                result = subprocess.run(
                    ["bash", "-e", "-c", gate],
                    env=os.environ | {"API_AND_UNIT_RESULT": api_result, "INFRA_RESULT": infra_result},
                    check=False,
                )
                self.assertEqual(result.returncode == 0, api_result == infra_result == "success")

    def test_publish_requires_passing_infrastructure_tests_for_the_build_sha(self):
        workflow = (ROOT / ".github/workflows/deploy.yml").read_text()
        build = workflow.split("  build:\n", 1)[1].split("  infra-tests:\n", 1)[0]
        infra_call = workflow.split("  infra-tests:\n", 1)[1].split("  publish:\n", 1)[0]
        publish = workflow.split("  publish:\n", 1)[1].split("  migrate-dev:\n", 1)[0]
        infra = (ROOT / ".github/workflows/infra-tests.yml").read_text()
        self.assertIn("needs: [build, infra-tests]", publish)
        self.assertNotRegex(publish, r"(?m)^    if:")
        self.assertIn("uses: ./.github/workflows/infra-tests.yml", infra_call)
        self.assertIn("ref: ${{ github.sha }}", build)
        self.assertIn("ref: ${{ github.sha }}", infra)
        self.assertIn("shard: [attendance-and-membership, remaining]", infra)
        self.assertNotRegex(infra, r"(?m)^\s+continue-on-error:")
        self.assertIn("INFRA_TEST_SHARD: ${{ matrix.shard }}", infra)
        self.assertIn('run: ./gradlew :infra:test --max-workers=1 -PinfraTestShard="$INFRA_TEST_SHARD"', infra)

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

    def test_active_development_deployment_passes_unique_run_attempt(self):
        script = (ROOT / "scripts/aws/deploy_switched_development.sh").read_text()
        self.assertIn('--arg revision "${GITHUB_RUN_ID}-${GITHUB_RUN_ATTEMPT}"', script)
        self.assertIn("ArtifactCodeSha256: $code_sha", script)

    def test_legacy_production_key_sync_runs_after_artifact_verification(self):
        workflow = (ROOT / ".github/workflows/deploy.yml").read_text()
        prod = workflow.split("  deploy-prod:\n", 1)[1]
        self.assertLess(prod.index("Reverify the exact artifact version"), prod.index("Sync production Apple signing key"))
        self.assertLess(prod.index("Sync production Apple signing key"), prod.index("Deploy the production stack"))
        self.assertEqual(prod.count("APPLE_PRIVATE_KEY_P8: ${{ secrets.APPLE_PRIVATE_KEY_P8 }}"), 1)
        job_env = prod.split("    env:\n", 1)[1].split("    steps:\n", 1)[0]
        self.assertNotRegex(job_env, r"(?m)^\s+APPLE_PRIVATE_KEY_P8:")
        self.assertNotRegex(job_env, r"(?m)^\s+NOTIFICATION_FIREBASE_SERVICE_ACCOUNT_JSON:")


if __name__ == "__main__":
    unittest.main()
