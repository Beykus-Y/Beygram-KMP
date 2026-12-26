#!/usr/bin/env python3
"""Seal KMP test packages for one independently verified owner hybrid ML-KEM-768 + X25519 recipient."""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import shutil
import stat
import subprocess as sp
import sys
import tarfile
import tempfile
import urllib.request
import zipfile

sys.dont_write_bytecode = True
import kmp_build as signing

REPOSITORY = "Beykus-Y/Beygram-KMP"
WORKFLOW_REF = REPOSITORY + "/.github/workflows/kmp-owner-export.yml@refs/heads/main"
AGE_VERSION = "v1.4.0"
RELEASE_SOURCE = "https://github.com/FiloSottile/age/releases/download/" + AGE_VERSION + "/"
AGE_PINS = {
    "linux": ("age-v1.4.0-linux-amd64.tar.gz", 19429511,
              "63d2f666efd5456eff86c956449ecb322f2b6eb6c5a5af4714ebb318650867cd"),
    "windows": ("age-v1.4.0-windows-amd64.zip", 20272849,
                "127128b0b996b289f83515cf623665c720260cbfbb3546fbf5954e5f50b7b45f"),
}
# Hybrid scheme: 1216 raw key bytes, padded to 1946 Bech32 digits, plus six checksum digits.
RECIPIENT = re.compile(r"age1pq1[qpzry9x8gf2tvdw0s3jn54khce6mua7l]{1952}")
FINGERPRINT = re.compile(r"[0-9a-f]{64}")
RUN_NUMBER = re.compile(r"[0-9]{1,24}")
AGE_HEADER = b"age-encryption.org/v1\n"
WORKSPACE = "beygram-owner-export-work"
RESULT = "beygram-owner-export-ciphertext"
BUNDLE_NAME = {
    "android": "BeyGram-KMP-Android-signed.zip.age",
    "windows": "BeyGram-KMP-Windows-x64.zip.age",
}
PAYLOAD_NAME = {
    "android": "BeyGram-KMP-Android-signed.apk",
    "windows": "BeyGram-KMP-Windows-x64.zip",
}
need = signing.need


def recipient_checked(recipient, fingerprint):
    need(RECIPIENT.fullmatch(recipient) and FINGERPRINT.fullmatch(fingerprint),
         "Expected a canonical age v1.4 hybrid public recipient and its lowercase SHA-256.")
    need(hashlib.sha256(recipient.encode("ascii")).hexdigest() == fingerprint,
         "The approved recipient fingerprint does not match the environment.")
    return recipient


def exact_download(out, basename, expected_size, sha):
    h = hashlib.sha256()
    remaining = expected_size
    with urllib.request.urlopen(RELEASE_SOURCE + basename, timeout=30) as resp, out.open("xb") as f:
        while remaining:
            block = resp.read(min(remaining, 1024 * 1024))
            need(bool(block), "Incomplete age release download.")
            h.update(block)
            f.write(block)
            remaining -= len(block)
        need(not resp.read(1) and h.hexdigest() == sha, "Pinned age release checksum does not match.")


def install_age(out):
    machine = platform.machine().lower()
    need(machine in ("amd64", "x86_64"), "The pinned age package requires a hosted x64 runner.")
    kind = platform.system().lower()
    need(kind in AGE_PINS, "Unsupported age tool runner platform.")
    archive, size, fingerprint = AGE_PINS[kind]
    out.mkdir(mode=0o700, parents=False)
    downloader = out / archive
    try:
        exact_download(downloader, archive, size, fingerprint)
        suffix = ".exe" if kind == "windows" else ""
        known = ("age" + suffix, "age-keygen" + suffix)
        members = {("age/" + name): name for name in known}
        if kind == "windows":
            with zipfile.ZipFile(downloader) as zipped:
                for path, name in members.items():
                    info = zipped.getinfo(path)
                    need(info.file_size > 0 and info.file_size < 60 * 1024 * 1024 and not info.is_dir(),
                         "Invalid age archive component.")
                    with zipped.open(info) as inp, (out / name).open("xb") as dst:
                        shutil.copyfileobj(inp, dst)
        else:
            with tarfile.open(downloader) as tar:
                for path, name in members.items():
                    info = tar.getmember(path)
                    need(info.isfile() and 0 < info.size < 60 * 1024 * 1024, "Invalid age archive component.")
                    with tar.extractfile(info) as inp, (out / name).open("xb") as dst:
                        shutil.copyfileobj(inp, dst)
        for name in known:
            (out / name).chmod(stat.S_IRUSR | stat.S_IWUSR | stat.S_IXUSR)
        return out / known[0], out / known[1]
    finally:
        downloader.unlink(missing_ok=True)


