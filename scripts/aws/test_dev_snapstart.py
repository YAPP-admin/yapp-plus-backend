import importlib.util
import unittest
from unittest.mock import MagicMock, patch
import io
import urllib.error
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("verify_dev_snapstart", ROOT / "scripts/aws/verify_dev_snapstart.py")
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


class DevSnapStartTest(unittest.TestCase):
    def setUp(self):
        self.env = {"GITHUB_REF": "refs/heads/dev", "STACK_NAME": "yappplus-dev", "AWS_REGION": "ap-northeast-2", "ENABLE_API_SNAPSTART": "true"}
        self.calls = []
        self.config = {"state": "Active", "snapStart": {"ApplyOn": "PublishedVersions", "OptimizationStatus": "On"},
                       "runtime": "java21", "architectures": ["x86_64"], "poolSuspension": "true"}

    def read(self, *args):
        self.calls.append(args)
        if args[:2] == ("cloudformation", "describe-stacks"):
            return [{"OutputKey": "ApplicationFunctionName", "OutputValue": "yappplus-dev-lambda"},
                    {"OutputKey": "HttpApiId", "OutputValue": "testapi"}]
        if args[:2] == ("lambda", "get-alias"):
            return {"version": "42"}
        return self.config

    def test_published_live_version_is_verified_before_http_probe(self):
        result = module.verify(self.env, self.read, lambda api, region: {"db_probe_status": 401, "openapi_status": 200})
        self.assertEqual(result["version"], "42")
        self.assertEqual(result["snapstart"], "On")
        self.assertIn("--qualifier", self.calls[-1])
        self.assertIn("42", self.calls[-1])
        self.assertNotIn("$LATEST", self.calls[-1])

    def test_mismatched_prod_context_is_rejected_before_any_aws_call(self):
        for change in [{"GITHUB_REF": "refs/heads/main"}, {"STACK_NAME": "yappplus-prod"}]:
            with self.assertRaises(RuntimeError):
                module.verify({**self.env, **change}, self.read)
        self.assertEqual(self.calls, [])

    def test_prod_verifies_only_prod_published_version(self):
        def prod_read(*args):
            if args[:2] == ("cloudformation", "describe-stacks"):
                self.assertIn("yappplus-prod", args)
                return [{"OutputKey": "ApplicationFunctionName", "OutputValue": "yappplus-prod-lambda"},
                        {"OutputKey": "HttpApiId", "OutputValue": "prodapi"}]
            self.assertIn("yappplus-prod-lambda", args)
            return {"version": "7"} if args[:2] == ("lambda", "get-alias") else self.config
        result = module.verify({**self.env, "GITHUB_REF": "refs/heads/main", "STACK_NAME": "yappplus-prod"},
                               prod_read, lambda api, _: {"api_matches": api == "prodapi"})
        self.assertEqual(result["version"], "7")
        self.assertTrue(result["api_matches"])

    def test_prod_rejects_dev_function_output_and_unpublished_alias(self):
        with self.assertRaisesRegex(RuntimeError, "Unexpected function target"):
            module.verify({**self.env, "GITHUB_REF": "refs/heads/main", "STACK_NAME": "yappplus-prod"}, self.read)
        def latest_read(*args):
            return {"version": "$LATEST"} if args[:2] == ("lambda", "get-alias") else self.read(*args)
        with self.assertRaisesRegex(RuntimeError, "published version"):
            module.verify(self.env, latest_read)

    def test_prod_role_read_permissions_are_scoped_to_api(self):
        bootstrap = (ROOT / "infrastructure/aws/bootstrap.yaml").read_text()
        scope = bootstrap.split("Sid: ReadProdApiSnapStartMetadata", 1)[1].split("      Tags:", 1)[0]
        self.assertIn("lambda:GetAlias", scope)
        self.assertIn("lambda:GetFunctionConfiguration", scope)
        self.assertIn("function:yappplus-prod-lambda:*", scope)
        self.assertNotIn("function:yappplus-dev", scope)
        self.assertNotIn('Resource: "*"', scope)

    def test_inactive_or_unoptimized_or_unsafe_pool_blocks_probe(self):
        for change in [{"state": "Pending"}, {"snapStart": {"ApplyOn": "PublishedVersions", "OptimizationStatus": "Off"}}, {"poolSuspension": None}]:
            original = self.config
            self.config = {**original, **change}
            with self.assertRaises(RuntimeError):
                module.verify(self.env, self.read, lambda *_: self.fail("unsafe version must not pass"))
            self.config = original

    def test_disabled_flag_checks_off_version(self):
        self.config["snapStart"] = {"ApplyOn": "None", "OptimizationStatus": "Off"}
        result = module.verify({**self.env, "ENABLE_API_SNAPSTART": "false"}, self.read, lambda *_: {})
        self.assertEqual(result["snapstart"], "Off")

    def test_rollout_transient_is_retried_but_database_failure_is_not_hidden(self):
        transient = urllib.error.HTTPError("https://example.test", 503, "", {}, io.BytesIO(b"{}"))
        invalid_login = urllib.error.HTTPError("https://example.test", 401, "", {}, io.BytesIO(b'{"code":"STAFF_AUTHENTICATION_FAILED"}'))
        docs = MagicMock()
        docs.__enter__.return_value.status = 200
        docs.__enter__.return_value.read.return_value = b'{"openapi":"3.1.0"}'
        with patch.object(module.urllib.request, "urlopen", side_effect=[transient, invalid_login, docs]), patch.object(module.time, "sleep"):
            result = module.probe("testapi", "ap-northeast-2")
        self.assertEqual(result["db_probe_attempts"], 2)
        self.assertEqual(result["db_probe_status"], 401)

    def test_template_enables_selected_api_and_keeps_version_alias(self):
        template = (ROOT / "infrastructure/aws/template.yaml").read_text()
        conditions = template.split("Conditions:\n", 1)[1].split("Resources:\n", 1)[0]
        self.assertIn('IsDev: !Equals [!Ref Environment, dev]', conditions)
        self.assertIn('ApiSnapStart: !Equals [!Ref EnableApiSnapStart, "true"]', conditions)
        api = template.split("  ApplicationFunction:\n", 1)[1].split("  ApplicationVersion:\n", 1)[0]
        self.assertIn('SnapStart: !If\n        - ApiSnapStart\n        - ApplyOn: PublishedVersions\n        - !Ref AWS::NoValue', api)
        self.assertIn('SPRING_DATASOURCE_HIKARI_ALLOW_POOL_SUSPENSION: !If [ApiSnapStart, "true", !Ref AWS::NoValue]', api)
        version = template.split("  ApplicationVersion:\n", 1)[1].split("  ApplicationAlias:\n", 1)[0]
        self.assertIn('DeletionPolicy: Retain', version)
        self.assertIn('UpdateReplacePolicy: Retain', version)
        self.assertIn('CodeSha256: !Ref ArtifactCodeSha256', version)
        self.assertIn('${DeploymentRevision}', version)
        self.assertIn('FunctionVersion: !GetAtt ApplicationVersion.Version', template)
        workers = template.split("  TeamPhotoCleanupRole:\n", 1)[1]
        self.assertNotIn('SnapStart:', workers)

    def test_both_environments_pass_snapstart_parameter_and_verify_it(self):
        workflow = (ROOT / ".github/workflows/deploy.yml").read_text()
        dev = workflow.split("  deploy-dev:\n", 1)[1].split("  deploy-prod:\n", 1)[0]
        prod = workflow.split("  deploy-prod:\n", 1)[1]
        self.assertIn('ENABLE_API_SNAPSTART: ${{ vars.ENABLE_API_SNAPSTART', dev)
        self.assertIn('EnableApiSnapStart="${ENABLE_API_SNAPSTART}"', dev)
        self.assertIn('python3 scripts/aws/verify_dev_snapstart.py', dev)
        self.assertIn('EnableApiSnapStart="${ENABLE_API_SNAPSTART}"', prod)
        self.assertIn('python3 scripts/aws/verify_dev_snapstart.py', prod)


if __name__ == "__main__":
    unittest.main()
