# Ghost Mode (приватность и Chat Memory)

Изолированный слой поверх TDLib-обёртки KMP-клиента: подавляет исходящие privacy-сигналы (квитанции прочтения,
typing, online, открытие контента, просмотры историй) и хранит в памяти удалённые/отредактированные сообщения.
По умолчанию все флаги выключены (`Normal`), и поведение приложения полностью совпадает с клиентом без Ghost Mode:
никаких дополнительных запросов в TDLib и никакого хранения текстов.

UI, `App.kt` и общая навигация намеренно не изменялись — слой готов к подключению в настройки.

## Что перенесено из BeyGram

Референс: `D:\Agents\BeyGram` (Android, срез Stealth 2.0 из `docs/stealth-2-audit.md`).

| Источник в BeyGram | Что перенесено в KMP |
| --- | --- |
| `data/settings/StealthSettingsStore.kt` — `StealthSettings`, `ChatStealthMode` (Inherit/Allow/Block), `failClosed` | `GhostModeConfig` (`ghost-core`): чистые флаги, per-chat `GhostChatException` (Inherit/Allow/Block), `failClosed`; `GhostModeController` — in-memory `StateFlow` без платформенного хранилища |
| `ui/screens/settings/StealthPresets.kt` — Normal / HiddenReading / Maximum (+ Custom) | `GhostPreset`, `GhostModeConfig.withPreset`, `GhostModeConfig.preset` |
| `domain/model/InteractionPolicy.kt` — `InteractionEffect`, `InteractionPolicy`, `StealthBlockedException` | `GhostEffect`, `GhostPolicy.allows(config, effect, chatId)` |
| `data/tdlib/TdConversationEffects.kt` — `UpdatePresence` → `SetOption("online")`, `visible` → `ViewMessages(forceRead=false, ChatHistory)`, `markRead` → `ViewMessages(forceRead=true, ChatList)`, `startActivity`/`endActivity` → `SendChatAction`/`ChatActionCancel`, `contentOpened` → `OpenMessageContent` | `GhostTransport` / `TdPrivacyOps`, `GhostModeGateway` (он же `GhostTdInterceptor`) и приватно-безопасные методы `TdGateway`/`Telegram` |
| `data/tdlib/MessageHistoryStore.kt` (`markDeleted`, `deletedAtMillis`) и `data/chatmemory/ChatMemory*` (SQLite, `versions`, `observe`, `chatMemorySaves`, `ChatMemoryStore.markDeleted`) | `GhostMessageArchive` (`ghost-core`) + интеграция в `TdGateway.history()` и подписку `td.updates`; вместо SQLite — ограниченный по памяти in-memory архив |

Не переносились (осознанно, вне объёма KMP-среза):

- серверное планирование отправки (`TdStealthScheduler`, scheduled messages) и `warnRiskyActions`, `StealthSendGuard`;
- отдельный экран/хранилище настроек и SharedPreferences-персистентность (см. «Как подключать»);
- UI историй и `OpenStory`/`CloseStory` (флаг `hideStoryViews` и политика есть, транспорта/UI историй в KMP пока нет);
- медиа в архиве: Chat Memory в BeyGram тоже не хранит медиа, только текст/подпись и признак вложения.

## Архитектура

- `ghost-core` (`com.beykus.beygram.kmp.ghost`) — чистый Kotlin Multiplatform (desktop JVM, Android, iOS), без TDLib/Android/Compose. Содержит конфиг, пресеты, политику, контроллер и архив сообщений.
- `composeApp` (`com.beykus.beygram.kmp.ghost`) — адаптер:
  - `GhostTransport` — абстракция четырёх privacy-эффектов TDLib (`sendChatAction`, `viewMessages`, `setOnline`, `openMessageContent`), позволяет тестировать политику без TDLib;
  - `TdPrivacyOps` — реальная реализация поверх `TdClient` (`SendChatAction`, `ViewMessages`, `SetOption("online", ...)`, `OpenMessageContent`);
  - `GhostModeGateway` (`typealias GhostTdInterceptor`) — интерсептор: перед каждым запросом спрашивает `GhostPolicy` по актуальному `GhostModeConfig`; при активном флаге транспорт не вызывается и возвращается `GhostRequestResult.Suppressed`, при выключенном запрос уходит как раньше (`Sent`);
  - `TdGateway` — владеет `GhostModeController` (опциональный параметр конструктора с дефолтом `GhostModeController()`) и `GhostMessageArchive`, реализует privacy-безопасные методы и обрабатывает `td.updates`.

## Флаги `GhostModeConfig` ↔ эффекты TDLib

