# Native per-chat mute — Stable Android parity slice

Reference only, original BeyGram Android 0.0.9.0, commit
[776251b](https://github.com/Beykus-Y/BeyGram/tree/776251b25e893456757954c0369eefd44b9913b8).

- [ChatActionsSheet.kt 115–137](https://github.com/Beykus-Y/BeyGram/blob/776251b25e893456757954c0369eefd44b9913b8/app/src/main/java/com/beykus/beygram/ui/screens/chats/ChatActionsSheet.kt#L115-L137):
  «Выключить звук» / «Включить звук», a single toggle.
- [TdLibTelegramRepository.kt 815–823](https://github.com/Beykus-Y/BeyGram/blob/776251b25e893456757954c0369eefd44b9913b8/app/src/main/java/com/beykus/beygram/data/tdlib/TdLibTelegramRepository.kt#L815-L823):
  read GetChat; preserve the native ChatNotificationSettings object and
  change only useDefaultMuteFor=false, muteFor=Int.MAX_VALUE/0.
- [ChatMuteState.kt 35–95](https://github.com/Beykus-Y/BeyGram/blob/776251b25e893456757954c0369eefd44b9913b8/app/src/main/java/com/beykus/beygram/data/tdlib/ChatMuteState.kt#L35-L95):
  effective mute inherits Private/Group/Channel; a scope change affects
  inheriting chats, not chats with explicit settings.
- [ChatsScreen.kt 1955, 2019–2054](https://github.com/Beykus-Y/BeyGram/blob/776251b25e893456757954c0369eefd44b9913b8/app/src/main/java/com/beykus/beygram/ui/screens/chats/ChatsScreen.kt#L2019-L2054):
  16dp muted icon first in the preview row with 6dp trailing space, muted-color unread badge, unread timestamp stays accent, accessibility «Без уведомлений».
- [BeyGramApp.kt 2946–2975](https://github.com/Beykus-Y/BeyGram/blob/776251b25e893456757954c0369eefd44b9913b8/app/src/main/java/com/beykus/beygram/BeyGramApp.kt#L2946-L2975),
  [4462–4472](https://github.com/Beykus-Y/BeyGram/blob/776251b25e893456757954c0369eefd44b9913b8/app/src/main/java/com/beykus/beygram/BeyGramApp.kt#L4462-L4472):
  verified exact ordinary profile (not self, secret, protected, blocked,
  bot/deleted), no optimistic toggle. [ProfileScreen.kt 1337–1349](https://github.com/Beykus-Y/BeyGram/blob/776251b25e893456757954c0369eefd44b9913b8/app/src/main/java/com/beykus/beygram/ui/screens/profile/ProfileScreen.kt#L1337-L1349):
  «Звук» action with current status.
- ArchiveScreen has no mute action. The list marker may still reflect native
  settings on an archived row. No duration picker is invented for this action.

## Implementation and safety

Separate owner-scoped UI projection in notifications/OwnedChatMute.kt
reuses the existing notification scope mapping and effective-mute rule, without
changing automatic alert/reply/read policy. Its facts come only from exact
positive GetMe owner/client/epoch/probe, existing folder GetChat receipts and
native notification setting updates. If initial list rows were received before
positive identity, a bounded in-flight read obtains missing metadata. Each
verified list/profile re-entry or native hydration may recover an incomplete
prior read; a canceled view releases only its exact owner/token reservation.
Concurrent missing reads join one RPC. A failed/timeout receipt does not spin
or consume the row permanently. Three authoritative scope reads follow positive
verification, with the same deduped explicit re-entry recovery for unknown
inherited scope. The existing
background notifications controller's pre-verification state is not authority
for this UI. Unknown inherited scope or chat settings are not treated as false.

Each receipt carries a monotonic dispatch/observation stamp; newer full or
individual native settings (even equal values) fence delayed old results.
The same shared state drives compact/wide markers, context action, and the
profile action. A new Ready hold/account switch removes old authority and UI
facts. No extra reads for already-known ordinary rows. Settings changes require
a still-current menu/list membership or selected verified profile route, exact
view baseline and native positive identity. The fresh GetChat and inherited
scope preflight revalidate effective state. Private profile writes additionally
verify a fresh accessible regular user, not bot/deleted. Protected/block-list
updates revoke the profile capability; a fresh allowed snapshot is required
to restore it. The original setter's two fields are copied, all other
ChatNotificationSettings fields remain native values. The previous all-default
profile setter is removed from the native adapter. A single write at most,
bounded post-dispatch fresh GetChat or newer native update to confirm actual
explicit state; acknowledgement alone is not proof. No automatic retry of a
mutation, no SetScopeNotificationSettings, no read/view/send/open-content RPC.

## Verification and limitations

Common EngineTdFixture tests exercise actual typed TDLib JSON dispatch:
inherited Private/Group/Channel, explicit override, preservation of sound/
preview/story/mention/pinned settings, no-update readback, ack-only failure,
failure+native confirmation, stale route, owner hold, canceled missing row
read and cached-list re-entry, failed inherited scope recovery, concurrent
missing-read deduplication, and newer chat/scope receipts. Desktop compact/wide App tests use the actual menu and profile and
check real bell placement before preview and unread timestamp ink, and export PNGs; Android instrumentation uses the actual App over an offline
native fixture and exports row/menu PNGs. CI is required to verify these
tests and inspect the actual artifacts; none is a real account/device or
notification-sound test. Full per-chat notification preferences, story settings,
mute duration picker, original swipe/peek actions, Archive mutation, profile
full visual parity, and expiry timing/live TDLib behavior remain outside
this slice. The finite native mute duration is interpreted by the original
muteFor>0 rule; no local countdown is manufactured.
