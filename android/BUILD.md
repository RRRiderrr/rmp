# Сборка и установка

Проверено на Windows с JDK 21, Android SDK Platform 35, Build Tools 35.0.0, AGP 8.9.2 и Gradle Wrapper 8.11.1. Нужны JAVA_HOME, ANDROID_HOME и доступ к Google Maven и Maven Central. В Android Studio открывать каталог android/. Выполнять из android/ в PowerShell.

```powershell
.\gradlew.bat testDebugUnitTest testReleaseUnitTest lintDebug lintRelease assembleDebug assembleDebugAndroidTest assembleRelease
.\gradlew.bat connectedDebugAndroidTest
```

В Linux использовать ./gradlew. Подпись в Gradle не настраивается. Неподписанная сборка лежит в app/build/outputs/apk/release/app-release-unsigned.apk. Debug имеет другой applicationId. APK универсальный, разбивки по ABI нет. Библиотеки JNI загружает Gradle.

Для повторной проверки на одном эмуляторе с установленным debug и тестовым APK можно использовать следующие команды. Заменить серийный номер на показанный командой adb devices. Последняя команда запускает отдельную сетевую проверку MP4.

```powershell
adb -s emulator-5560 install -r app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5560 install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s emulator-5560 shell am instrument -w -e class app.rmp.DeviceTest app.rrriderrr.rmp.debug.test/androidx.test.runner.AndroidJUnitRunner
adb -s emulator-5560 shell am instrument -w -e live yes -e class 'app.rmp.OpenMediaTest#mp4' app.rrriderrr.rmp.debug.test/androidx.test.runner.AndroidJUnitRunner
```

Доступные методы OpenMediaTest — mp4, webm, audio, hls, dash, studio, openTorrent и torrentPlayback. Два последних используют открытый фильм Blender и реальный BitTorrent. Участники могут видеть IP и получать части файла. Для них нужен API 28+. Сетевые сценарии при обычном прогоне пропускаются.

## Как поставить локальную версию

1. Проверить SHA-256 из RELEASE.md и подпись. Передать RMP.apk на совместимое устройство по USB или локально.
2. Открыть файл системным установщиком Android. При необходимости разрешить установку из конкретного доверенного источника. Сохранить штатное подтверждение установки.
3. Выбрать режим управления и открыть фильм на главной. ТВ работает через D-pad и OK. Для обновления установить APK поверх имеющегося пакета, не удаляя его.

```powershell
Get-FileHash -Algorithm SHA256 .\RMP.apk
apksigner verify --verbose --print-certs .\RMP.apk
adb -s emulator-5560 install --no-incremental -r .\RMP.apk
```

Это Android APK. Для Tizen и webOS он не предназначен. На API 23–27 недоступен встроенный BitTorrent. Проверенные сценарии и неподтверждённые функции перечислены в TEST_REPORT.md.
