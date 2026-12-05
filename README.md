# SolidPicker Xposed

LSPosed / Xposed модуль для Android (включая Nothing OS / Android 14–16+), который перенаправляет системный файл-пикер (`DocumentsUI`) сразу в **Solid Explorer** (или любой другой выбранный файловый менеджер) без лишних нажатий и бокового меню.

## Возможности

- **Мгновенный редирект `ACTION_GET_CONTENT`** — сразу открывает Solid Explorer (`pl.solidexplorer2`) с `FLAG_ACTIVITY_FORWARD_RESULT`, полностью минуя экран системного пикера.
- **Перенаправление `ACTION_OPEN_DOCUMENT`** — если целевое приложение предоставляет `DocumentsProvider`, открывает его корень; иначе перенаправляет запрос прямо в Solid Explorer.
- **Стартовая папка для `ACTION_CREATE_DOCUMENT` и `ACTION_OPEN_DOCUMENT_TREE`** — вместо «Недавних» и случайных папок сразу открывает корень внутренней памяти (или указанную папку, например `Download`), либо `DocumentsProvider` выбранного приложения.
- **Выбор любого файлового менеджера** — по умолчанию настроен на Solid Explorer (`pl.solidexplorer2`), но в настройках модуля можно выбрать любое установленное приложение.
- **Встроенные кнопки тестирования** (`GET_CONTENT`, `OPEN_DOCUMENT`, выбор папки) прямо в приложении.

## Установка

1. Скачайте APK из **Actions → Build APK → Artifacts** (или соберите локально).
2. Установите APK на телефон.
3. Откройте **LSPosed** → **Модули** → включите **SolidPicker Xposed**.
4. Убедитесь, что в области действия (Scope) отмечены **Файлы** (`com.google.android.documentsui` и/или `com.android.documentsui`).
5. Принудительно остановите системное приложение **Файлы** (или перезагрузите устройство).
6. Откройте **SolidPicker Xposed** и проверьте статус (должно быть «Модуль LSPosed активен») и кнопки тестирования.

> **Примечание по `ACTION_OPEN_DOCUMENT`:** если какое-то конкретное приложение требует именно постоянные SAF-права (`takePersistableUriPermission`) и не принимает URI от Solid Explorer, можно отключить переключатель «Перенаправлять ACTION_OPEN_DOCUMENT» в настройках модуля — изменения применяются сразу без перезагрузки.

## Локальная сборка

```bash
./gradlew assembleRelease
```

Готовый APK будет лежать в `app/build/outputs/apk/release/app-release.apk`.
