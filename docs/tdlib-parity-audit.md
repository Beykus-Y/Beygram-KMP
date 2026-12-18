# TDLib Engine Parity Audit: BeyGram (Android) vs Beygram-KMP

> Scope: file-by-file comparison of the TDLib data layer in `D:\Agents\BeyGram` (read-only Android reference) and `D:\Agents\Antigravity\Beygram-KMP` (KMP Desktop/Android/iOS), with a concrete migration plan for `perf/tdlib-engine-parity`.

---

## 1. TDLib Parameters & Storage Optimization

| Aspect | BeyGram Android (`data/tdlib/TdLibConfig.kt`, `TdLibTelegramRepository.kt`, `TdCacheMaintenance.kt`) | Beygram-KMP (`composeApp/.../TdGateway.kt`) | Gap & Action |
|---|---|---|---|
| `SetTdlibParameters` | Explicitly sets `useTestDc = false`, `databaseDirectory`, separate `filesDirectory`, `databaseEncryptionKey`, `useFileDatabase = true`, `useChatInfoDatabase = true`, `useMessageDatabase = true`, `useSecretChats = true`, `systemLanguageCode`, `deviceModel`, `systemVersion`, `applicationVersion` (`TdLibTelegramRepository.kt:3639-3655`). | Passes only `databaseDirectory`, `apiId`, `apiHash`, `useMessageDatabase = true`, `systemLanguageCode = "en"`, `deviceModel = "BeyGram KMP"`, `applicationVersion = "0.1.0"` (`TdGateway.kt:329-334`). Leaves `useFileDatabase` and `useChatInfoDatabase` at wrapper defaults. | Explicitly enable `useFileDatabase = true`, `useChatInfoDatabase = true`, `useMessageDatabase = true`, `useTestDc = false`, and set `use_storage_optimizer = true` option safely on start/configure (keeping `databaseDirectory` as root so existing `checkedChatMediaBytes` path validation remains 100% compatible). |
| Storage maintenance | `TdCacheMaintenance.kt` runs periodic storage optimization every 6h while authorized; failures are logged and non-fatal. | No automatic storage optimizer option or maintenance hook. | Enable TDLib's built-in `use_storage_optimizer` option (`SetOption("use_storage_optimizer", OptionValueBoolean(true))`) in `TdGateway.start()`/`configure()`, safe across Desktop/Android/iOS. |
| Network & connection state | `TelegramNetworkMonitor.kt` tracks `ConnectivityManager` routes and pushes `SetNetworkType`; `UpdateConnectionState` is tracked and logged. | `UpdateConnectionState` is ignored; no connection state exposure or reconnect awareness. | Track `UpdateConnectionState` in `TdGateway` (exposed as a `StateFlow` without breaking existing `Telegram` contract) so reconnect transitions can be observed cleanly. |

---

## 2. Chat List & Folders Loading

| Aspect | BeyGram Android (`TdLibTelegramRepository.kt`, `ChatListProjection.kt`, `CoalescedPublisher.kt`) | Beygram-KMP (`folders/TdChatFoldersController.kt`, `folders/ChatFoldersModels.kt`, `TdGateway.kt`) | Gap & Action |
|---|---|---|---|
| Initial & paginated loading | Calls `LoadChats(ChatListMain, 100)` and `LoadChats(ChatListArchive, 100)` until `TdApi.Error(404)` (`TdLibTelegramRepository.kt:3783-3788`). Per-folder `loadMoreFolderChats` uses `folderPageLocks` (`Mutex`) and `LoadChats(ChatListFolder(id), 100)`, treating 404 as `hasMore = false, loadedOnce = true` (`TdLibTelegramRepository.kt:770-798`). | `TdChatFoldersController.loadMorePage` sends `LoadChats(chatList, limit)` (404 → `hasMore = false`), then calls `GetChats(chatList, window)` and **sequentially** sends `GetChat(id)` for every chat ID in the entire window (`TdChatFoldersController.kt:197-220`), even for chats already cached! | Cache chats from `UpdateNewChat` and only fetch `GetChat` for IDs not yet in `chatCache` (and fetch missing chats concurrently in bounded batches instead of serial loop). Support `UpdateNewChat`, `UpdateChatPhoto`, `UpdateChatPosition`, `UpdateChatLastMessage`, `UpdateChatTitle`, `UpdateChatReadInbox`, `UpdateChatIsMarkedAsUnread`, and `ChatListArchive` tracking. |
| Burst throttling & recomposition storm protection | `CoalescedPublisher(chatListScope, 100L)` coalesces burst TDLib updates into a single publish per 100ms window using `AtomicBoolean` + `Mutex` (`CoalescedPublisher.kt:14-34`). | **None.** Every `UpdateChatPosition`, `UpdateChatLastMessage`, `UpdateChatTitle`, `UpdateChatReadInbox`, and background `GetChat` synchronously calls `publishLists()`, copying all chats and re-sorting Main + every folder on every single update! | Port KMP-safe `CoalescedPublisher` (using `kotlinx.atomicfu`/coroutine-safe lock) and `ChatListProjection` (incremental delta splicing, reference equality preservation so unchanged `StateFlow` lists never re-emit). Flush immediately on explicit `loadMore*`/`selectChatList` calls while coalescing burst updates (e.g. 60–100ms window). |
| Sorting & pins | `ChatListProjection.kt` maintains `main`, `archive`, and `folders` via `spliceRows` in `telegramListOrder` (pinned desc → order desc → id desc), preserving list identity when a list is untouched. | `orderedMainChats` / `orderedFolderChats` re-sort the full collection every time (`ChatFoldersModels.kt:91-95`). | Integrate incremental `ChatListProjection` into `TdChatFoldersController` while keeping `telegramChatListOrder` (`isPinned` desc, `order` desc, `id` desc) exact and deterministic. |

