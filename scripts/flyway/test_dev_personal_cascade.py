import os
import pathlib
import shutil
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "scripts/flyway/migrate.sh"
WORKFLOW = ROOT / ".github/workflows/deploy.yml"


class DevPersonalCascadeDeploymentTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.directory = pathlib.Path(self.temp.name)
        shutil.copy2(SCRIPT, self.directory / "migrate.sh")
        (self.directory / "gradlew").write_text(
            "#!/usr/bin/env bash\n"
            "printf '%s\\n' \"$FLYWAY_JDBC_URL\" \"$FLYWAY_USERNAME\" \"$FLYWAY_PASSWORD\" "
            "\"$ENVIRONMENT\" \"$FLYWAY_DEV_PERSONAL_CASCADE_ENABLED\" \"$*\" > \"$CAPTURE_PATH\"\n"
        )
        (self.directory / "gradlew").chmod(0o700)

    def invoke(self, *, url_suffix="one", environment="dev", branch="refs/heads/dev", flag="true", operation="MIGRATE"):
        capture = self.directory / f"capture-{url_suffix}"
        variables = os.environ.copy()
        variables.update(
            DB_JDBC_URL=f"jdbc:postgresql://test-host:6543/{url_suffix}",
            DB_USERNAME=f"synthetic-user-{url_suffix}",
            DB_PASSWORD=f"synthetic-password-{url_suffix}",
            ENVIRONMENT=environment,
            FLYWAY_DEV_PERSONAL_CASCADE_ENABLED=flag,
            FLYWAY_OPERATION=operation,
            GITHUB_ACTIONS="true",
            GITHUB_REF=branch,
            CAPTURE_PATH=str(capture),
        )
        result = subprocess.run(
            ["bash", "migrate.sh"], cwd=self.directory, env=variables,
            text=True, capture_output=True, check=False,
        )
        return result, capture

    def test_dev_환경값은_구성캐시없이_매번_전달된다(self):
        for suffix, operation in (("one", "MIGRATE"), ("two", "CHECK")):
            result, capture = self.invoke(url_suffix=suffix, operation=operation)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(
                capture.read_text().splitlines(),
                [f"jdbc:postgresql://test-host:5432/{suffix}",
                 f"synthetic-user-{suffix}", f"synthetic-password-{suffix}",
                 "dev", "true",
                 f"--no-daemon --no-configuration-cache :infra:flyway{operation.title()}"],
            )

    def test_비dev_환경이나_다른_브랜치는_Gradle을_실행하지_않는다(self):
        for environment, branch, flag in (
            ("prod", "refs/heads/main", "true"),
            ("dev", "refs/heads/main", "true"),
            ("dev", "refs/heads/dev", "invalid"),
        ):
            result, capture = self.invoke(environment=environment, branch=branch, flag=flag)
            self.assertNotEqual(result.returncode, 0)
            self.assertFalse(capture.exists())
            self.assertNotIn("synthetic-password", result.stderr)

    def test_dev_마이그레이션만_전용_suffix를_활성화한다(self):
        workflow = WORKFLOW.read_text()
        dev = workflow.split("  migrate-dev:", 1)[1].split("  migrate-prod:", 1)[0]
        prod = workflow.split("  migrate-prod:", 1)[1].split("  deploy-dev:", 1)[0]
        self.assertIn("environment:\n      name: dev", dev)
        self.assertIn('ENVIRONMENT: dev', dev)
        self.assertIn('FLYWAY_DEV_PERSONAL_CASCADE_ENABLED: "true"', dev)
        self.assertIn('test "${GITHUB_REF}" = "refs/heads/dev"', dev)
        self.assertNotIn("FLYWAY_DEV_PERSONAL_CASCADE_ENABLED", prod)
        self.assertNotIn("ENVIRONMENT: dev", prod)


if __name__ == "__main__":
    unittest.main()
