import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]

class DevQaSessionContractTest(unittest.TestCase):
    def test_prod_runtime_forces_zero_and_parameter_defaults_off(self):
        template = (ROOT / "infrastructure/aws/template.yaml").read_text()
        parameter = template.split("  DevQaCurrentWeekSessionId:\n", 1)[1].split("  EnableApiSnapStart:", 1)[0]
        self.assertIn('Default: "0"', parameter)
        self.assertIn('DEV_QA_CURRENT_WEEK_SESSION_ID: !If [IsDev, !Ref DevQaCurrentWeekSessionId, "0"]', template)
    def test_only_dev_workflow_passes_validated_variable(self):
        workflow = (ROOT / ".github/workflows/deploy.yml").read_text()
        dev = workflow.split("  deploy-dev:\n", 1)[1].split("\n  deploy-prod:", 1)[0]
        prod = workflow.split("  deploy-prod:\n", 1)[1]
        self.assertIn("vars.DEV_QA_CURRENT_WEEK_SESSION_ID || '0'", dev)
        self.assertIn('9223372036854775807', dev)
        self.assertIn('DevQaCurrentWeekSessionId="${DEV_QA_CURRENT_WEEK_SESSION_ID}"', dev)
        self.assertNotIn('DEV_QA_CURRENT_WEEK_SESSION_ID', prod)
        self.assertNotIn('DevQaCurrentWeekSessionId=', prod)

if __name__ == "__main__":
    unittest.main()
