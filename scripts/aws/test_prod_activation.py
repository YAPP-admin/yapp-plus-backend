"""Guard activation resource ownership, isolation, and IAM policy size limits."""
import json
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


class ProdActivationTest(unittest.TestCase):
    def setUp(self):
        self.template = json.loads((ROOT / 'infrastructure/aws/prod-activation-bootstrap.json').read_text())
        self.resources = self.template['Resources']

    def test_keys_and_empty_secrets_are_retained_without_secret_material(self):
        self.assertEqual(sum(r['Type'] == 'AWS::KMS::Key' for r in self.resources.values()), 2)
        self.assertEqual(sum(r['Type'] == 'AWS::SecretsManager::Secret' for r in self.resources.values()), 2)
        for resource in self.resources.values():
            if resource['Type'] in ('AWS::KMS::Key', 'AWS::SecretsManager::Secret'):
                self.assertEqual(resource['DeletionPolicy'], 'Retain')
                self.assertEqual(resource['UpdateReplacePolicy'], 'Retain')
                self.assertNotIn('SecretString', resource['Properties'])
                self.assertNotIn('GenerateSecretString', resource['Properties'])

    def test_existing_roles_bucket_and_firebase_are_not_redeclared(self):
        types = [r['Type'] for r in self.resources.values()]
        self.assertNotIn('AWS::IAM::Role', types)
        self.assertNotIn('AWS::S3::Bucket', types)
        names = [r['Properties'].get('Name') for r in self.resources.values()]
        self.assertNotIn('yappplus-prod-notification-firebase', names)
        self.assertIn('NotificationFirebaseSecretArn', self.template['Parameters'])
        self.assertIn('ArtifactBucketName', self.template['Parameters'])
        for resource in self.resources.values():
            properties = resource['Properties']
            if resource['Type'] in ('AWS::IAM::Policy', 'AWS::IAM::ManagedPolicy'):
                self.assertNotEqual(properties.get('PolicyName'), 'manage-yappplus-prod')
                self.assertTrue(all(role in ['yappplus-prod-deploy', 'yappplus-prod-cloudformation-execution']
                                    for role in properties.get('Roles', [])))

    def test_no_dev_or_unresolved_template_references(self):
        text = json.dumps(self.template)
        self.assertNotIn('yappplus-dev', text)
        names = set(self.resources) | set(self.template['Parameters'])
        for reference in re.findall(r'\$\{([^}]+)\}', text):
            self.assertTrue(reference.startswith('AWS::') or reference.split('.')[0] in names, reference)
        def check(value):
            if isinstance(value, dict):
                if 'Ref' in value:
                    self.assertTrue(value['Ref'].startswith('AWS::') or value['Ref'] in names, value)
                if 'Fn::GetAtt' in value:
                    target = value['Fn::GetAtt']
                    self.assertIn(target.split('.')[0] if isinstance(target, str) else target[0], self.resources)
                for item in value.values(): check(item)
            elif isinstance(value, list):
                for item in value: check(item)
        check(self.template)

    def test_boundary_uses_exact_keys_and_covers_all_runtime_paths(self):
        boundary = self.resources['ProdActivationLambdaBoundary']['Properties']['PolicyDocument']
        text = json.dumps(boundary)
        for expected in ['ProdNotificationKey.Arn', 'ProdAppleCredentialKey.Arn', 'ProdApplePrivateKeySecret',
                         'ProdNotificationHmacSecret', 'NotificationFirebaseSecretArn',
                         'yappplus-prod-notification-dispatch', 'yappplus-prod-apple-revoke', 'sqs:SendMessage']:
            self.assertIn(expected, text)
        self.assertNotIn('key/*', text)

    def test_cf_supplements_are_managed_and_fit_each_document_quota(self):
        cf_policies = []
        for resource in self.resources.values():
            props = resource['Properties']
            if 'yappplus-prod-cloudformation-execution' in props.get('Roles', []):
                self.assertEqual(resource['Type'], 'AWS::IAM::ManagedPolicy')
                cf_policies.append(props['ManagedPolicyName'])
            if resource['Type'] == 'AWS::IAM::ManagedPolicy':
                size = len(json.dumps(props['PolicyDocument'], separators=(',', ':')))
                self.assertLessEqual(size, 6144, props['ManagedPolicyName'])
        self.assertEqual(len(cf_policies), 2)
        self.assertEqual(len(set(cf_policies)), 2)


if __name__ == '__main__':
    unittest.main()