def age_tool(work):
    return work / "age" / ("age.exe" if os.name == "nt" else "age")


def seal_payload(age, recipient, payload, output):
    need(payload.is_file() and not output.exists(), "Invalid encryption input or output.")
    signing.run((age, "-r", recipient, "-o", output, payload), timeout=160,
                message="Age encryption failed. No package was uploaded.")
    with output.open("rb") as f:
        need(f.read(len(AGE_HEADER)) == AGE_HEADER and output.stat().st_size > payload.stat().st_size,
             "Encrypted output verification failed.")


def check_hosted_identity(env):
    # Second fail-closed check alongside the workflow's job conditions.
    need(env.get("GITHUB_ACTIONS") == "true" and env.get("GITHUB_EVENT_NAME") == "workflow_dispatch"
         and env.get("GITHUB_REPOSITORY") == REPOSITORY and env.get("GITHUB_REF") == "refs/heads/main"
         and env.get("GITHUB_REF_PROTECTED") == "true" and env.get("GITHUB_WORKFLOW_REF") == WORKFLOW_REF
         and env.get("GITHUB_ACTOR") == "Beykus-Y" and env.get("GITHUB_TRIGGERING_ACTOR") == "Beykus-Y",
         "Owner export is allowed only in the reviewed protected-main dispatch.")


def run_info(checkout, target):
    env = os.environ
    check_hosted_identity(env)
    sha = env.get("KMP_EXPORT_COMMIT", "")
    need(signing.COMMIT.fullmatch(sha) and sha == env.get("GITHUB_SHA")
         and sha == signing.checkout_sha(checkout), "Export checkout is not the reviewed main commit.")
    recipient = recipient_checked(env.get("KMP_EXPORT_RECIPIENT", ""), env.get("KMP_EXPORT_FINGERPRINT", ""))
    run_id, attempt = env.get("GITHUB_RUN_ID", ""), env.get("GITHUB_RUN_ATTEMPT", "")
    need(RUN_NUMBER.fullmatch(run_id) and RUN_NUMBER.fullmatch(attempt), "Invalid export run identity.")
    embed = env.get("KMP_EXPORT_EMBED", "")
    need(embed in ("0", "1"), "Invalid export mode.")
    need(target == ("windows" if os.name == "nt" else "android"), "Incorrect export runner target.")
    root = Path(env.get("RUNNER_TEMP", ""))
    need(root.is_absolute() and root.is_dir(), "Private runner work directory is unavailable.")
    meta = {"commit": sha, "target": target, "run": run_id, "attempt": attempt, "embedded": embed,
            "recipient_sha256": env["KMP_EXPORT_FINGERPRINT"]}
    return root / WORKSPACE, root / RESULT, recipient, meta


def prepare(work, recipient, meta):
    need(not work.exists(), "This runner already contains an export workspace.")
    work.mkdir(mode=0o700)
    age, _ = install_age(work / "age")
    probe = work / "probe.txt"
    probe.write_bytes(b"recipient validation only")
    try:
        seal_payload(age, recipient, probe, work / "probe.age")
    finally:
        probe.unlink(missing_ok=True)
        (work / "probe.age").unlink(missing_ok=True)
    (work / "metadata.json").write_text(json.dumps(meta), encoding="utf-8")


def verify_metadata(work, current):
    path = work / "metadata.json"
    need(path.is_file() and path.stat().st_size <= 512 and json.loads(path.read_text(encoding="utf-8")) == current,
         "Export inputs changed during this run.")


def without_runner_controls():
    # Build child cannot alter Actions' later step env, output, or PATH files.
    return {k: v for k, v in signing.clean_env().items()
            if not k.startswith(("ACTIONS_", "GITHUB_", "RUNNER_", "KMP_EXPORT_"))}