---

## 3. Chat History Pagination & Live Update Merging

| Aspect | BeyGram Android (`MessageHistoryStore.kt`, `TdLibTelegramRepository.kt:2895-2927`) | Beygram-KMP (`TdGateway.kt:364-428`, `ChatTimeline.kt`, `Telegram.kt:83-90`) | Gap & Action |
|---|---|---|---|
| Short-page multi-fetch | `requestHistory` loops up to `pagesLeft = 3` calls to `GetChatHistory(chatId, fromMessageId, 0, 50, false)` when TDLib returns a short local-cache page (`remaining > page.size && pagesLeft > 1`), preventing 1–3 message empty-looking opens (`TdLibTelegramRepository.kt:2907-2927`). | `TdGateway.historyPage` issues a single `GetChatHistory` call (`TdGateway.kt:364-398`). If TDLib only has 1–2 messages in local cache, the user sees a near-empty chat until manually scrolling/refreshing. | Add bounded multi-page fill (up to 3 requests while `accumulated < target` and cursor advances) in `TdGateway.historyPage` for both initial (`before == 0`) and older pages, without breaking `HistoryPage` contract or tests. |
| Deduplication & live merge | `MessageHistoryStore.kt` tracks `revision` + `changed[chatId]` so in-flight `GetChatHistory` snapshots never overwrite fresher `UpdateNewMessage` / `UpdateMessageContent` / `UpdateMessageSendSucceeded`. Handles temp→server ID replacement via `retiredIds` (`MessageHistoryStore.kt:94-148, 196-219`). | `ChatTimeline.kt` deduplicates by `id` + `contentRevision` and caps at `HISTORY_WINDOW_LIMIT = 250`, but has no temp→server ID retirement on `UpdateMessageSendSucceeded` and no direct live message splice; `Telegram.observeHistory` reloads 50 messages on every `changedChats` event. | Enhance `ChatTimeline` with `retireAndPut` / `replaceMessageId` (preventing duplicate pending+sent bubbles), fast-path splice/dedup preserving higher `contentRevision`, and cached `Chat` metadata in `TdGateway` to avoid redundant `GetChat` RPCs on every history page. |
| Empty bubbles & media resolution | Maps media + registers files immediately in `MediaFileStore` so thumbnails/previews resolve without waiting for extra round-trips. | `TdGateway.historyPage` calls `loadMediaChat(chat)` (`GetChat`) on every page and every `timelineRow` call; media files are only requested when UI collects `transferMedia`. | Reuse cached `allowedChats` / `lastReadOutboxMessageId` when already known (refreshing via `UpdateChatReadOutbox` / `UpdateChatHasProtectedContent` / `UpdateNewChat`), and prefetch thumbnails for loaded history rows. |

---

## 4. File & Media Download Engine

