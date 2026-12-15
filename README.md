<p align="center">
  <img src="docs/media/logo.png" width="96" alt="Логотип AI Code Screening">
</p>
<h1 align="center">AI Code Screening · сервер</h1>
<p align="center">Kotlin · Ktor · PostgreSQL</p>
<p align="center">
  <a href="https://github.com/Royal17x/candidate-screening">Android-приложение</a>
  · <a href="https://github.com/Royal17x/candidate-screening/releases/latest">Скачать APK</a>
  · <a href="docs/openapi.yaml">OpenAPI</a>
</p>

Этот сервер принимает ссылку на GitHub, загружает снимок репозитория и собирает отчёт. В нём видны языки, технологии, структура проекта, важные фрагменты кода и вопросы для интервью. Пока анализ идёт, Android получает статус и процент выполнения. Когда всё готово, приложение запрашивает отчёт.

<p align="center">
  <img src="docs/media/report.png" width="250" alt="Готовый отчёт сервера в Android-приложении">
  <img src="docs/media/questions.png" width="250" alt="Вопросы с указанием файлов и строк кода">
</p>

На скриншотах результат гостевого анализа `android/architecture-samples`. Запись того же сценария есть в [README приложения](https://github.com/Royal17x/candidate-screening#как-это-выглядит).

## Запустить сервер и базу

Установите Docker Desktop или Docker Engine с Compose. Скопируйте `.env.example` в `.env` и задайте свой `DB_PASSWORD`. Из папки репозитория выполните:

```sh
docker compose --env-file .env -f infra/compose.yaml up -d --build
curl --fail --retry 8 --retry-all-errors --retry-delay 2 http://127.0.0.1:8080/health
```

В PowerShell используйте `curl.exe`. При первом запуске Compose собирает сервер, ждёт готовности PostgreSQL, а Flyway создаёт таблицы. Ответ `OK` означает, что сервер принимает запросы. Если порт 8080 занят, укажите другой `BACKEND_PORT` в `.env` и измените порт в проверочной команде.

Остановить контейнеры с сохранением данных можно командой `docker compose --env-file .env -f infra/compose.yaml down`.

## Проверить API

`POST /v1/sessions` создаёт гостевую сессию. Передайте полученный `sessionToken` в заголовке `Authorization: Bearer …`. На каждый новый анализ нужна отдельная строка UUID в `Idempotency-Key`. Если запрос оборвался и вы отправляете его ещё раз, сохраните тот же UUID и тело.

<details>
<summary>Пример анализа в PowerShell</summary>

```powershell
$base = 'http://127.0.0.1:8080'
$session = Invoke-RestMethod -Method Post -Uri "$base/v1/sessions"
$headers = @{
    Authorization = "Bearer $($session.sessionToken)"
    'Idempotency-Key' = [guid]::NewGuid().ToString()
}
$body = @{
    repositoryUrl = 'https://github.com/octocat/Spoon-Knife'
    roleText = 'Frontend Developer'
    roleProfile = 'FRONTEND'
    level = 'MIDDLE'
    accessMode = 'PUBLIC'
    options = @{
        analyzeReadme = $false
        analyzeStructure = $true
        analyzeTechnologies = $true
        analyzeKeyPlaces = $true
        analyzeAiSignals = $false
    }
    aiConsent = @{ granted = $false; noticeVersion = '1' }
} | ConvertTo-Json -Depth 5
$analysis = Invoke-RestMethod -Method Post -Uri "$base/v1/analyses" `
    -Headers $headers -ContentType 'application/json' -Body $body
$statusUrl = "$base$($analysis.statusUrl)"
Invoke-RestMethod -Uri $statusUrl -Headers $headers
# Когда статус станет COMPLETED, получите отчёт.
Invoke-RestMethod -Uri "$statusUrl/report" -Headers $headers
```

</details>

Как сервер ищет важные места и формирует вопросы, описано в [правилах анализа](docs/analysis-rubric.md). Тела запросов, ответы и ошибки есть в [OpenAPI](docs/openapi.yaml).

## Ключи и подключение клиента

Гостевой анализ открытых репозиториев запускается сразу после установки. Для Android-эмулятора адрес локального сервера — `http://10.0.2.2:8080`. Для физического устройства укажите доступный ему HTTPS-адрес. Как поменять адрес, показано в [инструкции Android-клиента](https://github.com/Royal17x/candidate-screening/tree/main/frontend#readme).

<details>
<summary>Аккаунты, GigaChat и GitHub App</summary>

- Аккаунт хранит профиль и до 50 отчётов. Для восстановления пароля пользователь сохраняет код, показанный при регистрации. При удалении аккаунта сервер отзывает сессии и удаляет данные аккаунта.
- Для личных ключей GigaChat задайте `ACCOUNT_SECRET_KEY` — случайные 32 байта в Base64. Храните значение между перезапусками. Ключи пользователей сервер хранит зашифрованными. Если Java требует [корневой сертификат](https://developers.sber.ru/docs/ru/gigachat/certificates), передайте путь к PEM через `GIGACHAT_CA_CERT`.
- Для общего ключа задайте `GIGACHAT_AUTH_KEY`. При необходимости поменяйте тариф и модель через `GIGACHAT_SCOPE` и `GIGACHAT_MODEL`. В Android включите «Дополнять вопросы с ИИ». При сбое GigaChat отчёт сохраняет вопросы, составленные самим сервером.
- Для приватных репозиториев API поддерживает GitHub App с разрешениями **Contents: Read-only** и **Metadata: Read-only**. Задайте callback `/v1/github/callback` и переменные `GITHUB_APP_CLIENT_ID`, `GITHUB_APP_CLIENT_SECRET`, `GITHUB_APP_CALLBACK_URL` и `GITHUB_TOKEN_KEY` (32 случайных байта в Base64).
- Для OpenAI предусмотрены `OPENAI_API_KEY` и `OPENAI_MODEL`. Суточный лимит сервера для генерации задаётся через `AI_DAILY_TOKEN_BUDGET`. Платные вызовы и GitHub App проверяйте отдельно с данными своего окружения.

Передайте эти переменные процессу Ktor. Для контейнера добавьте нужные значения в окружение сервиса `server` через локальный Compose override. При необходимости подключите PEM как файл только для чтения.

</details>

## Для разработки

Запускайте тесты командой `./gradlew check` или `.\gradlew.bat check` на Windows. Для части тестов нужен Docker: Testcontainers запускает отдельный PostgreSQL. Чтобы запустить Ktor из IDE, укажите JDK 21, передайте `DB_URL`, `DB_USER` и `DB_PASSWORD` и выполните `:backend:server:run`. Для базы можно оставить только сервис `postgres` из Compose.

Общие проверки и обновление VPS находятся в [основном репозитории](https://github.com/Royal17x/candidate-screening/actions). Эта копия подходит для локального запуска сервера через Compose.