def fixture_gradle_failure_kind(log):
    """Fixed diagnostics only: never return arbitrary compiler/runner stdout."""
    low = log.lower()
    for markers, category in (
        ((b"filename or extension is too long", b"filename too long", b"path too long"), "windows-path-length"),
        ((b"java heap space", b"outofmemoryerror", b"unable to create native thread"), "jvm-resource-exhaustion"),
        ((b"daemon disappeared", b"daemon has disappeared"), "gradle-daemon-stopped"),
        ((b"could not download", b"could not resolve", b"could not get resource"), "dependency-or-wrapper-download"),
        ((b"connection reset", b"connect timed out", b"read timed out", b"unknownhostexception"), "network-transport"),
        ((b"jpackage failed", b"execution failed for task ':composeapp:createdistributable'"), "native-packaging"),
        ((b"compilation error", b"compilekotlindesktop"), "kotlin-compilation"),
    ):
        if any(marker in low for marker in markers):
            return category
    return "unclassified"


def run_fixture_gradle(args, *, cwd, env, meta):
    # This code path is deliberately only for the public PR fixture. Even on
    # failure its temporary combined log stays private and only a fixed category
    # and numeric exit status escape; owner runs still discard all output.
    need(os.environ.get("GITHUB_ACTIONS") == "true" and
         os.environ.get("GITHUB_EVENT_NAME") == "pull_request" and
         os.environ.get("GITHUB_REPOSITORY") == REPOSITORY and
         meta["embedded"] == "0", "Public build diagnostics require the synthetic PR fixture.")
    protected = set(signing.TELEGRAM + signing.SIGNING + signing.PROVIDER)
    need(not any(value for k, value in os.environ.items() if k.upper() in protected) and
         not any(value for k, value in env.items() if k.upper() in protected),
         "Public fixture diagnostics refuse credentials.")
    try:
        with tempfile.TemporaryFile(mode="w+b") as output:
            result = sp.run([str(x) for x in args], cwd=cwd, env=env, stdout=output,
                            stderr=sp.STDOUT, timeout=1500, check=False)
            if result.returncode != 0:
                output.seek(max(0, output.tell() - 128 * 1024))
                kind = fixture_gradle_failure_kind(output.read(128 * 1024))
                raise signing.BuildError(f"Synthetic Gradle packaging failed: exit={result.returncode}, class={kind}.")
    except sp.TimeoutExpired:
        raise signing.BuildError("Synthetic Gradle packaging timed out.") from None
    except OSError:
        raise signing.BuildError("Synthetic Gradle packaging failed to launch.") from None


def assemble(checkout, work, meta, *, synthetic_fixture=False):
    verify_metadata(work, meta)
    archive, project, gradle, build_temp = [
        work / name for name in ("source.tar", "checkout", "gradle", "tmp")]
    payload = work / "payload.partial"
    try:
        env = without_runner_controls()
        signing.run(("git", "archive", "-o", archive, meta["commit"]), cwd=checkout, env=env,
                    message="Failed to export the verified checkout.")
        project.mkdir(mode=0o700)
        with tarfile.open(archive) as source:
            source.extractall(project, filter="data")
        archive.unlink()
        env["GRADLE_USER_HOME"] = str(gradle)
        build_temp.mkdir(mode=0o700)
        for key in ("TMPDIR", "TMP", "TEMP"):
            env[key] = str(build_temp)
        env[signing.EMBED] = meta["embedded"]
        if meta["embedded"] == "1":
            env.update(signing.load_values(None, signing.TELEGRAM))
        for provider_key in signing.PROVIDER:
            provider_val = os.environ.get(provider_key, "")
            if provider_val:
                need(not any(ord(c) < 32 or ord(c) == 127 for c in provider_val),
                     "Invalid control character in provider build variable.")
                env[provider_key] = provider_val
        target = ":composeApp:createDistributable" if meta["target"] == "windows" else ":androidApp:assembleRelease"
        wrapper = project / ("gradlew.bat" if os.name == "nt" else "gradlew")
        gradle_args = (wrapper, target, "--no-daemon", "--no-build-cache", "--no-configuration-cache",
                       "-Pkotlin.incremental=false", "-Pkotlin.compiler.execution.strategy=in-process")
        if synthetic_fixture:
            run_fixture_gradle(gradle_args, cwd=project, env=env, meta=meta)
        else:
            signing.run(gradle_args, cwd=project, env=env, timeout=1500,
                        message="Private packaging failed (no credential-bearing logs were retained).")
        for key in signing.TELEGRAM + signing.PROVIDER + (signing.EMBED,):
            env.pop(key, None)
        if meta["target"] == "windows":
            signing.package_windows_image(checkout, project, work, payload, meta["commit"])
        else:
            unsigned = project / "androidApp/build/outputs/apk/release/androidApp-release-unsigned.apk"
            need(unsigned.is_file(), "Expected an unsigned Android release package.")
            shutil.move(unsigned, payload)
        (work / "receipt.json").write_text(json.dumps(dict(meta, payload_sha256=signing.digest(payload))), encoding="utf-8")
    finally:
        archive.unlink(missing_ok=True)
        for path in (project, gradle, build_temp):
            if path.exists():
                signing.remove_disposable_tree(path)


