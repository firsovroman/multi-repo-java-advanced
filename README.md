# multi-repo-java-advanced

Payment Platform — модуль 1: individuals-api.

Внешний входной слой платформы: регистрация, вход, обновление токена и получение текущего пользователя.
`individuals-api` оркестрирует **person-service** (доменный пользователь, `user_uid`) и **Keycloak**
(учётная запись и токены) и сам доменных данных не хранит. Контекст и договорённости — в [CONTEXT.md](CONTEXT.md).

## Структура монорепозитория

Корень — не Gradle-проект. У каждого модуля свой Gradle Wrapper; модули зависят друг от друга
только через опубликованные артефакты (`com.paymentplatform:person-client`).

| Путь | Назначение |
|---|---|
| `gradle/libs.versions.toml` | общий каталог версий, подключается каждым модулем |
| `person-service/openapi/person-service.yaml` | финальный контракт сервиса пользователей |
| `person-service/src/main/resources/db/migration` | миграции Flyway для модуля 2 |
| `person-client/` | HTTP Service Client (`@HttpExchange`) и DTO, сгенерированные из `person-service.yaml` |
| `individuals-api/` | оркестратор аутентификации; контракт — `individuals-api/openapi/individuals-api.yaml` |
| `individuals-api/src/main/resources/realm/realm-export.json` | realm Keycloak `payment-platform` |
| `infra/alloy`, `infra/prometheus`, `infra/loki`, `infra/tempo` | сбор и хранение телеметрии (см. «Наблюдаемость») |
| `infra/grafana` | provisioning источников данных и дашборды |
| `infra/wiremock` | заглушка person-service: mapping-и в `mappings/*.json` |
| `postman/individuals-api.postman_collection.json` | ручная проверка сценариев |
| `insomnia/individuals-api.insomnia.yaml` | то же для Insomnia (Import → файл) |
| `insomnia/person-service.insomnia.yaml` | проверка контракта person-service в Insomnia (на стенде — заглушка WireMock, порт 8082) |
| `docker-compose.yml`, `Makefile` | локальный стенд и команды управления им |
| `scripts/healthcheck.sh` | проверка, что стенд поднялся (`make health`) |

## Требования

- Docker Engine + Docker Compose v2 (на Windows — Docker Desktop с WSL2);
- JDK 17+ для запуска Gradle при отдельной публикации person-client, сборке и тестах вне Docker
  (JDK 25 Gradle скачает сам: toolchain + foojay);
- GNU Make и bash. На Windows — Git Bash или WSL, а `make` ставится отдельно, например
  `winget install ezwinports.make`. Без make подойдут команды `docker compose` из Makefile;
- свободные порты: 3000, 3100, 3200, 4317, 4318, 5433, 5434, 8080, 8081, 8082, 8091, 9090, 12345.

## Быстрый старт

```bash
make nexus           # запустить хранилище артефактов и дождаться готовности
make publish-client  # отдельно опубликовать person-client:4.0.0 в maven-releases
make up              # собрать образ, поднять весь стенд и проверить его (make health)
make help            # все команды
```

По умолчанию публикация выполняется в `http://localhost:8091/repository/maven-releases/` с фиксированными для учебного
стенда учётными данными `admin / admin`; они заданы прямо в Makefile и Compose. `make publish-client` запускает Nexus,
если он ещё не запущен. При повторном запуске стенда публиковать неизменённую версию снова не нужно.

`make up` вызывает `docker compose up -d --build`. Dockerfile individuals-api двухстадийный: на JDK собирается
только `bootJar`, а зафиксированная версия person-client скачивается из Nexus. Итоговый образ на JRE содержит только jar.
Перед первой сборкой и после повышения версии клиента нужно выполнить `make publish-client`.

| Команда | Что поднимает |
|---|---|
| `make up` | весь стенд, включая Nexus |
| `make nexus` / `make publish-client` | Nexus / отдельная публикация текущей версии person-client |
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
| Nexus | http://localhost:8091 | admin / admin |
| Keycloak | http://localhost:8080 | admin / admin, realm `payment-platform` |
| person-service (заглушка WireMock) | http://localhost:8082 | `taken@example.com` всегда даёт 409 |
| Grafana | http://localhost:3000 | admin / admin, папка дашбордов *Payment Platform* |
| Alloy | http://localhost:12345 | граф компонентов сбора телеметрии |
| Prometheus | http://localhost:9090 | метрики (PromQL) |
| Loki | http://localhost:3100 | журналы (LogQL), смотреть через Grafana → Explore → Loki |
| Tempo | http://localhost:3200 | трассы (TraceQL), смотреть через Grafana → Explore → Tempo |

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
| Alloy | `GET http://localhost:12345/-/ready` → 200; на http://localhost:12345 все компоненты зелёные |
| Prometheus | `GET http://localhost:9090/-/ready` → 200 |
| Loki / Tempo | `GET http://localhost:3100/ready` / `http://localhost:3200/ready` → `ready` |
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
иначе хранилище трасс быстро переполняется. Секреты и пароли стенда (`KEYCLOAK_CLIENT_SECRET`, `*_DB_PASSWORD`,
`GRAFANA_ADMIN_PASSWORD` и т. д.) можно переопределить переменными окружения или файлом `.env` рядом с `docker-compose.yml`.

