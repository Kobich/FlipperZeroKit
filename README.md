# FlipperZeroKit

Рабочая ветка — **`codex/bootstrap`**. Клиент Flipper, модуль условий и экран проверки хранятся здесь. Для сборки достаточно одного клона без Git-подмодулей.

## Быстрый запуск на Android 16

Откройте корень проекта в Android Studio и выберите **condition-sample**. Нужны JDK 17+ и Android SDK Platform 36. Приложение Flipper Conditions использует обычную debug-подпись и отдельный application ID.

```bash
git clone -b codex/bootstrap https://github.com/Kobich/FlipperZeroKit.git
cd FlipperZeroKit
./gradlew :condition-sample:assembleDebug
```

В Windows используйте `gradlew.bat :condition-sample:assembleDebug`. APK появится в `condition-sample/build/outputs/apk/debug/`.

1. Если потребуется поиск новых BLE-устройств, откройте **Conditions → Request permissions**, разрешите доступ к ближайшим устройствам и точной геопозиции. Включите геолокацию. Для подключения к уже известному Flipper достаточно разрешения на подключение.
2. На вкладке **Flipper** подключитесь к устройству и вернитесь в **Conditions**. Вкладки используют общий BLE-клиент и кеш.
3. Когда RPC активен, в **Saved NFC** и **Saved RFID** доступны `getData`, `isMeetsCondition` и **Refresh from Flipper**. Примеры ввода — `UID|01 02 03 04` и `EM4100|00 11 22 33 44`. Несколько вариантов разделяются запятыми.

**Фундамент проекта:** [основная задача](docs/TASK.md) и [поэтапный план](docs/ROADMAP.md). Цель — приложение-передатчик с подключением/восстановлением связи, сведениями и зарядом, просмотром файлов, скачиванием и отправкой с прогрессом.

## Модули

- [`:features:condition-data-fetcher`](features/condition-data-fetcher/README.md) — семь источников данных и проверка условий через `FeatureMediator`.
- [`:condition-sample`](condition-sample/src/main/kotlin/dev/flipper/conditions) — совместное приложение для Android 16+. Здесь находится адаптер `FlipperSavedTags`, который связывает две библиотеки.

- `:flipper` — единая Android Library фичи: BLE/GATT/RPC, файловый обмен и Compose UI в пакете ui. Публичные входы: dev.flipper.api.Flipper и dev.flipper.ui.FlipperScreen. Без Hilt, Activity и глобальной навигации.
- `:sample` — демонстрационный хост с одним пунктом Flipper на нижнем баре. Здесь Hilt, тема и владелец клиента; он встраивает FlipperScreen как destination. Стандартное сохранение устройства/reconnect находится внутри фичи.

