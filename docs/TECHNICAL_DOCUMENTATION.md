# shadow-ssh Android: техническая документация

Дата ревью проекта: 2026-07-16.

Документ описывает текущее устройство Android-приложения `shadow-ssh`: архитектуру, основные сценарии, хранение данных, VPN runtime, Public Routes (`OpenSource` внутри кода)/Xray runtime, обновления, сборку, безопасность и известные ограничения.

## 1. Назначение приложения

`shadow-ssh` - нативный Android VPN-клиент на Kotlin и Jetpack Compose. Приложение имеет три рабочих режима:

- `shadow-ssh`: VPN поверх SSH. Android `VpnService` поднимает TUN-интерфейс, а пользовательский TCP/DNS forwarder прокидывает трафик через SSH `direct-tcpip` каналы.
- `smart` (`Smart Connect`): изолированно обновляет и проверяет публичный Xray-каталог, удаляет подтверждённо недоступные профили, выбирает минимальный ping и автоматически восстанавливает VPN при подтверждённом отказе.
- `Public Routes` (persisted/internal id `opensource`): VPN поверх публичных VLESS/VMess/Trojan/Hysteria 2 конфигураций. Android `VpnService` поднимает TUN-интерфейс, а runtime Xray core обрабатывает TUN и выбранный proxy profile.

Все режимы используют общий routing mode, общий выбор приложений, общую тему, updater приложения и process-wide VPN state/lease. Smart-каталог, его Room rows, selection, sync metadata и Tink secrets не пересекаются с OpenSource. Одновременно активной может быть только одна VPN-сессия.

## 2. Технологический стек

- Язык: Kotlin.
- UI: Jetpack Compose, Material 3, Navigation Compose.
- Android API: `minSdk 26`, `targetSdk 37`, `compileSdk 37`.
- DI: ручной `AppContainer`.
- Persistence:
  - Room `2.8.4` для структурированных сущностей.
  - SharedPreferences для пользовательских настроек и легкого runtime state.
  - Tink `1.22.0` + Android Keystore для секретов.
- VPN:
  - Android `VpnService`.
  - JSch `2.28.3` для SSH.
  - BouncyCastle `1.84` для EdDSA/Ed25519 поддержки в JSch.
  - Xray Android binding как runtime core, скачиваемый отдельно от APK.
- Background work: WorkManager `2.11.2`.
- Build: Gradle `9.5.1`, AGP `9.2.1`, Kotlin Compose plugin `2.4.0`, KSP `2.3.9`.

## 3. Структура проекта

Ключевые директории:

- `app/src/main/java/com/stansful/sshvpnclient` - основной код приложения.
- `domain/model` - доменные модели и enum-ы.
- `domain/repository` - интерфейсы репозиториев.
- `domain/usecase` - application use cases.
- `data` - реализации репозиториев, Room, SharedPreferences, Tink, updater, source sync.
- `vpn` - Android VPN services, SSH runtime, TUN forwarder, diagnostics, quick settings tile.
- `xray` - генерация Xray config, runtime loading/install bridge.
- `ui` - Compose экраны, ViewModel-и, общие UI-компоненты, темы.
- `work` - WorkManager worker для автообновления public configs.
- `scripts` - сборка APK, Xray core, release assets, lint/test/install.
- `app/src/test` - unit-тесты.

## 4. Высокоуровневая архитектура

Основной поток зависимостей:

```text
MainActivity
  -> SshVpnApplication
    -> AppContainer
      -> repositories
      -> use cases
      -> managers/services bridges
      -> ViewModel factories
```

UI не создает инфраструктуру напрямую. Экраны получают `AppContainer`, ViewModel-и получают зависимости через `AppViewModelFactory`.

Слои:

- UI layer: Compose screens и ViewModel-и. Хранит только UI state, вызывает use cases и repository methods.
- Domain layer: модели, интерфейсы репозиториев, валидация и use cases.
- Data layer: Room, Tink, SharedPreferences, GitHub update API, public source sync.
- Runtime layer: `SshVpnService`, `SmartConnectVpnService`, `OpenSourceVpnService`, `SshConnectionManager`, `SmartConnectCatalogManager`, `VpnTunnelManager`, `Tun2SocksManager`, `XrayCoreBridge`.

## 5. Application startup

`SshVpnApplication.onCreate()`:

1. Создает `AppContainer`.
2. Проверяет `openSourceConsentVersion` и `openSourceAutoUpdateEnabled`.
3. Если OpenSource consent принят и auto-refresh включен, планирует `ProxySourceSyncWorker`.
4. Иначе отменяет periodic work.

`MainActivity.onCreate()`:

1. Подписывается на `AppSettingsRepository.settings`.
2. Вычисляет active theme.
3. Обновляет status/navigation bar colors.
4. Отрисовывает `SshVpnTheme` и `GlobalTabsHost`.

## 6. Навигация и основные экраны

Глобальные вкладки:

- `shadow-ssh`.
- `smart` (`Smart Connect`).
- `Public Routes` (internal id `opensource`).

Активная вкладка сохраняется в настройках (`activeGlobalTab`).

`shadow-ssh` использует `SshVpnNavGraph`:

- `MAIN` - главный экран подключения SSH VPN.
- `CONFIGS` - список SSH конфигураций.
- `EDIT_CONFIG` - создание/редактирование SSH конфигурации.
- `KEYS` - список приватных ключей.
- `EDIT_KEY` - создание/редактирование приватного ключа.
- `APP_PICKER` - выбор приложений для `Selected apps`.

`smart` и `Public Routes` отображаются отдельными route внутри `GlobalTabsHost` и используют единый глобальный app picker без переключения на SSH navigation graph.

## 7. Общие настройки приложения

Модель `AppSettings` хранит:

- `showLogsOnMain` - показывать diagnostics на SSH главной.
- `showLogsOnOpenSource` - показывать diagnostics на OpenSource вкладке.
- `showLogsOnSmartConnect` - показывать diagnostics на Smart Connect вкладке.
- `showTerminalOnMain` - показывать SSH terminal panel.
- `themeMode` - `System`, `Light`, `Dark`, `Custom`.
- `customThemeColors` - палитра custom theme.
- `vpnMode` - `Proxy` или `Selected apps`.
- `selectedAppPackages` - набор package name для `Selected apps`.
- `activeGlobalTab` - последняя выбранная вкладка.
- `openSourceConsentVersion` - принятая версия предупреждения OpenSource.
- `showOpenSourceWarningOnEnter` - показывать warning dialog при переходе на OpenSource.
- `openSourceRiskBannerExpanded` - раскрытость warning banner.
- `openSourceAutoUpdateEnabled` - автообновление public configs, по умолчанию выключено.
- `smartConnectConsentVersion` и `showSmartConnectWarningOnEnter` - отдельное согласие и warning policy Smart Connect.
- `dnsOverHttps` - DNS over HTTPS во всех режимах, по умолчанию включён (ключ `dns_over_https`, см. 15 и 22). Переключатель в Settings -> Connection; значение применяется при следующем подключении.

Настройки хранятся в `SharedPreferencesAppSettingsRepository` в файле `ssh-vpn-client-settings`.

## 8. Routing mode и selected apps

Доступны два режима маршрутизации:

- `Proxy`: весь трафик приложений идет через VPN.
- `Selected apps`: через VPN идут только приложения из `selectedAppPackages`.

Режим общий для SSH, Smart Connect и OpenSource.

`VpnTunnelManager.applySplitTunnelSettings()`:

- Для `Proxy` не добавляет package filters и маршрутизирует все приложения.
- Для `Selected apps` вызывает `VpnService.Builder.addAllowedApplication()` для каждого выбранного package.
- Если выбран `Selected apps`, но список пустой, подключение блокируется ошибкой `No apps selected`.

App picker:

- Читает установленные приложения через `PackageManagerInstalledAppsRepository`.
- Кеширует список на 5 минут.
- Сортирует сначала пользовательские приложения, затем системные.
- В UI отображает label, package name, marker `System` и иконку приложения.
- Декодирует иконки максимум двумя IO-задачами, объединяет одинаковые запросы и хранит bitmap в 4 MiB LRU с TTL 5 минут между повторными открытиями экрана.

UI design system:

- Сохраняет существующие launcher icon и чёрно-оранжевую dark-палитру.
- Использует единую системную sans-serif типографику, стандартную нижнюю навигацию и grouped inset-поверхности с общей шкалой радиусов.
- Не использует blur, shader effects или бесконечные декоративные анимации; короткие press/state transitions создаются только во время пользовательского действия или смены состояния.
- Root tabs сохраняют собственное состояние, а нижняя панель скрывается на SSH secondary screens и в глобальном app picker.

Режима bypass в текущей модели нет.

## 9. Room database

База данных: `ssh-vpn-client.db`.

Версия схемы: `4`.

Entities:

Помимо SSH/OpenSource таблиц схема v4 содержит `smart_proxy_profiles`: отдельную копию metadata публичных профилей для Smart Connect. Она не имеет foreign key или DAO-пути к `proxy_profiles`, а секреты используют отдельный префикс `smart-proxy-profile-*`.

### `ssh_configs`

Хранит SSH конфигурации:

- `id`, `name`, `host`, `port`, `username`.
- `authType`: `PASSWORD` или `PRIVATE_KEY`.
- `passwordSecretId` - ссылка на Tink secret.
- `privateKeyId` - ссылка на `ssh_private_keys`.
- `fingerprint` - optional expected host fingerprint.
- `keepAliveIntervalSec`.
- `enableUdpForwarding` - experimental flag.
- `note`.
- `isSelected`.
- `createdAt`, `updatedAt`.

### `ssh_private_keys`

Хранит metadata приватных ключей:

- `id`, `name`.
- `privateKeySecretId`.
- `passphraseSecretId`.
- `note`.
- `createdAt`, `updatedAt`.

Сам приватный ключ и passphrase в Room не лежат.

### `proxy_profiles`

Хранит public/manual proxy profiles:

- `id`, `name`, `protocol`, `host`, `port`.
- `protocol` хранится именем enum `ProxyProtocol` (`VLESS`, `VMESS`, `TROJAN`, `HYSTERIA2`) и читается обратно через `enumValueOf`, поэтому имена entries нельзя переименовывать.
- `transport`, `security`, `flow`.
- `source`: `MANUAL`, `CLIPBOARD`, `REMOTE`.
- `sourceUrl`.
- `secretId` - raw URI в Tink secret storage.
- `fingerprint` - unique canonical hash.
- `isSelected`, `isPinned`, `isStale`.
- `lastTestStatus`, `lastLatencyMs`, `lastTestAt`.
- `createdAt`, `updatedAt`, `lastSeenAt`.

Миграции:

- `1 -> 2`: добавляет `proxy_profiles`.
- `2 -> 3`: добавляет `isPinned`.

## 10. Secret storage

`TinkSecretStorage` хранит sensitive values:

- SSH passwords.
- SSH private keys.
- SSH private key passphrases.
- Raw proxy profile URI.

Схема:

- Keyset: Android Keystore URI `android-keystore://ssh_vpn_secret_master_key`.
- Preferences: `ssh_vpn_tink_secrets`.
- Associated data: `ssh-vpn-secret:<id>`.

Есть миграция legacy secrets из `EncryptedSharedPreferences` `ssh_vpn_secrets`. Миграция идемпотентная и помечается в preferences.

Keystore-ключ не покидает устройство. Если keyset сохранён, но не читается, а исправный Keystore
отвечает, что master key `ssh_vpn_secret_master_key` отсутствует (данные перенесены с другого
телефона), `RecoveringKeysetLoader` стирает keyset и шифртексты под ним и создаёт новый keyset; в
Activity пишется строка `Saved passwords and keys can't be decrypted: ...` через `appendNotice()`: первое чтение
секрета часто происходит внутри Connect, прямо перед `setConnecting()`, который очищает лог. Провайдер
Keystore отвечает «ключа нет» на любую свою ошибку (до Android 12 - пока сервис недоступен, с Android 12 -
на всё, кроме KEY_NOT_FOUND), поэтому «нет» засчитывается, только если согласны все проверки
(`keystoreHasKey`): создаётся пробный ключ, и в двух раундах с паузой `500 ms` сначала ищется master
key, а сразу после него пробный ключ. Не нашёлся пробный ключ - вердикта нет; сбой одного поиска
master key должен повториться после паузы. Любая другая ошибка (ключ есть, Keystore не ответил,
`ProviderException`) пробрасывается как есть, без стирания.

Строки Room при этом остаются, и их secret id указывает в пустоту. Импорт маршрутов и каталога Smart
Connect проверяет, читается ли секрет строки с тем же fingerprint (`readableSecretIds`, пачками по 256);
если нет, строка получает ссылку из импорта под новым secret id, а старый id удаляется. Поэтому
маршруты из источника и каталог Smart Connect возвращаются со следующим sync, а повторный импорт
ручного маршрута восстанавливает его: это `updated`, а не `duplicates`, и source, выбор, pin и
результаты проверки строки не меняются. SSH-пароли и ключи восстанавливаются через Edit: `update()`
пишет секрет под прежний id.

Нечитаемой считается только ссылка, чей шифртекст не расшифровался. Чтение секретов глотает и сбой
загрузки keyset (тогда «не читается» всё сразу), поэтому `readableSecretIds` сначала вызывает
`SecretStorage.checkAvailable()`: `TinkSecretStorage` загружает keyset и бросает ошибку, если не
смог. Импорт или sync тогда падает до каких-либо изменений («Couldn’t import routes. Nothing was
changed»), и ссылки, которые читаются, не заменяются и не удаляются. Загруженный keyset остаётся в
памяти, так что после проверки не расшифроваться может только сам шифртекст.

## 11. Глобальное состояние VPN

`VpnConnectionState`:

- `status`: `DISCONNECTED`, `CONNECTING`, `CONNECTED`, `RECONNECTING`, `DISCONNECTING`, `ERROR`.
- `activeConfigId`.
- `errorMessage`.
- `diagnostics`.
- `activeTransport`: `SSH`, `XRAY` или `null`.
- `sessionOwner`: `SHADOW_SSH`, `SMART_CONNECT`, `OPEN_SOURCE` или `null`.

Реализация: `InMemoryVpnConnectionRepository`.

Особенности:

- Состояние живет в памяти через `MutableStateFlow`.
- Diagnostics буферизуются и публикуются в UI батчами раз в 250 мс.
- Diagnostics сохраняются в SharedPreferences `ssh-vpn-connection-state`.
- Diagnostics ограничены 500 строками, 131 072 символами суммарного текста и 2 048 символами на запись; TUN destination metadata редактируется до persistence.
- Persistence diagnostics ограничена интервалом 15 секунд, кроме forced updates.
- При `setConnecting()` diagnostics очищаются. Исключение - строки, записанные через `appendNotice()`: они
  переживают ближайшую очистку при `setConnecting()` (одну, не больше; в памяти процесса, до 8 строк), чтобы
  попасть в лог попытки, которую объясняют. `clearDiagnostics()` убирает и их.
