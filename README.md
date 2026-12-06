# KeyGallery

KeyGallery для кнопочного телефона **Ctyon CT07**: Android 6.0 (API 23), MT6737M, 512 МБ ОЗУ, экран 240×320, только кнопки.
Пакет: `io.github.keygallery`.

> Это отдельный репозиторий проекта [Ctyon CT07](https://github.com/karpfish2/ct07): остальные приложения,
> деблоатер и документация — в главном репозитории.

<img src="docs/screenshot.png" width="240" alt="KeyGallery на CT07">

## Возможности и управление

- Альбомы (2 колонки) → сетка 3×3 (цифры 1–9 открывают ячейку) → просмотр.
- В просмотре: ←/→ листать, `*`/`#` масштаб (чёткий фрагмент через `BitmapRegionDecoder`), 1/3 поворот, зелёная = отправить. Есть слайд-шоу, «установить обоями», сортировка.
- **VideoActivity** — видеоплеер вместо стокового (Gallery2 был единственным плеером): OK пауза, ←/→ ±10 с, ↑/↓ громкость, 1–9 переход к 10…90 %, 0 в начало. Открывает также ссылки http/https/rtsp.
- **CropActivity** — `com.android.camera.action.CROP`, его зовут Контакты для фото контакта.
- Закрывает все интенты стоковой галереи: `REVIEW` (из камеры), `VIEW image/video`, `PICK`, `GET_CONTENT`. Если `GET_CONTENT` открывает системный DocumentsUI, это нормальное поведение Android 6.
- `install.sh` дополнительно выдаёт права на память.

## Сборка и установка

Gradle не нужен. Нужны Android SDK (aapt2, d8, zipalign, apksigner), JDK и adb.

```sh
./build.sh      # -> build/app.apk
./install.sh    # установка на подключённый CT07, выдача прав и запуск
```

`install.sh` выдаёт `WRITE_SECURE_SETTINGS`, убирает пакет из «режима мыши» прошивки
и запускает приложение через `force-stop` + `am start`.
Скрипты сборки и установки лежат локально в `scripts/`, поэтому репозиторий собирается
без остального проекта. Подпись — debug-ключ `~/.android/debug.keystore`; `versionCode`
растёт автоматически (минуты от эпохи), чтобы `adb install -r` не ловил `VERSION_DOWNGRADE`.

## Ссылки

- Главный репозиторий проекта: https://github.com/karpfish2/ct07
- Этот репозиторий: https://github.com/karpfish2/ct07-keygallery
