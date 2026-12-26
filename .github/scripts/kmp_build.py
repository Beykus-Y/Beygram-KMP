#!/usr/bin/env python3
"""Build a confidential local package or verify signing in an isolated hosted job."""
import argparse
import base64
import binascii
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess as sp
import sys
import time
import tarfile
import tempfile
import zipfile

TELEGRAM = ("TELEGRAM_API_ID", "TELEGRAM_API_HASH")
SIGNING = ("ANDROID_KEYSTORE_BASE64", "ANDROID_KEYSTORE_PASSWORD",
           "ANDROID_KEY_ALIAS", "ANDROID_KEY_PASSWORD")
PROVIDER = ("OAUTH_CLIENT_ID", "OAUTH_CLIENT_SECRET", "MP3_SALT", "SIGN_KEY")
EMBED = "BEYGRAM_EMBED_TELEGRAM_APP_IDENTITY"
OMIT = set(TELEGRAM + SIGNING + PROVIDER + (EMBED, "GITHUB_TOKEN", "GH_TOKEN",
    "ACTIONS_RUNTIME_TOKEN", "GIT_DIR", "GIT_WORK_TREE", "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS",
    "GRADLE_OPTS", "PYTHONPATH", "PYTHONHOME"))
COMMIT = re.compile(r"[0-9a-f]{40}")
MAX_APK = 300 * 1024 * 1024


class BuildError(Exception):
    """Fixed diagnostic only; values and process output never go to logs."""


def need(condition, reason):
    if not condition:
        raise BuildError(reason)


def parse_env(path, wanted):
    if not wanted or path is None:
        return {}
    with path.open("rb") as file:
        raw = file.read(160 * 1024 + 1)
    need(len(raw) <= 160 * 1024, "Local env file is too large.")
    data = {}
    seen = set()
    for line in raw.decode("utf-8-sig").splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        name, sep, value = line.partition("=")
        name = name.strip()
        need(sep and re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]*", name), "Malformed local env assignment.")
        need(name not in seen, "Duplicate local env assignment.")
        seen.add(name)
        if name not in wanted:
            continue
        value = value.strip()
        if value[:1] in ('"', "'"):
            need(len(value) >= 2 and value[-1] == value[0], "Malformed local env quoting.")
            value = value[1:-1]
        need(not any(ord(c) < 32 or ord(c) == 127 for c in value), "Invalid control character in local env.")
        data[name] = value
    return data


def load_values(path, names):
    local = parse_env(path, set(names))
    found = {name: os.environ.get(name, local.get(name, "")) for name in names}
    need(all(found.values()), "Required build variables are missing.")
    need(not any(any(ord(c) < 32 or ord(c) == 127 for c in v) for v in found.values()),
         "Invalid control character in build variables.")
    return found


def clean_env():
    return {k: v for k, v in os.environ.items() if k.upper() not in OMIT}


def run(args, *, env=None, cwd=None, timeout=90, message, capture=False, quiet=True):
    try:
        p = sp.run([str(x) for x in args], cwd=cwd, env=clean_env() if env is None else env,
                   stdout=sp.PIPE if capture else (sp.DEVNULL if quiet else None),
                   stderr=sp.DEVNULL if quiet else None, timeout=timeout, check=False)
    except (OSError, sp.TimeoutExpired):
        raise BuildError(message) from None
    need(p.returncode == 0, message)
    return p.stdout if capture else None


def checkout_sha(root):
    sha = run(("git", "rev-parse", "HEAD"), cwd=root, message="Cannot read checkout SHA.", capture=True)
    sha = sha.decode("ascii").strip()
    need(COMMIT.fullmatch(sha), "Invalid checkout SHA.")
    return sha


def digest(path):
    need(path.is_file() and not path.is_symlink() and 0 < path.stat().st_size <= MAX_APK,
         "Invalid or oversized APK or ZIP.")
    with path.open("rb") as fh:
        return hashlib.file_digest(fh, "sha256").hexdigest()


def tools_dir(sdk):
    sdk = sdk or os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    need(sdk, "Set ANDROID_HOME to the installed Android SDK.")
    directory = Path(sdk) / "build-tools" / "36.0.0"
    need(directory.is_dir(), "Install Android SDK build-tools;36.0.0 first.")
    return directory


