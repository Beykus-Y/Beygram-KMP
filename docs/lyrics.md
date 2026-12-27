# Тексты песен (Lyrics)

Поддержка обычных и синхронизированных (LRC) текстов песен для музыки в Beygram-KMP.

## Ядро (`music-core/.../music/lyrics/`)

- `LyricsModels.kt` — `LyricsDocument`, `LyricsLine`, `LyricsMode` (`Synced`, `Plain`, `Instrumental`, `Unavailable`), `LyricsTrack`, `LyricsProvider`, `LyricsFetchResult`, `LyricsLoadState`.
- `LrcParser.kt` — парсер LRC:
  - `[mm:ss]`, `[mm:ss.x]`, `[mm:ss.xx]`, `[mm:ss.xxx]`;
  - несколько таймкодов на одной строке;
  - `[offset:±ms]` (положительное значение сдвигает текст раньше, как в референсе);
  - служебные теги `[ar:]`, `[ti:]`, `[al:]`, `[by:]`, `[re:]`, `[ve:]`, `[length:]`, `[au:]` пропускаются;
  - Enhanced LRC-теги `<mm:ss.xx>` удаляются из отображаемого текста;
  - текст без валидных таймкодов возвращается как `Plain`; пустой ввод — `Unavailable`.
- `activeLyricLineIndex(lines, positionMs)` / `LyricsDocument.activeLineIndex(positionMs)` — бинарный поиск активной строки без аллокаций. Возвращает `-1` до первой строки и для обычного текста.
- `YandexLyricsProvider.kt` — провайдер Яндекс Музыки, перенос логики референса:
  - подпись `Base64(HMAC-SHA256(SIGN_KEY, trackId + timeStamp))` (без обрезания padding);
  - `GET /tracks/{id}/lyrics?format=LRC&timeStamp=...&sign=...` с `Authorization: OAuth <token>`;
  - файл по `result.downloadUrl` скачивается без токена;
  - если LRC отсутствует (404, нет ссылки, нет строк с таймкодами) — запрос `format=TEXT`;
  - пустой `SIGN_KEY` или отсутствие токена — запрос не отправляется, возвращается `NotFound`.
- `LrcLibLyricsProvider.kt` — публичный фоллбэк `https://lrclib.net` для SoundCloud, локальных файлов и случаев, когда основной провайдер ничего не вернул:
  - нормализация названия/артиста (расширение файла, битрейт/технические теги, `slowed`/`sped up`/`reverb`/`nightcore`, ссылки и `@`), варианты запроса с разбиением `Artist - Title`;
  - `/api/get`, затем `/api/search` (не более 4 поисковых запросов);
  - проверка совпадения названия, артиста, версии и длительности;
  - безопасный таймаут на каждый запрос (`8 с` по умолчанию);
  - обработка 404, 429/5xx, сетевых ошибок и некорректного JSON.
- `LyricsCache.kt` — in-memory LRU (64 записи) + дисковый JSON-кэш через `LyricsDiskStorage`; TTL: 7 дней для найденного текста, 6 часов для «не найдено»; ошибки не кэшируются.
- `LyricsRepository.kt` — связывает основной и фоллбэк-провайдеры, кэш и дедупликацию параллельных запросов на один трек (`CompletableDeferred` + `Mutex`), таймауты `12 с` / `8 с`, `forceRefresh` для кнопки «Повторить».

## Приватность внешнего поиска

Яндекс-источник работает по известному ID из каталога, не по имени локального файла. LRCLIB по умолчанию отключён: для записи с явно подтверждённой публичностью кнопка сообщает, что название, исполнитель и длительность будут отправлены стороннему сервису. Неизвестные/приватные записи и неподтверждённые локальные файлы не отправляются. Согласие действует на текущую запись в открытом экране, не сохраняется после перезапуска. Старый кэш с неограниченным поиском больше не используется, запросы и кэш первичного/внешнего поиска разделены. Полный постоянный переключатель как в Android остаётся задачей паритета.

## Секреты

`SIGN_KEY` не хранится в коде. Он берётся из существующей конфигурации проекта:

- build-time: переменная окружения `SIGN_KEY` → сгенерированный `YandexBuildConfig.SIGN_KEY` в `composeApp/build/generated/yandex/kotlin` (не коммитится);
- desktop runtime: переменная окружения `SIGN_KEY` через `yandexMusicConfig()`.

Токен Яндекс Музыки читается из существующего `YandexTokensStore` (OAuth-вход в приложении). Без `SIGN_KEY` Яндекс-провайдер не делает запросов, но LRCLIB-фоллбэк продолжает работать.

## Кэш на диске

`composeApp/.../music/lyrics/LyricsDiskStorage.*.kt`:

- Desktop: `%APPDATA%/BeyGram-KMP/lyrics` (или `~/.beygram-kmp/lyrics`), файлы `<hash>.json`;
- Android: `filesDir/lyrics/<hash>.json`;
- iOS: `NSUserDefaults` с префиксом `com.beykus.beygram.kmp.lyrics.`.

## UI (`composeApp/.../music/lyrics/LyricsPanel.kt`)

`LyricsPanel(state, positionMs, onSeekTo, modifier, onRetry)`:

