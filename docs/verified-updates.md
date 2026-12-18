# Stable app updates (KMP)

Updates never poll at startup. Android: long-press the app icon → **Updates** → **Check for updates**. Windows portable: **BeyGram → Check for updates…**. These paths make an anonymous request only to the official `Beykus-Y/Beygram-KMP` stable Releases endpoint. No Actions artifact, fork, prerelease, draft or “latest commit” serves as an update. A 404 means no stable release exists. Network failures are errors, not an *up-to-date* verdict.

## Android

Only release-mode Android 9+ installs can offer an APK. The feed must have `BeyGram-KMP-release.apk`, with the exact repository/tag path. After a separate download tap, validate installed/candidate application IDs, matching current signer sets, increasing versionCode, non-debuggable package, and versionName equal to the tag without `v`. A changed signer is refused even when the OS might accept a rotation. Bytes stay in app-private cache and the only URI grant is a read grant to the system installer. Opening it is a separate action; unknown-sources consent and installation remain under Android's control. Never uninstall or clear data to resolve a signer mismatch. No keystore, identity, release or account is provisioned by this change.

## Windows portable

New sessions live in `%APPDATA%\BeyGram-KMP\tdlib`. An existing populated `~/.beygram-kmp/tdlib` is reused **in place**; it is not copied, deleted, moved, or silently replaced by an empty login. If both locations contain distinct data, startup refuses to pick one. Close both apps and back up both directories before deciding which to use. Current KMP instances take an exclusive per-session lease. The native smoke entry point uses a fresh temporary profile instead.

A stable tag is `vMAJOR.MINOR.PATCH`. The catalog expects `BeyGram-KMP-Windows-x64.zip` (portable app directory at the root), `BeyGram-KMP-update-v1.txt`, and `BeyGram-KMP-update-v1.sig` (64 raw Ed25519 signature bytes over the complete ASCII manifest including its final LF):

```text
BeyGram-KMP update v1
repository=Beykus-Y/Beygram-KMP
release=vX.Y.Z
asset=BeyGram-KMP-Windows-x64.zip
size=<exact decimal ZIP byte count>
sha256=<64 lowercase hexadecimal digits>
```

The trust anchor is an Ed25519 **public** key (X509 SubjectPublicKeyInfo DER, base64) compiled into `WINDOWS_RELEASE_KEY_SPKI`. An owner designation and separate code review are required to populate it. **There is intentionally no key in this revision. Windows update install fails closed**; an ordinary release digest is not a signature, and a key delivered by the same feed is not trusted. Do not copy a signing private key to the client or to PR jobs.

Where enabled, the user confirms an update before any download or restart. The client verifies the independent manifest, size, hash and bounded ZIP tree; staging is next to the *actual* portable executable. NTFS-style owner/DACL checks must establish that only the current owner, SYSTEM, local Administrators or TrustedInstaller can write the app and transaction, or replace them via ancestors. The bundled ACL check is run from installed bytes before any helper is written, and again before handoff. Public-writable drives, FAT/exFAT, unverifiable paths and policy failures require manual update; permissions are never relaxed. Writable personal directories only; no protected/system/data locations or unmanaged extra files at the root. The exact bundled Concentus redistribution notice is retained. Both logical and canonical paths are compared in both directions against roaming and legacy sessions, including redirected or not-yet-created folders. The bundled local Windows helper waits for a separate, transaction-local GO signal and normal shutdown; canceled or late helpers may not replace anything. It verifies the staged files again, renames directories on the same volume, and requires a unique token-bound native/window smoke and actual launcher package-version match to the signed tag both before the switch and after relocation. The ordinary portable smoke marker remains unchanged. No script is fetched/executed from Releases, no elevation or execution-policy bypass. The helper is compatible with ordinary PowerShell 5.1; policy may legitimately block it.

The switch consists of two directory renames, not one globally atomic operation. If validation or native startup fails, the helper restores the entire previous image. If the machine loses power mid-switch, the sibling `.beygram-update-*/previous` is retained. Close both programs and restore that directory to the original `BeyGram-KMP` location if necessary; never move/delete profile data. After successful update, backups are retained for deliberate manual cleanup. Local same-user/administrator tampering with an already installed application is outside this trust boundary.