- При `setDisconnected()` transport сбрасывается в `null`.
- При `setError()` transport сбрасывается в `null`.

UI учитывает и transport, и logical owner: Smart/OpenSource не показывают чужую Xray-сессию как собственную, но блокируют операции с общим native runtime до полного teardown.

## 12. Взаимоисключение VPN-сессий

Одновременно может быть активен только один VPN transport.

`ConnectVpnUseCase`:

1. Валидирует выбранную SSH конфигурацию.
2. Валидирует selected apps.
3. Валидирует SSH key для private key auth.
4. Если активен `XRAY`, отправляет `OpenSourceVpnService.disconnectIntent()`.
5. Ждет до 2 секунд, пока состояние станет disconnected или transport перестанет быть `XRAY`.
6. Запускает `SshVpnService`.

`ConnectProxyVpnUseCase`:

1. Валидирует выбранный proxy profile.
2. Валидирует selected apps.
3. Если активен `SSH`, отправляет `SshVpnService.disconnectIntent()`.
4. Ждет до 2 секунд, пока состояние станет disconnected или transport перестанет быть `SSH`.
5. Запускает `OpenSourceVpnService`.

`ConnectSmartVpnUseCase` валидирует routing, останавливает чужую logical VPN-сессию, сохраняет `desiredActive` и запускает `SmartConnectVpnService`. Process-wide `VpnRuntimeLeaseRegistry` не позволяет поздней команде одного logical owner вытеснить уже живой runtime другого owner; новая generation того же owner безопасно инвалидирует только его старую generation.

`DisconnectVpnUseCase` отправляет disconnect intent в сервис активного транспорта.

## 13. Android VPN interface

`VpnTunnelManager` создает Android TUN:

- Session name: `Secure connection`.
- MTU/mode: SSH `8500` + blocking I/O, Xray `1500` + nonblocking I/O.
- IPv4 для обоих режимов: address `10.10.0.2/32`, route `0.0.0.0/0`, DNS `1.1.1.1`/`8.8.8.8`.
- IPv6 только для Xray: address `fd00:10:10::2/128`, route `::/0`, Cloudflare/Google IPv6 DNS. SSH остаётся IPv4-only, поскольку Kotlin forwarder не реализует IPv6.
- Android Q+: `setMetered(false)`.
- TUN owner token не позволяет cleanup старого service/run закрыть новый interface.
- Физическая сеть задаётся через `setUnderlyingNetworks` и должна иметь `INTERNET + NOT_VPN`; `VALIDATED` предпочтителен, но не обязателен для cellular fallback.
- Split tunneling через `addAllowedApplication()` для `Selected apps`.

Один `VpnTunnelManager` общий для SSH, Smart Connect и OpenSource runtime; owner token и runtime lease защищают новый TUN от cleanup устаревшей команды.

## 14. SSH VPN runtime

Основные классы:

- `SshVpnService`.
- `SshConnectionManager`.
- `VpnTunnelManager`.
- `Tun2SocksManager`.
- `KotlinTunForwarder`.
- `VpnProtectedSocketFactory`.
- `SshTransportLink` / `LinkWatchdog` (раздел 14.1).
- `ReconnectSupervisor`, `ReconnectWakeHelper` (раздел 16).

Поток подключения:

```text
MainViewModel.connect()
  -> ConnectVpnUseCase
    -> SshVpnService.connectIntent()
      -> SshVpnService.runConnectionLoop()
        -> SshConnectionManager.connect()
        -> VpnTunnelManager.establish()
        -> Tun2SocksManager.start()
        -> KotlinTunForwarder.start()
```

`SshConnectionManager.connect()`:

- Создает JSch session.
- При private key auth загружает ключ из Tink-backed repository.
- Настраивает BouncyCastle-backed EdDSA support.
- Настраивает `PreferredAuthentications`: `password` или `publickey`.
- Использует `StrictHostKeyChecking=yes` и custom `HostKeyRepository`: configured fingerprint проверяется во время key exchange до user authentication.
- Увеличивает JSch `max_input_buffer_size` до 4 MiB; буфер стартует малым и растёт динамически.
- Настраивает server alive interval в диапазоне 15–300 секунд; при выключенном экране effective interval не менее 120 секунд и восстанавливается без reconnect после `SCREEN_ON`.
- Использует `VpnProtectedSocketFactory`: DNS выполняется выбранной физической сетью, затем socket проходит `bind -> protect -> connect` с общим deadline и fallback по A/AAAA адресам.

Fingerprint behavior:

- Фактический server host key fingerprint логируется.
- Если expected fingerprint пустой, совместимость сохраняется, но UI/diagnostics показывают явное предупреждение о непроверенной host identity.
- Поддерживаются OpenSSH SHA-256 и legacy MD5; сравнение digest выполняется constant-time.
- При mismatch authentication не запускается, возвращается `Fingerprint mismatch`.

### 14.1 SSH link: транспорт, который нельзя потерять молча

Каждая SSH-сессия получает `SshTransportLink` (`SSH link #N` в логе). Сокет по-прежнему открывает
`VpnProtectedSocketFactory` (`resolve -> bind -> protect -> connect`), но теперь им владеет приложение,
а не JSch:

- `TCP_USER_TIMEOUT = 30 s` через `ParcelFileDescriptor.fromSocket` + `Os.setsockoptInt`: если
  отправленные данные 30 s бодрствования не подтверждены, ядро рвёт соединение, и все зависшие
  `read()`/`write()` JSch падают. Без опции Linux ретраит около 15 минут, и всё это время JSch считает
  сессию живой. Если опция не встала - строка `TCP_USER_TIMEOUT not applied`, не фатально.
- Обёртки стримов сокета считают байты: возраст последнего байта в обе стороны, где сейчас reader
  JSch, висит ли запись, первая запись без ответа сервера.
- `kill()` закрывает сокет из любого потока без блокировки, в том числе посреди `connect()`.
- Общий дедлайн попытки: `2 x connectTimeout`, не меньше 15 s (реконнект 8 s -> 16 s, первое
  подключение 20 s -> 40 s). `session.connect(timeout)` ограничивает только отдельное чтение
  handshake; сервер, который цедит байты, раньше держал попытку бесконечно. Ошибка маппится в
  `Connection timeout`.
- Разбор никогда не ждёт сеть: сначала закрывается сокет, `Session.disconnect()` уходит в пул
  потоков. На мёртвом линке `disconnect()` пишет `CHANNEL_CLOSE` через тот же lock записи JSch, на
  котором висит писатель, и раньше мог встать вместе с реконнектом. `disconnectIfCurrent`,
  `prepareForReconnect` и полный teardown закрывают сокет раньше, чем трогают каналы и форвардер.

Watchdog (`LinkWatchdog`, чистая логика - `LinkJudge`) тикает только пока CPU не спит, все пороги
считаются в `uptimeMillis`. Вердикты:

- `PROBE_TIMEOUT`: после SSH keepalive (`keepalive@jcraft.com`, отвечает сам sshd) 8 s не пришло ни
  байта, а reader JSch всё это время ждал в `read()`. Часы ответа стартуют, когда keepalive реально
  записан; отметка RX берётся прямо перед записью, так что быстрый ответ не теряется. Ответом
  считается любой байт от сервера.
- Keepalive, записанный сразу после аплоада от 32 KiB (за последние 8-16 s), может стоять в очереди
  ядра за этими данными - очередь приложению не видна. Такая проба ждёт ответа 45 s, вердикт пишет
  `written behind X of upload`. Живой аплоад отвечает раньше: sshd шлёт window adjust примерно на
  каждые 96 KiB, а мёртвый путь под аплоадом ловит TCP_USER_TIMEOUT.
- Проба одна за раз: пока предыдущая без ответа, новая не уходит (`ALREADY_PENDING`). Keepalive,
  который JSch не смог даже записать за минуту, снимается без вердикта.
- `READER_GONE`, `BLOCKED_WRITE` (запись в сокет не возвращается 45 s - страховка к
  TCP_USER_TIMEOUT), `PROBE_SEND_FAILED`.
- `READER_STALLED`: reader 20 s стоит на доставке данных в один канал (`PipedInputStream.awaitSpace`)
  и не читает сокет - head-of-line, заморожены все потоки. С 5 s пишется строка со стеком reader'а.
  Это страховка к собственному пределу форвардера в 10 s для потока, ждущего окно клиента.

Проба уходит на каждое включение экрана, событие сети и `TUN stall`; на новый TCP-поток, если линк
молчал 20 s реального времени, сон включительно (не чаще раза в 10 s); и по собственному триггеру
линка - что-то отправили, а сервер 6 s молчит (не чаще раза в 15 s). Последнее ловит путь, умерший под аплоадом: писатели JSch стоят
там на SSH-окне канала, а не в `socket.write`, и другие признаки не срабатывают. При вердикте сокет
уже закрыт, `isConnected` падает за миллисекунды, сервис получает `TransportDead(linkId)`.

Для полевой проверки half-open без изменений на сервере есть `tools/blackhole_proxy.py`: прокси на
Mac, который по `b` перестаёт пропускать байты в обе стороны без FIN и RST.

## 15. Kotlin TUN forwarder

`KotlinTunForwarder` читает IPv4 packets из TUN и реализует forwarding на уровне приложения.

Поддерживается:

- TCP forwarding через SSH `direct-tcpip`.
- UDP DNS на port `53`.
- DNS-over-TCP через SSH, только port `53` на стороне сервера. Это fallback для каждого запроса.
- DNS over HTTPS через SSH (`dnsOverHttps`, по умолчанию включён):
  - Запрос уходит POST'ом (RFC 8484) на `https://cloudflare-dns.com/dns-query` (`1.1.1.1:443`) и
    `https://dns.google/dns-query` (`8.8.8.8:443`) - по TLS, а TLS идёт поверх SSH `direct-tcpip`
    канала (`DnsOverHttps.kt`): имя не видно ни сети телефона, ни сети сервера.
  - TLS поднимает платформа: `SSLSocket` поверх `SshChannelSocket` (потоки канала как `Socket`),
    SNI и проверка сертификата по имени хоста (`endpointIdentificationAlgorithm = HTTPS`).
    Дедлайн запроса по-прежнему обеспечивает отключение канала, а не таймаут сокета.
  - Ответ принимается только если это ответ (QR) на тот же transaction id; всё остальное -
    ошибка, а не ответ. HTTP-обвязка (`DohHttp`) разбирает `Content-Length`, `chunked` и тело до
    закрытия, с потолками на заголовки (`8 KiB`) и тело (`4 KiB`).
  - DoH получает не больше половины оставшегося времени запроса; при любой ошибке (отказ канала,
    сертификат, HTTP-ошибка, не тот ответ) запрос уходит обычным DNS-over-TCP. Включённая настройка
    не может стоить ни одного lookup'а.
  - Endpoint, который не ответил, выключается на `5` минут или до смены SSH-транспорта
    (`DohEndpointAvailability`), в лог пишется одна строка на транспорт.
- Порядок резолверов (`TunnelDnsPolicy`): тот, что спросило приложение, затем резолверы туннеля
  (`1.1.1.1`, `8.8.8.8` - те же, что VPN-интерфейс отдаёт приложениям). Ответ всегда возвращается от
  адреса, который спросило приложение. Резолвер, за которым идёт следующий, получает половину
  оставшегося времени запроса, а резолвер на частном адресе - не больше `1.5 s`: внутренний резолвер
  на стороне сервера отвечает за миллисекунды, а роутер телефона (`192.168.x.1`, резолвер оператора в
  `10.x`/`100.64.x`) из сети сервера недостижим.
- Резолвер, который не ответил, запоминается как молчащий на `5` минут (до смены SSH-транспорта) и
  пропускается: платит только первый запрос. Ответ запасного резолвера отметку не снимает, снимает
  только ответ самого резолвера, истечение срока или смена транспорта (`SilentResolverTracker`). Учёт
  ответов и отказов держит `TunnelDnsHealth`: ответ обрывает серию отказов, но отметки не трогает;
  серия из `3` отказов пишется в лог один раз. Строка в логе:
  `DNS over SSH: <резолвер> did not answer (...); asking <следующий> instead`.
- Открытие `direct-tcpip` канала ждёт, пока сервер дозвонится до адресата, до `10 s` для
  недостижимого. Поэтому открытия идут в своём пуле (`connect`, поток на поток TCP, до двух лимитов
  сессий + `32`: закрытый поток держит своё открытие до таймаута), а не в общем пуле: раньше несколько недостижимых адресов занимали все `8`
  общих потоков, и за ними вставали загрузки всех живых потоков - замирал весь туннель. DNS -
  `16` воркеров вместо `4`.
- Запись аплоада в SSH-канал тоже у каждого потока своя (пул `upload`, handoff без очереди, до лимита
  сессий + `16`, простаивающий writer живёт `15 s`). Запись JSch ждёт окно канала без таймаута и не
  реагирует на interrupt; раньше несколько потоков с закрытым окном занимали все `8` общих
  control-потоков, и замирал аплоад всех остальных. Теперь такой поток держит только свой writer,
  а закрытие канала (reset, idle/pressure cleanup, смена транспорта) его освобождает.
- Writer JSch держит монитор канала всю запись, в том числе пока ждёт сокет сессии за записями
  других потоков; `disconnect()` нужен тот же монитор, а потом сокет для CLOSE. Поэтому поток чтения
  TUN (RST клиента, ACK на наш FIN) канал не отключает сам: поток сразу становится CLOSED и уходит из
  таблицы, а `disconnect()` выполняет `ChannelCloser` (пул `close`, `4` потока, очередь без ограничения,
  простаивающие живут `15 s`). Остальные потоки и остановка форвардера отключают каналы сами; при
  остановке отложенные отключения, которые ещё не начались, выполняются на месте, так что ни один канал
  не остаётся открытым.
- VoIP UDP на Telegram-рефлекторы - relay поверх TCP (см. ниже).

### 15.0 Кэш DNS и watchdog датапата

- Ответы UDP/53 кэшируются в forwarder (`DnsCache.kt`): ключ - резолвер плюс вопрос с именем в
  нижнем регистре, срок жизни - минимальный TTL записи в ответе, потолок `600 s`, `512` ответов,
  вытеснение LRU. Без кэша каждый запрос стоил отдельного SSH-канала и двух round trip'ов, а одна
  страница тянет десятки имён.
- Переиспользованный ответ переадресуется на новый query id, а TTL всех записей уменьшается на
  время, проведённое в кэше, чтобы клиент не держал его дольше положенного. Кэшируются только
  обычные запросы с одним вопросом и ответы `NOERROR`/`NXDOMAIN`; всё, что не разобралось, идёт к
  резолверу. Кэш переживает реконнект SSH и отвечает во время него.