| Флаг `GhostModeConfig` (по умолчанию `false`) | `GhostEffect` | Запрос TDLib | Где перехватывается | Поведение при включённом флаге |
| --- | --- | --- | --- | --- |
| `hideReadReceipts` | `READ_RECEIPTS` | `ViewMessages(forceRead=false, source=ChatHistory)` и `ViewMessages(forceRead=true, source=ChatList)` | `GhostModeGateway.viewMessages` / `markRead` ← `TdGateway.markRead(chat, ids, forceRead)` / `Telegram.markRead` | запрос не отправляется, возвращается `GhostRequestResult.Suppressed` |
| `hideTyping` | `TYPING` | `SendChatAction` (`ChatActionTyping`, запись/загрузка) и `ChatActionCancel` | `GhostModeGateway.sendTyping` ← `TdGateway.sendTyping(chat, typing)` / `Telegram.sendTyping` | не уходит ни `SendChatAction`, ни отмена; `Suppressed` |
| `hideOnline` | `ONLINE` | `SetOption("online", OptionValueBoolean(...))` | `GhostModeGateway.setOnline` + коллектор готовности в `TdGateway` | при `LoginStep.Ready` и при включении флага отправляется `online=false`; `online=true` подавляется; при выключении флага, если до этого был forced offline, отправляется `online=true` для восстановления. В `Normal` `SetOption("online")` не отправляется вообще |
| `hideOpenContent` | `OPEN_CONTENT` | `OpenMessageContent` | `GhostModeGateway.openContent` ← `TdGateway.openContent(chat, messageId)` / `Telegram.openContent` | запрос не отправляется; `Suppressed` |
| `hideStoryViews` | `STORY_VIEW` | `OpenStory` / `CloseStory` | `GhostPolicy` / `GhostModeGateway.allows(STORY_VIEW, chat)` | политика запрещает эффект; транспорт и UI историй в KMP пока отсутствуют |
| `preserveDeletedMessages` | — (архив) | `UpdateDeleteMessages` (`fromCache=false`), `GetChatHistory`, `UpdateNewMessage` | `TdGateway` + `GhostMessageArchive` | входящие сообщения, удалённые собеседником, остаются в `history(chat)` с `TextRow.deleted=true` (тело — текст на момент удаления) |
| `preserveEditedMessages` | — (архив) | `UpdateMessageContent`, `UpdateMessageEdited`, `GetChatHistory` | `TdGateway` + `GhostMessageArchive` | у отредактированных сообщений сохраняются прежние версии; `TextRow.edited=true`, `TextRow.originalBody` — первый запомненный текст |
| `chats: Map<Long, GhostChatException>` | все чатовые эффекты | — | `GhostPolicy` | `Allow` разрешает эффекты выбранного чата даже при включённых флагах; `Block` запрещает их даже при выключенных; `Inherit` = удалить исключение (контроллер нормализует и не хранит его) |
| `failClosed` | все эффекты | — | `GhostPolicy` | запрещает все эффекты, включая `Allow`-исключения; `online=false` при этом всё равно разрешён как безопасное направление |

Принципы политики (как в `StealthSettings.allows`):

1. `failClosed` имеет приоритет над всем.
2. `ONLINE` — общеаккаунтный эффект, per-chat исключения к нему не применяются.
3. `Allow`/`Block` чата перекрывают глобальный переключатель только для эффектов этого чата.
4. Иначе решает соответствующий глобальный флаг; `GhostModeConfig.Normal` разрешает всё.

`TdGateway.open(chat)` по-прежнему отправляет только `OpenChat`: сам по себе он не создаёт read receipts, `ViewMessages` туда не добавлялся (см. `docs/stealth-2-audit.md`).

## Пресеты

Пресет задаёт только пять сигнальных флагов; исключения чатов, флаги архива и `failClosed` сохраняются (как в
`StealthPresets.kt`, где пресет не трогает исключения и остальные настройки). `GhostPreset.Custom` — любая
комбинация, не совпадающая ни с одним пресетом (`GhostModeConfig.preset` вернёт `Custom`); `withPreset(Custom)`
оставляет конфиг без изменений.

| Флаг | Normal | HiddenReading | Maximum |
| --- | --- | --- | --- |
| `hideTyping` | нет | да | да |
| `hideReadReceipts` | нет | да | да |
| `hideOpenContent` | нет | да | да |
| `hideStoryViews` | нет | да | да |
| `hideOnline` | нет | нет | да |
| `preserveDeletedMessages` / `preserveEditedMessages` | не меняются | не меняются | не меняются |
| `chats` (Allow/Block) | не меняются | не меняются | не меняются |

`GhostModeController.setEnabled(true)` включает `Maximum`, `setEnabled(false)` — `Normal`.

## Как подключать в настройках