def wrap_bundle(out, payload, name, sha):
    with zipfile.ZipFile(out, "x", zipfile.ZIP_STORED) as z:
        z.write(payload, name)
        z.writestr("BUILD-COMMIT.txt", sha + "\n")
        z.writestr("SHA256SUMS.txt", signing.digest(payload) + "  " + name + "\n")


def finish(work, output, recipient, meta, fixture_signer=None):
    verify_metadata(work, meta)
    payload = work / "payload.partial"
    receipt = work / "receipt.json"
    need(receipt.is_file() and receipt.stat().st_size <= 768 and
         json.loads(receipt.read_text(encoding="utf-8")) == dict(meta, payload_sha256=signing.digest(payload)),
         "Untrusted or stale payload receipt.")
    temp = work / "sealed-bundle.zip"
    final_name = BUNDLE_NAME[meta["target"]]
    cipher = work / final_name
    if meta["target"] == "android":
        package = work / "signed.apk"
        values = signing.load_values(None, signing.SIGNING) if fixture_signer is None else fixture_signer
        signing.sign_apk(payload, package, values, work)
    else:
        package = payload
    wrap_bundle(temp, package, PAYLOAD_NAME[meta["target"]], meta["commit"])
    seal_payload(age_tool(work), recipient, temp, cipher)
    output.mkdir(mode=0o700, parents=False)
    shutil.move(cipher, output / final_name)
    return signing.digest(package)


def cleanup():
    # Deletion is restricted to this workflow's fixed scratch name on its disposable runner.
    check_hosted_identity(os.environ)
    root = Path(os.environ.get("RUNNER_TEMP", ""))
    need(root.is_absolute() and root.is_dir(), "Private runner work directory is unavailable.")
    work = root / WORKSPACE
    need(not work.is_symlink(), "Refusing to delete an unexpected linked workspace.")
    if work.is_dir():
        signing.remove_disposable_tree(work)
    need(not work.exists(), "Private runner workspace was not cleaned.")


def self_test():
    for text, expected in (
        (b"secret fixture data\nFilename or extension is too long", "windows-path-length"),
        (b"java.lang.OutOfMemoryError: Java heap space", "jvm-resource-exhaustion"),
        (b"Could not resolve runtime dependencies", "dependency-or-wrapper-download"),
        (b"arbitrary confidential text", "unclassified"),
    ):
        need(fixture_gradle_failure_kind(text) == expected, "Fixture build diagnostic classifier mismatch.")
    fixture_env = {"GITHUB_ACTIONS": "true", "GITHUB_EVENT_NAME": "workflow_dispatch",
        "GITHUB_REPOSITORY": REPOSITORY, "GITHUB_REF": "refs/heads/main", "GITHUB_REF_PROTECTED": "true",
        "GITHUB_WORKFLOW_REF": WORKFLOW_REF, "GITHUB_ACTOR": "Beykus-Y", "GITHUB_TRIGGERING_ACTOR": "Beykus-Y"}
    check_hosted_identity(fixture_env)
    for name in fixture_env:
        try:
            check_hosted_identity(dict(fixture_env, **{name: "wrong"}))
        except signing.BuildError:
            continue
        raise signing.BuildError("Hosted identity check accepted invalid input.")
    with tempfile.TemporaryDirectory(prefix="kmp-age-fixture-") as raw:
        temp = Path(raw)
        age, gen = install_age(temp / "age")
        key, other = temp / "owner.key", temp / "wrong.key"
        for path in (key, other):
            signing.run((gen, "-o", path), message="Could not create a disposable test identity.")
        recipient = signing.run((gen, "-y", key), message="Could not read the public fixture recipient.",
                                capture=True).decode("ascii").strip()
        good = hashlib.sha256(recipient.encode("ascii")).hexdigest()
        need(recipient_checked(recipient, good) == recipient, "Recipient check rejected the fixture.")
        for candidate, fingerprint in ((recipient, "f" * 64), (recipient + "\n", good), ("age-plugin-invalid", good)):
            try:
                recipient_checked(candidate, fingerprint)
            except signing.BuildError:
                continue
            raise signing.BuildError("Recipient check accepted invalid input.")
        plain, strict_zip, cipher, decoded = [temp / p for p in ("fixture.bin", "test.zip", "test.zip.age", "verified.zip")]
        plain.write_bytes(b"synthetic confidential payload\x00vanilla fixture")
        wrap_bundle(strict_zip, plain, "fixture.bin", "b" * 40)
        seal_payload(age, recipient, strict_zip, cipher)
        try:
            signing.run((age, "-d", "-i", other, "-o", temp / "wrong.zip", cipher),
                        message="Expected fixture permission failure.")
        except signing.BuildError:
            pass
        else:
            raise signing.BuildError("Ciphertext opened with the wrong fixture key.")
        signing.run((age, "-d", "-i", key, "-o", decoded, cipher), message="Fixture recipient could not decrypt the bundle.")
        need(decoded.read_bytes() == strict_zip.read_bytes(), "Decrypted fixture bundle is not byte-identical.")
    print("Approved fixture decrypted byte-for-byte; wrong key, recipient, fingerprint and workflow identity rejected.")


