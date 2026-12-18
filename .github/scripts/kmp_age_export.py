#!/usr/bin/env python3
"""Seal KMP test packages for one independently verified owner hybrid ML-KEM-768 + X25519 recipient."""
import argparse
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


def package_windows_image(repo, out):
    matches = list((repo / "composeApp/build/compose/binaries/main/app").rglob("BeyGram-KMP.exe"))
    need(len(matches) == 1, "Expected exactly one Windows launcher in the Compose image.")
    image = matches[0].parent
    need((image / "runtime").is_dir() and (image / "app").is_dir(), "Windows runtime or application is missing.")
    with zipfile.ZipFile(out, "x", zipfile.ZIP_DEFLATED) as z:
        for path in sorted(image.rglob("*")):
            if path.is_file():
                z.write(path, path.relative_to(image.parent))


def assemble(checkout, work, meta):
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
        target = ":composeApp:createDistributable" if meta["target"] == "windows" else ":androidApp:assembleRelease"
        wrapper = project / ("gradlew.bat" if os.name == "nt" else "gradlew")
        signing.run((wrapper, target, "--no-daemon", "--no-build-cache", "--no-configuration-cache",
                     "-Pkotlin.incremental=false", "-Pkotlin.compiler.execution.strategy=in-process"),
                    cwd=project, env=env, timeout=1500, message="Private packaging failed (no credential-bearing logs were retained).")
        for key in signing.TELEGRAM + (signing.EMBED,):
            env.pop(key, None)
        if meta["target"] == "windows":
            package_windows_image(project, payload)
        else:
            unsigned = project / "androidApp/build/outputs/apk/release/androidApp-release-unsigned.apk"
            need(unsigned.is_file(), "Expected an unsigned Android release package.")
            shutil.move(unsigned, payload)
        (work / "receipt.json").write_text(json.dumps(dict(meta, payload_sha256=signing.digest(payload))), encoding="utf-8")
    finally:
        archive.unlink(missing_ok=True)
        for path in (project, gradle, build_temp):
            if path.exists():
                shutil.rmtree(path)


def wrap_bundle(out, payload, name, sha):
    with zipfile.ZipFile(out, "x", zipfile.ZIP_STORED) as z:
        z.write(payload, name)
        z.writestr("BUILD-COMMIT.txt", sha + "\n")
        z.writestr("SHA256SUMS.txt", signing.digest(payload) + "  " + name + "\n")


def finish(work, output, recipient, meta):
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
        signing.sign_apk(payload, package, signing.load_values(None, signing.SIGNING), work)
    else:
        package = payload
    wrap_bundle(temp, package, PAYLOAD_NAME[meta["target"]], meta["commit"])
    seal_payload(age_tool(work), recipient, temp, cipher)
    output.mkdir(mode=0o700, parents=False)
    shutil.move(cipher, output / final_name)


def cleanup():
    # Deletion is restricted to this workflow's fixed scratch name on its disposable runner.
    check_hosted_identity(os.environ)
    root = Path(os.environ.get("RUNNER_TEMP", ""))
    need(root.is_absolute() and root.is_dir(), "Private runner work directory is unavailable.")
    work = root / WORKSPACE
    need(not work.is_symlink(), "Refusing to delete an unexpected linked workspace.")
    if work.is_dir():
        shutil.rmtree(work)
    need(not work.exists(), "Private runner workspace was not cleaned.")


def self_test():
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


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("prepare", "assemble", "finish", "cleanup", "self-test"))
    parser.add_argument("--target", choices=("android", "windows"))
    args = parser.parse_args()
    try:
        if args.action == "self-test":
            self_test()
        elif args.action == "cleanup":
            cleanup()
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
    except (OSError, ValueError, UnicodeError, KeyError, tarfile.TarError, zipfile.BadZipFile):
        print("Encrypted export input or filesystem validation failed.", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
