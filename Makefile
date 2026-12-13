# Управление локальным стендом поверх docker compose. Список целей: make help
# На Windows: GNU Make из Git Bash/WSL (например, `winget install ezwinports.make` или `choco install make`).

COMPOSE := docker compose

# Группы сервисов. Зависимости (depends_on) compose поднимает сам.
OBSERVABILITY := prometheus loki tempo alloy grafana
KEYCLOAK      := keycloak-postgres keycloak
PERSON        := person-postgres person-migrations person-service-stub
INDIVIDUALS   := $(KEYCLOAK) person-service-stub individuals-api

# Сервис для logs/restart/shell: make logs s=keycloak
s ?= individuals-api

.DEFAULT_GOAL := help
.PHONY: help up down clean ps build observability keycloak person individuals logs restart health test

help: ## Показать список целей
	@grep -E '^[a-z-]+:.*## ' $(MAKEFILE_LIST) | awk 'BEGIN {FS = ":.*## "} {printf "  make %-14s %s\n", $$1, $$2}'

up: ## Поднять весь стенд (с пересборкой individuals-api) и проверить его
	$(COMPOSE) up -d --build
	@$(MAKE) --no-print-directory health

observability: ## Только наблюдаемость: Prometheus, Loki, Tempo, Alloy, Grafana
	$(COMPOSE) up -d $(OBSERVABILITY)

keycloak: ## Keycloak с базой + наблюдаемость
	$(COMPOSE) up -d $(KEYCLOAK) $(OBSERVABILITY)

person: ## База person-service, миграции, заглушка person-service + наблюдаемость
	$(COMPOSE) up -d $(PERSON) $(OBSERVABILITY)

individuals: ## individuals-api с Keycloak и заглушкой person-service + наблюдаемость
	$(COMPOSE) up -d --build $(INDIVIDUALS) $(OBSERVABILITY)

build: ## Пересобрать образ individuals-api (двухстадийный Dockerfile)
	$(COMPOSE) build individuals-api

down: ## Остановить и удалить контейнеры (данные в контейнерах теряются)
	$(COMPOSE) down --remove-orphans

clean: ## То же, что down, плюс тома и локальные образы стенда
	$(COMPOSE) down --remove-orphans --volumes --rmi local

ps: ## Состояние контейнеров
	$(COMPOSE) ps -a

logs: ## Журнал сервиса: make logs s=keycloak
	$(COMPOSE) logs -f $(s)

restart: ## Перезапустить сервис: make restart s=person-service-stub
	$(COMPOSE) restart $(s)

health: ## Проверить, что всё поднялось (ждёт до 180 с)
	@bash scripts/healthcheck.sh

test: ## Проверки всех модулей (нужен запущенный Docker для Testcontainers)
	cd person-service && sh ./gradlew check
	cd person-client && sh ./gradlew build publishToMavenLocal
	cd individuals-api && sh ./gradlew check
	cd sandbox && sh ./gradlew check