def decrypted_verified_payload(age, key, ciphertext, scratch, *, meta, expected):
    bundle = scratch / "verified-decrypted.zip"
    signing.run((age, "-d", "-i", key, "-o", bundle, ciphertext), timeout=160,
                message="The full sealed fixture package did not decrypt.")
    name = PAYLOAD_NAME[meta["target"]]
    result = scratch / name
    with zipfile.ZipFile(bundle) as z:
        need(set(z.namelist()) == {name, "BUILD-COMMIT.txt", "SHA256SUMS.txt"} and len(z.namelist()) == 3,
             "The decrypted archive has unexpected entries.")
        need(z.getinfo("BUILD-COMMIT.txt").file_size <= 64 and z.getinfo("SHA256SUMS.txt").file_size <= 256
             and 0 < z.getinfo(name).file_size <= signing.MAX_APK, "Invalid decoded fixture size.")
        need(z.read("BUILD-COMMIT.txt").decode("ascii").strip() == meta["commit"],
             "Decrypted fixture SHA does not match the reviewed checkout.")
        need(z.read("SHA256SUMS.txt").decode("ascii").strip() == expected + "  " + name,
             "Decrypted fixture digest receipt does not match the packaged bytes.")
        with z.open(name) as source, result.open("xb") as dest:
            shutil.copyfileobj(source,dest)
    need(signing.digest(result) == expected, "The decrypted package changed.")
    return result


def synthetic_signer(scratch):
    secret = "disposable-fixture-password"
    alias = "temporary-kmp-fixture"
    key = scratch / "disposable-fixture.p12"
    signing.run(("keytool", "-genkeypair", "-storetype", "PKCS12", "-alias", alias, "-keyalg", "RSA",
                 "-keysize", "2048", "-validity", "1", "-dname", "CN=Disposable CI fixture",
                 "-keystore", key, "-storepass", secret, "-keypass", secret),
                message="Could not create disposable Android signing fixture.")
    cert = signing.run(("keytool","-exportcert","-keystore",key,"-storepass",secret,"-alias",alias),
                       capture=True, message="Could not read the public fixture signing certificate.")
    return dict(zip(signing.SIGNING, (base64.b64encode(key.read_bytes()).decode("ascii"), secret, alias, secret))), hashlib.sha256(cert).hexdigest()


