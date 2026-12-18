# Прокси: TDLib Proxy и Mihomo Core

Ветка `feat/proxy-tdlib-and-mihomo`. Добавляет поддержку прокси до входа в аккаунт и в настройках.

## Что реализовано

- `composeApp/.../proxy/ProxyModels.kt`, `ProxyGateway`, `TdProxyGateway` — работа с TDLib API:
  `GetProxies`, `AddProxy`, `EditProxy`, `EnableProxy`, `DisableProxy`, `RemoveProxy`, `PingProxy`.
  Типы: MTProto (`server`, `port`, `secret`), SOCKS5 (`username`, `password`), HTTP (`username`, `password`, `httpOnly`).
- Точка входа в `TdGateway.kt`: `gateway.proxy(): ProxyGateway` (изолированный метод, чужие методы не тронуты).
- `composeApp/.../proxy/ProxyLinkParser.kt` — разбор `tg://proxy?...`, `tg://socks?...`, `t.me/proxy`, `t.me/socks`.
- `composeApp/.../proxy/mihomo/`:
  - `MihomoController` (`expect/actual`) и `MihomoCoreController`.
  - `MihomoProfileNormalizer` — порт нормализатора из `D:\Agents\BeyGram`:
    `allow-lan: false`, `bind-address: 127.0.0.1`, `socks-port: 17891`,
    `authentication` + `skip-auth-prefixes`, `tun.enable: false`, `dns.proxy-server-nameserver: [system]`,
    группа `BeyGram Telegram` (`select`, `include-all`), `rules: [MATCH,BeyGram Telegram]`.
  - `MihomoUriParser` — `vless://`, `vmess://`, `trojan://`, `ss://`, `hysteria2://`, `tuic://`,
    плюс Base64-подписка и обычный список URI.
  - Desktop: локальный процесс `mihomo -d <home> -f <config>` (исполняемый файл ищется в `BEYGRAM_MIHOMO_BIN`,
    `~/.beygram-kmp/mihomo/mihomo[.exe]`, `~/.beygram-kmp/mihomo/bin/`, рядом с приложением).
    Внешний controller слушает только `127.0.0.1:17892` со случайным `secret`; статус/логи/узлы читаются оттуда.
    При включении TDLib переводится на локальный SOCKS5 `127.0.0.1:17891` с логином/паролем установки.
  - Android: порт 1-в-1 из `D:\Agents\BeyGram` (`libmihomo` JNI, порт `17891`, credentials `mihomo-loopback`,
    выбор узла в `mihomo-selection`, `getProxies/changeProxy/testDelay/setupConfig/startListener/stopListener`).
    Мост JNI написан через рефлексию, чтобы KMP-сборка не зависела от AAR; если `libmihomo` нет в сборке,
    запуск вернёт понятную ошибку.
  - iOS: заглушка, профиль и выбранный узел хранятся в `NSUserDefaults`, `start()` возвращает ошибку.
- `ProxySettingsStore` (`expect/actual`) — локальное хранилище настроек:
  Desktop `~/.beygram-kmp/proxy-settings.properties`, Android `SharedPreferences`, iOS `NSUserDefaults`;
  профиль mihomo хранится в `mihomo/config.yaml` (Desktop/Android).
- UI: `design-ui/.../ui/proxy/ProxySettingsScreen.kt` — переключатель «Use proxy», вкладки `TDLib Proxy` и
  `Mihomo Core`, список серверов с пингом и статусом, диалог добавления/редактирования (вставка `tg://proxy?...`
  и mihomo-конфигов/ссылок), Start/Stop mihomo, выбор активного узла и Ping.
  `ProxyAuthButton` / `ProxyAuthDialog` — компактная кнопка «🛡 Proxy» для экрана авторизации.
- Мост: `composeApp/.../proxy/ProxyWorkspaceBridge.kt`:
  `rememberProxyWorkspaceController`, `ProxyWorkspaceHost`, `ProxyAuthControl`.

## Подключение

- Экран входа: `App.kt` — на шагах до `LoginStep.Ready` показывается `ProxyAuthControl(tdGateway)`.
- Настройки: `SettingsHost.kt` — пункт «Proxy» в блоке Data & Security / Network открывает `ProxyWorkspaceHost`.
- Если нужно встроить в другое место:
  ```kotlin
  val controller = rememberProxyWorkspaceController(gateway as TdGateway)
  ProxySettingsScreen(controller.state.collectAsState().value, controller.uiActions, onBack = ...)
  ```

## Проверка

```bash
./gradlew.bat :design-ui:desktopTest :composeApp:desktopTest :androidApp:assembleDebug
```

Против живого Telegram и реального бинарника mihomo не запускалось: проверены сборка и модульные/UI-тесты.
Для Desktop положите `mihomo` (`mihomo.exe`) в `~/.beygram-kmp/mihomo/` или задайте `BEYGRAM_MIHOMO_BIN`.
