# DriveCam

## 📲 Установка / Installation / התקנה

**[⬇️ Download DriveCam.apk](https://github.com/Alexli18/drivecam-android/releases/download/latest/DriveCam.apk)**

📖 Пошаговая инструкция для всех, без технических знаний:

- 🇬🇧 [Installation guide (English)](https://alexli18.github.io/drivecam-android/install.html#en)
- 🇮🇱 [מדריך התקנה (עברית)](https://alexli18.github.io/drivecam-android/install.html#he)
- 🇷🇺 [Инструкция по установке (русский)](https://alexli18.github.io/drivecam-android/install.html#ru)

🐞 Нашли проблему? В приложении нажмите **? → Report a problem**: отчёт автоматически появится в [Issues](https://github.com/Alexli18/drivecam-android/issues).

🔒 [Privacy Policy](https://alexli18.github.io/drivecam-android/privacy.html)

---

Приложение для Android: снимает видео без остановки, а каждые 30 секунд сохраняет готовый ролик и загружает его на Google Диск пользователя: в папку **DriveCam** или в выбранную им папку.

- Каждый пользователь входит своим Google-аккаунтом, поэтому ролики попадают на его собственный Диск.
- Приложение получает доступ только к тем файлам, которые создало само (`drive.file`), а не ко всему Диску.
- Качество: 1080p со сжатием до 5 Мбит/с (≈2,3 ГБ в час) или 720p с 3 Мбит/с (≈1,4 ГБ в час). Ролики по 30 секунд: если телефон отберут, пропасть может максимум полминуты.
- Загрузка идёт в фоне: если нет интернета, ролики ждут в очереди и загружаются позже. С телефона файл удаляется только после успешной загрузки.
- Можно включить загрузку только по Wi‑Fi.
- Папку на Диске можно выбрать или создать прямо в приложении (кнопка с папкой). В списке видны только папки, созданные в DriveCam: приложение не имеет доступа к остальному Диску. Если выбранную папку удалить, ролики пойдут в папку DriveCam.
- Интерфейс на английском и иврите (справа налево), переключатель EN / עב вверху.
- Запись идёт, пока приложение открыто: экран не гаснет. Если свернуть приложение, запись остановится, а последний ролик всё равно загрузится.
- Требуется Android 8.0 или новее.

## Ссылки

- Сайт: https://alexli18.github.io/drivecam-android/
- Политика конфиденциальности: https://alexli18.github.io/drivecam-android/privacy.html
- Google Cloud: проект «My First Project» (`rosy-hangout-456909-g2`), приложение опубликовано (In production).

## Сборка

GitHub Actions собирает APK при каждом push в `main`. Готовый файл появляется в **Releases → latest → DriveCam.apk**.

## Настройка Google Cloud (один раз, бесплатно)

Без этой настройки Google не разрешит вход (ошибка с кодом 10).

1. Откройте https://console.cloud.google.com и создайте проект, например `DriveCam`.
2. **APIs & Services → Library**: найдите **Google Drive API** и нажмите **Enable**.
3. **Google Auth Platform** (или **OAuth consent screen**):
   - **Branding**: название приложения DriveCam и ваш email.
   - **Audience**: тип **External**. Пока приложение в режиме **Testing**, в **Test users** нужно добавить email каждого, кто будет входить (до 100 человек).
   - **Data access**: добавьте scope `https://www.googleapis.com/auth/drive.file`.
4. **Clients → Create client → Android**:
   - Package name: `com.rut.drivecam`
   - SHA-1: `9D:5F:F0:74:34:2F:D9:28:C3:E7:5C:5A:20:61:3B:8A:D1:47:BC:8A`

Client ID и секреты в код вставлять не нужно: для Android Google находит приложение по имени пакета и SHA-1.

### Открыть приложение для всех

Чтобы не добавлять каждого вручную, в разделе **Audience** нажмите **Publish app**. Scope `drive.file` не считается чувствительным, поэтому Google проверяет только название и логотип, без долгого аудита безопасности.

## Отчёты о проблемах

Кнопка **?** → **Report a problem** в приложении отправляет описание, данные устройства и журнал на скрипт Google Apps Script (`relay/Code.gs`, аккаунт alexligay1807), который создаёт issue в этом репозитории. Токен GitHub (fine-grained, только Issues для drivecam-android, до 17.12.2027) хранится в свойствах скрипта `GITHUB_TOKEN`, в приложении его нет. Лимит: 30 отчётов в час.

## Файлы

- `MainActivity.kt` — экран, камера, нарезка на ролики по 30 секунд.
- `GoogleAuth.kt` — вход и выход через Google.
- `DriveApi.kt` — создание папки на Диске и загрузка файла.
- `UploadWorker.kt` — очередь загрузок с повторными попытками.
