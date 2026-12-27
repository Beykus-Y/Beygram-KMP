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

    def test_public_application_config_requires_all_six_and_filters_other_credentials(self):
        pair = {"TELEGRAM_API_ID":"42","TELEGRAM_API_HASH":"0"*32}
        complete = dict(pair, **{name:"fixture-"+name for name in builder.PROVIDER})
        extra = {name:"synthetic-marker" for name in builder.SIGNING + ("GH_TOKEN",)}
        self.assertEqual(builder.required_public_application_config(dict(complete, **extra)),
                         dict(complete, **{builder.EMBED:"1"}))
        for name in builder.PUBLIC_APPLICATION:
            with self.assertRaises(builder.BuildError) as error:
                builder.required_public_application_config(dict(complete, **{name:" "}))
            self.assertIn(name, str(error.exception))
            self.assertNotIn("fixture-", str(error.exception))
        for env in (dict(complete, TELEGRAM_API_ID="2147483648"),
                    dict(complete, TELEGRAM_API_HASH="synthetic-marker"),
                    dict(complete, SIGN_KEY="synthetic-marker\n")):
            with self.assertRaises(builder.BuildError) as error:
                builder.required_public_application_config(env)
            self.assertNotIn("synthetic-marker", str(error.exception))

    def test_public_application_event_is_exact_main_or_owner_dispatch(self):
        commit = "a"*40
        repo = "Beykus-Y/Beygram-KMP"
        valid = {"GITHUB_ACTIONS":"true","GITHUB_EVENT_NAME":"push",
                 "GITHUB_REPOSITORY":repo,"GITHUB_REF":"refs/heads/main",
                 "GITHUB_WORKFLOW_REF":repo+"/.github/workflows/portable-build.yml@refs/heads/main",
                 "GITHUB_ACTOR":"Beykus-Y","GITHUB_TRIGGERING_ACTOR":"Beykus-Y","GITHUB_SHA":commit}
        builder.check_public_application_event(valid, commit, commit, "android")
        manual = dict(valid, GITHUB_EVENT_NAME="workflow_dispatch")
        builder.check_public_application_event(manual, commit, commit, "windows")
        for key in ("GITHUB_ACTIONS","GITHUB_EVENT_NAME","GITHUB_REPOSITORY","GITHUB_REF",
                    "GITHUB_WORKFLOW_REF","GITHUB_ACTOR","GITHUB_TRIGGERING_ACTOR","GITHUB_SHA"):
            with self.assertRaises(builder.BuildError):
                builder.check_public_application_event(dict(manual, **{key:"other"}), commit, commit, "android")
        with self.assertRaises(builder.BuildError):
            builder.check_public_application_event(valid, commit, "b"*40, "linux")
        builder.check_public_application_event(dict(valid,
            GITHUB_WORKFLOW_REF=repo+"/.github/workflows/ios-ipa.yml@refs/heads/main"), commit, commit, "ios")
        with self.assertRaises(builder.BuildError):
            builder.check_public_application_event(valid, commit, commit, "ios")

    def test_generated_application_receipt_is_exact_and_errors_are_redacted(self):
        vals = builder.required_public_application_config(dict(
            {name:'fixture-$-"' for name in builder.PROVIDER},
            TELEGRAM_API_ID="42",TELEGRAM_API_HASH="0"*32))
        base = self.root / "composeApp/build/generated"
        id_path = base / "telegramIdentity/com/beykus/beygram/kmp/BuildTelegramAppIdentity.kt"
        y_path = base / "yandex/kotlin/com/beykus/beygram/kmp/YandexBuildConfig.kt"
        for path in (id_path,y_path):
            path.parent.mkdir(parents=True)
        id_path.write_text('internal fun embeddedTelegramIdentity(): TelegramAppIdentity? = TelegramAppIdentity(42, "' + "0"*32 + '")\n')
        escaped = r'fixture-\$-\"'
        y_path.write_text("\n".join('const val ' + k + ': String = "' + escaped + '"' for k in builder.PROVIDER))
        builder.verify_generated_application_config(self.root, vals)
        y_path.write_text("synthetic-marker")
        with self.assertRaises(builder.BuildError) as error:
            builder.verify_generated_application_config(self.root, vals)
        self.assertNotIn("synthetic-marker", str(error.exception))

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
