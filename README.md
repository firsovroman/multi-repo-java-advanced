# multi-repo-java-advanced

Payment Platform — модуль 1: individuals-api.

Внешний входной слой платформы: регистрация, вход, обновление токена и получение текущего пользователя.
`individuals-api` оркестрирует **person-service** (доменный пользователь, `user_uid`) и **Keycloak**
(учётная запись и токены) и сам доменных данных не хранит. Контекст и договорённости — в [CONTEXT.md](CONTEXT.md).

## Структура монорепозитория

Каждый сервисный модуль является независимой Gradle-сборкой. Модули зависят друг от друга только через
опубликованные артефакты (`com.paymentplatform:person-service-client`). Правила работы с репозиторием — в [AGENTS.md](AGENTS.md).

| Путь | Назначение |
|---|---|
| `gradle/libs.versions.toml` | общий каталог версий, подключается каждым модулем |
| `person-service/openapi/person-service.yaml` | пять операций `/api/v1/users` и deprecated-операции совместимости |
| `person-service/src/main/resources/db/migration` | миграции Flyway для модуля 2 |
| `person-client/` | синхронный HTTP Service Client (`@HttpExchange`, RestClient) и DTO; артефакт `person-service-client` |
| `individuals-api/` | Spring MVC-оркестратор; контракт — `individuals-api/openapi/individuals-api.yaml` |
| `individuals-api/src/main/resources/realm/realm-export.json` | realm Keycloak `payment-platform` |
| `infra/alloy`, `infra/prometheus`, `infra/loki`, `infra/tempo` | сбор и хранение телеметрии |
| `infra/grafana` | provisioning источников данных и дашборды |
| `infra/wiremock` | заглушка всех пяти операций person-service |
| `postman/`, `insomnia/` | ручные проверки сценариев |
| `docker-compose.yml`, `Makefile` | локальный стенд и команды управления им |
| `scripts/healthcheck.sh` | проверка стенда (`make health`) |
| `.env.example` | имена обязательных переменных без значений |

## Требования

- Docker Engine + Docker Compose v2 (на Windows — Docker Desktop с WSL2);
- JDK 17+ для запуска Gradle (JDK 25 скачивается через toolchain + foojay);
- GNU Make и bash. На Windows — Git Bash или WSL, `make` ставится отдельно, например
  `winget install ezwinports.make`;
- свободные порты: 3000, 8080, 8081, 8082, 8091, 9090. PostgreSQL, Loki, Tempo и Alloy доступны
  только внутри Docker-сети.

## Быстрый старт

```bash
cp .env.example .env  # затем заполнить все значения локально; .env не коммитится
make nexus            # запустить хранилище артефактов и дождаться готовности
make publish-client   # отдельно опубликовать person-service-client:5.0.2 в maven-releases
make up               # собрать образ, поднять весь стенд и проверить его (make health)
make help             # все команды
```

Makefile читает локальный `.env`; те же переменные можно передать через окружение. Значения паролей
в Compose и Makefile не заданы. Публикация использует `NEXUS_URL`, `NEXUS_USERNAME` и `NEXUS_PASSWORD`.
При повторном запуске стенда публиковать неизменённую версию снова не нужно.

`make up` вызывает `docker compose up -d --build`. Dockerfile individuals-api двухстадийный: на JDK собирается
только `bootJar`, а зафиксированная версия person-service-client скачивается из Nexus. Итоговый образ на JRE содержит только jar.
Перед первой сборкой и после повышения версии клиента нужно выполнить `make publish-client`.

| Команда | Что поднимает |
|---|---|
| `make up` | весь стенд, включая Nexus |
| `make nexus` / `make publish-client` | Nexus / отдельная публикация текущей версии person-service-client |
| `make build` | образ individuals-api с зависимостью из Nexus |
| `make individuals` | individuals-api + Keycloak (с БД) + заглушка person-service + наблюдаемость |
| `make keycloak` | Keycloak с БД + наблюдаемость |
| `make person` | БД person-service, миграции, заглушка person-service + наблюдаемость |
| `make observability` | Alloy, Prometheus, Loki, Tempo, Grafana |
| `make ps` / `make logs s=<сервис>` / `make restart s=<сервис>` | состояние, журнал, перезапуск |
| `make down` / `make clean` | остановить стенд / то же с удалением томов и образа |

