# Test builds, Telegram application identity and Android signing

The repository is public. Read access is enough to [download its Actions artifacts](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/download-workflow-artifacts); signing an APK or restricting who can launch a workflow does not make the artifact confidential.

## Public test distribution and anonymous proof builds

PRs, synthetic verification workflows and other untrusted refs do not read secrets. The downloadable anonymous Windows/Linux images and debug APKs still ask for the Telegram application ID and hash. Trusted main distributables explicitly approved by the owner (main pushes and owner dispatches) embed only the six named application configuration values through `portable-build.yml` and the unsigned device `ios-ipa.yml`; their artifact names end in `-AppConfig`. These public values are extractable. No Android signing keys/passwords or user login/session/PAT credentials are supplied. Read [portable-builds.md](portable-builds.md) for details and the difference between actual distribution and anonymous CI tests. These are engineering builds, not a production release. The Android package and storage are separate from BeyGram Android. Never uninstall or clear a package to get around an APK signature mismatch.

## Owner-local builds with a Telegram application identity

[Create an application with Telegram](https://core.telegram.org/api/obtaining_api_id) and use only that application's own ID/hash. Shipping those values in a binary makes them **extractable**; this does not authenticate a Telegram account. Phone, activation code, two-step password, sessions, and device data must never go into a build. On a fresh database an embedded identity starts at the phone screen; a missing, rejected or timed-out identity leaves the manual app ID/hash form available.

Copy `.env.example` to an ignored `.env` in a trusted local checkout, if needed. The script does **not** source it. Use one literal `NAME=value` per line; full single/double quotes preserve spaces, with no interpolation or escapes. Explicit process environment wins; never pass a value as a command argument or into a log. The signing keystore Base64 must be unwrapped standard Base64.

Run the owner-local script with Python 3.12+, Java 21, the compatible Android SDK for Android or PowerShell 7 on Windows x64 for its portable build, from a checkout you have reviewed. The input SHA must match the checkout; the script builds a fresh archive of the committed tree with a disposable Gradle home. The output must be a **new absolute directory** under an existing private parent outside Git. On Unix create the parent with mode 0700; on Windows its owner must be your current account and its ACL may grant access only to you, System and Administrators. Do not use shared/synced output folders.

```text
python3 .github/scripts/kmp_build.py owner-build --target android --commit <reviewed-sha> --env-file .env --embed-telegram --sign --out <new-absolute-directory>
python .github/scripts/kmp_build.py owner-build --target windows --commit <reviewed-sha> --env-file .env --embed-telegram --out <new-absolute-directory>
```

Android local signing requires Android SDK `build-tools;36.0.0`. Remove `--embed-telegram` for a manual-ID build; remove `--sign` to produce an **unsigned**, not directly installable APK. The only persisted outputs are explicitly exported packages and their commit/digests; the source staging and generated values are removed. The Windows package uses the same canonical native-launch smoke and notices as the public package. It does not configure Telegram application identity while testing. A Windows image bundles the JVM; extract all files before running `BeyGram-KMP.exe`. No local build is uploaded by this script.

Variable contract:

- `TELEGRAM_API_ID`, `TELEGRAM_API_HASH`: application identity only, optional on the explicit owner build. These enter the explicitly owner-approved public main distributables only; anonymous CI packages remain credential-free.
- `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`: only supplied during the signing operation. The keystore is decoded to a bounded, private temporary file, removed even on normal errors, and never cached, packaged or exported. Signing uses [Android apksigner](https://developer.android.com/tools/apksigner); its error output is suppressed in secret-bearing runs.
- `OAUTH_CLIENT_ID`, `OAUTH_CLIENT_SECRET`, `MP3_SALT`, `SIGN_KEY`: public application-level Yandex configuration in the approved trusted main distributables. The owner-local identity-only script retains its narrower behavior. Personal user tokens must never be embedded.

## Hosted owner signing check (verification, not delivery)

Protect `main` and configure the GitHub environment `beygram-kmp-owner-signing` to allow only `main` deployments. Prefer scoping the four signing secrets to that environment and an explicit owner-controlled approval; the workflow does not create, transfer or remove secrets. Repository-scoped secrets are also accessible to other trusted workflows according to GitHub settings; protection here is not a repository-wide audit.

The owner may dispatch **Owner Android signing verification (no signed upload)** on protected `main`, providing the reviewed current main SHA. For GitHub CLI with approved access, the equivalent is:

```text
gh workflow run kmp-owner-signing.yml --ref main -f reviewed_commit=<reviewed-sha>
```

Wrong branch, unprotected branch, wrong SHA or non-owner actor skips both jobs. The first job builds an anonymous unsigned APK without credentials and attaches only that file and its checkout/digest receipt. In a separate fresh signing job, only the last step receives the four signing variables. It checks the SHA/digest against the same run and checkout, aligns the APK, verifies its signature/alignment, and discards the signed APK and keystore. There is no signed, keystore-bearing or embedded-identity artifact in this workflow.

For a signed download, use the local owner export above or explicitly arrange a separately verified private destination. No destination is created or used by this workflow.