Исходная реализация framing и ping вошла в историю проекта в коммите `5d4be58`.
В библиотеке доступны getDeviceInfo, getPowerInfo, ping, listFiles, downloadFile, uploadFile и raw RPC. Внутренний RpcClient маршрутизирует ответы по command_id; файловые серии передаются потоком. В версии 1.4 добавлены автонумерация имён, очистка частичных файлов, ограниченный reconnect, foreground-передача и общий экран с блоками. [Таблица принятых решений](docs/TASK.md#7-решения-пользователя-и-выбранная-реализация--24112026). Физическая приёмка новых правил ещё предстоит.
Пользователь сообщил о первом успешном прогоне на Android 16 и отдельно подтвердил скачивание. 26.11 пользователь подтвердил, что отправка на реальный Flipper работает; autoreconnect и негативные сценарии требуют отдельного прогона. Статус и ближайшая работа — [ROADMAP.md](docs/ROADMAP.md), доказательства — [VALIDATION.md](docs/VALIDATION.md).

**Версии**. Для сканеров 2.0 соберите Android из этой ветки с исходным [ключом прототипа](signing/README.md). [Готовый APK 1.16](artifacts/FlipperZeroKit-debug.apk?raw=true) относится к предыдущей версии. Для него доступны [прежние сканеры](https://github.com/Kobich/FlipperZeroKit/tree/51c5a148bf1ff8b205866a0bb033520a0b3873db/artifacts). Обновите Android перед заменой FAP. Для проверки файловой передачи подходит [пошаговый сценарий приёмки 1.15](docs/ACCEPTANCE_1_15.md). Контрольные файлы — test-data/manual, архив — artifacts/flipper-test-files.zip.

API и встраивание UI: [flipper/README.md](flipper/README.md). Приложение-хост подключает одну библиотеку :flipper и владеет клиентом/внешним нижним баром.

## Удаление в Open files

Корзина доступна для новых файлов, успешно отправленных на этот Flipper с текущей установки Android. После подтверждения приложение сверяет UID устройства, фактический путь, размер и MD5. Штатные файлы, старые загрузки без записи в журнале и результаты сканирования защищены. Список хранится в `noBackupFilesDir/uploaded-files.json`. После очистки данных приложения список пуст.

## Сканирование NFC с телефона

1. Скачайте `nfc_uid_scan.fap` для своей официальной прошивки, [1.4.3](artifacts/firmware-1.4.3/nfc_uid_scan.fap?raw=true) или [1.5.1](artifacts/nfc_uid_scan.fap?raw=true), и скопируйте его на microSD в `apps/NFC/nfc_uid_scan.fap`.
2. Подключите Flipper по Bluetooth, оставьте его на рабочем столе и нажмите **Scan NFC** на главном экране Flipper в Android. Поднесите метку к Flipper и держите её до результата.

Откройте **NFC → Saved** на Flipper. Каждое чтение создаёт отдельную запись `/ext/nfc/Scan_<id>.nfc`. Полнота зависит от типа карты. Для MIFARE Classic сохраняются публичные параметры идентификации. FAP отправляет в отчёте технологию, протокол, UID, доступные ATQA/SAK, время, полноту и результат сохранения. Android скачивает файл и сохраняет его как `filesDir/nfc-scans/<id>.txt` во внутреннем хранилище приложения. Статус **Saved in app storage** появляется после записи файла. [NFC UID Scan](firmware/nfc_uid_scan/README.md)

## Сканирование RFID 125 кГц с телефона

1. Скачайте `rfid_scan.fap` для своей официальной прошивки, [1.4.3](artifacts/firmware-1.4.3/rfid_scan.fap?raw=true) или [1.5.1](artifacts/rfid_scan.fap?raw=true), и скопируйте его на microSD в `apps/RFID/rfid_scan.fap`.
2. Подключите Flipper по Bluetooth, оставьте его на рабочем столе и нажмите **Scan RFID** рядом с **Scan NFC**. Поднесите метку к Flipper и держите её до результата.

Откройте **125 kHz RFID → Saved** на Flipper. Сканер создаёт файл `/ext/lfrfid/Scan_<id>.rfid`. Android сохраняет отчёт с **Key type**, **Data**, временем и результатом записи в `filesDir/rfid-scans/<id>.txt`. После записи появляется статус **Saved in app storage**. Если импорт прервётся, следующее сканирование сначала сохранит оставшийся отчёт. [RFID Scan](firmware/rfid_scan/README.md)

В обоих режимах восстановленный отчёт хранится под исходным ID. Сообщение **Previous scan recovered to app storage** остаётся рядом со статусом новой попытки, даже если новая метка не считалась.

## Подключение и lifecycle

В этом проекте: `implementation(project(":flipper"))`.
Для другого Gradle-проекта можно подключить каталог `flipper` как модуль; его build script использует корневой version catalog, который нужно также предоставить или заменить зависимостями хоста. Публикация Maven-артефакта ещё не настроена.

```kotlin
import dev.flipper.api.FlipperPermissions
import dev.flipper.api.Flipper

val client = Flipper.create(applicationContext)
val permissions = FlipperPermissions.requiredPermissions // для поиска
// FlipperPermissions.connectPermissions — только список известных/прямое подключение
// Хост запрашивает runtime-разрешения и включает Bluetooth через системный UI.
// Для известного устройства можно обойтись без сканирования:
// val known = client.getKnownDevices() // KnownDevicesResult: сопряжённые + системный GATT
// Ниже — вызовы из coroutine после получения разрешений:
client.startScan()
// client.discoveredDevices: StateFlow<List<BleDevice>>
// client.connect(selectedDevice)
// client.connection и client.rpcStatus — отдельные состояния.
// После Connected + RPC ACTIVE:
// val info = client.getDeviceInfo() // версия, железо, UID и вся карта полей
// Для ручного sendMessage подписаться на messages нужно ДО отправки.
client.stopScan()
client.disconnect() // Можно подключиться снова.
client.close()      // Окончательное освобождение; после него нужен новый клиент.
```

Владелец клиента — хост. Один экземпляр на одну управляемую сессию; не создавать клиент при каждой рекомпозиции.
В sample он живёт в Hilt SingletonComponent до завершения процесса.
`Connected` означает завершение GATT-подписок; готовность RPC проверяется отдельно по `rpcStatus`.
На экране есть отдельный список уже известных устройств: сопряжённые BLE и текущие GATT-подключения Android. Их можно выбирать без общего поиска; существующее сопряжение переиспользуется. Системный статус подключения отделён от RPC-готовности приложения. Сканер новых устройств пока показывает все именованные BLE-устройства, а не только Flipper.
Успех sendMessage означает завершённые GATT write; ответ RPC нужно отдельно дождаться и проверить. Для ручного API messages не завершается при disconnect и может пропускать старые сообщения у медленных наблюдателей. Типизированные операции обрабатывают timeout/отмену/потерю сессии внутри модуля. Upload старается отмениться на границе кадра и удалить незавершённый файл без закрытия GATT. Для Read/ошибки транспорта сессия сбрасывается и восстанавливается; неудавшаяся очистка хранится до подключения. Передача имеет foreground service с уведомлением и отменой; общий лимит длительности удалён.

## Сборка

Проект использует AGP 8.13.0, Gradle 8.13 и Kotlin 2.2.20. По умолчанию используется SDK 36. Для `:flipper` и исходного `:sample` сохранён minSdk 23. Флаг `-PflipperSdk37=true` выбирает прежний вариант GATT и SDK 37 для этих двух модулей.

Запуск тестов из корня проекта

```bash
./gradlew :features:condition-data-fetcher:testDebugUnitTest :condition-sample:testDebugUnitTest :flipper:testDebugUnitTest
```

### Исходный прототип

Задача `:sample:assembleDebug` требует прежний ключ прототипа. Для разработки условий используйте `:condition-sample:assembleDebug`.

В Android Studio откройте корень проекта, выберите Gradle JDK и укажите установленный Android SDK. Для упаковки native-зависимостей sample закреплён NDK 28.2.13676358 (r28c); он должен быть установлен через SDK Manager.

```text
.\gradlew.bat :flipper:testDebugUnitTest :sample:assembleDebug
```

## Записи о проекте

- [Основная задача, исходный снимок и критерии приёмки](docs/TASK.md)

- [Исходная база и история найденных ограничений](docs/BASELINE.md)
- [Границы библиотеки и изменения при переносе](docs/ARCHITECTURE.md)
- [Очередность дальнейших работ и критерии готовности](docs/ROADMAP.md)
- [DeviceInfo: API, ошибки и проверка на Android 16](docs/DEVICE_INFO.md)
- [Результаты проверки](docs/VALIDATION.md)
- [Исправленные и оставшиеся предупреждения](docs/WARNINGS.md)
- [Происхождение кода](SOURCE_PROVENANCE.md)


26.11.2026: [точечные исправления ревью и оставшиеся ограничения](docs/FIXES_1_14.md). Версия 1.14 сохраняет структуру модуля и текущие экраны.


26.11.2026: пользователь подтвердил отправку на настоящем Flipper. В 1.15 ранний SAF-журнал, bounded ProviderIo, pinned debug-подпись 1.13–1.14, понятные ошибки/повтор доступа, время снимка сведений и sample Home для проверки ухода из фичи. Новый порядок ручной приёмки — docs/ACCEPTANCE_1_15.md; технический итог — docs/RELIABILITY_1_15.md. Не выдавать подтверждение отправки за физическую проверку всех новых негативных сценариев.

## Сохранённые метки по RPC

`flipper.savedTags(SavedTagKind.NFC)` и `flipper.savedTags(SavedTagKind.RFID)` возвращают путь, тип и идентификатор каждой сохранённой метки. Нет соединения — `null`, ошибка RPC при проверке — исключение. Если часть файлов недоступна, `complete = false`. Физическое сканирование и запись на устройство не запускаются.

Кеш в памяти привязан к активной RPC-сессии. При первом чтении выполняется обход с `include_md5`, при последующих проверяется общая отметка времени SD. Близкие вызовы обоих видов меток делят проверку в пределах двух секунд. Запись через клиент инвалидирует проверку. Через 15 минут при следующем запросе выполняется сверка списка с MD5. Можно вызвать `savedTags(kind, forceRefresh = true)` для немедленной сверки. При совпадении пути, размера и MD5 повторное скачивание не требуется.

Изменения с одинаковой отметкой времени могут стать видны только при сверке. Если прошивка сообщает об отсутствии поддержки timestamp, список сверяется при каждом опросе. Без MD5 файл загружается заново при сверке. Полные дампы в кеше не сохраняются.