- Watchdog датапата раз в `500 ms` проверяет связку «приложения шлют, а из SSH не пришло ничего
  дольше `1.5 s`» и пишет одну строку на эпизод: сколько сессий активно, сколько потоков стоит в
  ожидании окна клиента, насколько заполнена очередь TUN-writer'а, плюс строку о том, сколько
  залипание длилось. Это ответ на фризы, при которых в логе раньше было пусто: реконнекта нет,
  ошибки нет, значит стоп внутри датапата.
- Чистка сессий под давлением больше не трогает живые keep-alive: порог простоя `150 s`, короткий
  `20 s` - только когда таблица упёрлась в лимит и новый поток всё равно получил бы отказ. Каждый
  проход пишет строку с числом закрытых сессий и заполненностью таблицы.
- Начало и конец эпизода залипания уходят в сервис (`onTransportStall`): начало - повод для пробы
  SSH-линка и первая ступень лестницы деградации (раздел 16). Эпизод, переживший hot reconnect,
  сообщается заново - уже про новый транспорт. Новый TCP-поток (`onNewFlow`) даёт
  сервису проверить линк, молчавший 20 s. Оба колбэка только кладут событие и не блокируют поток
  чтения TUN.

### 15.1 VoIP UDP relay

SSH не умеет форвардить UDP: `direct-tcpip` - это только TCP. Из-за этого звонки Telegram
раньше не работали, а обычные приложения (HTTP/HTTPS) проблем не замечали.

Рефлекторы Telegram принимают тот же самый набор датаграмм по TCP, но не на UDP-медиапорту: SYN на
`598`/`599`/`1400` дропается и с SSH-сервера, и с посторонних сетей, а TCP-транспорт слушает `443`
(проверено на `91.108.9.4`, `.67`, `.101`, `.121`). Формат кадров - тот же, что пишет
`RawTcpSocket` в tgcalls: пролог `0xEEEEEEEE` и `uint32` little-endian длина на пакет. Forwarder
этим и пользуется:

- destination-IP проверяется по анонсированным Telegram префиксам (`TelegramNetworks`,
  источник - `core.telegram.org/resources/cidr.txt`);
- на каждый UDP flow (`client ip:port` -> `reflector ip:port`) открывается один SSH `direct-tcpip`
  канал на `reflector ip:443`; если `443` не ответил, вторым кандидатом пробуется исходный
  UDP-порт, а сработавший порт запоминается на хост до конца жизни SSH-транспорта;
- в канал один раз пишется пролог `0xEEEEEEEE`, дальше каждая датаграмма уходит как
  `uint32 little-endian длина + payload` без изменений: data-пакет рефлектора уже самодостаточен
  (`peer_tag | sender_tag | big-endian размер | payload`);
- 40-байтный UDP-ping рефлектора не пересылается как есть: каждый ping - и первый, и последующие
  keepalive - превращается в 20-байтный TCP hello (`peer_tag(16) | 00 00 00 00`). На TCP-стриме
  ping был бы прочитан как data-пакет с длиной `0xFFFFFFFF`;
- сразу после первого hello relay сам отдаёт клиенту этот ping обратно: tgcalls считает TCP-порт
  рефлектора готовым по факту установленного сокета, а клиент здесь работает по UDP-ветке, где
  готовность приходит только со входящим пакетом, несущим его `peer_tag`. Без этого ответа
  кандидат-рефлектор не используется, даже когда поток уже поднят;
- входящий поток разбирается обратно на кадры и отдаётся в TUN как UDP-датаграммы от
  `reflector ip:port`, то есть с исходного UDP-порта, а не с `443`;
- лимиты: `24` одновременных flow, uplink-очередь на flow `64 KiB` и `256` датаграмм, `16`
  датаграмм за один проход relay-воркера, connect timeout `2 s` на кандидата, idle-таймаут
  `45 s` с проверкой каждые `15 s`, park назначения на `5` минут, если не ответил ни один
  TCP-порт;
- downlink пишется в TUN с ограниченным ожиданием `25 ms` и дропается вместо блокировки writer.

Ограничения:

- Произвольный non-DNS UDP (QUIC, STUN, игры, WireGuard) не проксируется и отбивается ICMP
  `port unreachable`. Отказ теперь адресный, а не общий rate-limit: первая датаграмма каждого
  потока (`client ip:port` -> `dst ip:port`) получает ICMP всегда, повторы - не чаще раза в
  секунду на поток, а общий token bucket (`64` пакета, refill `15 ms`) остался только как потолок
  против флуда, чтобы writer queue не переполнилась. Это важно для клиентов на `connect`-нутых
  UDP-сокетах (QUIC, многие игры): они видят `ECONNREFUSED` сразу и уходят на TCP, вместо того
  чтобы ждать свой хендшейк-таймаут.
- Отклонённые потоки логируются с портом и подписью (`443 (QUIC)`, `3478 (STUN/TURN)`), лимит
  строк `20`; раз в минуту пишется сводка вида `N unsupported flow(s) rejected in the last 60s;
  top ports: ...`, поэтому после исчерпания лимита всё ещё видно, что именно не проходит.
- Если ни один TCP-порт рефлектора не ответил, forwarder один раз за транспорт пишет вердикт:
  проблема в egress SSH-сервера, а не в приложении (те же хосты отвечают на `443` из других
  сетей). Звонки через такой сервер не поднимутся, остальной Telegram не затронут.
- Полноценный UDP (звонки не-Telegram, игры, QUIC) доступен только в режиме `opensource`: TUN-
  инбаунд Xray несёт TCP и UDP, а VLESS/VMess/Trojan-аутбаунд умеет UDP поверх своего протокола.
  Hysteria 2 сама работает поверх UDP/QUIC и передаёт UDP приложений через UDP relay сервера. Если
  relay на сервере выключен, TCP проходит (и проверки маршрута зелёные), а UDP, включая DNS
  устройства, не работает (раздел 33).
- Relay работает только для рефлекторов Telegram: у других протоколов нет TCP-транспорта с той же
  семантикой датаграмм.
- Если Telegram договорился о версии стека без reflector-поддержки, звонок всё равно может не
  подняться - это решается на стороне Telegram, не в приложении.
- Legacy-поле `enableUdpForwarding` осталось только для совместимости схемы; no-op переключатель
  удалён из UI, relay включён всегда.

Оптимизации forwarder:

- Отдельные bounded executors для upload-записи (writer на flow), открытия каналов, DNS, UDP relay, remote reads и отложенных отключений каналов; deadline/cleanup scheduler queues логически ограничены числом активных операций, а отменённые futures удаляются через `removeOnCancelPolicy`.
- Пул, которому не удалось запустить поток (на Android `Thread.start` бросает `OutOfMemoryError`, когда не проходит `pthread_create`: у процесса кончились потоки или адресное пространство под их стеки), отказывает в задаче так же, как переполненный (`submitToPool`, `PoolRefusal.NO_THREAD`): поток TCP сбрасывается, UDP relay закрывается, DNS-запрос считается отказом. Пул `close`, пока в нём меньше `4` потоков, на каждое отключение канала запускает новый поток, а не ставит его в очередь; если поток не запустился, отключение уходит в очередь к ещё живым потокам `close` и выполняется на месте, только когда их не осталось, - и тогда вместе со всем, что лежит в очереди. Последний поток `close`, уходя по простою, запускает себе замену, если в очереди что-то появилось; не запустив её, он выполняет очередь сам. Замену он не запускает, пока пул считает другой поток, а пул считает поток уже с начала его запуска: если это поток следующего отключения и он не запустится, последний поток уйдёт, оставив очередь без потоков. Вызывающий этого отключения, когда счётчик уже вернулся назад, находит пул пустым и выполняет всю очередь. Раньше ошибка вылетала из `execute` на поток чтения TUN или поток пула и роняла процесс. В лог: `<pool> worker thread could not be started (process out of threads)`.
- Blocking TUN использует один bounded writer; переполнение переводит forwarding layer в degraded/rebuild вместо неограниченного роста памяти.
- MSS вычисляется из TUN MTU (`8460` при MTU `8500`), TCP/IP packet строится без промежуточной копии payload.
- Во всех профилях JSch local channel receive window, outer SSH socket request и dynamic input-buffer ceiling равны 4 MiB; upload queue — 512 KiB на flow, TUN write queue — 256 пакетов. Это сохраняет минимум `2 × BDP` для 100 Мбит/с при RTT 106 мс и не урезает активную передачу в Battery Saver.
- Normal/Battery Saver/Android low-RAM уменьшают только session cap `128/64/32` и retained packet pool `64/32/32`. Профиль применяется при построении нового TUN pipeline.
- 32-битный процесс (`Process.is64Bit() == false`: APK `armeabi-v7a`/`x86`) получает session cap не больше `64`, остальное в профиле не меняется. У TCP-потока до трёх своих потоков (remote reader, upload writer, connect, пока открытие закрытого потока ещё ждёт таймаута) по ~1 MiB стека: при `128` потоках пулы upload и connect вырастают до `144 + 288`, плюс до `168` reader'ов - около 600 MiB адресного пространства, которое 32-битный процесс делит с heap ART, boot image и native-библиотеками. При `64` потолки upload и connect - `80 + 160`, а reader'ов столько, сколько открытых каналов.
- Upload queue управляет advertised TCP window. Любое отправленное нулевое окно остаётся sticky до отдельного положительного reopen ACK на актуальном sequence; обычный positive packet со старым sequence не может ошибочно снять latch. FIN закрывает SSH output после drain очереди.
- Принятые payload coalesce-ятся в максимум восемь блоков по 64 KiB при capacity 512 KiB; два завершённых блока кешируются для повторного использования. Byte capacity является единственным advertised limit, поэтому мелкие сегменты не сжимают окно раньше времени. Rejected/duplicate/zero-window payload проверяется до копирования.
- Upload flush - один writer на flow за раз (порядок байт сохраняется), он пишет очередь блоками по 64 KiB, пока она не опустеет, затем закрывает SSH output после FIN. Fairness между параллельными upload больше не зависит от общего пула: у каждого flow свой writer.
- Outbound IPv4/TCP кеширует и переиспользует до 64 возвращённых полных MTU-буферов; буфер возвращается в cache только после TUN write/drop, а payload не создаёт отдельный packet-sized массив. Лимит 64 относится к retained cache, а не к общему числу transient allocations при backlog.
- `TcpPacketSender` имеет primitive JVM signature без `Function11` boxing; advertised window снимается под сериализованным outbound/session lock.
- TUN writer блокируется на `take()` и zero-window reader на `Condition.await()`, поэтому idle path не создаёт периодических wakeups.
- DNS query имеет hard timeout 10 секунд; timeout disconnects соответствующий channel.
- DNS timeout core threads завершаются после idle.
- Periodic session maintenance отсутствует: client/remote FIN cleanup планируется событийно, сохранённые futures отменяются при close/reschedule, pressure cleanup запускается single-flight только при превышении порога. Client-FIN cleanup использует 60 секунд именно бездействия после последней half-close активности, remote-FIN TTL — 30 секунд; cleanup worker также освобождает thread stack после 60 секунд idle.
- Лимит подробных diagnostic logs.
- Сброс idle TCP sessions после сна убран вместе со старым wake recovery: мёртвый SSH-линк заменяется
  целиком, и hot reconnect сам сбрасывает все клиентские потоки (раздел 16).

## 16. SSH reconnect и wake recovery

`SshVpnService` работает как foreground service и возвращает `START_NOT_STICKY`. Connect/disconnect сериализованы через lifecycle `Mutex`; монотонные command/run id, захваченный конкретным run process-wide runtime lease и service-owner identity отсекают устаревшие команды до захвата общих SSH/TUN/VPN managers. Terminal transition выполняется на main thread и меняет state/foreground только после успешного `stopSelfResult(startId)`, поэтому старый disconnect/failure не может остановить уже поставленный Android новый start. При disconnect SSH transport сначала закрывается на `Dispatchers.IO`, после чего отменённый connection job получает ограниченное время на завершение; `onDestroy` также ставит тяжёлый teardown в IO service scope. Xray runtime дополнительно привязан к generation, и stale cleanup может останавливать только generation своей попытки.

Один владелец реконнекта:

- Попытки подключения запускает только connection loop (`runConnectionLoop`). Решения принимает
  `ReconnectSupervisor` - чистый класс без Android и потоков: фазы `CONNECTING/CONNECTED/BACKOFF`,
  поколение (id SSH-линка), backoff и лестница деградации. Всё остальное - вердикты watchdog'а,
  сетевые колбэки, экран, подсказки форвардера, alarm - кладётся в канал `runtimeEvents` как
  `ReconnectTrigger` и получает решение: `Probe`, `Interrupt`, `RetryNow` или `Ignore`.
- Триггеры несут время постановки в очередь и, где это важно, id линка. Вердикт, сообщение о
  залипании или потеря адреса про линк #6 не трогают линк #7. Подсказка, пролежавшая в очереди всю
  неудачную попытку (включение экрана, SYN приложения), уже учтена этой попыткой и не сокращает
  следующее ожидание; смена сети - сокращает.
- Каждый триггер оставляет строку `Reconnect trigger [источник] -> решение`, включая
  проигнорированные, с причиной. Повтор одной пары (источник, тип решения) - не чаще раза в минуту,
  со счётчиком `(+N similar)`; `Interrupt` не сворачивается никогда. Пустой лог во время фриза теперь
  значит «ничего не сработало», а не «сработало и потерялось».

Reconnect:

- Initial delay 250 мс, max 30000 мс при включённом экране. При выключенном экране backoff растёт
  дальше, до 5 минут: каждая попытка во сне - это пробуждение, и лежащий сервер не должен будить
  телефон раз в 30 секунд всю ночь.
- Backoff сбрасывается только после соединения, прожившего минимум 30 секунд; потеря такого
  соединения - реконнект сразу.
- Ожидание прерывается триггерами: экран включился, сеть появилась, сменилась, прошла валидацию или
  разблокирована, alarm. Между стартами попыток минимум 1 s. Потеря валидации ожидание не сокращает.
- Трафик приложений без транспорта (SYN или DNS) тоже сокращает ожидание. Форвардер сообщает о нём и
  на паузе, то есть именно во время backoff. Но только вдвое и не дальше 15 s от начала ожидания:
  сессия, которая раз за разом умирает молодой, не должна оживляться каждым SYN.
- Корутинный `delay` в deep sleep стоит, поэтому ожидание длиннее 4 s страхуется
  `AlarmManager.setAndAllowWhileIdle(ELAPSED_REALTIME_WAKEUP)`, а короткое - wake lock'ом на его
  длительность (при включённом экране это ничего не стоит и страхует выключение экрана посреди
  ожидания). Когда триггер приближает дедлайн, защита перевзводится под новый.
