"""The resolver opens the provider-neutral KEK, so OpenBao-protected metadata can be decrypted."""

import json
import os
import tempfile
import unittest
from unittest.mock import MagicMock, patch

from airbyte_secure_codec.kms import RemoteKek
from source_attachment.config import Config
from source_attachment.errors import AttachmentFatalError
from source_attachment.resolver import RecordResolver

BAO_PROFILE = {
    "provider": "openbao-transit",
    "kms_key_uri": "openbao://transit_test/keys/test-key",
    "dek_algorithm": "AES-256-GCM",
    "payload_version": 1,
}
GCP_PROFILE = {
    "provider": "gcp-kms",
    "kms_key_uri": "gcp-kms://projects/p/locations/global/keyRings/r/cryptoKeys/k",
    "dek_algorithm": "AES-256-GCM",
    "payload_version": 1,
}


def config():
    return {
        "database": {"dsn": "postgresql://test.invalid/db"},
        "source_instance_id": "test-instance",
        "source_type": "http",
        "authentication": {"type": "bearer", "token": "PRIVATE-TEST-TOKEN"},
        "allowed_hosts": ["localhost"],
        "allow_private_network": True,
    }


MAPPINGS = {
    "version": 1,
    "mappings": {
        "test": {
            "source_type": "http",
            "schema": "metadata",
            "table": "issues",
            "raw_id_column": "_airbyte_raw_id",
            "columns": ["fields"],
            "attachment_path": "/fields/attachment",
            "reader_mapping": {"version": 2, "raw_id_column": "_airbyte_raw_id", "fields": []},
        }
    },
}


class ResolverKekTest(unittest.TestCase):
    def profiles_file(self, profiles):
        with tempfile.NamedTemporaryFile("w", suffix=".json", delete=False) as handle:
            self.addCleanup(os.unlink, handle.name)
            json.dump({"version": 1, "profiles": profiles}, handle)
        return handle.name

    def resolver(self, profiles, env=None):
        path = self.profiles_file(profiles)
        environment = {"AIRBYTE_ATTACHMENT_PROFILES_PATH": path, **(env or {})}
        with patch.dict(os.environ, environment), patch("airbyte_secure_codec.reader.RowDecryptor") as decryptor:
            resolver = RecordResolver(Config.parse(config()), MagicMock(), MAPPINGS)
        return resolver, decryptor

    def build(self, env=None, **extra):
        """RecordResolver with a profiles file and a patched row decryptor, mappings from `extra`."""
        profiles = self.profiles_file({"pii-bao-v1": BAO_PROFILE})
        environment = {"AIRBYTE_ATTACHMENT_PROFILES_PATH": profiles, **(env or {})}
        with patch.dict(os.environ, environment), patch("airbyte_secure_codec.reader.RowDecryptor"):
            return RecordResolver(Config.parse({**config(), **extra}), MagicMock())

    def mappings_file(self, document):
        with tempfile.NamedTemporaryFile("w", suffix=".json", delete=False) as handle:
            self.addCleanup(os.unlink, handle.name)
            json.dump(document, handle)
        return handle.name

    def test_mappings_come_from_the_source_configuration_without_a_mounted_file(self):
        resolver = self.build({"AIRBYTE_ATTACHMENT_MAPPINGS_PATH": "/does/not/exist.json"}, mappings=MAPPINGS)
        self.assertEqual(MAPPINGS["mappings"], resolver.mappings)
        resolver.close()

    def test_configuration_mappings_win_over_the_mounted_file(self):
        other = {"version": 1, "mappings": {"other": MAPPINGS["mappings"]["test"]}}
        resolver = self.build({"AIRBYTE_ATTACHMENT_MAPPINGS_PATH": self.mappings_file(other)}, mappings=MAPPINGS)
        self.assertEqual({"test"}, set(resolver.mappings))
        resolver.close()

    def test_the_mounted_file_is_still_the_fallback(self):
        resolver = self.build({"AIRBYTE_ATTACHMENT_MAPPINGS_PATH": self.mappings_file(MAPPINGS)})
        self.assertEqual({"test"}, set(resolver.mappings))
        resolver.close()

    def test_invalid_configuration_mappings_are_rejected(self):
        wrong_provider = {"version": 1, "mappings": {"test": {**MAPPINGS["mappings"]["test"], "source_type": "jira"}}}
        for bad in (
            {},
            {"version": 2, "mappings": MAPPINGS["mappings"]},
            {"version": 1, "mappings": {}},
            wrong_provider,
        ):
            with self.assertRaises(AttachmentFatalError) as raised:
                self.build(mappings=bad)
            self.assertEqual("INVALID_MAPPING", raised.exception.code)

    def test_default_kek_is_the_provider_neutral_factory(self):
        resolver, decryptor = self.resolver({"pii-bao-v1": BAO_PROFILE})
        try:
            self.assertIsInstance(resolver.remote, RemoteKek)
            self.assertIs(resolver.remote, decryptor.call_args.args[2])
        finally:
            resolver.close()

    def test_openbao_profile_uses_the_proxy_from_the_environment_and_never_google(self):
        env = {"AIRBYTE_OPENBAO_ADDR": "http://127.0.0.1:8100", "AIRBYTE_OPENBAO_ALLOW_INSECURE_HTTP": "true"}
        with patch("airbyte_secure_codec.crypto.GcpRemoteKek") as google:
            resolver, _ = self.resolver({"pii-bao-v1": BAO_PROFILE, "gcp": GCP_PROFILE}, env)
            try:
                with patch.dict(os.environ, env):
                    aead = resolver.remote(BAO_PROFILE)
                self.assertEqual("OpenBaoTransitAead", type(aead).__name__)
            finally:
                resolver.close()
        google.assert_not_called()

    def test_a_google_profile_still_opens_google_lazily(self):
        resolver, _ = self.resolver({"gcp": GCP_PROFILE})
        try:
            with patch("airbyte_secure_codec.crypto.GcpRemoteKek") as google:
                resolver.remote(GCP_PROFILE)
            google.assert_called_once_with()
        finally:
            resolver.close()


if __name__ == "__main__":
    unittest.main()
