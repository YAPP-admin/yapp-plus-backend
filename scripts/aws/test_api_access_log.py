"""Offline contract check for the API Gateway access log format."""
import json
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


class ApiAccessLogTest(unittest.TestCase):
    def test_access_log_records_latency_without_query_or_credentials(self):
        text = (ROOT / "infrastructure/aws/template.yaml").read_text()
        access_log_format = re.search(r"AccessLogSettings:.*?Format: >-\n\s+(\{.*\})\n", text, re.DOTALL).group(1)
        self.assertEqual(
            {
                "requestId": "$context.requestId",
                "routeKey": "$context.routeKey",
                "httpMethod": "$context.httpMethod",
                "path": "$context.path",
                "status": "$context.status",
                "responseLatency": "$context.responseLatency",
                "integrationError": "$context.integrationErrorMessage",
            },
            json.loads(access_log_format),
        )


if __name__ == "__main__":
    unittest.main()
