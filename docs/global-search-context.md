# Exact global message result navigation

Reference: Android Stable 0.0.9.0, [776251b](https://github.com/Beykus-Y/BeyGram/tree/776251b25e893456757954c0369eefd44b9913b8) (read-only).
- [GlobalSearchScreen selection](https://github.com/Beykus-Y/BeyGram/blob/776251b25e893456757954c0369eefd44b9913b8/app/src/main/java/com/beykus/beygram/ui/screens/chats/GlobalSearchScreen.kt#L699-L707) passes the concrete chat/message pair.
- [BeyGramApp routing](https://github.com/Beykus-Y/BeyGram/blob/776251b25e893456757954c0369eefd44b9913b8/app/src/main/java/com/beykus/beygram/BeyGramApp.kt#L3274-L3296) preserves message identity and routes to conversation.
- [ChatScreen anchor/context](https://github.com/Beykus-Y/BeyGram/blob/776251b25e893456757954c0369eefd44b9913b8/app/src/main/java/com/beykus/beygram/ui/screens/chat/ChatScreen.kt#L1348-L1381) handles target positioning.
- Previous KMP main accepted chatId but discarded messageId. The candidate reuses the scoped historical-search contract rather than a second timeline.

Only a published exact result from the current search query/filter/request and positive verified account may initiate the operation. Native reads use the captured client, account epoch/probe and revision. The returned target must match both identifiers; the exact anchor and current authority are verified again before installation. Protected, secret, ephemeral, unsaved, scheduled or pending message contexts are rejected; global historical rows are text-only, without file/reply leases or Ghost archive writes. This does not claim a separate media-navigation or forum-topic implementation. Native read-only evidence is bound to the returned window and privacy/content revision; invalid results leave the source selection unchanged or restore it if a transition was pending.

The candidate suspends latest-history loading and composing while preparing/holding the historical window. Existing same-chat draft hold is reused; a different target draft is loaded only after explicit return to latest. Android system Back first returns to latest, then the original global-search view; Desktop also provides the existing Latest action. No new read/view/content-open/download/send operation is introduced by this route.

## Test evidence

Candidate test sources exercise the native protocol (exact anchor, foreign/missing/protected/secret/timer targets, stale owner/revision, deletion and no retention or transfer), Desktop actual App in wide/compact layout (stale search, missing target, exact historical context, draft preservation, Latest/Back, account switch), and Android actual App with synthetic typed TDLib transport (exact target, no automatic latest, hardware Back, no view/download/send). Workflow publishes actual rendered synthetic screenshots and XML. No real account, physical device, live provider, or platform-native Telegram network validation was performed; compile/CI of this detached candidate is pending.

Remaining: forum-topic-specific native navigation, contact-specific global query results, media/gallery grants on explicit authorized action, and physical-device verification.