| Сервис | Адрес | Доступ |
|---|---|---|
| individuals-api | http://localhost:8081 | — |
| Nexus | http://localhost:8091 | учётные данные из `.env` |
| Keycloak | http://localhost:8080 | учётные данные из `.env`, realm `payment-platform` |
| person-service (заглушка WireMock) | http://localhost:8082 | `taken@example.com` всегда даёт 409 |
| Grafana | http://localhost:3000 | учётные данные из `.env`, папка *Payment Platform* |
| Prometheus | http://localhost:9090 | метрики (PromQL) |
| Alloy, Loki, Tempo | только Docker-сеть | телеметрия доступна через Grafana |

Сервис `person-migrations` при старте применяет миграции person-service к `person-postgres` и завершается.

## Проверка, что всё поднялось

```bash
make health    # = bash scripts/healthcheck.sh; ждёт готовности до 180 с (HEALTH_TIMEOUT)
```

Скрипт опрашивает каждый сервис и печатает таблицу. Код возврата 0 означает, что всё запущенное готово.
Сервисы, которые не запускались (например, после `make person`), помечаются `SKIP`.

| Сервис | Признак готовности |
|---|---|
| Nexus | `GET http://localhost:8091/service/rest/v1/status` → 200 |
| individuals-api | `GET http://localhost:8081/actuator/health/readiness` → `{"status":"UP"}` |
| Keycloak | `GET http://localhost:8080/realms/payment-platform/.well-known/openid-configuration` → 200 |
| keycloak-postgres, person-postgres | `pg_isready` внутри контейнера |
| person-migrations | контейнер завершился с кодом 0 |
| person-service-stub | `GET http://localhost:8082/__admin/health` → `healthy` |
| Alloy | `GET http://alloy:12345/-/ready` из контейнера Prometheus |
| Prometheus | `GET http://localhost:9090/-/ready` → 200 |
| Loki / Tempo | `GET http://loki:3100/ready` / `http://tempo:3200/ready` из Docker-сети |
| Grafana | `GET http://localhost:3000/api/health` → `"database": "ok"` |

Поступление телеметрии проверяется так:
- метрики: в Prometheus запрос `up` возвращает 1 для `individuals-api`, `keycloak` и двух `postgres`;
- журналы: в Grafana → Explore → Loki запрос `{service="individuals-api"}`;
- трассы: `traceId` из журнала или из `Problem` ищется в Grafana → Explore → Tempo.

## Конфигурация individuals-api

Всё, что зависит от окружения, задаётся переменными окружения, поэтому для смены адреса или секрета образ
пересобирать не нужно. Значения по умолчанию в `application.yml` рассчитаны на запуск из IDE рядом с поднятым
стендом, а для контейнера переменные задаёт `docker-compose.yml`.

| Переменная | По умолчанию | Назначение |
|---|---|---|
| `SERVER_PORT` | `8081` | порт HTTP |
| `PERSON_SERVICE_URL` | `http://localhost:8082` | адрес person-service |
| `KEYCLOAK_URL` | `http://localhost:8080` | адрес Keycloak для вызовов из сервиса (backchannel) |
| `KEYCLOAK_ISSUER_URI` | `http://localhost:8080/realms/payment-platform` | ожидаемый `iss` в токенах |
| `KEYCLOAK_REALM` | `payment-platform` | realm |
| `KEYCLOAK_CLIENT_ID` / `KEYCLOAK_CLIENT_SECRET` | `individuals-api` / `individuals-api-secret` | confidential client |
| `HTTP_CLIENT_CONNECT_TIMEOUT` / `HTTP_CLIENT_READ_TIMEOUT` | `2s` / `5s` | таймауты исходящих HTTP-вызовов |
| `OTLP_TRACES_ENDPOINT` | `http://localhost:4318/v1/traces` | куда отправлять трассы (Alloy) |
| `TRACING_SAMPLING_PROBABILITY` | `0.1` | доля трассируемых запросов; на стенде `1.0` |

Трассировка каждого запроса (`1.0`) нужна только учебному стенду: в эксплуатации трассы собираются по выборке,
иначе хранилище трасс быстро переполняется. Обязательные секреты стенда перечислены в `.env.example` без значений
и задаются через локальный `.env` или переменные окружения.

