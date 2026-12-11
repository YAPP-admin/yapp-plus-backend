import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]

class HomeSessionConfigurationContractTest(unittest.TestCase):
    def test_요일중립_조회에는_QA_세션_ID_인프라_설정이_없다(self):
        template = (ROOT / "infrastructure/aws/template.yaml").read_text()
        workflow = (ROOT / ".github/workflows/deploy.yml").read_text()
        for text in (template, workflow):
            self.assertNotIn("DEV_QA_CURRENT_WEEK_SESSION_ID", text)
            self.assertNotIn("DevQaCurrentWeekSessionId", text)
        self.assertIn("EnableApiSnapStart", template)
        self.assertIn("environment: development", workflow)
        self.assertIn("Environment=prod", workflow)

    def test_서비스_조립은_환경별_QA_설정없이_포트와_시계를_주입한다(self):
        source = (ROOT / "api/src/main/kotlin/backend/yappplus/config/SessionConfiguration.kt").read_text()
        self.assertNotIn("DEV_QA_CURRENT_WEEK_SESSION_ID", source)
        self.assertNotIn("qaSessionId", source)
        self.assertIn("CurrentWeekSessionService(currentWeekSessionQueryPort, clock)", source)

if __name__ == "__main__":
    unittest.main()
