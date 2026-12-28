# Manual unread chat marker (Stable parity candidate)

Reference: read-only BeyGram Android 0.0.9.0, `776251b25e893456757954c0369eefd44b9913b8`.

- `ChatActionsSheet.kt:94,140–147` offers «Не прочитано» only when unreadCount=0 and the manual marker is false.
- `ChatsScreen.kt:1210–1224,1912–1913,1937–1943,2042–2054` uses count OR manual marker; a manually marked chat without unread messages shows a 10dp dot, not a fake count. ArchiveScreen.kt:83,126 has only read action, not Mark unread.
- `TdLibTelegramRepository.kt:1170–1171,3086–3087,4395,4790–4791` uses ToggleChatIsMarkedAsUnread(true), native UpdateChatIsMarkedAsUnread and native Chat data.

KMP: FolderChatItem/UiChat carry the distinct native flag. Existing chat projections propagate it across Main, folders and Archive; compact and wide row dot (accessible «Отмечен непрочитанным») shown when count=0 and flag=true. The ordinary count and order/pin are unchanged. Main/custom menu marks only an explicitly selected read row. No mark-unread action in Archive, no mass action.

The controller reserves the exact current chat, verified owner/client/epoch/probe, list/selection version, and native GetChat before dispatch. One absolute true RPC under the native identity gate; fresh GetChat or newer native Update confirms the marker. Never infer success from Ok, never retry an uncertain RPC automatically. A newer native update fences a stale readback. The mutation does not send ViewMessages/OpenChat or change the Ghost read policy. Explicit mark-read/clearing via the original authorized read flow, swipe actions, mute-specific dot color and mass actions are outside this narrow candidate; incoming native false updates are rendered immediately.

Tests: ChatListUnreadNativeTest exercises actual native JSON fixture, Main/custom identity, exact mark true, update/no-update confirmation, ack-only failure, count preservation, stale native responses and Ready hold, no read/view; ChatListUnreadAppTest exercises production compact/wide App menu and dot with native fixture; ChatListUnreadAndroidTest separately verifies Android compact actual App UI with offline gateway fixture. PNG and test XML emitted by CI. No live Telegram account or physical device proof. CI pending.
