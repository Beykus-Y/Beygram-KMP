import importlib.util
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("builder", Path(__file__).parents[1] / "scripts/kmp_build.py")
builder = importlib.util.module_from_spec(spec)
spec.loader.exec_module(builder)


class BuildInputsTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)

    def test_dotenv_does_not_evaluate_shell_or_expand_other_keys(self):
        p = self.root / ".env"
        p.write_bytes(b'\xef\xbb\xbf# test\r\nTELEGRAM_API_ID=42\r\n'
                      b'ANDROID_KEY_PASSWORD="  $HOME=#$(touch never)  "\r\nMP3_SALT=unrelated\r\n')
        self.assertEqual(builder.parse_env(p, {"ANDROID_KEY_PASSWORD"}),
                         {"ANDROID_KEY_PASSWORD": "  $HOME=#$(touch never)  "})
        self.assertFalse((self.root / "never").exists())

    def test_duplicate_and_invalid_values_do_not_echo_secret(self):
        p = self.root / ".env"
        p.write_text("ANDROID_KEY_PASSWORD=fake-private-marker\nANDROID_KEY_PASSWORD=duplicate\n")
        with self.assertRaisesRegex(builder.BuildError, "Duplicate") as error:
            builder.parse_env(p, set(builder.SIGNING))
        self.assertNotIn("fake-private-marker", str(error.exception))
        p.write_text('ANDROID_KEY_PASSWORD="fake-private-marker\n')
        with self.assertRaisesRegex(builder.BuildError, "Malformed local env quoting") as error:
            builder.parse_env(p, set(builder.SIGNING))
        self.assertNotIn("fake-private-marker", str(error.exception))

    def test_gradle_child_env_never_inherits_signing_or_provider_credentials(self):
        with patch.dict(os.environ, {k: "synthetic" for k in builder.OMIT}, clear=False):
            self.assertFalse(builder.OMIT.intersection(builder.clean_env()))

    def test_rejects_bad_base64_empty_and_oversized_keystores(self):
        self.assertEqual(builder.decode_keystore("AAAB"), b"\0\0\1")
        for value in ("not-base64", "", "YWFh" * 17_000):
            with self.assertRaises(builder.BuildError):
                builder.decode_keystore(value)

    def test_unsigned_input_is_bound_to_commit_and_bytes(self):
        apk = self.root / "unsigned.apk"
        apk.write_bytes(b"fixture")
        meta = self.root / "checkout.json"
        sha = "a" * 40
        meta.write_text(json.dumps(builder.receipt(apk, sha)))
        builder.verify_receipt(apk, meta, sha)
        with self.assertRaisesRegex(builder.BuildError, "reviewed checkout"):
            builder.verify_receipt(apk, meta, "b" * 40)
        apk.write_bytes(b"same-length tamper")
        with self.assertRaisesRegex(builder.BuildError, "reviewed checkout"):
            builder.verify_receipt(apk, meta, sha)


if __name__ == "__main__":
    unittest.main()
