# NFC UID Scan для Flipper Zero

Из этого каталога соберите приложение официальным [uFBT](https://github.com/flipperdevices/flipperzero-ufbt) с SDK прошивки вашего Flipper.

```sh
ufbt update --channel=release
ufbt
```

Скопируйте `dist/nfc_uid_scan.fap` на microSD по пути `apps/NFC/nfc_uid_scan.fap`. Для прошивки 1.5.1 готовый файл находится в [artifacts](../../artifacts/nfc_uid_scan.fap?raw=true).

Android запускает приложение через `App.Start` и передаёт случайный идентификатор запроса. FAP опрашивает ISO 14443-A, ISO 14443-B и ISO 15693 примерно 12 секунд и публикует готовый отчёт `/ext/apps_data/nfc_uid_scan.txt` переименованием временного файла. Отчёт содержит идентификатор запроса и технологию с UID либо `TIMEOUT`. Android сверяет идентификатор запроса перед использованием результата и затем удаляет отчёт. При обрыве связи остаток отчёта удаляется на следующем запуске FAP.