- Если usable `INTERNET + NOT_VPN` physical network отсутствует, loop suspend-ится на `StateFlow` до
  network callback, без alarm и без lock попытки (мост до попытки истекает сам, максимум 10 s).
- До первого успешного подключения unrecoverable auth/key/fingerprint ошибки переводят state в `ERROR`.
- После первого успешного подключения сервис старается восстановиться автоматически.
- Если TUN pipeline жив, SSH reconnect может пройти без пересоздания Android VPN interface.
- Если forwarder деградировал или остановился, pipeline пересоздается.

Wake lock:

- `PARTIAL_WAKE_LOCK` `shadow-ssh:reconnect` берётся только на время реконнекта, всегда с таймаутом:
  - одна попытка подключения при выключенном экране, уже после выбора сети: «дедлайн попытки + 15 s»,
    отпускается в `finally`. Без него CPU засыпает между SYN и концом handshake, и начатый реконнект
    стоит до следующего чужого пробуждения;
  - ожидание backoff не длиннее 4 s (плюс 1 s запаса);
  - мост до 10 s при выключенном экране от решения о реконнекте (вердикт watchdog'а, потеря сессии,
    неудачная попытка, конец ожидания) до попытки: на любом переключении потоков CPU может уснуть, и
    реконнект встанет до чужого пробуждения. Снимается, когда ожидание встаёт на alarm или попытка
    берёт свой lock, иначе истекает сам;
  - alarm-ресивер держит CPU до 10 s, пока loop не подхватит событие.
- Держатели учитываются по отдельности, у каждого свой дедлайн: запоздалый release старой попытки не
  снимает lock новой. Платформенный lock не reference counted и держится до самого дальнего дедлайна.

Монитор активного соединения:

- Cadence 5 секунд при screen-on и 30 секунд при screen-off, плюс немедленно по любому триггеру.
- Транспорт считается живым по `isTransportAlive`, а не по `isConnected`: убитый или приговорённый
  watchdog'ом линк транспортом не считается, даже пока JSch ещё не заметил.
- `SSH heartbeat` раз в 5 минут: состояние линка (возраст последнего байта в обе стороны, где reader,
  пробы и RTT), число TCP-сессий, сеть, `blocked`, экран, Doze и сколько устройство проспало с прошлого
  heartbeat'а (рост `elapsedRealtime - uptimeMillis`).
- Лестница деградации: `TUN stall` -> проба линка; стоп держится 60 s при живом линке -> hot reconnect;
  вернулся в течение 10 минут -> полный rebuild VPN. Ступени срабатывают сразу: ступень существует,
  только пока форвардер сообщает о залипании - минуту без байта данных каналов, пока приложения шлют.
  Минута считается во времени бодрствования: телефон, проспавший её, залипания не наблюдал.
  Сигнал деградации самого форвардера по-прежнему откладывается через `shouldDeferVpnDisruption`.
  Транспорт, трижды подряд умерший моложе 30 s, получает один rebuild на серию.

Wake recovery:

- Сервис регистрирует dynamic receiver на `SCREEN_OFF` и `SCREEN_ON`.
- На каждое включение экрана (раньше - только после 5 минут) уходит одна SSH keepalive-проба. NAT,
  истёкший во сне, находится за время пробы, а не первым приложением, упавшим по таймауту.
- Прежняя проба `direct-tcpip` к `1.1.1.1:443` и сброс idle TCP sessions после сна не используются:
  мёртвый линк реконнектится целиком, а hot reconnect и так сбрасывает все клиентские потоки.

Сеть:

- Handoff на другую физическую сеть работает как раньше, но сокет старого транспорта закрывается до
  паузы форвардера, под `sessionLock` не остаётся ничего, что может ждать сеть.
- `UnderlyingNetworkMonitor` дополнительно сообщает о событиях выбранной сети, которые не handoff:
  смена адресов (`onLinkPropertiesChanged`), смена валидации, `onBlockedStatusChanged`. Исчез адрес
  SSH-сокета - hot reconnect сразу; иначе проба. Блокировка трафика приложения Android'ом (Doze, Data
  Saver, фоновые ограничения) пишется в лог и в heartbeat.

## 17. SSH diagnostics и terminal

Diagnostics:

- Все ключевые этапы подключения пишутся в `VpnConnectionRepository`.
- На SSH главной diagnostics показываются только если `showLogsOnMain == true` и активный transport не `XRAY`.
- Есть копирование diagnostics в clipboard.

Tunnel check:

- `MainViewModel.checkTunnel()` вызывает `SshConnectionManager.checkTcpForward()`.
- По умолчанию SSH `direct-tcpip` открывается к самому серверу: `127.0.0.1:<порт SSH>`, затем
  `127.0.0.1:22` (сервер за пробросом порта), затем адрес, к которому подключилось приложение.
  Проверяется проброс через туннель, а сервер никуда, кроме своего SSH-порта, не подключается.
- Кнопка меняет цвет по результату: idle, success, failure.

Terminal:

- Включается настройкой `showTerminalOnMain`.
- Открывает JSch shell channel с PTY type `xterm`.
- Output хранится chunk-буфером максимум 65 536 символов и публикуется в UI не чаще раза в 250 мс.
- Shell закрывается при collapse панели, `Activity.ON_STOP`, disposal, disconnect или смене active transport; late callbacks отсекаются generation token.

## 18. Quick Settings tile

`SshVpnTileService`:

- Показывает статус текущего global VPN state; subtitle (API 29+) — `<mode> · <status>`. Mode — `sessionOwner` живой сессии (connecting/connected/reconnecting/disconnecting), иначе режим, который запустит клик. Tile перерисовывается при изменении и VPN state, и сохранённого режима.
- По клику:
  - если VPN connecting/connected/reconnecting/disconnecting, вызывает `DisconnectVpnUseCase`, который останавливает сессию по её owner (SSH, OpenSource или Smart);
  - если disconnected/error, запускает последний committed режим из `LastVpnSessionStore`; без сохранённого значения — SSH.
- Повторный клик, пока предыдущий ещё обрабатывается, игнорируется.

`LastVpnSessionStore` (SharedPreferences `vpn-session-history`, key `last_session_owner`, значения `shadow-ssh` / `opensource` / `smart-connect`) хранит режим последнего committed старта. `ConnectVpnUseCase`, `ConnectProxyVpnUseCase` и `ConnectSmartVpnUseCase` записывают его в commit point: после всех проверок и успешного `canProceedAfterVpnOwnerStop`, непосредственно перед `setConnecting`/`setReconnecting` (для Smart — перед `smartConnectStateStore.begin()`). Поэтому запись покрывает кнопки вкладок, tile и settings reconnect, но не проваленную валидацию и не прерванное переключение owner. Disconnect, error, revoke и переключение вкладок значение не сбрасывают: `VpnConnectionState.sessionOwner` при отключении обнуляется, а этот store — нет.

Решение о запуске принимает чистая функция `resolveQuickTileConnectPlan` (`vpn/QuickTilePolicy.kt`): либо `Connect(owner)`, либо `OpenApp(tab, reason)`. Tile никогда не запускает другой режим вместо сохранённого. Проверки по режимам:

- SSH: выбрана config; для `PRIVATE_KEY` ключ существует.
- OpenSource: `openSourceConsentVersion >= OpenSourcePolicy.CONSENT_VERSION`, выбран route, Xray core установлен.
- Smart: consent по тому же условию, что и в `GlobalTabsHost`; Xray core установлен.
- Для всех: непустой `Selected apps` в режиме selected apps и выданное VPN permission.

Проверка Xray core выполняется на `Dispatchers.IO`: первая проверка загружает установленный core через class loader. При невыполненном условии tile публикует причину там, где её показывает вкладка режима: `setError(configId/profileId)`, а для Smart дополнительно `smartConnectStateStore.fail(keepDesiredActive = false)`. Затем tile выставляет `activeGlobalTab` (`GlobalTabsHost` следует за ним и в уже запущенной activity) и открывает приложение. Отсутствие consent ошибкой не считается: открывается вкладка, её consent dialog берёт управление на себя.

Публикация ошибки защищена `canPublishQuickTileStartFailure`: при проверке условий она не перетирает старт, успевший прийти из приложения. Если use case бросил исключение уже после commit point, состояние CONNECTING этого owner без сервиса превращается в error, и tile не зависает в Connecting.

## 19. OpenSource policy и предупреждения

`OpenSourcePolicy`:

- `CONSENT_VERSION = 1`.
- Public source: `https://gitverse.ru/api/repos/zieng2/wl/raw/branch/master/list_universal.txt`.
- Disclaimer: public configurations are third-party and used at user risk.

При переходе на OpenSource:

- Если `showOpenSourceWarningOnEnter == true`, показывается warning dialog.
- Confirm сохраняет consent version и, если auto-refresh включен, планирует background sync.
- Back возвращает на `shadow-ssh`.

На OpenSource странице есть risk banner. Его раскрытость хранится в `openSourceRiskBannerExpanded`.

## 20. OpenSource profile import и sync

Основные классы:

- `ProxyShareLinkParser`.
- `RoomProxyProfileRepository`.
- `PublicProxySourceSynchronizer`.
- `ProxySourceSyncWorker`.
- `OpenSourceViewModel`.

Поддерживаемые share links:

- `vless://`.
- `vmess://`.
- `trojan://`.
- `hysteria2://` и его алиас `hy2://` (Hysteria 2).

`hysteria://` (Hysteria v1) распознаётся, но не поддерживается: Xray-core реализует только Hysteria 2. Parser возвращает `Failure("Hysteria v1 is not supported", unsupported = true)`, такая ссылка никогда не сохраняется.

Parser:

- Максимальная длина одной ссылки: 65 536 символов.
- Максимум строк при bulk import: 10000.
- Пустые строки и строки `#...` игнорируются.
- Схема определяется без учёта регистра. `ProxyProtocol.fromScheme` сопоставляет и `scheme`, и `aliases` (`hy2` у `HYSTERIA2`).
- Для VLESS/Trojan используется URI parser. Credential (userinfo до `@`) percent-decoded, литеральный
  `+` остаётся `+` (как Go `url.Userinfo` и `URI.getUserInfo`): `trojan://abc+def@` - пароль `abc+def`.
  Query и имя декодируются как form, `+` - пробел: так их пишут `URLSearchParams` и Go `url.Values`
  (например, JSON в `extra`). Fingerprint ссылок без `+` в credential от этого не изменился. Строка,
  сохранённая раньше из ссылки с `+`, хранит прежний fingerprint (credential с пробелом вместо `+`);
  подключается она правильно (builder заново разбирает raw URI). Для такой ссылки parser отдаёт и
  `legacyFingerprint`, и импорт/sync/Edit (`legacyFingerprintMatches`) находят строку и по нему, но
  только если сохранённая ссылка строки разбирается в текущий fingerprint: ссылка с настоящим
  пробелом (`%20`) в credential даёт тот же старый fingerprint и остаётся отдельной строкой, как и
  строка, чья ссылка не читается. Найденная строка получает текущий fingerprint и сохраняет id,
  выбор, pin и результаты проверки; повторный импорт - `duplicates`, sync - `updated`, Edit другой
  строки на эту ссылку - `duplicates`. Читаются только секреты таких строк.
- Для VMess используется base64 JSON.
- Для Hysteria 2 используется отдельный `Hysteria2LinkParser` без `java.net.URI`: тот не читает multi-port authority (`host:443,20000-50000`), а порт в ссылке Hysteria 2 необязателен.
- Canonical fingerprint считается через SHA-256 по нормализованной конфигурации.
- `ProxyParseResult.Failure(reason, unsupported)`: `unsupported = true` помечает известную ссылку, которую движок не может запустить. Причины, которые Add sheet превращает в свои сообщения, собраны в `ProxyParseReasons`: `Host is missing`, `Port is invalid`, `Hysteria v1 is not supported`, `Obfuscation is not supported`, `Obfuscation password is missing`, `Obfuscation password is too short`, `Certificate pin is invalid`, `ECH config is invalid`.

Hysteria 2 (`Hysteria2LinkParser`):

- Формат: `hysteria2://[auth@]host[:port[,port|from-to]...][/]?query#name`.
- Порт необязателен, по умолчанию `443`. Multi-port authority (`host:443,20000-50000` или `host:20000-50000`): `port` профиля — первый порт так, как он записан в ссылке, а весь список становится hop list. Каждый порт `1..65535`, в списке не больше 64 элементов, иначе `Port is invalid`.
- IPv6 хранится в квадратных скобках, как его отдаёт `URI.host`. Невалидный хост — `Host is missing`.
- `auth` — percent-decoded userinfo целиком (до последнего `@`): как у официального клиента (Go `url.Userinfo`), `user:pass` остаётся одной строкой с `:`, а литеральный `+` остаётся `+` и не превращается в пробел, как в query (официальный `hysteria share` выдаёт, например, `abc+def@`). Без userinfo берётся query `auth`. Пустой auth допустим.
- Ключи query читаются без учёта регистра. Секреты (`obfs-password`, query `auth`, `ech`) не обрезаются, как у `url.Values.Get` в официальном клиенте; остальные значения обрезаются. Пустое значение считается отсутствующим и не перекрывает свой алиас: `sni=&peer=x` даёт `sni` = `x`.
- Всегда `protocol = HYSTERIA2`, `transport = HYSTERIA`, `security = TLS`, `flow = null`.
- Имя — `#fragment`, иначе `HYSTERIA2 host:port` (то же правило `${protocol.name} host:port`, что у остальных протоколов).
- Отказы. Настройки, которые не принимает официальный клиент, ломают ссылку, а не отбрасываются: подключение без пина или ECH, которые просит ссылка, молча ослабило бы её.
  - `obfs`, отличный от `salamander`, `gecko`, `none`, `plain` или пустого значения, даёт `Obfuscation is not supported` (`unsupported = true`, не сохраняется). `none`, `plain` и пусто означают «без obfuscation»; `obfs-password` без `obfs` тоже ничего не включает.
  - `salamander` и `gecko` требуют `obfs-password`: без него — `Obfuscation password is missing`, пароль короче 4 байт (UTF-8) — `Obfuscation password is too short`. Xray и официальный клиент отвергают такой пароль только при подключении.
  - Задан `pinSHA256`/`pcs`, но хоть один пин после нормализации не состоит из 64 hex-символов — `Certificate pin is invalid` (fail closed: официальный клиент такую ссылку тоже отвергает).
  - Непустой `ech`, который не читается как непустой base64, — `ECH config is invalid` (fail closed; значение с `://` Xray принял бы за DNS-сервер и запрашивал бы ECH config через DNS).
  - Все эти отказы, кроме неподдерживаемого `obfs`, — обычные невалидные ссылки.
