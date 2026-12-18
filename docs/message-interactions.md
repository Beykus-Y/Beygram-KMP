# Message interactions

Isolated layer for message reply, reaction, forward and edit actions.

## Gateway (`composeApp`, commonMain)

Package `com.beykus.beygram.kmp.interactions`:

- `MessageInteractionsGateway` — public contract used by UI code.
- `TdMessageInteractions` — internal TDLib adapter (`SendMessage` with `InputMessageReplyToMessage`,
  `EditMessageText` / `EditMessageCaption`, `DeleteMessages`, `ForwardMessages`,
  `AddMessageReaction` / `RemoveMessageReaction`, `GetMessage`).

Open it from the existing wrapper without changing the `Telegram` interface:

```kotlin
val interactions = (gateway as TdGateway).messageInteractions()
```

## UI (`design-ui`, commonMain)

Package `com.beykus.beygram.kmp.ui.interactions`:

- `MessageContextMenuAnchor` — wrap any message bubble. Right click on Desktop and long press on Android
  open the context menu with quick reactions and actions (Reply, Copy, Edit, Forward, Delete).
- `MessageContextMenu` — standalone menu if the host already owns pointer handling.
- `MessageReplyEditBar` — place directly above the message composer.
- `MessageReactionBar` — place under a message bubble.
- `ForwardChatDialog` — pick a destination chat for forwarding.

### Integration points in the chat feed

1. Wrap the bubble with `MessageContextMenuAnchor(...)` and map `UiMessageAction` to
   `MessageInteractionsGateway` calls (`sendReply`, `copyText`, `editMessage`, `forwardMessage`,
   `deleteMessage`, `addReaction` / `removeReaction`).
2. Keep `replyDraft: UiReplyPreview?` (or edit draft) in the chat screen state and render
   `MessageReplyEditBar(replyDraft, onCancel = ...)` above the composer. On send, call `sendReply`
   when a reply is active, otherwise `editMessage` for an edit draft.
3. Render `MessageReactionBar(reactions, onReactionClick)` under the bubble; map
   `MessageReactionSummary` to `UiReaction` and call `removeReaction` when a chosen chip is tapped,
   otherwise `addReaction`.
4. Show `ForwardChatDialog(chats.map { UiForwardTarget(it.id, it.title, avatar = ...) }, ...)`
   when the Forward action is chosen and call `forwardMessage(fromChatId, messageId, targetChatId)`.