Точка подключения — `GhostModeController`: он передаётся в `TdGateway` и доступен из интерфейса `Telegram` как
`gateway.ghost` (для фикстур/шлюзов без Ghost Mode — `null`). Контроллер не хранит настройки на диске: слой
настроек платформы должен загрузить `GhostModeConfig` при старте, передать его в конструктор и сохранять каждое
новое значение `state`; при нечитаемом хранилище — вызвать `markFailClosed()`.

```kotlin
// Создание шлюза (существующий вызов TdGateway(dir) продолжает работать с Normal):
val ghost = GhostModeController(initial = loadedConfig ?: GhostModeConfig.Normal)
val gateway = TdGateway(databaseDir, ghost) // или TdGateway(databaseDir) — контроллер создастся сам

// Экран настроек (Compose):
val config by (gateway.ghost ?: remember { GhostModeController() }).state.collectAsState()
Switch(checked = config.hideReadReceipts, onCheckedChange = { gateway.ghost?.setHideReadReceipts(it) })
Switch(checked = config.hideTyping, onCheckedChange = { gateway.ghost?.setHideTyping(it) })
Switch(checked = config.hideOnline, onCheckedChange = { gateway.ghost?.setHideOnline(it) })
Switch(checked = config.preserveDeletedMessages, onCheckedChange = { gateway.ghost?.setPreserveDeletedMessages(it) })
Switch(checked = config.preserveEditedMessages, onCheckedChange = { gateway.ghost?.setPreserveEditedMessages(it) })

// Пресеты:
gateway.ghost?.setPreset(GhostPreset.HiddenReading) // Normal / HiddenReading / Maximum / Custom
gateway.ghost?.setEnabled(true)                    // master-переключатель: true = Maximum, false = Normal

// Исключение для конкретного чата (контекст чата):
gateway.ghost?.setChatException(chatId, GhostChatException.Allow)  // или Block / Inherit (удаляет запись)
gateway.ghost?.clearChatException(chatId)

// Нечитаемое хранилище настроек:
gateway.ghost?.markFailClosed()
gateway.ghost?.clearFailClosed() // после успешной записи валидного конфига

// Приватно-безопасные вызовы через Telegram/TdGateway (при выключенном флаге уходят в TDLib как раньше):
gateway.sendTyping(chatId, typing = true)              // SendChatAction / ChatActionCancel
gateway.markRead(chatId, ids = listOf(messageId), forceRead = true) // ViewMessages
gateway.setOnline(false)
gateway.openContent(chatId, messageId)                 // OpenMessageContent
```

Тексты UI для новых флагов можно брать из таблицы выше; `TextRow.deleted` / `TextRow.edited` / `TextRow.originalBody`
— аддитивные поля с дефолтами (`false` / `false` / `null`), существующие экраны и фикстуры компилируются без изменений.
Пока UI не показывает эти поля, `history()` возвращает их только при включённых флагах архива; при `Normal` список
строк побайтно эквивалентен прежнему.

## Архив сообщений (Chat Memory)

`GhostMessageArchive` — pure-state in-memory архив в `ghost-core`:

- `remember(chatId, rows)` запоминает снимки сообщений (`id`, `body`, `outgoing`, `status`, `chatId`). Вызывается из `TdGateway.history(chat)` при включённом хотя бы одном флаге сохранения и из `UpdateNewMessage` для входящих. Пустой список не очищает архив (TDLib после удаления больше не возвращает сообщение в истории). Если у известного сообщения изменился текст, старая версия сохраняется как предыдущая.
- `onDeleted(chatId, ids, nowMillis)` вызывается на `UpdateDeleteMessages` с `fromCache=false`. Помечает только входящие (`outgoing=false`) сообщения: удаление собственного сообщения — наше действие, его архив не хранит (как `ChatMemoryStore.markDeleted` в BeyGram). Неизвестные id игнорируются, время первого удаления не перезаписывается; удалённое сообщение сохраняет текст на момент удаления и дальше не редактируется.
- `onEdited(chatId, id, newText, nowMillis)` вызывается на `UpdateMessageContent` (новый текст/подпись) и сохраняет предыдущий текст в `previousBodies`, если текст изменился. `onEdited(chatId, id, nowMillis)` вызывается на `UpdateMessageEdited` (там нет нового текста, только дата/разметка) и помечает сообщение как отредактированное. Неизвестные и удалённые сообщения не изменяются.
- `visible(chatId, currentRows, config)`:
  - при обоих выключенных флагах возвращает текущие строки как есть, без флагов и версий;
  - при `preserveEditedMessages` дополняет строки `edited=true`, `previousBodies` и `originalBody` (первый сохранённый текст);
  - при `preserveDeletedMessages` добавляет отсутствующие в текущей истории удалённые входящие сообщения с `deleted=true` и сортирует результат по `id` (хронологически), как это делает история Telegram; `edited`/`originalBody` у удалённых показываются только если включён и `preserveEditedMessages`.