- синхронный режим: плавный автоскролл к активной строке, подсветка текущей строки, приглушение прошлых/будущих, клик по строке вызывает `onSeekTo(timestampMs)`;
- ручной скролл ставит автоскролл на паузу и показывает кнопку «К текущему моменту»;
- обычный текст — читаемая типографика с прокруткой;
- состояния: загрузка, «Текст не найден», «Инструментал», ошибка с кнопкой «Повторить»;
- кнопка «Скопировать текст» использует системный буфер обмена и показывает «Скопировано»;
- цвета берутся из `workspaceColors()` (текущая тема).

## Мост (`composeApp/.../music/lyrics/LyricsWorkspaceBridge.kt`)

- `rememberLyricsRepository()` — собирает `YandexLyricsProvider` + `LrcLibLyricsProvider` + `LyricsCache` с дисковым хранилищем из существующих `yandexMusicConfig()`, `rememberPlatformYandexTokensStore()` и `newMusicHttpEngine()`.
- `rememberLyricsWorkspaceController(session)` / `LyricsWorkspaceController` — следит за текущим треком `MusicSession`, вызывает `repository.load`, отдаёт `state`, `retry()`, `seekTo(positionMs)`.
- `LyricsWorkspaceHost(session, modifier)` — готовый экран: `LyricsPanel` с `positionMs = session.status.positionMs`, `onSeekTo = controller::seekTo`, `onRetry = controller::retry`.

## Точка подключения кнопки «Текст» в плеере

`MusicPlayerUi.kt` и `MusicWorkspace.kt` намеренно не изменены, чтобы не конфликтовать с параллельным фиксом плеера. Точное место подключения:

1. В `FullMusicPlayer` (`composeApp/src/commonMain/kotlin/com/beykus/beygram/kmp/MusicPlayerUi.kt`) рядом с `var showQueue by remember { mutableStateOf(false) }` добавить:
   ```kotlin
   var showLyrics by remember { mutableStateOf(false) }
   ```
2. Перед проверкой `if (showQueue) { QueuePanel(...); return }` добавить:
   ```kotlin
   if (showLyrics) {
       LyricsWorkspaceHost(session, Modifier.fillMaxSize())
       return
   }
   ```
   (импорт: `com.beykus.beygram.kmp.music.lyrics.ui.LyricsWorkspaceHost`). Если нужна кнопка «Назад» внутри панели, обернуть в `Column` с `TextButton(onClick = { showLyrics = false }) { Text("← К плееру") }` по аналогии с `QueuePanel`.
3. В строке действий под прогрессом (там, где `TextButton` «Мне нравится» и регулятор громкости) добавить кнопку:
   ```kotlin
   TextButton(
       onClick = { showLyrics = true },
       modifier = Modifier.testTag("playerLyrics"),
   ) {
       Text("Текст", color = p.accentInk, fontWeight = FontWeight.SemiBold)
   }
   ```
4. При смене трека `LaunchedEffect(session.title)` уже сбрасывает состояние; при желании там же сбрасывать `showLyrics = false` при `session.title.isBlank()`.

Для мини-плеера (`MiniMusicPlayer`) кнопку можно не добавлять: текст открывается из полноэкранного плеера. Если нужна отдельная кнопка в `MusicLibrary`, достаточно `var showLyrics` и `LyricsWorkspaceHost(s)` в `MusicFrameContent` по аналогии с `FullMusicPlayer`.

## Проверка

```bash
./gradlew :music-core:desktopTest :design-ui:desktopTest :composeApp:desktopTest :androidApp:assembleDebug
```

Тесты ядра: `music-core/src/commonTest/kotlin/com/beykus/beygram/kmp/music/lyrics/LyricsCoreTest.kt` (LRC-парсер, offset, мультитаймкоды, plain fallback, бинарный поиск, кэш, ответы Яндекс/LRCLIB, таймаут, дедупликация).
UI-тест: `composeApp/src/desktopTest/kotlin/com/beykus/beygram/kmp/music/lyrics/LyricsPanelUiTest.kt`.

## BG Kinetic: «Чернила» (базовый режим)

В синхронном тексте можно переключать «Строки» и «Чернила». Перенесён
основной Ink-приём из Android 0.0.9.0 @776251b: группировка проверенных
слов по фразам (до пяти, с разделением на паузах и пунктуации), засечки,
курсив и жирное начертание текущего слова, проходящая подчёркивающая
полоса. Положение полосы вычисляется по фактической позиции MusicSession,
без отдельного таймера и без выдуманных пословных таймкодов. Нажатие на
фразу или ближайшую подсказку выполняет существующий seek. Длинные и
неподдерживаемые для разбиения фразы остаются читаемым цельным текстом;
превью и непроверенные пословные данные не получают точной подсветки.
Обычный текст и остальные состояния панели не меняются.

Настройка сохраняется отдельно от текстового кэша: Android SharedPreferences,
Desktop `lyrics-style.conf` рядом с каталогом приложения, iOS NSUserDefaults.
Хранятся только идентификаторы режима. Это часть Ink-направления, не
полный BG Kinetic: оригинальные композиции Hero/Stack, камера, ранний
вход/переходы, кинорежим, реакция на ритм, сцены с обложкой, Studio/Pulse
и оценочные тайминги пока не перенесены. Физические устройства,
плавность и полный визуальный паритет отдельно не подтверждены.
