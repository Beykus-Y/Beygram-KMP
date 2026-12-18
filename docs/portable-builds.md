# Test builds for Windows and Android

Run **Portable test builds** under Actions on your selected ref. Open the completed run and download its artifacts.
Each artifact includes `BUILD-COMMIT.txt` (the exact checked-out commit) and `SHA256SUMS.txt`. These are CI test builds, not a signed production release. Verify hashes after downloading. On Windows use `Get-FileHash -Algorithm SHA256 -LiteralPath <file>`; on Linux/macOS use `sha256sum -c SHA256SUMS.txt` or `shasum -a 256 -c SHA256SUMS.txt`.

- **Windows x64:** extract the entire inner ZIP, then run `BeyGram-KMP.exe` from the extracted application directory. Keep its `app` and `runtime` alongside the executable. There is no installer and no separate Java dependency. This app stores its session in `~/.beygram-kmp/tdlib`, not next to the executable.
- **Android:** `BeyGram-KMP-debug.apk` uses a CI-only Android debug key. It uses independent application ID `com.beykus.beygram.kmp.sandbox`, not the original app. Debug signing keys can differ between runs: a signature error is not a reason to uninstall an existing app or erase a session. The separate unsigned release APK is not directly installable; signing and production distribution are outside this workflow.

For real use, obtain your own Telegram application API ID and hash at [my.telegram.org](https://my.telegram.org), then enter them locally on the app's first screen, followed by your phone number, activation code and two-step password if requested. Do not share them with logs, CI, or screenshots. Never point the app at an existing Telegram or BeyGram database. CI opens login screens from an empty session and does not validate real authentication or message delivery.

## Sending a file in the test build

Open the intended chat, select **Attach file**, choose one readable local file, then tap **Send file**. Choosing a file alone never sends it. Files are sent as documents (including images/video selected this way), with a 32 MiB test-build cap. On Android the app requests access to the selected document through the system picker, not all files. It copies the selected data into an app-private, non-backed-up outbox capped at 128 MiB and 64 files, keeping attempted uploads available for TDLib's background read. TDLib terminal confirmations release staged copies; the app restores recorded pending copies after restart. Only stale never-submitted drafts can be pruned by age. A request with an unknown outcome retains its copy and is not automatically retried. Don't erase the app’s data while an upload is pending.
