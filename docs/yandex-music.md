# Яндекс Музыка в BeyGram KMP

Интеграция воспроизводит поток Яндекс Музыки в `music-core` (KMP: Android, desktop JVM, iOS) и подключает его в общем UI (`composeApp`, `YandexMusicPanel`). Секреты в репозиторий не входят и не имеют значений по умолчанию.

## Переменные окружения

| Переменная | Назначение |
| --- | --- |
| `OAUTH_CLIENT_ID` | client_id приложения для OAuth device flow |
| `OAUTH_CLIENT_SECRET` | client_secret приложения для OAuth device flow |
| `MP3_SALT` | соль подписи прямой ссылки из download-info XML |
| `SIGN_KEY` | ключ подписи legacy-запроса `/get-file-info` (fallback) |

При сборке `composeApp` задача `generateYandexBuildConfig` создаёт `composeApp/build/generated/yandex/kotlin/com/beykus/beygram/kmp/YandexBuildConfig.kt` со значениями из окружения сборки. Каталог `build/` в `.gitignore`; исходники и логи значений не содержат. Если переменная не задана, в сгенерированном объекте пустая строка — сборка без переменных работает, а UI показывает сообщение о ненастроенном входе.

- **Desktop JVM** дополнительно читает те же переменные из окружения процесса во время выполнения (приоритет над сгенерированными значениями).
- **Android** использует значения, вшитые на этапе сборки.
- **iOS** использует сгенерированный объект (пусто, если переменные не заданы при сборке).

Общий провайдер: `yandexMusicConfig()` в `composeApp` (`YandexConfigProvider.kt`), возвращает `YandexMusicConfig` из `music-core`.

### Локальный запуск без коммита секретов

Не создавайте и не коммитьте `.env` внутри репозитория. Задайте переменные только в окружении текущего процесса (например, загрузив их из локального файла вне репозитория, не выводя значения в лог):

```powershell
# Пример: значения задаются вручную в текущей сессии PowerShell
$env:OAUTH_CLIENT_ID = '<oauth-client-id>'
$env:OAUTH_CLIENT_SECRET = '<oauth-client-secret>'
$env:MP3_SALT = '<mp3-salt>'
$env:SIGN_KEY = '<sign-key>'

.\gradlew.bat :composeApp:run
```

Для Android-сборки те же переменные должны быть в окружении перед вызовом Gradle, чтобы значения попали в сгенерированный `YandexBuildConfig`.

## Что реализовано

### OAuth device flow (`YandexOAuth`)

- `POST https://oauth.yandex.ru/device/code` (form: `client_id`, `device_id`, `device_name`) → `device_code`, `user_code`, `verification_url`, `expires_in`, `interval`.
- Опрос `POST https://oauth.yandex.ru/token` (form: `grant_type=device_code`, `code`, `client_id`, `client_secret`) → `YandexPollOutcome`: `Tokens`, `Pending` (`authorization_pending`), `SlowDown` (`slow_down`), `AccessDenied`, `Expired`, `NetworkError`, `Failed`.
- Обновление `grant_type=refresh_token`; отказ (400–403) → `Lookup.Unauthorized`, `429` сохраняет `Retry-After`.
- `YandexTokens.toString()` и `YandexDeviceCode.toString()` не раскрывают секретные части.

UI входа: кнопка «Войти в Яндекс Музыку» → показ `user_code` и `verification_url` с заметной кнопкой «Скопировать код» (системный буфер обмена Compose на Desktop/Android/iOS и индикация «Скопировано ✓») и кнопкой «Открыть страницу входа» (desktop `java.awt.Desktop`, Android `Intent.ACTION_VIEW`, iOS no-op) → автоматический опрос с интервалом (при `slow_down` интервал увеличивается, при `429` учитывается `Retry-After`), отмена и истечение кода. Токены хранятся в платформенном хранилище до нажатия «Выйти»; ручной ввод токена Яндекса удалён.

### Поиск и воспроизведение (`YandexMusic`)

- Заголовки API: `User-Agent: okhttp/4.12.0`, `X-Yandex-Music-Client: YandexMusicAndroid/24024312`, `Accept: application/json`, `Authorization: OAuth <token>`.
- `search(query)` — `GET /search` (`type=track`, `page=0`), сохраняет прежний контракт `MusicCatalog`.
- `resolve(TrackId)`:
  1. `GET /tracks/{id}/download-info` (id — часть до `:`), выбор `codec=mp3`, `preview != true`, максимальный `bitrateInKbps`;
  2. при `direct != true` — `GET downloadInfoUrl` (XML, без OAuth-заголовка, только https-хосты Яндекса), отклонение `DOCTYPE`/`ENTITY`, сборка ссылки `https://{host}/get-mp3/{MD5(MP3_SALT + path без ведущего "/" + s)}/{ts}{path}`;
  3. fallback `/get-file-info` при настроенном `SIGN_KEY`: `quality=nq`, `codecs=mp3,aac,he-aac`, `transports=raw`, подпись `Base64(HMAC-SHA256(SIGN_KEY, ts + trackId + quality + codecs + transport без запятых))` без последнего символа Base64. Ответ с `preview`/`encrypted`/`key`/`encryptionKey`, чужим https-хостом или другим `quality` отклоняется.
