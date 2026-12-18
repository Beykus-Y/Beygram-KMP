# Storage and Devices settings capability

This change builds on PR #24 without enabling routes in the app. A follow-up should mount only
under settings while the exact current TDLib gateway is authorized. Reuse the gateway across
settings navigation and dismiss the routes if authorization is lost; keep navigation and styling
from the Appearance change. Do not mount these screens from a login, conversation, or music route.

- **Storage:** all TDLib categories are estimates and most are read-only. The sole one-shot
  operation, after explicit confirmation, passes the exact downloaded-sticker type to TDLib.
  This version has no local sticker authoring/upload path. It keeps TDLib's recency immunity;
  retention settings, broad file GC, filesystem traversal, and automatic deletion are not exposed.
  Device/account data and the document outbox are not targets. Add a new scope only once its
  re-downloadability and isolation are established against the pinned TDLib API.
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