Токен сервисной учётной записи Keycloak (client_credentials) хранится в `TokenContextHolder`, пока не истечёт
срок его жизни минус 30 с, и используется для Admin REST API и вызовов person-service. Пользовательский токен
в person-service не передаётся. До истечения срока token endpoint повторно не вызывается.

## Примеры вызовов

```bash
# Регистрация -> 201
curl -X POST http://localhost:8081/api/v1/auth/registration \
  -H "Content-Type: application/json" \
  -d '{"email":"user@example.com","password":"Str@ngPass!","confirmPassword":"Str@ngPass!","firstName":"Ivan","lastName":"Ivanov"}'
# {"userId":"3d6f3532-...","accessToken":"<jwt>","refreshToken":"<jwt>","expiresIn":300,"tokenType":"Bearer"}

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
# {"userId":"3d6f3532-...","email":"user@example.com",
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
| person создан, учётная запись Keycloak не создана | 500 | `REGISTRATION_INCONSISTENT` (+ `userId` в `details`) |
| внешний сервис вернул неожиданную ошибку | 502 | `EXTERNAL_SERVICE_ERROR` |
| учётная запись создана, но токены не получены | 503 | `KEYCLOAK_UNAVAILABLE` |
| person-service недоступен | 503 | `PERSON_SERVICE_UNAVAILABLE` |
| Keycloak недоступен | 503 | `KEYCLOAK_UNAVAILABLE` |

Проверить частичный сбой: `docker compose stop keycloak`, выполнить регистрацию, затем `docker compose start keycloak`.
В журнале появится ERROR-запись с `"event":"INCONSISTENT_REGISTRATION"` и `userUid`.

## Тесты

Для интеграционных тестов нужен запущенный Docker (Testcontainers поднимает Keycloak и PostgreSQL). Перед сборкой
person-client и individuals-api текущая версия клиента должна быть опубликована через `make publish-client`.

```bash
cd person-service && ./gradlew check    # openApiValidate + IT-DB-001 (Flyway на PostgreSQL)
cd person-client  && ./gradlew openApiValidate build
cd individuals-api && ./gradlew check   # openApiValidate + unit + integration + покрытие ≥ 80 %
```

Отчёт о покрытии: `individuals-api/build/reports/jacoco/test/html/index.html`. Порог 80 % по строкам проверяется
для пакетов `service`, `gateway`, `keycloak`.

| Код | Тест |
|---|---|
| UT-REG-001…004, UT-LOG-001/002, UT-REF-001, UT-ME-001 | `unit/AuthServiceTest`, HTTP-уровень — `unit/AuthControllerTest` |
| перевод ошибок внешних систем | `unit/PersonGatewayTest`, `unit/KeycloakGatewayTest` |
| хранение административного токена Keycloak | `unit/KeycloakAdminTokenProviderTest` |
| IT-KC-001…003, refresh, /me | `integration/KeycloakRegistrationIT` |
| IT-OBS-001…003 | `integration/ObservabilityIT` |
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
`com.paymentplatform:person-client` через Nexus, без `mavenLocal()`.

```bash
# 1. Запуск хранилища
make nexus

# 2. Публикация конкретной версии из gradle/libs.versions.toml с admin/admin
make publish-client
# Эквивалент с явными параметрами:
# cd person-client && NEXUS_URL=http://localhost:8091/repository/maven-releases/ \
#   NEXUS_USERNAME=admin NEXUS_PASSWORD=admin ./gradlew publish

# 3. Сборка приложения и запуск стенда
make build
make up
```

Для Docker BuildKit Compose задаёт `NEXUS_BUILD_URL=http://host.docker.internal:8091/repository/maven-releases/`
и пробрасывает `host.docker.internal` через `host-gateway`. Этот адрес отличается от хостового `NEXUS_URL`, потому что
`localhost` внутри build-контейнера указывал бы на сам контейнер. Логин и пароль `admin / admin` переданы в Compose
и Dockerfile непосредственно; такая конфигурация предназначена только для локального учебного стенда.

Проверить опубликованную версию можно в Nexus → Browse → `maven-releases` или непосредственно по пути
`repository/maven-releases/com/paymentplatform/person-client/4.0.0/`. В `maven-releases` повторная публикация той же
версии запрещена: после изменения контракта или кода клиента поднимите `person-client` в `gradle/libs.versions.toml`,
затем снова выполните `make publish-client` перед сборкой individuals-api.
