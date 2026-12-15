# AI Code Screening

Сервис готовит материалы для технического интервью по снимку GitHub-репозитория.
Android-клиент обращается к Ktor API. PostgreSQL хранит сессии, очередь и результаты анализа.

## Запуск через Docker Compose

Скопируйте `.env.example` в `.env` рядом с этим README. Задайте в `.env` собственный `DB_PASSWORD`. Запустите из папки проекта:

```sh
docker compose --env-file .env -f infra/compose.yaml up -d --build
curl --fail --retry 8 --retry-all-errors --retry-delay 2 http://127.0.0.1:8080/health
```

Сервер запускается после готовности PostgreSQL и применяет миграции Flyway. После запуска `/health` отвечает `OK`. Для базового анализа публичного репозитория ключ AI не требуется. Если порт 8080 занят, задайте другой `BACKEND_PORT` в `.env`.

Остановка сервера и PostgreSQL с сохранением данных:

```sh
docker compose --env-file .env -f infra/compose.yaml down
```

APK находится в [Releases основного проекта](https://github.com/Royal17x/candidate-screening/releases/latest).

## Запуск backend из исходников

Понадобятся JDK 21 и Docker Compose. В PowerShell из папки проекта:

```powershell
if (!(Test-Path .env)) { Copy-Item .env.example .env }
# В .env задай собственный DB_PASSWORD.
docker compose --env-file .env -f infra/compose.yaml up -d --wait postgres
$cfg = (docker compose --env-file .env -f infra/compose.yaml config --format json | Out-String | ConvertFrom-Json).services.postgres
$env:DB_USER = $cfg.environment.POSTGRES_USER
$env:DB_PASSWORD = $cfg.environment.POSTGRES_PASSWORD
$env:DB_URL = 'jdbc:postgresql://127.0.0.1:{0}/{1}' -f $cfg.ports[0].published, $cfg.environment.POSTGRES_DB
.\gradlew.bat :backend:server:run --console=plain
```

Для macOS или Linux запусти тот же Compose и передай в окружение Ktor
`DB_USER`, `DB_PASSWORD` из `.env` и `DB_URL=jdbc:postgresql://127.0.0.1:15432/screening`.
Команда запуска — `./gradlew :backend:server:run`. Flyway применяет миграции при старте.
Второй экземпляр сервера поднимет дополнительные фоновые обработчики, поэтому текущая
конфигурация рассчитана на один экземпляр backend. Проверка — `GET http://127.0.0.1:8080/health`.

Для тестов запусти Docker Desktop либо Docker Engine и выполни
`.\gradlew.bat build --console=plain` на Windows или `./gradlew build` на Linux.
Интеграционные тесты поднимают собственную базу через Testcontainers.

## API и пробный анализ

Маршруты, JSON и коды ошибок описаны в [OpenAPI](docs/openapi.yaml).
Сначала создай сессию через `POST /v1/sessions`. Сохрани `sessionToken`, передавай его
в `Authorization: Bearer …`. Для каждого нового анализа создай UUID в заголовке
`Idempotency-Key`. При сетевом повторе сохрани тот же UUID и тело.

```powershell
$base = 'http://127.0.0.1:8080'
$session = Invoke-RestMethod -Method Post -Uri "$base/v1/sessions"
$headers = @{ Authorization = "Bearer $($session.sessionToken)"; 'Idempotency-Key' = [guid]::NewGuid().ToString() }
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
$analysis = Invoke-RestMethod -Method Post -Uri "$base/v1/analyses" -Headers $headers -ContentType 'application/json' -Body $body
Invoke-RestMethod -Uri "$base$($analysis.statusUrl)" -Headers $headers
# После COMPLETED или PARTIAL:
Invoke-RestMethod -Uri "$base$($analysis.statusUrl)/report" -Headers $headers
```

Для Android Emulator адрес на машине разработчика — `http://10.0.2.2:8080`.
На устройстве используй доступный ему HTTPS-адрес. В текущем сервере отладочный
адрес задаётся через `SERVER_HOST` и `SERVER_PORT`.

Если HTTPS-прокси работает на том же сервере, оставь `SERVER_HOST=127.0.0.1`.
Для раздельных лимитов по IP включи `SERVER_TRUST_LOCAL_PROXY=true` и настрой
прокси так, чтобы он заменял заголовок `X-Real-IP` адресом своего клиента.

## Приватные репозитории и AI

- Установи GitHub App с разрешениями **Contents: Read-only** и **Metadata: Read-only**
  для нужных репозиториев и зарегистрируй callback `/v1/github/callback`.
  Передай Ktor `GITHUB_APP_CLIENT_ID`, `GITHUB_APP_CLIENT_SECRET`,
  `GITHUB_APP_CALLBACK_URL` и `GITHUB_TOKEN_KEY` (32 случайных байта в Base64).
  Приложение получает только ID подключения и адрес авторизации. Серверный токен
  хранится зашифрованным. По истечении токена требуется повторное подключение.
  Отзыв подключения закрывает доступ к сохранённым приватным результатам.
- Для GigaChat передай серверу `GIGACHAT_AUTH_KEY` из Сбер Studio.
  По умолчанию используются `GIGACHAT_API_PERS` и `GigaChat-2-Pro`.
  Их можно переопределить через `GIGACHAT_SCOPE` и `GIGACHAT_MODEL`.
  Если JVM не доверяет сертификатам провайдера, укажи путь к официальному PEM-файлу УЦ
  в `GIGACHAT_CA_CERT`. Проверка TLS остаётся включённой.

### Личные ключи и аккаунты

Базовый анализ доступен с гостевой сессией. Аккаунт хранит профиль и до 50 синхронизированных отчётов. Удаление аккаунта отзывает его сессии и удаляет связанные серверные данные. Для восстановления пароля пользователь сохраняет одноразовый код, показанный при регистрации.

Чтобы сервер принимал личные ключи GigaChat, задай `ACCOUNT_SECRET_KEY` — случайные 32 байта в Base64. Храни этот ключ в секретах сервера и сохраняй между перезапусками. Android передаёт ключ GigaChat по HTTPS, сервер проверяет тариф и хранит пользовательский ключ зашифрованным. Для проверки режима с личными ключами можно оставить `GIGACHAT_AUTH_KEY` пустым.

Для личных ключей также действует `GIGACHAT_CA_CERT`. Если цепочка GigaChat не входит в хранилище Java, укажи путь к [корневому сертификату Минцифры](https://developers.sber.ru/docs/ru/gigachat/certificates) при запуске сервера.

В кабинете общий расход считается по статистике генераций GigaChat и сохраняется при замене ключа. Значение для прогресс-бара по умолчанию — 100 000 токенов. Это настраиваемый ориентир приложения. Остаток пакета запрашивается отдельно и показывается, когда GigaChat возвращает его. Активность по дням считается в UTC после применения миграции V16.

Сервер использует `https://api.giga.chat/v1` — [основной адрес GigaChat](https://developers.sber.ru/docs/ru/gigachat/api/reference/rest/gigachat-api). При тайм-ауте подключения клиент повторяет установку соединения в пределах общего срока запроса.
  В Android открой **Настройки анализа → GigaChat** и нажми **Проверить подключение**.
  Для генерации включи **Дополнять вопросы с ИИ**. Согласие версии `2` разрешает
  передать выбранные фрагменты публичного репозитория, роль и уровень.
  Запрос генерации резервирует 12 000 токенов из `AI_DAILY_TOKEN_BUDGET`
  (по умолчанию 120 000 в сутки). При отказе провайдера сохраняются вопросы по правилам.
- Для OpenAI задай `OPENAI_API_KEY`, `OPENAI_MODEL` с поддержкой структурированных ответов
  и целочисленный `AI_DAILY_TOKEN_BUDGET`. Один вызов резервирует 4096 токенов
  из суточного лимита UTC. При отсутствии настройки или исчерпании бюджета
  собеседование остаётся доступным в статическом виде, а отчёт получает предупреждение.
  Провайдер получает только пронумерованные категории вопросов и уровень, если пользователь
  дал согласие версии `1`. Ключи и пароли передаются только в окружение сервера.
- Терминальные анализы и сохранённые источники хранятся до семи суток.
  Владелец может удалить их раньше через `DELETE /v1/analyses/{id}`.
  Для GitHub OAuth и платных вызовов требуется отдельная проверка в целевом окружении.

Правила статической оценки и ограничения описаны в [рубрике](docs/analysis-rubric.md).