Токен сервисной учётной записи Keycloak (client_credentials) хранится в `TokenContextHolder`, пока не истечёт
срок его жизни минус 30 с, и используется для Admin REST API и вызовов person-service. Пользовательский токен
в person-service не передаётся. До истечения срока token endpoint повторно не вызывается.

## Примеры вызовов

```bash
# Регистрация -> 201
curl -X POST http://localhost:8081/api/v1/auth/registration \
  -H "Content-Type: application/json" \
  -d '{"email":"user@example.com","password":"Str@ngPass!","confirmPassword":"Str@ngPass!","firstName":"Ivan","lastName":"Ivanov"}'
# {"userUid":"3d6f3532-...","accessToken":"<jwt>","refreshToken":"<jwt>","expiresIn":300,"tokenType":"Bearer"}

# Вход -> 200
curl -X POST http://localhost:8081/api/v1/auth/login \
  -H "Content-Type: application/json" \
  -d '{"email":"user@example.com","password":"Str@ngPass!"}'

# Обновление токена -> 200
curl -X POST http://localhost:8081/api/v1/auth/refresh-token \
  -H "Content-Type: application/json" \
  -d '{"refreshToken":"<jwt>"}'

# Текущий пользователь -> 200
curl http://localhost:8081/api/v1/auth/me -H "Authorization: Bearer <jwt>"
# {"userUid":"3d6f3532-...","email":"user@example.com",
#  "firstName":"Ivan","lastName":"Ivanov","roles":["USER"],"emailVerified":false}
```

Ошибки возвращаются в формате RFC 9457 `Problem` с типом содержимого `application/problem+json`;
код бизнес-ошибки — в расширении `code`:

```json
{"type":"https://payment-platform.example/problems/email-already-exists","title":"Conflict",
 "instance":"/api/v1/auth/registration","status":409,"code":"EMAIL_ALREADY_EXISTS",
 "detail":"Пользователь с таким email уже существует",
 "traceId":"803b448a0489f84084905d3093480352","details":[]}
```

| Ситуация | HTTP | `code` |
|---|---|---|
| невалидный запрос | 400 | `VALIDATION_FAILED` |
| пароль и подтверждение не совпадают | 400 | `PASSWORDS_DO_NOT_MATCH` |
| неверный email или пароль | 401 | `INVALID_CREDENTIALS` |
| refresh token недействителен | 401 | `INVALID_REFRESH_TOKEN` |
| нет или неверный Bearer token | 401 | `UNAUTHORIZED` |
| email уже существует (person-service) | 409 | `EMAIL_ALREADY_EXISTS` |
| person создан, учётная запись Keycloak не создана | 500 | `REGISTRATION_INCONSISTENT` (+ `userUid` в `details`) |
| внешний сервис вернул неожиданную ошибку | 502 | `EXTERNAL_SERVICE_ERROR` |
| учётная запись создана, но токены не получены | 503 | `KEYCLOAK_UNAVAILABLE` |
| person-service недоступен | 503 | `PERSON_SERVICE_UNAVAILABLE` |
| Keycloak недоступен | 503 | `KEYCLOAK_UNAVAILABLE` |

Проверить частичный сбой без отключения выдачи сервисного токена: вручную создать в realm Keycloak пользователя
с новым email, затем отправить регистрацию individuals-api с тем же email. WireMock успешно создаст доменного
пользователя, сервисный токен будет получен, а `POST /admin/realms/.../users` вернёт 409. Ответ —
`500 REGISTRATION_INCONSISTENT`; в журнале — ERROR с `"event":"REGISTRATION_INCONSISTENT"` и `user_uid`.

При остановке Keycloak результат зависит от кэша сервисного токена:
- если после успешной регистрации остановить Keycloak и сразу отправить регистрацию с другим email, пока кэшированный
  токен действителен, запрос дойдёт до person-service. Доменный пользователь будет создан, последующее создание
  учётной записи Keycloak завершится ошибкой, а ответом будет `500 REGISTRATION_INCONSISTENT` с ERROR в журнале;
- чтобы получить `503 KEYCLOAK_UNAVAILABLE` до вызова person-service, перезапустить individuals-api при работающем
  Keycloak (это очистит хранящийся в памяти `TokenContextHolder`), затем остановить Keycloak и отправить регистрацию.
  Перед вызовом person-service перехватчик запросит сервисный токен, не сможет его получить и не отправит запрос
  в person-service. Тот же результат будет при истёкшем кэше: токен считается действительным строго до момента
  «время получения + `expires_in` − 30 с»; начиная с этого момента запрашивается новый токен.