- В `parameters` попадают только нормализованные ключи `Hysteria2Parameters`, поэтому builder выдаёт их как есть:
  - `sni` — из `sni`, иначе из `peer`;
  - `pinsha256` — из `pinSHA256`, иначе из `pcs`: разделители `:`, `-` и пробельные символы удаляются, нижний регистр, повторы убираются, каждый пин ровно 64 hex-символа, список через запятую;
  - `insecure` = `1`, если `insecure`, `allowInsecure` или `allow_insecure` равен `1`/`true`/`t`/`yes`. В Xray config он не попадает (раздел 22), его читает только Add sheet для предупреждения;
  - `obfs` = `salamander` или `gecko` вместе с `obfs-password`;
  - `ech` — ECH config list: base64 обычный или URL-safe, паддинг необязателен, `+`, который декодирование query превратило в пробел, восстанавливается. Значение перекодируется в standard base64 с паддингом: другой формат Xray-core не декодирует;
  - `ports` — hop list из multi-port authority, иначе из query `mport`, иначе из `ports` (диапазоны через `-` или `:`); невалидный query-список игнорируется, ссылка остаётся валидной без hopping. Диапазоны сортируются, пересекающиеся и соседние сливаются (как `PortUnion` официального клиента), поэтому в списке не больше 65 535 портов: Xray разворачивает hop list порт за портом, и без слияния короткая ссылка с 64 повторами `1-65535` заняла бы память миллионами адресов. `port` профиля слияние не меняет;
  - `hop-interval` — из `hop-interval`, `hopInterval` или `hop_interval`: `30` или `10-30`, суффикс `s` допускается. `0` (и `0-0`) означает «не задан», как у остальных клиентов: ключ не сохраняется, и Xray берёт свой default 30 секунд; граница `0` внутри диапазона читается как `30`. Положительные значения меньше 5 поднимаются до 5 секунд (меньшие Xray отвергает). Сохраняется только вместе с `ports`;
  - `up`/`down` — из `up`/`upmbps` и `down`/`downmbps`. Число без единиц означает Mbps; принимаются единицы Xray `b`/`k`/`m`/`g`/`t` (плюс `b`/`bps`). Значения меньше 65 536 байт/с отбрасываются: Xray их отвергает, congestion control тогда остаётся BBR.
- Прочие параметры (`alpn`, `fp`, `security`, `type`, `fastopen`, …) игнорируются.
- Fingerprint: SHA-256 от `hysteria2://` + auth + `@` + host в нижнем регистре + `:` + port + отсортированных `|key=value` нормализованных параметров. Auth и каждое значение экранируются (`%` → `%25`, `|` → `%7C`, `=` → `%3D`, `@` → `%40`), чтобы секрет с `|` или `=` не мог изобразить другой параметр: `obfs-password=x%7Csni%3Dy` и `obfs-password=x&sni=y` дают разные fingerprint. Так как в fingerprint входят только нормализованные параметры, `hy2://` и `hysteria2://` одного сервера, а также ссылки, отличающиеся только алиасами параметров (`peer`/`sni`, `pcs`/`pinSHA256`, `mport`/`ports`, `upmbps`/`up`), записью пинов или порядком hop-диапазонов и игнорируемыми параметрами (`fp`, `alpn`, …), считаются дубликатами.
- Нормализацию нужно держать стабильной. Room хранит fingerprint, посчитанный при импорте, и любое изменение правил нормализации меняет fingerprint тех же ссылок, то есть ключ уже сохранённых строк: прежние профили перестают совпадать со своими ссылками при следующем импорте, refresh добавит их заново, а старые remote rows уйдут в stale.

Repository import:

- Deduplicate по fingerprint.
- `Failure(unsupported = true)` (Hysteria v1, Hysteria 2 с неподдерживаемым `obfs`) считается в сводке как `unsupported`, а не `invalid`, и не сохраняется. Edit такой ссылкой возвращает `unsupported = 1` и не меняет профиль. Профили с `UNKNOWN` transport/security (в том числе VLESS/VMess/Trojan с транспортом `hysteria`) по-прежнему сохраняются и тоже считаются `unsupported`. Так же считает изолированный repository Smart Connect.
- Raw URI сохраняется в Tink secret storage.
- Metadata сохраняется в Room.
- После импорта хотя бы одного валидного профиля все `REMOTE` профили, отсутствующие в новом sync (`lastSeenAt < syncStartedAt`), помечаются stale. `sourceUrl` в условии не участвует: remote source один, а совпадение по URL оставляло бы вечно свежими строки, импортированные до смены `OpenSourcePolicy.SOURCE_URL`. То же правило действует в изолированной таблице Smart Connect.
- Если выбранный профиль удален или stale, repository выбирает первый доступный профиль.
- Fingerprint lookup и массовое удаление разбиваются на SQLite-пакеты максимум по 900 bind-параметров; delete/fallback остаются одной Room-транзакцией даже для импорта/выбора до 10000 профилей.

Public sync:

- HTTP GET к `OpenSourcePolicy.SOURCE_URL`.
- Accept: `text/plain`.
- User-Agent: `shadow-ssh-android-opensource-sync`.
- Timeout: connect 10 секунд, read 15 секунд.
- Response size limit: 2 MiB.
- Поддерживается ETag через `If-None-Match`, кроме forced refresh. ETag хранится вместе с URL, который его выдал (`etag` + `etag_url` в prefs synchronizer-а), и отправляется только если `etag_url` совпадает с текущим source URL. ETag без сохранённого URL (записанный до этого изменения) игнорируется, поэтому первый sync после обновления — одна полная загрузка. ETag также привязан к ревизии parser'а, импортировавшей список (`etag_parser_revision`, `IMPORT_PARSER_REVISION`; сборки без записанной ревизии считаются ревизией 1, ревизия 2 добавила Hysteria 2): при другой или отсутствующей ревизии `If-None-Match` не отправляется. Иначе `304` для неизменённого списка оставил бы неимпортированными строки, которые старый parser пропускал. `IMPORT_PARSER_REVISION` нужно поднимать каждый раз, когда parser начинает принимать новые типы ссылок. Ответ `200` без заголовка ETag удаляет все три ключа.
- Structured cancellation watcher вызывает `HttpURLConnection.disconnect()` при отмене, поэтому blocking `responseCode`/`read` не удерживает worker до сетевого timeout; normal/error path также всегда закрывает connection и watcher.

Background sync:

- Work name: `public-proxy-source-sync`.
- Periodic interval: 12 часов.
- Flex interval: 4 часа.
- WorkManager constraints: unmetered network, battery not low.
- Перед запросом worker независимо выбирает физическую сеть с `INTERNET + VALIDATED + NOT_VPN + NOT_METERED`; Android VPN, объявленная через `setMetered(false)`, не считается подходящим transport.
- HTTP открывается через `selectedPhysicalNetwork.openConnection(url)`, поэтому public sync не маршрутизируется обратно в VPN. Если подходящей физической сети нет, worker завершает текущий запуск успешно без retry.
- Retry backoff: exponential, старт 30 минут, только для I/O и transient HTTP 408/429/5xx; permanent 4xx/parser/import ошибки не повторяются в текущем запуске.
- Max retry: 3.
- Работает только если consent принят и auto-refresh включен пользователем.
- VPN runtime не держит ради sync собственный long-lived wake lock; WorkManager/Android могут использовать кратковременный управляемый wake lock во время исполнения worker.

Manual refresh всегда force-запрос и не должен полагаться на cached ETag.

## 21. OpenSource UI и операции

OpenSource экран поддерживает:

- Risk banner.
- Search, который открывается кнопкой с лупой.
- Compact pinned filter.
- Выбор активного profile без перемещения карточки вверх.
- Long press multi-select.
- `Select all`, исключающий pinned profiles.
- Delete selected.
- `Remove all unavailable tunnels except pinned`: confirmation, полный unfiltered count и атомарное удаление только `UNAVAILABLE && !isPinned` с cleanup encrypted secrets.
- Pin/unpin profile.
- Add/edit manual profile.
- Bulk import from clipboard/text.
- Scroll-to-top / scroll-to-bottom floating buttons.
- Logs panel.
- Settings bottom sheet.
- Текст ошибки под статусом подключения, если VPN state в `ERROR` и ошибка опубликована для выбранного route (`activeConfigId == selectedProfile.id`). Сюда попадают причины от quick settings tile и runtime ошибки `OpenSourceVpnService`. Ошибки других вкладок и ошибки без route id здесь не показываются.

Pinned behavior:

- `isPinned` сохраняется в Room.
- Pinned profiles остаются на своем месте в текущем порядке списка.
- Для просмотра pinned используется `pinnedOnly` filter.
- `Select all` не выбирает pinned profiles автоматически.

Check operations:

- `Check selected` передаёт выбранный profile в тот же batch pipeline, что и `Check all`; `Check all` bulk-загружает все profile secrets через repository batch API.
- На весь batch создаётся один Xray runtime. Это сохраняет требование pinned core «не более одного Server» и не запускает несколько process-global Xray instances.
- `XrayConfigBuilder` создаёт один authenticated SOCKS inbound на `127.0.0.1`, отдельный tagged outbound для каждого profile и точное routing rule `SOCKS username -> outbound tag`. Пароль batch генерируется криптографически случайно.
- Lightweight clients параллельно проходят SOCKS5 auth, выполняют `CONNECT www.youtube.com:443`, TLS hostname verification и `HEAD /generate_204`. SOCKS reply без последующего TLS/HTTP ответа не считается успешной проверкой.
- Timeout одного probe — до 5 секунд. Worker pool является transient, непрерывно занимает освободившиеся slots и имеет concurrency не выше 128; nominal limits составляют 64 slots в Battery Saver и 32 на Android low-RAM. Deadline floor может минимально поднять nominal limit для очень большого batch, чтобы все пятисекундные slots помещались в оставшийся 60-секундный budget. После завершения или отмены фоновых probe workers не остаётся.
- Для примерно 500 profiles целевой end-to-end результат — около 10 секунд. Внешний защитный budget составляет 60 секунд; profile, не получивший полноценное окно до hard deadline, возвращается как `NOT_TESTED`, а не `UNAVAILABLE`.
- Некорректный config изолируется рекурсивным делением batch: rejected profile получает `UNSUPPORTED`, а остальные продолжают проверяться, пока остаётся budget. Runtime-start, physical-network bind и общие локальные ошибки дают `NOT_TESTED`, чтобы не создавать массовый false-negative.
- Dialer file descriptors сначала проходят `VpnService.protect`, затем best-effort `Network.bindSocket` к выбранной physical network. Selection использует active physical -> sticky current -> validated fallback -> любую `INTERNET + NOT_VPN`, поэтому delayed cellular validation и старый Wi-Fi не создают VPN loop/ложный handoff.
- Callback каждого завершения обновляет live `Checking tunnels X/N`; count coalesce ограничивает Compose churn, не скрывая медленные завершения.
- Во время probes прежние persisted statuses сохраняются: промежуточные `RUNNING` rows не записываются. После batch все terminal results фиксируются одной Room-транзакцией с общим timestamp.
- Закреплённый native binding выполняет start/stop через blocking JNI без cancellable context. Поэтому цель около 10 секунд и защитный 60-секундный budget являются best-effort при аномально зависшем native-вызове; безопасно «убить» его из Kotlin нельзя без отдельного Android process или изменения libXray API.
- Checks запрещены, пока Xray runtime принадлежит VPN, включая disconnect teardown. Отмена закрывает активные Java sockets, затем дожидается обязательного native cleanup перед новым запуском.
- Итоговый message содержит elapsed time и counts `available`, `unavailable`, `unsupported`, `not tested`.
- Проверки автоматически отменяются при `Activity.ON_STOP` и disposal OpenSource route.

## 22. Xray config generation

`XrayConfigBuilder` строит JSON config.

TUN config:

- Inbound protocol: `tun`.
- Tag: `tun-in`.
- TUN name: `xray0`.
- MTU: 1500.
- Sniffing enabled.
- `destOverride`: `http`, `tls`, `quic`.
- Outbound строится из выбранного `ProxyProfile`.

DNS over HTTPS (`dnsOverHttps`, по умолчанию включён):

- В конфиг добавляется `dns` с `servers: ["https://1.1.1.1/dns-query", "https://8.8.8.8/dns-query"]` и `queryStrategy: "UseIP"`. DoH-запрос проходит через routing, то есть уходит через `proxy-out`: он зашифрован до резолвера и несётся туннелем.
- Добавляется outbound `dns-out` (`protocol: "dns"`) с правилами `hijack` для `qType 1,28` (A и AAAA уходят во встроенный резолвер, то есть в DoH) и `direct` для остальных типов - они, как и раньше, пересылаются тому резолверу, который спросило приложение. Встроенный резолвер отвечает только на A/AAAA, поэтому без `direct` такие запросы (MX, TXT, SRV, PTR, HTTPS) ломались бы.
- Первой в `routing.rules` идёт правило `inboundTag: ["tun-in"], port: 53 -> dns-out`. `proxy-out` остаётся первым outbound'ом и потому default'ом для всего, что правилам не подошло, включая собственные DoH-запросы резолвера.
- При выключенной настройке конфиг не меняется: секции `dns`, outbound'а `dns-out` и правила нет.

Batch SOCKS test config:

- Один inbound protocol `socks` слушает динамический порт только на `127.0.0.1`.
- Authentication: username/password; общий пароль криптографически случайный и живёт только во время batch.
- UDP выключен: каждый probe выполняет TCP CONNECT, TLS verification и HTTP HEAD.
- Для каждого profile создаются уникальные username, outbound tag и routing rule по authenticated user.
- Один rejected outbound изолируется от остальных profiles вместо падения всей проверки.

Supported outbound protocols:

- VLESS.
- VMess.
- Trojan.
- Hysteria 2: `ProxyProtocol.HYSTERIA2`, в Xray outbound `protocol: "hysteria"` (`ProxyProtocol.xrayProtocol`).

Supported transports:

- RAW.
- XHTTP.
- gRPC.
- WebSocket.
- HTTP Upgrade.
- mKCP.
- Hysteria: только у профилей Hysteria 2, которые собираются отдельной веткой (ниже). VLESS/Trojan с `type=hysteria` (VMess с `net=hysteria`) parser сводит к `UNKNOWN`: такому транспорту нужна собственная auth транспорта, которую share link не передаёт. Такой профиль сохраняется, но считается unsupported и не подключается; общая ветка `buildStreamSettings` для `HYSTERIA` ничего не выдаёт.

Supported security:

- None.
- TLS.
- Reality.

Unknown transport/security считаются unsupported для checks и не должны запускаться в Xray.

TLS settings (`buildTlsSettings`, все протоколы кроме Hysteria 2): `serverName` из `sni` или `host`, `fingerprint` из `fp`, `alpn`. Параметр `allowInsecure` из ссылки намеренно игнорируется для любого протокола: Xray-core v26 после 2026-06-01 отказывается собирать любой config, где есть `allowInsecure` (`The feature allowInsecure has been removed and migrated to pinnedPeerCertSha256`). Раньше такая ссылка ломала весь маршрут; теперь сертификат проверяется обычным образом, и маршрут работает, если сертификат сервера валиден.

