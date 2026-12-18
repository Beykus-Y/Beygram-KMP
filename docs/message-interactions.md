# Message interaction contracts

Fresh TDLib `GetMessageProperties` are authoritative for each operation; the draft app doesn't make
menu visibility stand in for permission. An action uses its exact chat/message; compose hosts must reset
drafts and disable callback delivery on account/gateway/conversation changes using the supplied UI scope.
No mutation is fired by choosing a reply/edit mode, a forward row, or a delete scope.

- Forward accepts an explicitly confirmed destination chat. A known forum or channel direct-messages
  group without an explicit thread cannot be selected by this contract. TDLib must return exactly one
  nonfailed row belonging to that destination. Queued is not delivered; message send outcome events stay
  authoritative. No paid options are enabled.
- Delete requires an explicit `LocalOnly` or `Everyone`. Only native-permitted scopes are offered; do
  not advertise local-only where TDLib always revokes.
- Copy/forward fail closed on protected, ephemeral, restricted, and secret content or unknown chat
  kinds. Copy returns real nonblank text/caption only; the UI must not write to clipboard after a failed
  request or after its active scope changes.
- Reaction additions require the actual available ordinary non-premium reactions. Custom and paid
  reactions display separately, without click or payment affordances. Ordinary removal is limited to
  the chosen ordinary reaction.
- No raw TDLib failure text, message body, account state or secrets are logged. Cancellation propagates.

The offline fixture covers the real TDLib JSON boundary using generated messages, permissions and
destination responses; the Compose tests cover confirmation and click semantics. No real account data,
Telegram service mutation, physical device, or paid reaction was used.