def decode_keystore(encoded):
    need(len(encoded) <= 65536, "Encoded keystore exceeds the size limit.")
    try:
        result = base64.b64decode(encoded, validate=True)
    except (ValueError, binascii.Error):
        raise BuildError("Invalid keystore Base64. Use unwrapped standard Base64.") from None
    need(0 < len(result) <= 49152, "Invalid decoded keystore size.")
    return result


def sign_apk(source, destination, values, scratch, sdk=None):
    need(not destination.exists(), "Refusing to overwrite an existing signed APK.")
    directory = tools_dir(sdk)
    windows = os.name == "nt"
    align = directory / ("zipalign.exe" if windows else "zipalign")
    signer = directory / ("apksigner.bat" if windows else "apksigner")
    # Call the official launcher jar on Windows so a nontrivial alias never goes through cmd.exe.
    launcher = (Path(os.environ["JAVA_HOME"]) / "bin" / "java.exe"
                if windows and "JAVA_HOME" in os.environ else "java")
    sign_prefix = [launcher, "-jar", directory / "lib" / "apksigner.jar"] if windows else [signer]
    encoded = values[SIGNING[0]]
    alias = values[SIGNING[2]]
    need(len(alias) <= 256, "Android signing alias is invalid.")
    need(all(len(values[name]) <= 4096 for name in (SIGNING[1], SIGNING[3])),
         "Android signing credential is too long.")
    aligned = scratch / "aligned.apk"
    key = scratch / "key"
    run((align, "-P", "16", "-f", "4", source, aligned), message="Could not align the unsigned APK.")
    key_fd = os.open(key, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
    env = clean_env()
    env["KMP_TEMPORARY_STORE_PASSWORD"] = values[SIGNING[1]]
    env["KMP_TEMPORARY_KEY_PASSWORD"] = values[SIGNING[3]]
    try:
        with os.fdopen(key_fd, "wb") as fh:
            fh.write(decode_keystore(encoded))
        if os.name == "nt":
            restrict_windows_file(key)
        run((*sign_prefix, "sign", "--ks", key, "--ks-key-alias", alias,
             "--ks-pass", "env:KMP_TEMPORARY_STORE_PASSWORD",
             "--key-pass", "env:KMP_TEMPORARY_KEY_PASSWORD", "--v4-signing-enabled", "false",
             "--out", destination, aligned), env=env, message="APK signing failed; check the key settings.")
    finally:
        key.unlink(missing_ok=True)
        aligned.unlink(missing_ok=True)
        env.pop("KMP_TEMPORARY_STORE_PASSWORD", None)
        env.pop("KMP_TEMPORARY_KEY_PASSWORD", None)
    run((*sign_prefix, "verify", destination), message="APK signature verification failed.")
    run((align, "-c", "-P", "16", "4", destination), message="Signed APK alignment verification failed.")


def receipt(source, commit):
    need(COMMIT.fullmatch(commit), "Invalid expected checkout SHA.")
    return {"commit": commit, "sha256": digest(source)}


def verify_receipt(source, manifest, sha):
    need(manifest.is_file() and not manifest.is_symlink() and manifest.stat().st_size <= 512,
         "Invalid unsigned-input manifest.")
    expected = receipt(source, sha)
    current = json.loads(manifest.read_text(encoding="utf-8"))
    need(current == expected, "Unsigned APK receipt does not match the reviewed checkout.")


def restrict_windows_file(path):
    """Replace inherited Windows ACLs on a temporary secret file with a current-user-only DACL."""
    env = clean_env()
    env["KMP_PRIVATE_FILE"] = str(path)
    script = r"""
$ErrorActionPreference = 'Stop'
$id = [Security.Principal.WindowsIdentity]::GetCurrent().User
$acl = New-Object System.Security.AccessControl.FileSecurity
$acl.SetAccessRuleProtection($true, $false)
$rule = New-Object System.Security.AccessControl.FileSystemAccessRule($id, 'FullControl', 'Allow')
$acl.AddAccessRule($rule)
Set-Acl -LiteralPath $env:KMP_PRIVATE_FILE -AclObject $acl
"""
    run(("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script),
        env=env, message="Could not restrict temporary signing material on Windows.")


def check_private_parent(parent):
    if os.name != "nt":
        need(parent.stat().st_mode & 0o077 == 0, "Output parent must be private (chmod 700).")
        return
    env = clean_env()
    env["KMP_CHECK_PRIVATE_OUTPUT"] = str(parent)
    exercise = r"""
$ErrorActionPreference = 'Stop'
$id = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
$acl = Get-Acl -LiteralPath $env:KMP_CHECK_PRIVATE_OUTPUT
if ($acl.GetOwner([Security.Principal.SecurityIdentifier]).Value -ne $id) { exit 1 }
$known = @($id, 'S-1-5-18', 'S-1-5-32-544')
foreach ($rule in $acl.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier])) {
    if ($rule.AccessControlType -eq 'Allow' -and $known -notcontains $rule.IdentityReference.Value) { exit 1 }
}
exit 0
"""
    run(("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", exercise),
        env=env, message="Windows output parent must be owned privately by this user, System and Administrators only.")


def export_private(output, files, sha):
    need(output.is_absolute() and not output.exists(), "Choose a new absolute output directory.")
    output.mkdir(mode=0o700, parents=False)
    hashes = []
    for source in files:
        fp = output / source.name
        with source.open("rb") as inp, os.fdopen(os.open(fp, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600), "wb") as out:
            shutil.copyfileobj(inp, out)
        hashes.append(digest(fp) + "  " + fp.name)
    (output / "BUILD-COMMIT.txt").write_text(sha + "\n", encoding="ascii")
    (output / "SHA256SUMS.txt").write_text("\n".join(hashes) + "\n", encoding="ascii")


def remove_disposable_tree(path):
    need(not path.is_symlink(), "Refusing to delete an unexpected linked workspace.")
    if not path.exists():
        return
    if os.name != "nt":
        shutil.rmtree(path)
        return
    # JDK images may carry write-protected files, and Windows scanner/process handles can
    # outlive WaitForExit briefly. Retry boundedly without leaving a plaintext package behind.
    def retry_readonly(action, filename, exc):
        if not isinstance(exc, PermissionError) or os.path.islink(filename):
            raise exc
        os.chmod(filename, 0o700)
        action(filename)
    for attempt in range(7):
        try:
            if path.exists():
                shutil.rmtree(path, onexc=retry_readonly)
            return
        except OSError:
            if attempt == 6:
                raise
            time.sleep(min(2.0, 0.3 * (attempt + 1)))


def package_windows_image(checkout, repo, work, out, sha):
    # Reuse the canonical portable packaging, exact native launch, and dependency checks.
    # A git archive itself has no .git; permit this manifest lookup against the reviewed checkout.
    need(checkout_sha(checkout) == sha, "Windows package checkout has moved.")
    git_dir = run(("git", "rev-parse", "--absolute-git-dir"), cwd=checkout,
                          capture=True, message="Cannot read Windows packaging commit provenance.")
    git_metadata = Path(git_dir.decode("utf-8").strip())
    need(git_metadata.is_absolute() and git_metadata.is_dir(), "Invalid Windows packaging commit provenance.")
    smoke = work / "windows-native"
    smoke.mkdir(mode=0o700)
    env = {k: v for k, v in clean_env().items()
           if not k.startswith(("ACTIONS_", "GITHUB_", "RUNNER_", "KMP_EXPORT_"))}
    env.update({"GIT_DIR": str(git_metadata), "GIT_WORK_TREE": str(repo), "RUNNER_TEMP": str(smoke),
                "TEMP": str(smoke), "TMP": str(smoke)})
    try:
        # Never forward launcher stdout/stderr from an image built with an embedded identity.
        run(("pwsh", "-NoProfile", "-File", repo / ".github/scripts/package-windows.ps1"),
                    cwd=repo, env=env, timeout=250,
                    message="Canonical Windows packaging or native launcher smoke failed.")
        packaged = repo / "out" / "windows"
        archive = packaged / "BeyGram-KMP-Windows-x64.zip"
        proof = packaged / "STARTUP-PROOF.txt"
        need(proof.is_file() and proof.stat().st_size <= 80 and
             proof.read_text(encoding="utf-8") == "window-visible; TDLib=1.8.71",
             "Canonical Windows launcher smoke proof is missing.")
        commit = packaged / "BUILD-COMMIT.txt"
        need(commit.is_file() and commit.stat().st_size <= 64 and
             commit.read_text(encoding="ascii").strip() == sha, "Wrong Windows package provenance.")
        sums = packaged / "SHA256SUMS.txt"
        need(sums.is_file() and sums.stat().st_size <= 200 and
             sums.read_text(encoding="ascii").strip() == digest(archive) + "  " + archive.name,
             "Windows packager integrity receipt did not match its ZIP.")
        shutil.move(archive, out)
        print("Canonical Windows ZIP was natively launched and its exact digest verified.", flush=True)
    finally:
        remove_disposable_tree(smoke)



def owner_build(args, root):
    need(checkout_sha(root) == args.commit and COMMIT.fullmatch(args.commit),
         "Checkout must match the explicitly reviewed commit.")
    need(args.target == "android" or (os.name == "nt" and not args.sign),
         "Windows portable needs Windows; Android signing is only for the Android target.")
    output = args.out.resolve()
    need(root not in output.parents and output != root, "Use a private output directory outside the git checkout.")
    need(not output.exists() and output.parent.is_dir(), "Provide a new output directory under an existing private directory.")
    check_private_parent(output.parent)
    # Extract the reviewed committed tree, not dirty or untracked project files. Use a disposable Gradle home.
    with tempfile.TemporaryDirectory(prefix="beygram-kmp-owner-") as work:
        area = Path(work)
        archive = area / "source.tar"
        repo = area / "checkout"
        run(("git", "archive", "-o", archive, args.commit), cwd=root,
            message="Could not export the reviewed checkout.")
        repo.mkdir(mode=0o700)
        with tarfile.open(archive) as tar:
            tar.extractall(repo, filter="data")
        archive.unlink()
        env = clean_env()
        env["GRADLE_USER_HOME"] = str(area / "gradle")
        if args.embed_telegram:
            env.update(load_values(args.env_file, TELEGRAM))
            env[EMBED] = "1"
        target = ":androidApp:assembleRelease" if args.target == "android" else ":composeApp:createDistributable"
        wrapper = repo / ("gradlew.bat" if os.name == "nt" else "gradlew")
        run((wrapper, target, "--no-daemon", "--no-build-cache", "--no-configuration-cache",
             "-Pkotlin.incremental=false", "-Pkotlin.compiler.execution.strategy=in-process"),
            cwd=repo, env=env, timeout=2400, message="Private build failed (no credential-bearing logs were retained).")
        for name in TELEGRAM + (EMBED,):
            env.pop(name, None)
        if args.target == "android":
            source = repo / "androidApp/build/outputs/apk/release/androidApp-release-unsigned.apk"
            need(source.is_file(), "Expected an unsigned release APK.")
            final = area / ("BeyGram-KMP-owner-signed.apk" if args.sign else "BeyGram-KMP-owner-unsigned.apk")
            if args.sign:
                sign_apk(source, final, load_values(args.env_file, SIGNING), area, args.sdk)
            else:
                shutil.copyfile(source, final)
        else:
            final = area / "BeyGram-KMP-owner-Windows-x64.zip"
            package_windows_image(root, repo, area, final, args.commit)
        export_private(output, [final], args.commit)
    print("Private build exported. Compare BUILD-COMMIT.txt and SHA256SUMS.txt before use.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="action", required=True)
    owner = commands.add_parser("owner-build")
    owner.add_argument("--target", choices=("android", "windows"), required=True)
    owner.add_argument("--out", type=Path, required=True)
    owner.add_argument("--commit", required=True)
    owner.add_argument("--env-file", type=Path)
    owner.add_argument("--sdk")
    owner.add_argument("--embed-telegram", action="store_true")
    owner.add_argument("--sign", action="store_true")
    for action in ("stage-input", "verify-signing"):
        p = commands.add_parser(action)
        p.add_argument("--apk", type=Path, required=True)
        p.add_argument("--manifest", type=Path, required=True)
        p.add_argument("--commit", required=True)
        if action == "verify-signing":
            p.add_argument("--sdk")
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[2]
    try:
        if args.action == "owner-build":
            owner_build(args, root)
        else:
            need(checkout_sha(root) == args.commit, "Workflow checkout does not match expected SHA.")
            if args.action == "stage-input":
                args.manifest.write_text(json.dumps(receipt(args.apk, args.commit)) + "\n", encoding="ascii")
            else:
                verify_receipt(args.apk, args.manifest, args.commit)
                runner = os.environ.get("RUNNER_TEMP") or None
                with tempfile.TemporaryDirectory(prefix="kmp-sign-", dir=runner) as temp:
                    scratch = Path(temp)
                    sign_apk(args.apk, scratch / "disposable-signed.apk", load_values(None, SIGNING), scratch, args.sdk)
                print("Verified alignment and Android APK signature; discarded signed output without exporting it.")
    except BuildError as e:
        print(str(e), file=sys.stderr)
        return 1
    except (OSError, ValueError, UnicodeError, tarfile.TarError, zipfile.BadZipFile):
        print("Build input or filesystem validation failed.", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
