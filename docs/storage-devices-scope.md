# Storage and Devices settings capability

This change builds on PR #24 without enabling routes in the app. A follow-up should mount only
under settings while the exact current TDLib gateway is authorized. Reuse the gateway across
settings navigation and dismiss the routes if authorization is lost; keep navigation and styling
from the Appearance change. Do not mount these screens from a login, conversation, or music route.

- **Storage:** read-only estimated media, database, language and logs totals from
  `GetStorageStatisticsFast`. No app-initiated directory traversal, cache optimizer, retention
  policy, uploads/database changes or manual cleanup is exposed on Android, Desktop or iOS.
  At the [pinned TDLib revision](https://github.com/tdlib/td/blob/fb93d53452290a7d3baa471e0e527e2a81e3411d/tdutils/td/utils/port/path.cpp#L604-L621),
  directory enumeration on Windows can follow directory reparse points. A file-type allowlist
  alone does not demonstrate containment. A later cleanup must verify an app-owned,
  re-downloadable file's provenance and scope without scanning untrusted paths.
- **Devices:** single-device sign-out only. The originally displayed account, current-device
  identifier, and non-current target must match a fresh account-bound response just before sending.
  Closing settings does not cancel an in-flight sign-out. The UI deadline only changes the notice.
  After sending, an absent target from the same authorized list is the verification criterion, not
  a generic Ok. No retries while the outcome is uncertain; a read-only refresh can reconcile it.
  TDLib itself can replay a user-confirmed single-device request after process restart. A new
  gateway always requires a fresh list and fresh confirmation, and never resets all sessions.
  TTL, unconfirmed sign-in and permissions are displayed, not changed by this slice.
- IP/location live in device details only; no storage or session error displays raw native errors,
  and models redact their string representations. Do not enable native informational/verbose
  logging, which can include authorization responses.

The targeted tests use synthetic responses and a virtual clock. They do not make real Telegram
session changes or delete files.
