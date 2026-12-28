# Участники реакций, read-only Stable slice

Read-only Android 0.0.9.0 reference `Beykus-Y/BeyGram@776251b25e893456757954c0369eefd44b9913b8`:
`app/.../ui/screens/chat/MessageReactions.kt:147–179` opens participants
by long press on non-paid reaction chips; `ReactionParticipantsDialog.kt:65–123`
filters all/emoji/custom, appends pages, deduplicates identity+reaction,
clears identities when access fails. Native `TdLibTelegramRepository.kt:1771–1790`
uses GetChat, GetMessage, then GetMessageAddedReactions with native page size
40, excludes protected/secret/canBeSaved=false/self-destruct/unavailable and paid.
`TdProfiles.kt:96–110` maps sender user/chat identity.

- KMP long press and accessible action share the real participant request
  on eligible non-paid chips. Ordinary emoji toggling is unchanged. Paid
  summaries are identified and never open this dialog.
- The user-selected dialog filters all/non-paid emoji/custom IDs. Exact native
  target and chat verified before every page, re-verified after resolving names.
  A captured client/owner/epoch/probe and existing bounded privacy/watch
  registry guard every RPC, response and UI commit. A changed receipt clears
  previous names; no replay on owner replacement or revoked privacy.
- List is names-only: no avatar grant/download, profile navigation, native
  mutation, read receipt or paid action. Unknown/inaccessible identities are
  shown as unavailable, not invented or exposed numerically. Native page
  size 40, cursor repeats stop, dedup by exact sender+reaction, explicit
  bounded 800 displayed rows. This is not full original participant avatar,
  profile navigation or Custom Emoji animation parity.
- Tests: ReactionParticipantsNativeTest verifies native path/filter/offset,
  exact metadata before listing, paid/wrong filters and duplicates, protected/
  TTL/disallowed entries, unrelated chat and same row revocation, held response
  across replacement probe; ReactionParticipantsAppTest exercises a real
  compact reaction chip long press, append, filter and removing old names
  on privacy revocation. Synthetic TDLib fixtures only; CI/real-device/account
  unverified at authoring.

Review hardening: sender chat/user dependencies are bounded per exact native session (800 total), registered before lookup and kept until close. A fresh same-sender denial or matching protected/TTL/user-inaccessible update retires previously displayed names; already known chat privacy facts prevent stale positive metadata from being queried. First unseen 404 or inaccessible identity is a placeholder, not a page failure. The selected native reaction capability/filter retiring closes the mounted sheet; changed receipts require a new session.

Sender user denials and native reaction-summary receipts now share the bounded owner/source/epoch ledger; a changed native filter receipt cannot be bypassed by a held positive message summary. The full message is checked before and after paging, and only current native non-paid membership is listed. Reaction-only exhaustion fails closed without disabling other pin/reply tooling.