## Тесты

Для интеграционных тестов нужен запущенный Docker (Testcontainers поднимает Keycloak и PostgreSQL). Перед сборкой
individuals-api текущая версия `person-service-client` должна быть опубликована через `make publish-client`.

```bash
cd person-service && ./gradlew check         # openApiValidate + IT-DB-001 (Flyway на PostgreSQL)
cd person-client  && ./gradlew openApiValidate build
cd individuals-api && ./gradlew check        # openApiValidate + unit + integration + покрытие ≥ 80 %
# или все модульные проверки одной командой из корня:
./gradlew check
make test  # то же самое через Make
```

Отчёт о покрытии: `individuals-api/build/reports/jacoco/test/html/index.html`. Порог 80 % по строкам проверяется
для пакетов `service`, `gateway`, `keycloak`.

| Код | Тест |
|---|---|
| UT-REG-001…005, UT-LOG-001/002, UT-REF-001, UT-ME-001 | `unit/AuthServiceTest`, HTTP-уровень — `unit/AuthControllerTest` |
| границы email и пароля, отказ до внешних вызовов | `unit/AuthControllerTest` |
| перевод ошибок внешних систем | `unit/PersonGatewayTest`, `unit/KeycloakGatewayTest` |
| хранение административного токена Keycloak | `unit/KeycloakAdminTokenProviderTest` |
| IT-KC-001…003, валидный и недействительный refresh, /me и 404 person-service | `integration/KeycloakRegistrationIT` |
| задержка и 500 person-service | `integration/KeycloakRegistrationIT` |
| IT-OBS-001…003, точное значение `auth_registration_total{result="success"}` | `integration/ObservabilityIT` |
| IT-DB-001 | `person-service: FlywayMigrationIT` |

## Наблюдаемость

Три столпа: метрики, журналы, трассы. У каждого своё хранилище, а единая точка сбора — **Grafana Alloy**
(`infra/alloy/config.alloy`). Сервисы не знают, где хранится телеметрия: при замене Tempo, Loki или Prometheus
на другое хранилище меняется только конфигурация Alloy.

```
individuals-api ──OTLP──────────────────► Alloy ──OTLP gRPC─────► Tempo       (TraceQL)
individuals-api, Keycloak ◄──scrape────── Alloy ──remote_write──► Prometheus  (PromQL)
PostgreSQL ×2 ◄──postgres_exporter─────── Alloy
stdout всех контейнеров ──docker.sock───► Alloy ──push──────────► Loki        (LogQL)
                                              Grafana ◄── Prometheus, Loki, Tempo
```

- **Метрики**. Alloy сам опрашивает `/actuator/prometheus` individuals-api, `keycloak:9000/metrics` и обе базы
  через встроенный postgres_exporter, а затем пушит метрики в Prometheus (`--web.enable-remote-write-receiver`).
  Поэтому при добавлении сервиса конфигурацию Prometheus менять не нужно. Прикладные метрики: `auth_registration_total`,
  `auth_login_total` и `auth_refresh_total` с меткой `result` (`success`, `rejected`, `failed`), а также
  `auth_registration_inconsistent_total`; таймеры `external_keycloak_requests_seconds` и `external_person_service_requests_seconds`
  (теги `operation`, `outcome`).
- **Журналы**. Сервисы пишут в stdout, Alloy читает журналы контейнеров стенда через `docker.sock` и отправляет их
  в Loki с метками `service` и `container`. Журнал individuals-api — JSON (ECS, встроенное structured logging
  Spring Boot). Alloy выносит из него метку `level` и structured metadata `trace_id`. В записях есть `service.name`,
  `traceId`, `spanId`, `http.path`, `http.method`, `http.status`, `errorCode` и `userUid`, если он уже известен.
- **Трассы**. individuals-api отправляет OTLP HTTP в Alloy (`http://alloy:4318/v1/traces`), Alloy пересылает их в Tempo.
  Trace context передаётся в person-service и Keycloak (заголовок `traceparent`).
- **Связи в Grafana**. Из записи журнала в Loki есть ссылка «Открыть трассу», а из спана в Tempo — переход
  к журналам этой трассы.

