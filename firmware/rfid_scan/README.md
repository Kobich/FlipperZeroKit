# RFID Scan для Flipper Zero

Скачайте `rfid_scan.fap` для официальной прошивки [1.4.3](../../artifacts/firmware-1.4.3/rfid_scan.fap?raw=true) или [1.5.1](../../artifacts/rfid_scan.fap?raw=true) и скопируйте его на microSD по пути `apps/RFID/rfid_scan.fap`.

Из этого каталога FAP можно пересобрать официальным [uFBT](https://github.com/flipperdevices/flipperzero-ufbt) с SDK f7 для 1.5.1.

```sh
ufbt update --url=https://update.flipperzero.one/builds/firmware/1.5.1/flipper-z-f7-sdk-1.5.1.zip
ufbt
```

Файл сборки появится в `dist/rfid_scan.fap`.

## Кнопка сканирования

FAP 3.0 принимает через `App.Start` аргумент `local:<id>`, где id содержит 32 строчных hex-символа. Экран остаётся подсвеченным до результата. Сканер работает без отчётов и не меняет прежние файлы в apps_data. Для совместимости вызов с одним id без префикса включает импорт отчёта.

Версия 3.0 отображает ожидание и результат на Flipper. Штатный SDK сохраняет каждое чтение в `/ext/lfrfid/Scan_<id>.rfid`.

## Явный импорт через scanRfid()

В отчёт входят также время в секундах по часам Flipper, Read и Saved с путём или FAILED. Ошибка записи на SD отображается отдельно, если удалось передать отчёт.

Android передаёт 32-символьный идентификатор через `App.Start`. FAP около 12 секунд пытается считать метку штатным LF RFID worker в режиме Auto. При чтении он сохраняет идентификатор запроса, `Key type` и все байты `Data` в uppercase hex с двумя символами на байт. При истечении времени FAP пишет отдельный маркер `/ext/apps_data/rfid_scan.status`.

Android дожидается выхода FAP и проверяет идентификатор. Успешный отчёт `/ext/apps_data/rfid_scan.txt` удаляется с Flipper после записи в `filesDir/rfid-scans/<id>.txt`. Если загрузка или запись прервалась, Android импортирует отчёт по его исходному идентификатору и удаляет с microSD перед следующим запуском RFID. Повторный импорт тех же байтов использует уже сохранённый файл.
