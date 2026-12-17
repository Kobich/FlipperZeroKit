# NFC UID Scan для Flipper Zero

Из этого каталога соберите приложение официальным [uFBT](https://github.com/flipperdevices/flipperzero-ufbt) с SDK прошивки вашего Flipper.

```sh
ufbt update --url=https://update.flipperzero.one/builds/firmware/1.5.1/flipper-z-f7-sdk-1.5.1.zip
ufbt
```

Скопируйте `dist/nfc_uid_scan.fap` на microSD по пути `apps/NFC/nfc_uid_scan.fap`. Готовые сборки для официальных прошивок [1.4.3](../../artifacts/firmware-1.4.3/nfc_uid_scan.fap?raw=true) и [1.5.1](../../artifacts/nfc_uid_scan.fap?raw=true).

Android запускает FAP 2.0 через `App.Start` и передаёт 32-значный ID в hex. На экране Flipper видны ожидание и результат. Время обнаружения ограничено 12 секундами, чтения — ещё 7 секундами. Если карта поддерживает несколько протоколов, используется первый из списка штатного NFC Scanner.

Штатный SDK сохраняет результат в `/ext/nfc/Scan_<id>.nfc`. У NTAG/Ultralight статус FULL или PARTIAL определяется по прочитанным страницам. Для ISO 14443-3/4 и MIFARE Classic статус IDENTITY означает чтение публичных параметров, без защищённых секторов. AVAILABLE означает, что прочитаны доступные данные протокола, полная память не подтверждена. Эмуляция зависит от возможностей прошивки и данных карты.

Отдельный отчёт `/ext/apps_data/nfc_uid_scan.txt` содержит ID, технологию, UID, протокол, ATQA и SAK для NFC-A, Time (секунды по часам Flipper), Read и Saved (путь или FAILED). TIMEOUT означает отсутствие метки, READ_FAILED — сбой после обнаружения. Телефон сохраняет успешное чтение в `filesDir/nfc-scans/<id>.txt` и удаляет временный отчёт. Файл в Saved остаётся на устройстве.
