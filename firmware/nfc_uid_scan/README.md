# NFC UID Scan для Flipper Zero

Из этого каталога соберите приложение официальным [uFBT](https://github.com/flipperdevices/flipperzero-ufbt) с SDK прошивки вашего Flipper.

```sh
ufbt update --channel=release
ufbt
```

Скопируйте `dist/nfc_uid_scan.fap` на microSD по пути `apps/NFC/nfc_uid_scan.fap`. Готовые сборки для официальных прошивок [1.4.3](../../artifacts/firmware-1.4.3/nfc_uid_scan.fap?raw=true) и [1.5.1](../../artifacts/nfc_uid_scan.fap?raw=true).

Android запускает приложение через `App.Start` и передаёт случайный идентификатор запроса. FAP опрашивает ISO 14443-A, ISO 14443-B и ISO 15693 примерно 12 секунд и публикует готовый отчёт `/ext/apps_data/nfc_uid_scan.txt` переименованием временного файла. Отчёт содержит идентификатор запроса и технологию с UID либо `TIMEOUT`.

Android сверяет идентификатор запроса и сохраняет успешный отчёт без преобразований в `filesDir/nfc-scans/<id>.txt`. Только после сохранения он удаляет исходный временный отчёт с Flipper. Если импорт прервался, при следующем скане Android сначала сохраняет оставшийся успешный отчёт, затем запускает FAP. Сообщение `TIMEOUT` обрабатывается как отсутствие метки.