Hysteria 2 outbound (`buildHysteria2StreamSettings`). Parser уже нормализовал `Hysteria2Parameters`, поэтому builder выдаёт только значения, которые принимает Xray-core v26. Например, неизвестное имя congestion заставило бы native dialer паниковать и уронило бы весь процесс приложения.

```text
{
  "protocol": "hysteria",
  "settings": { "version": 2, "address": <host>, "port": <port> },
  "streamSettings": {
    "network": "hysteria",
    "security": "tls",
    "tlsSettings": {
      "serverName": <sni или host без []>,
      "pinnedPeerCertSha256": <pinsha256>,           // только если есть пины
      "echConfigList": <ech>                         // только если есть ech
    },
    "hysteriaSettings": { "version": 2, "auth": <auth> },
    "finalmask": {                                   // есть всегда
      "udp": [{                                      // только с obfs
        "type": "salamander",
        "settings": { "password": <obfs-password>, "packetSize": "512-1200" }  // packetSize только у gecko
      }],
      "quicParams": {
        "keepAlivePeriod": 10,                       // всегда
        "brutalUp": <up>, "brutalDown": <down>,      // только заданные направления
        "udpHop": { "ports": <ports>, "interval": <hop-interval> }  // только с ports, interval только если задан
      }
    }
  }
}
```

- `version` всегда `2` (`HYSTERIA_VERSION`): Xray-core реализует только Hysteria 2 и отвергает другие версии.
- TLS обязателен: Hysteria 2 всегда работает поверх QUIC с TLS, `security` из ссылки не читается.
- `serverName` задаётся всегда. Hysteria dialer строит TLS config без destination, и без явного `serverName` quic-go отправил бы и проверял бы placeholder-хост `hysteria`.
- Self-signed сертификат сервера Xray-core принимает только через пин `pinnedPeerCertSha256`; `allowInsecure` не выдаётся (см. выше), поэтому `insecure=1` без `pinSHA256` работает лишь с CA-валидным сертификатом.
- `alpn`, `fingerprint`, `congestion` и `allowInsecure` не выдаются. Без явного congestion Xray использует Brutal, когда обе стороны объявили bandwidth, и BBR в остальных случаях, как официальный клиент.
- `echConfigList` — ECH config list из ссылки в standard base64 с паддингом. Невалидный `ech` parser отвергает (`ECH config is invalid`), поэтому ссылка с ECH никогда не подключается без него.
- `finalmask.udp` — obfuscation. Salamander выдаётся как есть. Gecko (Salamander плюс фрагментация handshake) Xray запускает как маску `salamander` с диапазоном размеров пакетов; в URI официального клиента размеров нет, поэтому builder явно пишет его defaults `packetSize: "512-1200"` (они же defaults Xray).
- `finalmask.quicParams.keepAlivePeriod: 10` выдаётся всегда (`HYSTERIA_KEEP_ALIVE_SECONDS`, default официального клиента; Xray принимает 2..60). Без него Xray не шлёт QUIC keep-alive, и простаивающий туннель (например, push-соединение мессенджера при выключенном экране) упирался бы в 30-секундный idle timeout и сбрасывал бы все потоки. Поэтому `finalmask` с `quicParams` есть у каждого outbound Hysteria 2.
- `quicParams.brutalUp`/`brutalDown` — Brutal bandwidth, только для заданных в ссылке направлений; `quicParams.udpHop` — port hopping, только с hop list, `interval` только если он задан в ссылке (иначе default Xray 30 секунд).
- `auth` и `obfs-password` — секреты: они есть только в raw URI (Tink) и в inline JSON для native core и не должны попадать в diagnostics. В UI маскированный вид ссылки скрывает auth Hysteria 2 и значения `obfs-password`, `auth`, `auth_str`, `obfsparam`. Форма Edit открывается замаскированной, а Add показывает ссылку так, как её ввели, пока пользователь не нажмёт иконку-глаз.

## 23. Xray runtime core

APK по умолчанию не содержит `libXray.aar`, чтобы universal APK оставался легким. Core скачивается отдельно.

Основные классы:

- `GitHubXrayCoreUpdateRepository`.
- `XrayCoreBridge`.
- `XrayCoreStore` внутри `XrayCoreBridge.kt`.

Release source:

- GitHub latest release API: `https://api.github.com/repos/stansful/ssh-vpn-client-kotlin/releases/latest`.
- User-Agent: `shadow-ssh-android-xray-core-updater`.
- GitHub API version: `2026-03-10`.
- Скачивание разрешено только с path prefix `/stansful/ssh-vpn-client-kotlin/releases/download/`.

Asset selection:

- Ищутся `.aar` assets.
- ABI определяется по имени asset.
- Поддерживаемые ABI: `arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`.
- Universal `libXray.aar` или asset с `universal` может подходить всем ABI.
- Пользователю показывается asset для runtime ABI устройства.

Download validation:

- Max release response: 1 MiB.
- Max core download: 90 MiB.
- Optional GitHub `digest: sha256:<hash>` проверяется, если есть.
- AAR должен содержать:
  - `classes.dex`.
  - `jni/<runtimeAbi>/libgojni.so`.

Install:

- Скачанный asset кешируется в `filesDir/xray-core-downloads`.
- Установленный slim core хранится в `filesDir/xray-core/libXray.aar`.
- В slim core остаются только `classes.dex` и `jni/<runtimeAbi>/libgojni.so`.
- Перед загрузкой core распаковывается в `filesDir/xray-core/prepared`.
- `classes.dex` и native library помечаются read-only.
- Binding грузится через `DexClassLoader`.

Native library limitation:

- Android не позволяет загрузить тот же native library из другого ClassLoader в уже живом процессе.
- Если core уже был загружен, обновление может вернуть `INSTALLED_AFTER_RESTART`.
- В этом случае новый файл установлен, но приложение нужно перезапустить, чтобы использовать новый runtime.

## 24. Smart Connect runtime

Smart Connect использует отдельные `SmartProxyProfileDao`/`RoomSmartProxyProfileRepository`, `IsolatedSmartProxySourceSynchronizer`, sync preferences и Tink secret ids. Профили, имя которых содержит `🇷🇺`, отбрасываются при импорте, удаляются из существующего каталога перед batch и дополнительно исключаются UI/selection policy.

Один пользовательский Start выполняет bounded workflow:

```text
refresh isolated source
  -> one-runtime check all through youtube.com
  -> atomic Room finalization (save + prune + select)
  -> connect lowest verified latency
  -> adaptive live health
  -> confirmed failure: refresh/check/prune/select replacement
```

- Общий budget refresh/check/finalization — 60 секунд; probe-stage оставляет 3 секунды для durable commit. Непроверенный хвост остаётся `NOT_TESTED`.
- Refresh source и ETag. Finalization удаляет unavailable/stale строки, поэтому `304` по ETag не вернул бы в каталог серверы, удалённые раньше, пока не изменится сам upstream-файл. `SmartSourceRefreshSchedule` (`vpn/SmartConnectPolicy.kt`) передаёт в `refreshCheckPruneAndSelect(forceSourceRefresh = ...)` значение `true` для первого прохода каждой сессии (Start из вкладки или tile, Android restore) и для каждого прохода после неудачного прохода или прохода, чей sync упал и который ушёл в cached catalog (`SmartCatalogSelection.sourceSynchronized = false`). ETag/`304` принимается только в failover после прохода, реально достучавшегося до источника. Каталог без пригодных строк по-прежнему форсирует загрузку (`shouldForceSmartSourceRefresh`). Control request при all-negative snapshot остаётся conditional.
- Исход refresh пишется в diagnostics: `Smart Connect source refreshed: <import summary>`, `Smart Connect source not modified; ...` или `Smart Connect refresh failed; trying cached catalog: ...`. In-session `publishConnectingState` вызывает `setConnecting(..., clearDiagnostics = false)`, поэтому эти строки не стираются при переходе в Connecting; новая сессия (`ConnectSmartVpnUseCase`, restore) по-прежнему очищает log.
- До 128 transient probes используют один authenticated batch Xray runtime и timeout до 5 секунд на профиль. Progress публикуется монотонно и coalesced.
- All-negative/zero-result snapshot не очищает каталог. При массовом отказе выполняется control request через ту же захваченную physical network; без хотя бы одного текущего `AVAILABLE` destructive prune не выполняется.
- Результаты, удаление unavailable/stale и выбор winner объединены одной guarded Room-транзакцией. Если physical network/settings revision устарела, исключение откатывает всю транзакцию; secrets удаляются только после commit.
- HTTP sync, batch probes, DNS и live Xray sockets используют один захваченный `Network`; dialer fd проходит `VpnService.protect()` и best-effort `Network.bindSocket()`. Поэтому мобильная сеть не попадает обратно в TUN и не зависит от Wi‑Fi route/DNS.
- До открытия дополнительного live-health соединения проверяется активный или недавний RX. Если payload движется, probe вообще не создаётся: это защищает длинный download от публичных proxy с лимитом одновременных streams.
- Первый tunnel проверяется двумя отрицательными YouTube probes с паузой 2 секунды. Уже подтверждённый tunnel переключается только после не менее трёх отрицательных раундов и 30 секунд непрерывной ошибки. Stop, handoff и routing revision проверяются после confirmation и прямо перед durable `UNAVAILABLE`, поэтому инфраструктурная гонка не отравляет профиль.
- Непрерывный UID RX и 45-секундное recent-RX окно не разрешают health-check разрушить активное скачивание; device-only fallback ограничен 15 минутами, TX-only — 5 минутами. Это учитывает Android VPN accounting, но не позволяет трафику исключённого приложения скрывать мёртвый tunnel бесконечно; polling/wake lock не используются.
- Profile после подтверждённого health failure получает 15-минутный monotonic cooldown, после повторной runtime-ошибки — 2-минутный. Cooldown profiles не пробуются batch-ом и не участвуют в выборе, поэтому клиент не переключается по кругу A → B → A.
- Cadence здорового tunnel: 10 секунд в первую минуту, затем 30 секунд при активном экране, 120 секунд screen-off и 300 секунд в Battery Saver. После первого failure подтверждающие раунды временно идут раз в 10 секунд. Retry backoff: 30/60/120 секунд, 5/15 минут, но ожидание сокращается до ближайшего окончания profile cooldown.
- Persisted `desiredActive` восстанавливается при входе во вкладку, если VPN permission сохранён; без permission stale flag очищается и UI просит явный Start.

## 25. OpenSource VPN runtime

Поток подключения:

```text
OpenSourceViewModel.connect()
  -> ConnectProxyVpnUseCase
    -> OpenSourceVpnService.connectIntent(profileId)
      -> OpenSourceVpnService.runConnectionLoop()
        -> VpnTunnelManager.establish()
        -> XrayCoreBridge.startTun()
```

`OpenSourceVpnService`:

- Foreground service.
- Lifecycle-команды сериализуются через `Mutex` и защищаются command/run id; остановка native core разблокирует connection loop до ожидания его завершения, а teardown выполняется в IO service scope.
- Blocking native `runFromJson`/`stopXray` дополнительно проходят через один reentrant lifecycle gate. Disconnect ждёт завершения текущего native start, а отменённый start перед освобождением gate останавливает свою generation; поздно стартовавший unowned core остаться не может.
- Проверяет выбранный profile.
- Проверяет наличие Xray core.
- Проверяет selected apps.
- Создает Android VPN interface.
- Регистрирует один стабильный socket-protector controller на binding и при reconnect заменяет только текущий delegate, чтобы native controller list не накапливал Java Proxy/старые service closures.
- Для каждого запуска берёт DNS endpoint из `LinkProperties` выбранной physical network и вызывает Android `libXray.initDns` через тот же protected dialer controller; cleanup вызывает `resetDns`.
- Dialer и listener используют разные delegates: outbound проходит protect + best-effort bind, listener только `protect`.
- Передает TUN fd в Xray binding.
- Запускает Xray из inline JSON config.
- Мониторит `xrayCoreBridge.isRunning()` и generation-scoped socket-routing failure каждые 10 секунд при screen-on и 30 секунд при screen-off; screen/network/protector event прерывает ожидание conflated signal.
- При unexpected stop запускает reconnect loop.
- При отсутствии usable `INTERNET + NOT_VPN` physical network suspend-ится до callback без reconnect polling.

Reconnect:

- Initial delay: 250 мс.
- Max delay: 30000 мс.
- На ошибке service чистит Xray runtime и Android VPN interface.

## 26. Обновление приложения

Основные классы:

- `GitHubAppUpdateRepository`.
- `AndroidAppUpdateDownloader`.
- Общий `AppUpdateUiState` и одинаковый update UI используются на вкладках SSH,
  OpenSource и Smart Connect; каждая вкладка наблюдает единый process-wide downloader.

Release check:

- GitHub latest release API: `https://api.github.com/repos/stansful/ssh-vpn-client-kotlin/releases/latest`.
- Strict SemVer для tag/version.
- Автоматическая проверка запускается через 1500 мс при инициализации `MainViewModel` на SSH главной.
- Успешная автоматическая проверка кешируется на 24 часа.
- Manual check force-режим.
- Ручная кнопка `Check for updates` доступна и в Smart Connect settings; это обновление
  приложения, отдельное от расположенного там же обновления Xray runtime core.
- Поддерживается ETag/304.
- Network выбирается как validated non-VPN, если доступен.

APK asset selection:

- Предпочитается APK для первого supported ABI устройства.
- Если ABI asset не найден, fallback на universal APK.
- Сохраняется совместимость со старым single APK release.

Download:

- Используется app-owned resumable `HttpURLConnection` downloader: системный DownloadManager
  намеренно не используется, поскольку его отдельный UID может остаться в
  `WAITING_FOR_NETWORK` при активном full-tunnel VPN.
- `ValidatedPhysicalNetworkSelector` перебирает `ConnectivityManager.allNetworks`, исключает VPN
  и выбирает validated Ethernet/Wi-Fi/cellular. Загрузчик делает до четырёх ограниченных попыток,
  начиная с app-owned default route (через SSH, если он активен) и чередуя его с заново выбранной физической сетью,
  поэтому переживает Wi-Fi/cellular handoff и блокировку прямого маршрута.
- Redirects обрабатываются вручную: только HTTPS, не более пяти переходов и только GitHub/
  `*.githubusercontent.com`.
- Destination: external app-specific Downloads `/updates`.
- Незавершённый файл хранится как `.part`; HTTP Range + If-Range позволяют продолжить загрузку
  после обрыва сети или перезапуска процесса. После исчерпания автоматических попыток UI показывает
  `Resume update download`, не требуя повторного запроса GitHub release metadata.