- Лимиты памяти (bounded): по умолчанию 500 сообщений на чат, 32 чата (LRU-вытеснение самого давно затронутого чата), 8 предыдущих версий текста на сообщение (первая, «оригинальная», версия сохраняется). При переполнении чата первыми вытесняются неудалённые сообщения с наименьшим id, сохранённые удалённые — в последнюю очередь.
- Когда оба флага сохранения выключены, `TdGateway` очищает архив (`clearAll()`); при включении флагов позже ранее удалённые сообщения не «воскресают». В `ghost-core` доступны также `clear(chatId)` и диагностические `archived(chatId)` / `messageCount` / `totalMessages`.

Ограничения архива: только текст/подпись (медиа не хранится и у сохранённых удалённых `media=null`), только память
процесса (перезапуск приложения очищает архив), нет персистентности и шифрованного хранилища, сервисные/эфемерные
сообщения не фильтруются отдельно (берётся то, что вернул `history()`/`UpdateNewMessage`).

## Ограничения и приватность

- **Сервер и другие сессии.** Подавление — локальное: уже отправленный в TDLib/сеть сигнал (например, typing,
  отправленный до включения флага, или прочтение с другого клиента/сессии) отозвать нельзя; `OpenChat` не создаёт
  read receipt, но влияет на подписки TDLib. Другие сессии аккаунта и настройки приватности Telegram (Last Seen & Online,
  read receipts в аккаунте) действуют независимо. `SetOption("online", false)` — локальная опция TDLib, а не
  серверная настройка приватности аккаунта; после выключения `hideOnline` клиент отправляет `online=true` для
  восстановления, но фактическую видимость определяет сервер и правила аккаунта.
- **Условия Telegram API.** `docs/stealth-2-audit.md` (§1.4 Telegram API Terms) отмечает, что вмешательство в
  read/presence/typing и исчезновение контента ограничено условиями; функции подавления сигналов требуют отдельного
  решения о допустимости перед публичным выпуском.
- **Per-chat исключения** действуют только на чатовые эффекты (`READ_RECEIPTS`, `TYPING`, `OPEN_CONTENT`,
  `STORY_VIEW`). `ONLINE` — общеаккаунтный и исключениями не управляется. `failClosed` перекрывает любые `Allow`.
- **Fail-closed** — это только флаг состояния в `GhostModeConfig`/`GhostModeController`; загрузка/валидация
  хранилища настроек и вызов `markFailClosed()` — ответственность слоя настроек.
- **Не реализовано:** серверные scheduled-сообщения (отложенная отправка), `warnRiskyActions`, экран рискованных
  действий, ответы из уведомлений, звонки, BG Wave; политика `STORY_VIEW` есть, но транспорта/UI историй нет;
  `hideOpenContent`/`openContent` есть на уровне шлюза, но текущий UI не открывает view-once/медиа через этот вызов.
- **TDLib-сериализация:** обёртка `tdlib-kmp` опускает поля со значениями по умолчанию (`force_read=false`,
  `OptionValueBoolean(false)` без поля `value`); TDLib трактует отсутствующее булево как `false`. Тесты учитывают это.
- **Privacy:** при `Normal` архив не заполняется и очищается, тексты сообщений не логируются и не пишутся на диск,
  сетевых запросов сверх обычных нет. Архив хранится только в оперативной памяти и ограничен по размеру. Секреты,
  `.env`, подписи и настройки аккаунта не затрагиваются.

## Проверка

```powershell
$env:JAVA_HOME='C:\Program Files\Eclipse Adoptium\jdk-25.0.3.9-hotspot'
.\gradlew.bat :ghost-core:desktopTest :composeApp:compileKotlinDesktop :composeApp:desktopTest --console=plain
```

Тесты:

- `ghost-core/src/commonTest/.../GhostCoreTest.kt` — пресеты, политика (матрица флагов × исключений), `failClosed`,
  контроллер и `StateFlow`, архив (удалённые/отредактированные, только входящие, лимиты, очистка).
- `composeApp/src/commonTest/.../GhostModeGatewayTest.kt` — интерсептор с фейковым `GhostTransport`: подавление и
  пропуск сигналов, per-chat Allow/Block, fail-closed, `online=false` всегда проходит.
- `composeApp/src/commonTest/.../GhostTdGatewayTest.kt` — сквозные проверки с `ScriptedTd`: в TDLib не уходят
  `viewMessages`/`sendChatAction`/`openMessageContent`/`setOption online=true` при включённых флагах и уходят при
  выключенных; `online=false` при `hideOnline` на `Ready` и восстановление при выключении; `open()` не шлёт
  `ViewMessages`; удалённые сообщения сохраняются/исчезают по флагу, включая `fromCache`; версии правок и
  `originalBody`; очистка архива при выключении флагов.