Дашборды (Grafana → папка *Payment Platform*), у каждого компонента стенда — свой:

| Дашборд | Что показывает |
|---|---|
| individuals-api | регистрации, входы, refresh, коды ответов, p95 своих и внешних вызовов |
| Keycloak | запросы и их длительность, события пользователей (вход, регистрация, ошибки), JVM, пул соединений с БД |
| PostgreSQL | доступность, соединения, транзакции, cache hit ratio, размер баз — для `keycloak-postgres` и `person-postgres` |
| Журналы | поток журналов по сервисам, количество записей по уровням, ошибки individuals-api |

## Nexus

Nexus 3.97.2 входит в общий Compose и хранит данные в томе `nexus-data`. При запуске `make nexus` скрипт
`scripts/nexus-onboarding.sh` принимает EULA Community Edition через REST API: без этого Nexus блокирует загрузку
и скачивание компонентов. Клиент публикуется отдельно от сборки приложения, а individuals-api всегда разрешает
`com.paymentplatform:person-service-client` через Nexus, без `mavenLocal()`.

```bash
# 1. Запуск хранилища
make nexus

# 2. Публикация версии из gradle/libs.versions.toml с учётными данными из .env
make publish-client
# Эквивалент с явными параметрами:
# cd person-client && NEXUS_URL=http://localhost:8091/repository/maven-releases/ \
#   NEXUS_USERNAME="$NEXUS_USERNAME" NEXUS_PASSWORD="$NEXUS_PASSWORD" ./gradlew publish

# 3. Сборка приложения и запуск стенда
make build
make up
```

Для Docker BuildKit Compose задаёт `NEXUS_BUILD_URL=http://host.docker.internal:8091/repository/maven-releases/`
и пробрасывает `host.docker.internal` через `host-gateway`. Этот адрес отличается от хостового `NEXUS_URL`, потому что
`localhost` внутри build-контейнера указывал бы на сам контейнер. Учётные данные передаются из `.env` через build args.

Проверить опубликованную версию можно в Nexus → Browse → `maven-releases` или непосредственно по пути
`repository/maven-releases/com/paymentplatform/person-service-client/5.0.2/`. В `maven-releases` повторная публикация той же
версии запрещена: после изменения контракта или кода клиента поднимите версию клиента в `gradle/libs.versions.toml`,
затем снова выполните `make publish-client` перед сборкой individuals-api.

## Разбор черновика OpenAPI (п. 12)

Проверка выявила и исправила следующие расхождения с актуальным заданием:

| Черновик | Исправление |
|---|---|
| Три операции `/api/v1/persons`, без PATCH и DELETE | Пять операций `/api/v1/users`: POST `/api/v1/users`, GET по id и email, PATCH, DELETE |
| Создание возвращало только `userId` | `201` возвращает полный `UserResponse` с доменным `id`, `AddressResponse` и `IndividualResponse` |
| Запросы создания и изменения имели прежние имена | Добавлены `CreateUserRequest` и `UpdateUserRequest` |
| В ответах individuals-api использовался `userId` | Везде используется `userUid`; Keycloak `sub` наружу не возвращается |
| Email допускал 255 символов | Ограничение 254 в обоих контрактах и тестах границ |
| LoginRequest принимал пароль длиной от одного символа | Границы 8–128; длины 7 и 129 отклоняются до Keycloak |
| 404 person-service содержал `NOT_FOUND` | Код `USER_NOT_FOUND`, тело `application/problem+json` по схеме `Problem` |
| Описание 503 смешивало этапы регистрации | Разделены сбой сервисного токена до person-service и сбой пользовательских токенов после создания учётной записи |
| Клиент генерировался реактивным | Синхронный `UsersApi` через RestClient; прежние `/persons` оставлены deprecated для совместимости |

Обе спецификации проходят `openApiValidate`. Для изменений клиента предназначена отдельная версия `person-service-client:5.0.2`; перед сборкой individuals-api её нужно опубликовать через `make publish-client`.

## Использование ИИ

В модуле 1 использовался Kimi Code CLI: разбор замечаний ревью, обновление OpenAPI и генератора, переход на
Spring MVC/RestClient, синхронизация WireMock, тестов и документации. После генерации вручную проверялись сигнатуры
`UsersApi` и `AuthApi`; по результатам тестов исправлены HTTP/2-настройка WireMock и MVC-конфигурация тестов.