- `PlaybackStream` не печатает URL в `toString()`; ссылки короткоживущие и не логируются/не сохраняются.
- `accountStatus()` читает `/account/status`.

### «Моя волна» (`YandexRadio`, `YandexWave`, `YandexWaveSettings`)

- `start` / `startMyWave`: `POST /rotor/session/new` с `seeds: ["user:onyourwave", ...]`, `includeTracksInResponse: true`, опционально `queue`.
- `next`: `POST /rotor/session/{sessionId}/tracks` с последними 50 queue id.
- `feedback`: `POST /rotor/session/{sessionId}/feedback` (`event` с ISO-8601 timestamp, `batchId`, `from` для `radioStarted`).
- Разбор `sequence[].track` в `Track` (`id`, `title`, артисты, `durationMs`, `albumId`, `artworkUrl`); недоступные треки и записи без id/title пропускаются.
- Очередь дедупликации: `YandexWave.queueId(track)` = `id:albumId` (или `id` без альбома), `YandexWave.queueHint()` ограничивает подсказку 50 id.
- Настройки волны: статические группы «Занятие» (`activity:*`), «Настроение» (`settingMoodEnergy:calm|energetic`), «Характер» (`settingDiversity:*`), «Язык» (`settingLanguage:*`), encode/decode и общий summary; серверный каталог `GET /rotor/wave/settings` (`blocks` contexts + `settingRestrictions`) разбирается защитно, значения дают дополнительные seeds.
- В UI: hero-карточка «Моя волна» с бейджем эфира/паузы, крупным заголовком, summary настроек, кнопками «Слушать»/«Пауза» и «Настроить»; карточка настроек с чипами, «Сбросить» и «Слушать» (новый запуск с выбранными seeds); «Ещё треки» догружает порцию с дедупликацией, ошибки показываются текстом.

### Библиотека, лайки, плейлисты и поиск

- `likedTrackIds(uid)`: `GET /users/{uid}/likes/tracks` (`result.library.tracks[].id`).
- `tracksByIds(ids)`: `POST /tracks` form `track-ids` чанками по 50; `likedTracks(uid, limit)` сохраняет порядок лайков.
- `playlists(uid)` / `likedPlaylists(uid)`: `GET /users/{uid}/playlists/list` и `/likes/playlists` (обёртка `playlist`), разбор kind/title/trackCount/owner/cover/ogImage/uuid.
- `playlistTracks(uid, kind)`: `GET /users/{uid}/playlists/{kind}` с обёрткой `track`.
- `setLiked(uid, trackId, liked)`: `POST /users/{uid}/likes/tracks/add-multiple|remove` form `track-ids`.
- `search(query)`: `GET /search` (`type=track`), у треков парсятся `coverUri` (и обложка альбома как fallback) в `artworkUrl` `https://...` с размером `400x400`.
- UI: секция «Моя музыка» с карточкой «Мне нравится» (обложка, счётчик, превью, прослушивание) и полкой плейлистов; экран коллекции с обложкой, списком треков, лайками и переходом «К библиотеке»; обложки грузятся через общий `rememberRemoteArtwork`; плавный поиск с debounce 350 мс, отменой устаревших запросов, кнопкой «Найти», очисткой и индикатором «Ищем…».

## Ограничения

- Токены переживают перезапуск при доступном платформенном хранилище: Android Keystore, Windows DPAPI, iOS Keychain. На Linux/POSIX токены шифруются AES-GCM случайным локальным ключом в отдельном файле `.key` с режимом `0600`; это защищает файл токенов отдельно, но не компрометацию обоих файлов или процесса с тем же UID. Secret Service/keyring пока не интегрирован. При ошибке защиты новые токены не записываются открытым текстом. Старый plaintext-файл мигрирует при следующей успешной записи.
- Потоковое воспроизведение на desktop зависит от desktop audio backend (отдельный PR): пока `MusicSession.streamSupported == false`, кнопки Play не показываются и выводится пояснение. На Android `MediaPlayer` уже играет HTTP MP3; iOS-бэкенд воспроизведения пока отсутствует.
- Живые запросы к OAuth/API не проверяются в CI: тесты используют Ktor MockEngine и синтетические ключи. Проверка на реальном аккаунте требует собственных `OAUTH_CLIENT_ID`/`OAUTH_CLIENT_SECRET` и действующей подписки для полных треков.
- Не реализованы плейлисты/лайки/история и сохранение очереди волны между запусками.
- `MusicDesktop.kt`, `MusicWindows.kt`, `App.kt`, навигация и CI-workflow не изменялись.

## Проверка

```powershell
$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-25.0.3.9-hotspot'
.\gradlew.bat :music-core:desktopTest :composeApp:compileKotlinDesktop :composeApp:desktopTest --console=plain
```

Секреты намеренно не выводятся в командах и логах; перед коммитом проверьте `git status` и `git diff` на отсутствие `.env` и реальных значений ключей.
