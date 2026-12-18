# Контекст проекта Subaru Teyes OBD

Этот файл создан, чтобы любой новый чат в проекте `subaru-teyes-obd` сразу знал все детали автомобиля, магнитолы и сборки.

## Автомобиль и железо
- **Автомобиль:** Subaru Outback 2012 (4 поколение, кузов BR).
- **Двигатель:** **EJ253** (2.5 л, 167 л.с., ремень ГРМ).
  - Физического датчика температуры моторного масла и аналогового датчика давления масла на EJ253 с завода **нет**.
  - Температура ОЖ (ECT), впуска (IAT), обороты, скорость, нагрузка, STFT/LTFT, MAF, ошибки ECM — стандартные OBD-II CAN (`7E0`, 500 кбит/с).
- **Трансмиссия:** вариатор **Lineartronic TR690**.
  - Температура масла CVT читается из блока **TCM (`7E1`)** по расширенному CAN Mode 22 (`221017` / `2210D2`).
  - В настройках приложения есть переключатель калибровки формулы **`A - 50`** (стандарт Subaru) / **`A - 40`** (проверяется тестом «холодное утро»).
- **Головное устройство:** **Teyes SPRO Plus** (платформа FYT UIS7862, Android 10, есть SIM-карта с мобильным интернетом).
- **OBD-II адаптер:** **`Vgate vLinker BM+`** (Bluetooth Classic SPP `vLinker BM-Android` + BLE 4.0 GATT `vLinker BM-IOS`, чип STN, автосон). Приложение также поддерживает USB (`Vgate vLinker FS USB` / `ELM327 USB`).

## Сборка, подпись и OTA-обновления по воздуху
- **GitHub-репозиторий:** публичный `https://github.com/platna/subaru-teyes-obd` (секретов в коде нет).
- **Постоянная подпись APK:** ключ хранится в GitHub Actions Secrets (`SIGNING_KEYSTORE_B64`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD`). Все релизы подписываются одним ключом — обновления ставятся поверх старой версии без потери настроек!
- **OTA-обновления (`OtaUpdater.kt`):**
  - GitHub Actions автоматически собирает подписанный `Release APK` и публикует GitHub Release (`SubaruTeyesOBD-latest.apk` + `update.json`).
  - Приложение на Teyes само проверяет `https://github.com/platna/subaru-teyes-obd/releases/latest/download/update.json` по SIM-карте, показывает кнопку **«Обновить»**, скачивает APK с прогрессом и запускает установщик.
- **Текущая версия:** `v1.4.0` (`versionCode = 5`) — студийные голоса ElevenLabs (женский и мужской, вшиты напрямую в `app/src/main/res/raw/voice_*.mp3`), без генерации Silero в Actions. При выпуске новой версии достаточно поднять `versionCode` и `versionName` в `app/build.gradle.kts` и запушить в `main`.