def package_fixture(checkout, target, fixture_apk_out):
    # This route never accepts a recipient, configured credentials, or an arbitrary output destination.
    env = os.environ
    need(env.get("GITHUB_ACTIONS") == "true" and env.get("GITHUB_EVENT_NAME") == "pull_request"
         and env.get("GITHUB_REPOSITORY") == REPOSITORY, "Only the public PR fixture may run this route.")
    need(not any(env.get(k) for k in signing.TELEGRAM + signing.SIGNING + signing.PROVIDER),
         "The public fixture must not receive repository credentials.")
    need(target == ("windows" if os.name == "nt" else "android"), "Incorrect fixture runner.")
    base = Path(env.get("RUNNER_TEMP", ""))
    need(base.is_absolute() and base.is_dir(), "Invalid fixture temporary directory.")
    sha = signing.checkout_sha(checkout)
    need(env.get("GITHUB_SHA") == sha, "Fixture must build the exact synthetic checkout.")
    with tempfile.TemporaryDirectory(prefix="kmp-sealed-e2e-", dir=base) as raw:
        scratch = Path(raw)
        age, gen = install_age(scratch / "fixture-age")
        key = scratch / "disposable-fixture.agekey"
        signing.run((gen,"-o",key), message="Could not create disposable age identity.")
        recipient = signing.run((gen,"-y",key),capture=True, message="Could not read the fixture public age key.").decode("ascii").strip()
        approved = hashlib.sha256(recipient.encode("ascii")).hexdigest()
        recipient_checked(recipient, approved)
        meta = {"commit":sha,"target":target,"run":env["GITHUB_RUN_ID"],
                "attempt":env["GITHUB_RUN_ATTEMPT"],"embedded":"0","recipient_sha256":approved}
        work, out = scratch / "work", scratch / "out"
        prepare(work, recipient, meta)
        assemble(checkout, work, meta, synthetic_fixture=True)
        if target == "android":
            values, cert_digest = synthetic_signer(scratch)
            expected = finish(work, out, recipient, meta, fixture_signer=values)
        else:
            expected = finish(work, out, recipient, meta)
        result = decrypted_verified_payload(age,key,out / BUNDLE_NAME[target],scratch,meta=meta,expected=expected)
        if target == "android":
            tools = signing.tools_dir(None)
            certs = signing.run((tools / "apksigner","verify","--print-certs",result),
                                capture=True, message="Could not verify the decrypted Android signature.")
            need(("Signer #1 certificate SHA-256 digest: " + cert_digest).encode("ascii") in certs,
                 "The decrypted APK was not signed by the disposable fixture identity.")
            signing.run((tools / "zipalign","-c","-P","16","4",result),
                        message="Decrypted signed fixture alignment was invalid.")
            if fixture_apk_out:
                exported = base / "kmp-age-fixture-decrypted.apk"
                with result.open("rb") as source, exported.open("xb") as destination:
                    shutil.copyfileobj(source,destination)
                need(signing.digest(exported) == expected, "Emulator fixture copy changed.")
            print("Real release APK signed, sealed, recovered, hash-checked and verified with disposable keys.")
        else:
            with zipfile.ZipFile(result) as portable:
                names = portable.namelist()
                need(sum(n.endswith("/BeyGram-KMP.exe") for n in names) == 1, "Decrypted portable launcher missing.")
                need(any("/runtime/" in n for n in names), "Decrypted Windows runtime missing.")
            print("Native-launched Windows ZIP sealed and recovered byte-for-byte, with bundled runtime.")
    print("Fixture inputs and keys removed; no build or ciphertext was uploaded.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("prepare", "assemble", "finish", "cleanup", "self-test", "package-fixture"))
    parser.add_argument("--target", choices=("android", "windows"))
    parser.add_argument("--stage-emulator-fixture", action="store_true")
    args = parser.parse_args()
    try:
        if args.action == "self-test":
            self_test()
        elif args.action == "cleanup":
            cleanup()
        elif args.action == "package-fixture":
            package_fixture(Path(__file__).resolve().parents[2],args.target,args.stage_emulator_fixture)
        else:
            checkout = Path(__file__).resolve().parents[2]
            work, output, recipient, meta = run_info(checkout, args.target)
            if args.action == "prepare":
                prepare(work, recipient, meta)
            elif args.action == "assemble":
                assemble(checkout, work, meta)
            else:
                finish(work, output, recipient, meta)
    except signing.BuildError as exc:
        print(str(exc), file=sys.stderr)
        return 1
    except (OSError, ValueError, UnicodeError, KeyError, tarfile.TarError, zipfile.BadZipFile) as exc:
        # Keep all hosted owner-run diagnostics redacted. Only the deliberately synthetic PR route
        # can expose a Python failure location; no owner credentials are mapped to that job.
        if args.action == "package-fixture" and not any(os.environ.get(k) for k in signing.TELEGRAM + signing.SIGNING + signing.PROVIDER):
            import traceback
            traceback.print_exc()
        print("Encrypted export input or filesystem validation failed.", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