- Проверяются опубликованный размер APK и hard limit 512 MiB.
- Показывается progress: downloaded bytes, total bytes и percent.

Validation перед install:

- Optional GitHub SHA-256 digest, если release asset содержит digest.
- Package name.
- VersionName/SemVer.
- VersionCode должен быть выше установленного.
- Signing certificate должен совпадать с установленным приложением.

Install:

- APK отдается через FileProvider `${applicationId}.fileprovider`.
- Permission `REQUEST_INSTALL_PACKAGES`.
- Unknown-source settings открывается только по явному действию пользователя.

## 27. Сборка и release artifacts

Основные scripts:

- `scripts/make-release.sh` - новая версия в `app/build.gradle.kts` (выше текущей и всех релизных тегов) и коммит `feat: release - version X.Y.Z`.
- `scripts/build-release.sh` - файлы релиза: release APK, ABI-specific Xray core assets и `SHA256SUMS` (`--test`, `--no-xray`, `--out DIR`).
- `scripts/lib/version.sh` - общие функции версий: чтение и запись `appVersionName`, `versionCode`, релизные теги, список файлов релиза.
- `scripts/lib/test.sh` - unit tests.
- `scripts/lib/lint.sh` - lint.
- `scripts/lib/build-debug.sh` - debug APK.
- `scripts/lib/build-xray-core.sh` - pinned build `libXray.aar`.
- `scripts/lib/package-xray-core-assets.sh` - ABI-specific Xray core release assets.
- `scripts/tests/run.sh` - тесты релизных скриптов на временных git-репозиториях.

GitHub Actions:

- `.github/workflows/ci.yml` - push в любую ветку, кроме `master`, и pull request: shellcheck, actionlint и тесты релизных скриптов, unit tests, lint, release build с временным ключом без Xray.
- `.github/workflows/release.yml` - push в `master`: весь `ci.yml`, затем, если у версии ещё нет релиза, сборка `libXray.aar`, подписанная сборка `scripts/build-release.sh`, проверка ключа подписи по последнему релизу и публикация релиза `X.Y.Z` (черновик, загрузка и проверка файлов, публикация; тег создаёт GitHub).

Release APK:

- Версия — строка `val appVersionName = "X.Y.Z"` в `app/build.gradle.kts`, её меняет `scripts/make-release.sh`.
- `versionCode = major * 1_000_000 + minor * 1_000 + patch`.
- ABI splits включены для:
  - `arm64-v8a`.
  - `armeabi-v7a`.
  - `x86`.
  - `x86_64`.
- Universal APK включен.
- Release build:
  - `minifyEnabled = true`.
  - `shrinkResources = true`.
  - ProGuard optimize rules.

Signing:

- Production signing читается из:
  - `SSH_VPN_RELEASE_STORE_FILE`.
  - `SSH_VPN_RELEASE_STORE_PASSWORD`.
  - `SSH_VPN_RELEASE_KEY_ALIAS`.
  - `SSH_VPN_RELEASE_KEY_PASSWORD`.
- Если все переменные отсутствуют, script создает локальный release keystore в `.local/signing`.
- Если переменные заданы частично, сборка падает.
- `build-release.sh` проверяет, что появились signed APK, а не только `*-unsigned.apk`.

Xray core build:

- `scripts/lib/build-xray-core.sh` клонирует pinned upstream:
  - `libXray`: `9bb7cad11a225f1039274dc8afd9810bcf458038`.
  - `Xray-core`: `94ffd50060f1cfd5d7482ec90a23a92bdefdff68`.
  - `gomobile`: `v0.0.0-20260611195102-4dd8f1dbf5d2`.
- Требуются `git`, `go`, `python3`, `ANDROID_HOME`, Android NDK.
- Результат: `app/libs/libXray.aar`.

Xray release assets:

- `scripts/lib/package-xray-core-assets.sh` берет source AAR.
- D8 компилирует `classes.jar` в `classes.dex`.
- Для каждого ABI создает `libXray-<appVersion>-<abi>.aar`.
- В asset остаются только base AAR entries, `classes.dex` и один `jni/<abi>/libgojni.so`.
- Отдельных `.sha256` файлов нет: `scripts/build-release.sh` пишет один `SHA256SUMS` на все файлы релиза, и он публикуется вместе с ними.

По умолчанию Xray core не бандлится в APK. Для forced bundled build есть Gradle property `-PbundleXrayCore=true` и env `SSH_VPN_BUNDLE_XRAY_CORE=1`.

## 28. Manifest и permissions

Permissions:

- `INTERNET`.
- `ACCESS_NETWORK_STATE`.
- `QUERY_ALL_PACKAGES`.
- `FOREGROUND_SERVICE`.
- `FOREGROUND_SERVICE_SPECIAL_USE`.
- `POST_NOTIFICATIONS`.
- `REQUEST_INSTALL_PACKAGES`.

Components:

- `MainActivity`: launcher.
- `SshVpnService`: non-exported, `BIND_VPN_SERVICE`, foreground service type `specialUse`.
- `OpenSourceVpnService`: non-exported, `BIND_VPN_SERVICE`, foreground service type `specialUse`.
- `SshVpnTileService`: exported, `BIND_QUICK_SETTINGS_TILE`.
- `FileProvider`: non-exported, grant URI permissions.

Backup:

- `android:allowBackup="false"`.
- `dataExtractionRules` (Android 12+) исключают все домены (`root`, `file`, `database`, `sharedpref`,
  `external` и их `device_*`) и из `cloud-backup`, и из `device-transfer`: перенос между устройствами
  на Android 12+ идёт, несмотря на `allowBackup="false"`, а ключ Keystore не переносится, так что
  перенесённые секреты всё равно не расшифровать. `backup_rules` исключают то же самое для Android 11
  и ниже. На новом телефоне приложение начинает с нуля.

## 29. Безопасность и privacy

Сделано:

- Секреты не хранятся в Room в открытом виде.
- Tink AEAD + Android Keystore.
- Sensitive raw proxy URI хранится как secret.
- App backup отключен.
- VPN sockets защищаются через `VpnService.protect()`, чтобы избежать loopback в VPN.
- Update APK проверяется по package, version, signing cert и optional SHA-256.
- Xray core download URL ограничен GitHub release path.
- Xray core asset проверяется на наличие `classes.dex` и native library под runtime ABI.
- Public configs имеют explicit warning/consent.
- Ссылка не может отключить проверку TLS-сертификата: `allowInsecure` не выдаётся ни для одного протокола, а self-signed сервер Hysteria 2 принимается только по пину `pinSHA256`.

Риски и ограничения:

- Public proxy configurations являются third-party. Приложение не может гарантировать безопасность public endpoints.
- `QUERY_ALL_PACKAGES` используется для app picker и может требовать обоснования при публикации.
- Configured JSch host key pin проверяется до authentication; профиль без pin остаётся совместимым, но явно помечается небезопасным.
- Если fingerprint не задан, SSH host authenticity не закреплена.
- Xray runtime core доверяется release repository и Android package sandbox, но это исполняемый native code.

## 30. Производительность и батарея

Текущие меры:

- Xray core вынесен из APK и скачивается по ABI.
- Release build включает R8 и resource shrinking.
- PackageManager app list кешируется на 5 минут.
- Package icons декодируются максимум двумя параллельными `Dispatchers.IO` задачами, одинаковые запросы объединяются single-flight, результат хранится в LRU до 4 MiB с TTL 5 минут и повторно используется после закрытия app picker.
- Public proxy import получает существующие fingerprints batch-запросами, staging secrets делает одним durable Tink commit, а Room switch выполняет одной транзакцией.
- Public config auto-refresh выключен по умолчанию; если пользователь включает его, WorkManager запускается раз в 12 часов с flex 4 часа и constraints `network unmetered` + `battery not low`. Worker дополнительно требует физическую `VALIDATED + NOT_VPN + NOT_METERED` сеть и открывает HTTP через `Network.openConnection`.
- VPN runtime не держит long-lived wake/wifi lock. WorkManager/Android могут использовать кратковременный управляемый wake lock на время worker. Единственное исключение в самом VPN - SSH реконнект: wake lock на одну попытку при выключенном экране (дедлайн + 15 s), мост до 10 s от решения о реконнекте до попытки, wake lock на ожидание backoff до 4 s и allow-while-idle alarm на более длинное; при выключенном экране backoff растёт до 5 минут.
- SSH wake recovery event-driven: screen on/off receiver во время foreground service, на каждое включение экрана одна SSH keepalive-проба (один пакет).
- Watchdog SSH-линка ничего не будит: тикает раз в 5 s, пока CPU бодрствует, и раз в 1 s только во время пробы, записи или молчания после записи.
- SSH/Xray local monitor замедляется при screen-off; SSH keepalive увеличивается минимум до 120 секунд.
- TUN writer и zero-window TCP используют blocking wait; periodic session maintenance отсутствует.
- Outbound TCP кеширует до 64 возвращённых MTU-буферов в normal и до 32 в Battery Saver/low-RAM; sender не выполняет primitive boxing. Профили используют соответственно 128/64/32 flow, но одинаковые bounded 512 KiB upload queues и TUN queue 256. Retained-pool cap не является пределом transient allocations при backlog.
- Diagnostics и terminal output публикуются в UI батчами раз в 250 мс; terminal ring ограничен 65 536 символами и имеет отдельный revision для auto-scroll после заполнения.
- Diagnostics persistence throttled до 15 секунд.
- Xray/OpenSource checks используют один native runtime и bounded transient pool до 128 authenticated SOCKS/TLS probes с timeout до 5 секунд. Для примерно 500 profiles pipeline целится примерно в 10 секунд при защитном 60-секундном budget, публикует live coalesced progress и сохраняет terminal results одной Room-транзакцией без `RUNNING`. Проверки не пересекаются с Xray VPN runtime.
- Smart Connect не держит WorkManager/alarm/wake lock: health живёт только внутри foreground VPN service, интервалы адаптируются к экрану/Battery Saver, а network/settings события будят conflated channel.
- Перед Smart failover и SSH rebuild RX/TX counters защищают активные передачи: UID RX откладывает teardown без искусственного лимита, device-only fallback — максимум на 15 минут, TX-only — на 5 минут.
- Smart и OpenSource updater core используют process-wide single-flight mutex для общих `.tmp`/target files; уже проверенный asset переиспользуется после ожидания.
- ViewModel flows используют `SharingStarted.WhileSubscribed(5_000)` там, где это подходит UI.

Потенциально дорогие операции:

- `Check all` может кратковременно открыть до 128 параллельных local SOCKS/TLS probes и соответствующих Xray outbound connections.
- Xray tunnel checks выполняют реальный network probe через один temporary authenticated SOCKS inbound; после операции workers и runtime закрываются.
- Package icon rendering в app picker идет из PackageManager, но concurrency ограничен и bitmap кешируется bounded LRU.
- Kotlin TUN forwarder держит worker pools, пока активен SSH VPN.

## 31. Локализация

Текущая база:

- Часть строк вынесена в `app/src/main/res/values/strings.xml`.
- `strings.xml` сейчас содержит английские строки для notifications, QS tile, OpenSource warning, diagnostics labels и settings labels.

Текущее ограничение:

- В Compose-коде все еще есть hardcoded English strings.

Рекомендуемый контракт для дальнейшей локализации:

- Новый пользовательский текст добавлять в `strings.xml`.
- Для новых языков добавлять `values-<locale>/strings.xml`.
- ViewModel status messages, которые показываются пользователю, тоже постепенно выносить в UI/resource layer или в отдельный message abstraction, чтобы не смешивать domain/runtime и language text.

## 32. Тестовая поверхность

Точное количество тестов в документации намеренно не фиксируется: источником истины служит отчёт актуального запуска `scripts/lib/test.sh`.

Основные unit test suites:

