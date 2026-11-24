"""Offline contract checks for the settlement IAM/cleanup composition."""
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


class SettlementInfrastructureTest(unittest.TestCase):
    def test_account_key_is_independent_of_fcm_enable_flag(self):
        text = (ROOT / "infrastructure/aws/template.yaml").read_text()
        condition = next(line for line in text.splitlines() if "HasSettlementAccountKey:" in line)
        self.assertIn("NotificationKmsKeyArn", condition)
        self.assertNotIn("EnableNotification", condition)
        self.assertIn('"kms:EncryptionContext:purpose": "afterparty-settlement-account/v1"', text)
        policy = text[text.index("PolicyName: settlement-account-encryption"):]
        policy = policy[:policy.index("- !Ref AWS::NoValue")]
        self.assertIn("!Ref NotificationKmsKeyArn", policy)
        self.assertNotIn('Resource: "*"', policy)

    def test_photo_version_read_and_cleanup_are_scoped_to_settlement_prefix(self):
        text = (ROOT / "infrastructure/aws/template.yaml").read_text()
        self.assertIn("PolicyName: read-settlement-photo-version", text)
        self.assertIn("s3:GetObjectVersion", text)
        self.assertIn("PolicyName: delete-settlement-photo-versions", text)
        self.assertIn('s3:prefix: "afterparty/settlements/*"', text)
        self.assertIn('${ImageBucket.Arn}/afterparty/settlements/*', text)
        self.assertIn("s3:DeleteObjectVersion", text)
        handler = (ROOT / "api/src/main/kotlin/backend/yappplus/lambda/TeamPhotoCleanupLambdaHandler.kt")
        if not handler.exists():
            handler = next((ROOT / "api/src/main/kotlin").rglob("TeamPhotoCleanupLambdaHandler.kt"))
        self.assertIn("settlement", handler.read_text().lower())

    def test_sensitive_account_cipher_is_never_copied_into_history(self):
        sql = (ROOT / "infra/src/main/resources/db/migration/V46__add_afterparty_settlement.sql").read_text()
        history = sql[sql.index("CREATE TABLE afterparty_settlement_payment_histories"):]
        self.assertNotIn("account_number", history)
        self.assertNotIn("account_holder", history)
        self.assertNotIn("encrypted_account_payload", history)


if __name__ == "__main__":
    unittest.main()