| Aspect | BeyGram Android (`MediaFileStore.kt`, `TdLibTelegramRepository.kt:2519-2685`) | Beygram-KMP (`ChatMediaDownloads.kt`, `TdGateway.kt:72-78`, `stickers/TdStickerAndVideoNoteController.kt:207-362`) | Gap & Action |
|---|---|---|---|
| Concurrency & Priority Scheduling | Uses `MediaFileStore` keyed by `fileId` (max 2000 entries) fed by `UpdateFile` + `GetFile`. Delegates queue ordering to TDLib with fixed priority `16`. | Two separate downloaders (`ChatMediaDownloads` and `RawMediaDownloads`), each with a plain FIFO `Semaphore(4)`. **Priority inversion bug**: `TdGateway.kt:74` sends TDLib priority `4` for Avatar/Thumbnail vs `16` for Document/Audio (in TDLib, higher number = higher priority!). Small assets stall behind large downloads both in the FIFO semaphore AND inside TDLib! | Build a dedicated priority-aware `TdFileDownloadScheduler` / upgraded `ChatMediaDownloads` with: **(1) Separate concurrency lanes** (fast lane for Avatars/Thumbnails/Stickers/Voice so they NEVER block behind large Video/Audio/Document downloads, plus bulk lane for large media, with configurable limits); **(2) Correct TDLib priorities (1..32)**: Avatar/Thumbnail = `32`, Sticker/Voice = `28`, Photo = `24`, VideoNote = `20`, Audio/Document = `12`, Prefetch = `4`; **(3) Priority-ordered wait queue** inside each lane; **(4) Deduplication by `fileId`** across concurrent callers (upgrading priority if a higher-priority caller joins); **(5) Event-driven `UpdateFile` streaming** (no polling); **(6) Cancellation** via `CancelDownloadFile(fileId, onlyIfPending = false)` when last subscriber leaves; **(7) Exponential backoff retry** on transient errors (e.g. network/5xx/timeout, max 2 retries, never retrying permanent 400/403/404 or TooLarge/revoked). |
| Capacity limit | `EvictableStateMap` up to 2000 entries, evicting only idle entries. | Hard cap `entries.size >= 48` immediately returns `Unavailable` instead of queueing! | Replace the hard 48-entry rejection with priority queueing + bounded LRU cache (`ready`), so scrolling fast through chats/media never drops avatars or photos as `Unavailable`. |

---

## 5. Media & Avatar Prefetching

| Aspect | BeyGram Android (`TdLibTelegramRepository.kt:2529-2546`, `AutoDownloadTdlibMapping.kt`) | Beygram-KMP (`TdGateway.kt`) | Gap & Action |
|---|---|---|---|
| Avatars & thumbnails prefetch | `downloadFileInBackground` for avatars/thumbnails; `SetAutoDownloadSettings` synced to TDLib. | No prefetching; avatars and thumbnails only start downloading when rendered. | Add non-blocking low-priority prefetch hooks in `ChatMediaDownloads` / `TdGateway`: automatically warm up a bounded window of chat-list avatars and visible history thumbnails (using low priority so active UI requests always preempt prefetch). |

---

## 6. Dispatchers, Threading & Error Handling

| Aspect | BeyGram Android (`TdLibTelegramRepository.kt`, `TdRequests.kt`) | Beygram-KMP (`TdGateway.kt`) | Gap & Action |
|---|---|---|---|
| Dispatchers | Dedicated `chatListScope` (`Dispatchers.Default`), `Dispatchers.IO` for disk/network I/O, `authScope` (`Dispatchers.Main.immediate`). | Single `lifetime` scope on `Dispatchers.Default`; file reads (`checkedChatMediaBytes`) run on `Dispatchers.Default`. | Introduce a KMP-safe `tdIoDispatcher` (using `Dispatchers.IO` on JVM/Android/Native) for disk reads (`checkedChatMediaBytes`) so TDLib update processing and chat-list projection on `Dispatchers.Default` are never blocked by disk I/O. |
| Error handling & reconnects | `TdRequests.kt` enforces 30s timeout, distinguishes `FLOOD_WAIT` (429), 404, transient vs permanent errors, and never swallows `CancellationException`. | `TdGateway.kt` catches generic `Exception` in several places; no transient error classification or retry in downloads; no `UpdateConnectionState` tracking. | Add `TdErrorClassification` (transient vs permanent, 404, 429 flood-wait) used by the download scheduler and history/chat loaders; track `UpdateConnectionState` in `TdGateway`. |