- `ProxyShareLinkParserTest` - parser VLESS/VMess/Trojan/Hysteria 2, limits, failures; `+` в userinfo VLESS/Trojan остаётся плюсом, а query и имя декодируются как form (`+` - пробел); у такой ссылки есть `legacyFingerprint` прежнего чтения, у ссылок без `+` в userinfo его нет; для Hysteria 2 - canonical fingerprint и общий fingerprint алиасов, bulk import, `hysteria://` v1 как `unsupported`.
- `Hysteria2LinkParserTest` - сама ссылка `Hysteria2LinkParser`: схемы `hysteria2://`/`hy2://` в любом регистре, порт по умолчанию, IPv6, multi-port authority и слияние hop-диапазонов, auth (`+` в userinfo, `@` и `:` в auth, query `auth`), имя, экранирование в fingerprint.
- `Hysteria2ParametersTest` - параметры `Hysteria2LinkParser`: пустые значения и алиасы, `sni`/`peer`, пины (разделители, fail closed), `insecure`, Salamander/Gecko и слишком короткий `obfs-password`, неподдерживаемый `obfs` как `unsupported`, ECH (нормализация, fail closed), hop ports и `hop-interval` (включая `0`), Brutal bandwidth, отбрасывание прочих параметров.
- `XrayConfigBuilderTest` - генерация Xray JSON, включая Hysteria 2 outbound (`serverName`, пины, Salamander, Gecko `packetSize`, `echConfigList`, `keepAlivePeriod`, Brutal, port hopping) и отсутствие `allowInsecure` у всех протоколов.
- `RouteLibraryLogicTest` - анализ ссылок в Add sheet (Hysteria 2 и v1, новые причины отказа, предупреждение `insecure=1` без пина, batch rows), маскирование секретов, поиск по `hysteria2`/`hy2`, `editorSaveError` для неподдерживаемых ссылок.
- `GitHubAppUpdateRepositoryTest` - выбор APK asset по ABI/universal fallback.
- `AndroidAbiTest` - runtime ABI и asset matching.
- `SemanticVersionTest` - SemVer parsing/comparison.
- `AppUpdateDownloadStateTest` - progress state.
- `SshPrivateKeyValidatorTest` - private key validation.
- `WakeRecoveryPolicyTest` - screen off/on policy.
- `SshLinkLivenessTest` - счётчики SSH-сокета, вердикты watchdog'а (проба, reader, head-of-line, зависшая запись, молчание после записи), `kill()` на реальном loopback-сокете.
- `TunnelDnsPolicyTest` - порядок резолверов через SSH, пропуск молчащих, короткий бюджет для частного адреса, границы частных диапазонов.
- `TunnelDnsHealthTest` - ответ на запрос не снимает отметки молчащих резолверов; серия отказов попадает в лог один раз на пороге, ответ её обрывает; смена транспорта обнуляет серию и отметки.
- `SilentResolverTrackerTest` - отметка молчащего резолвера держится весь срок и переживает ответы запасных резолверов, снимается ответом самого резолвера и сменой транспорта, отметка от старого транспорта игнорируется.
- `ChannelCloserTest` - отключение, которое ждёт монитор канала у writer'а, не задерживает вызывающий поток; при остановке ещё не начатые отключения выполняются на вызывающем потоке, после остановки и когда у closer'а нет потоков и новый не запускается - на месте; если новый поток не запускается, отключение выполняет простаивающий поток closer'а, а не вызывающий; в гонке с уходящим последним потоком (момент задан очередью, которая придерживает поток на проверке пустоты) отключение выполняется ровно один раз: на месте, если поток уже вышел из пула, или им самим, когда он не может запустить себе замену; отключение, которое последний поток оставил в очереди, приняв запускаемый поток следующего отключения за живой (запуск придерживается фабрикой и потом не проходит), выполняет вызывающий следующего отключения вместе со своим, каждое один раз; исключение из отключения не выходит из потока пула.
- `SubmitToPoolTest` - пул upload-writer'ов и таймер, которым не удаётся запустить поток (`OutOfMemoryError` из фабрики потоков), отказывают в задаче (`NO_THREAD`) вместо исключения у вызывающего, не оставляют посчитанных воркеров и снова принимают задачи, когда потоки запускаются; остановленный пул - `SATURATED`.
- `FlowWriterExecutorTest` - потоки, застрявшие на закрытом окне SSH-канала, не задерживают аплоад другого потока; закрытие канала освобождает writer; число writer'ов ограничено.
- `InMemoryVpnConnectionRepositoryNoticeTest` - notice, записанный перед Connect, остаётся в логе этой попытки и только её; Connect без очистки лога переносит его на следующую очистку; ручная очистка лога его убирает.
- `RecoveringKeysetLoaderTest` - keyset без своего Keystore-ключа заменяется новым; при существующем ключе, неотвечающем Keystore, отсутствии keyset и runtime-ошибках ничего не стирается.
- `KeystoreHasKeyTest` - найденный ключ есть без пробного ключа; «ключа нет» только когда оба раунда согласны; никакая непрерывная серия сбоев Keystore (в том числе та, что сбивала прежний порядок «проба, потом ключ») не превращает существующий ключ в отсутствующий; сбой создания или удаления пробного ключа и прерванная пауза дают «нет вердикта».
- `ReconnectSupervisorTest` - backoff (включая screen-off), поколения линков, устаревшие триггеры (время постановки в очередь, id линка), прерывание ожидания и его пределы, лестница деградации, flapping, throttle строк триггеров.
- `ReconnectBackoffTest` - exponential backoff.
- `ConnectionPowerPolicyTest` - cadence, network handoff и stable-connection backoff policy; TUN-профили, в том числе cap `64` для 32-битного процесса без других изменений профиля.
- `TunPacketWriterTest` - ownership/recycle pooled packets и корректная длина TUN write.
- `CoalescedActivityTimestampTest` - ограничение частоты activity timestamp updates.
- `TunForwarderConfigTest` - normal/low-RAM flow limits и pressure thresholds.
- `BoundedTerminalOutputBufferTest` - ограничение terminal output по символам и chunks.
- `ProxySourceSyncNetworkSelectionTest` - выбор физической validated non-VPN unmetered сети для background sync.
- `SmartConnectPolicyTest`/`SmartConnectViewModelPolicyTest` - ranking, `🇷🇺` exclusion, deadlines, terminal-result accumulation и расписание forced source refresh (первый проход, успех с/без sync, неудачный проход).
- `PublicProxySourceEtagTest` - `If-None-Match` только для не-forced запроса к тому же URL, который выдал ETag, и при той же ревизии parser'а (`IMPORT_PARSER_REVISION`).
- `RoomProxyProfileRepositoryBatchTest`/`RoomSmartProxyProfileRepositoryBatchTest` - в том числе импорт Hysteria 2 (protocol, QUIC transport, TLS), один профиль для `hy2://` и `hysteria2://`, подсчёт неподдерживаемых ссылок (`hysteria://` v1, неизвестный `obfs`) как `unsupported`, а не `invalid`, без сохранения, и Edit такой ссылкой без изменения профиля; строка, чей секрет не читается (хранилище секретов началось заново), получает ссылку обратно при sync и при повторном импорте, а строка с читаемым секретом свой secret id сохраняет; импорт или sync в момент, когда keyset на миг не загружается, падает, ничего не заменив и не удалив, а после него тот же импорт - обычный duplicate.
- `LegacyFingerprintsTest` - строка под старым fingerprint находится, если её ссылка разбирается в текущий; строку, которую другая ссылка нашла по текущему fingerprint, старый не забирает; без `legacyFingerprint` секреты не читаются. В `RoomProxyProfileRepositoryBatchTest`/`RoomSmartProxyProfileRepositoryBatchTest` - sync и повторная вставка находят такую строку (id, выбор, pin сохраняются, fingerprint становится текущим), строка с пробелом в credential и строка с нечитаемой ссылкой остаются отдельно, Edit другой строки на эту ссылку - duplicate, исключённое Smart Connect имя удаляет такую строку.
- `ReadableSecretIdsTest` - нечитаемы только нерасшифровавшиеся значения, чтение пачками по 256; хранилище, которое нельзя открыть, бросает ошибку вместо «не читается ничего».
- `QuickTilePolicyTest`/`LastVpnSessionStoreTest` - выбор режима tile, матрица preconditions → `Connect`/`OpenApp(tab, reason)`, guard публикации ошибки, subtitle mode и storage-значения режима.
- `OpenSourceUiStatePolicyTest` - OpenSource tab показывает текст ошибки только для выбранного route.
- `VpnTrafficActivityMonitorTest` - RX/TX liveness policy для длинных download/upload.
- `VpnRuntimeLeaseRegistryTest`/`VpnLifecyclePolicyTest` - logical owner isolation и stale command races.
- `RoomSmartProxyProfileRepositoryBatchTest` - isolated secrets, batch queries и guarded atomic finalization.
- `XrayCoreDownloadGateTest` - process-wide single-flight core downloads.

Что проверено стендом вне репозитория (при изменениях SSH-транспорта стоит повторить): настоящий JSch и OpenSSH через `tools/blackhole_proxy.py` - idle half-open, half-open под аплоадом, дедлайн handshake, abort зависшего connect, head-of-line, отсутствие ложных вердиктов под нагрузкой.

Hysteria 2 (при изменениях parser/builder Hysteria 2 стоит повторить): configs, сгенерированные `XrayConfigBuilder`, запускались в настоящем Xray v26.6.1, собранном из закреплённого commit, против двух серверов: Hysteria 2 сервера на том же Xray v26.6.1 и официального сервера apernet/hysteria. Plain, Salamander, Gecko, ECH (с чужим ECH config подключение не проходит, значит ECH действительно используется), auth `user:pass` и `+` в auth (ссылки сгенерированы официальным `hysteria share`), port hopping (диапазон в authority и `mport`, 25 секунд трафика с hop каждые 5 секунд через UDP-forwarder, работающий как DNAT), Brutal up/down, пин без `sni`, а также batch config приложения с отдельным SOCKS-пользователем на каждый профиль - трафик до `https://www.google.com/generate_204` проходит (HTTP 204). Неверный пароль, неверный `obfs-password` и `insecure=1` без пина при self-signed сертификате ожидаемо не проходят.

Что не покрыто автоматикой:

- Реальное Android `VpnService` поведение.
- Реальный TUN packet forwarding на устройстве.
- Реальный Xray native runtime start/stop на устройстве.
- Android installer/unknown sources OEM screens.
- QS tile на разных Android версиях.

## 33. Основные известные ограничения

- SSH режим полноценно проксирует TCP и DNS, плюс VoIP UDP на Telegram-рефлекторы поверх TCP.
  Произвольный UDP (QUIC, STUN, игры) не поддержан и отбивается rate-limited ICMP.
- Legacy `enableUdpForwarding` не показывается в UI и не означает full UDP forwarding.
- OpenSource зависит от скачанного Xray runtime core. Без core подключение заблокировано.
- Smart Connect также зависит от Xray core, но установить/обновить его можно прямо из Smart settings без перехода в OpenSource.
- Обновление уже загруженного Xray native core может требовать restart приложения.
- Public source может отдавать stale/unsupported configs. Они импортируются с metadata и помечаются status checks.
- Hysteria v1 (`hysteria://`) не поддерживается: Xray-core реализует только Hysteria 2. Такие ссылки считаются `unsupported` и не сохраняются.
- Hysteria 2 работает только поверх UDP/QUIC. В сетях, которые блокируют или душат UDP/QUIC, маршруты Hysteria 2 не проходят проверку и не подключаются, хотя TCP-маршруты VLESS/VMess/Trojan работают. TCP-пинг endpoint для них бессмыслен (TCP listener у сервера нет), поэтому исключение в `OpenSourceViewModel.tcpPingCanRejectTunnel` привязано к transport `HYSTERIA`, который parser ставит всегда.
- Сервер Hysteria 2 с выключенным UDP relay проходит проверку маршрута (она идёт по TCP), но UDP приложений, включая DNS устройства, через такой маршрут не работает.
- `insecure=1` без `pinSHA256` не работает с self-signed сертификатом: Xray-core не умеет пропускать проверку сертификата. Маршрут не блокируется и работает, если сертификат сервера CA-валиден; для self-signed сервера в ссылке нужен пин.
- Старое скачанное Xray core может не принять config Hysteria 2; тогда проверка показывает `UNSUPPORTED`, а помогает обновление core.
- При реальном обрыве physical network или proxy уже существующий TCP download невозможно бесшовно перенести на другой tunnel; приложение избегает ложного teardown при живом RX, но окончательное продолжение реального разрыва зависит от HTTP Range/resume сервера и браузера.
- Автоматический public sync не должен запускаться без consent и отключается настройкой auto-refresh.
- App updater зависит от GitHub releases и корректной публикации APK assets.

## 34. Типовые runtime сценарии

### Подключение SSH VPN

1. Пользователь выбирает SSH config.
2. Нажимает `Connect`.
3. UI вызывает `ConnectVpnUseCase`.
4. Если активен Xray, он отключается.
5. `SshVpnService` стартует как foreground service.
6. JSch подключается к SSH server.
7. Android TUN interface создается через `VpnTunnelManager`.
8. `KotlinTunForwarder` начинает читать TUN и открывать SSH direct TCP channels.
9. `VpnConnectionRepository` публикует `CONNECTED` с `activeTransport = SSH`.

### Подключение OpenSource VPN

1. Пользователь выбирает proxy profile.
2. Нажимает `Connect`.
3. UI вызывает `ConnectProxyVpnUseCase`.
4. Если активен SSH, он отключается.
5. Проверяется установленный Xray core.
6. `OpenSourceVpnService` стартует как foreground service.
7. Выбирается active/sticky physical `INTERNET + NOT_VPN` network и её DNS из `LinkProperties`.
8. Android TUN interface создается через `VpnTunnelManager` с IPv4+IPv6 routes.
9. Xray binding получает protected dialer, listener protector, physical DNS, TUN fd и JSON config.
10. `VpnConnectionRepository` публикует `CONNECTED` с `activeTransport = XRAY`; поздний socket-protection failure будит monitor и запускает reconnect.

### Автоматическое подключение Smart Connect

1. Пользователь нажимает центральную кнопку Start; `ConnectSmartVpnUseCase` сохраняет `desiredActive` и получает logical runtime lease.
2. `SmartConnectVpnService` ждёт usable physical `NOT_VPN` network без polling.
3. Изолированный источник обновляется; `🇷🇺` и повреждённые secret rows удаляются до проверки.
4. Один batch проверяет все свежие профили через YouTube, после чего guarded Room-транзакция фиксирует только terminal results, prune и winner.
5. Минимальный подтверждённый ping запускается как Xray TUN и повторно проверяется live endpoint.
6. При двух отрицательных probes и отсутствии активного RX профиль помечается unavailable; сервис повторяет полный цикл и выбирает замену.
7. Handoff/settings/Stop инвалидируют текущую revision и никогда не превращаются в profile failure.

### Refresh public configs

1. Пользователь нажимает refresh или worker запускается по расписанию.
2. `PublicProxySourceSynchronizer` скачивает source.
3. `ProxyShareLinkParser` парсит конфиги.
4. `RoomProxyProfileRepository` делает upsert по fingerprint.
5. Все remote profiles, отсутствующие в новом списке, помечаются stale (независимо от `sourceUrl`).
6. Выбор active profile нормализуется через `ensureSelection()`.

### Check all OpenSource configs

1. `OpenSourceViewModel.checkAll()` берёт полный набор profile ids независимо от search/filter.
2. Repository одним batch загружает Room rows и расшифровывает raw URIs.
3. Один временный Xray runtime создаёт authenticated SOCKS inbound и отдельный user -> outbound route для каждого profile.
4. Bounded worker pool параллельно выполняет SOCKS/TLS/HTTP probes до 5 секунд и публикует live completed/total.
5. Terminal results сохраняются одной Room-транзакцией; revision fingerprint не позволяет результату старого URI обновить отредактированный profile.
6. Normal target для ~500 profiles — около 10 секунд, safety budget — 60 секунд; непроверенный хвост остаётся `NOT_TESTED`.

### Remove unavailable OpenSource tunnels

1. UI считает `UNAVAILABLE && !isPinned` по полному unfiltered списку и показывает кнопку только при count > 0.
2. После confirmation ViewModel блокирует concurrent check/sync/cleanup.
3. Room-транзакция повторно выбирает подходящие rows, удаляет их пакетами до 900 ids и выбирает fallback, если active row удалён.
4. Соответствующие Tink secrets очищаются best-effort; pinned и все статусы кроме `UNAVAILABLE` сохраняются.

## 35. Правила для будущих изменений

- Любой новый VPN state должен учитывать `activeTransport` и `sessionOwner`, иначе Smart/OpenSource UI снова начнут читать чужое состояние.
- Любое изменение split tunneling должно проходить через общий `AppSettings.vpnMode` и `selectedAppPackages`.
- Raw credentials и raw proxy URI нельзя хранить в Room или логах.
- Новые OpenSource operations должны уважать pinned behavior: pinned не перемещается автоматически и не попадает в bulk select all.
- Smart catalog и secrets нельзя объединять с OpenSource: синхронизация, selection, cleanup и test statuses должны оставаться раздельными.
- Новые background задачи должны иметь battery/network constraints и не держать wake lock без отдельного обоснования.
- Любой новый release asset selection должен сохранять ABI-specific preference и universal fallback.
- Новые пользовательские строки нужно выносить в resources, чтобы не ухудшать будущую локализацию.
- SSH-транспорт закрывается только через `SshConnectionManager` (`killTransport`, `disconnectOwner`, `disconnectIfCurrent`): сокет первым, `Session.disconnect()` никогда синхронно на пути реконнекта и никогда под `sessionLock`.
- Реконнект запускает только connection loop; новый источник событий - это новый `ReconnectTrigger` с решением в `ReconnectSupervisor`, а не ещё один путь, который сам рвёт сессию.
