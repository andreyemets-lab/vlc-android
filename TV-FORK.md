# Мій плеєр

Особистий форк [VLC для Android](https://code.videolan.org/videolan/vlc-android) для Android TV. Ставиться поруч зі звичайним VLC, ліцензія та сама (GPL).

## Що додано

| Функція | Де в коді |
| --- | --- |
| Канали IPTV: списки M3U, телепрограма XMLTV, обрані | `application/iptv`, `application/television/src/main/java/tvfork/iptv` |
| Перемикання каналів пультом, повторне підключення після обриву | `application/vlc-android/src/tvfork/iptv` |
| Продовження перегляду після ввімкнення телевізора | `application/vlc-android/src/tvfork/autoshow` |
| Підключення телефона через QR-код, без введення коду | `application/remote-access-server/src/main/java/tvfork/pairing` |
| Назва, іконка, окремий `applicationId` | `application/app/src/main/res`, `build.gradle.kts` |

Новий код лежить у пакетах `tvfork.*`, тексти в `tvfork.xml`. Файли VLC змінено мінімально, щоб форк легко оновлювався:

```bash
git fetch upstream && git merge upstream/master
```

## Збірка

APK збирає GitHub Actions після кожного push у гілку `tv` (`.github/workflows/apk.yml`). Готовий файл лежить в артефактах запуску. Він один для всіх телевізорів (ARM 32 і 64 біти).

APK підписано ключем `buildsystem/tvfork/debug.keystore`. Він відкритий і потрібен лише для того, щоб нова версія ставилася поверх старої. Щоб роздавати застосунок іншим, потрібен секретний ключ.

## Пульт

- На каналі: CH+ і CH− або стрілки вправо і вліво перемикають канали.
- У списку каналів: довге натискання OK додає канал в обрані або прибирає його.

## Перевірка на емуляторі

`.github/workflows/tv-test.yml` запускає застосунок на емуляторі Android TV і проходить його пультом: підключення телефона, канали, обриви, автозапуск після сну й перезавантаження. Варто запускати після кожного оновлення з VLC:

```bash
git push -f origin tv:tv-test
```

Журнал і знімки екрана з'являться в гілці `tv-test-results`.

## Дозвіл на автозапуск

Android 10 і новіші не дають застосунку відкритися самостійно без дозволу показу поверх інших програм. Якщо на телевізорі немає такого екрана налаштувань:

```bash
adb shell appops set io.github.andreyemets_lab.player SYSTEM_ALERT_WINDOW allow
```
