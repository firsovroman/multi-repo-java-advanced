#!/usr/bin/env bash
# Проверка локального стенда: каждый сервис опрашивается по своему health-эндпоинту.
# Ждёт готовности до HEALTH_TIMEOUT секунд (по умолчанию 180), затем печатает таблицу и возвращает
# код 0, только если всё, что запущено, здорово. Не запущенные сервисы помечаются SKIP (make person и т.п.).
#
#   bash scripts/healthcheck.sh          # или make health
set -uo pipefail

cd "$(dirname "$0")/.."

TIMEOUT="${HEALTH_TIMEOUT:-180}"

# сервис | что проверяем | команда проверки
CHECKS=(
  "nexus|http://localhost:8091/service/rest/v1/status|curl -fsS http://localhost:8091/service/rest/v1/status >/dev/null"
  "individuals-api|http://localhost:8081/actuator/health/readiness|curl -fsS http://localhost:8081/actuator/health/readiness | grep -q '\"UP\"'"
  "keycloak|http://localhost:8080/realms/payment-platform|curl -fsS http://localhost:8080/realms/payment-platform/.well-known/openid-configuration >/dev/null"
  "keycloak-postgres|pg_isready (localhost:5433)|docker compose exec -T keycloak-postgres pg_isready -q"
  "person-service-stub|http://localhost:8082/__admin/health|curl -fsS http://localhost:8082/__admin/health | grep -q 'healthy'"
  "person-postgres|pg_isready (localhost:5434)|docker compose exec -T person-postgres pg_isready -q"
  "person-migrations|миграции Flyway применены (exit 0)|[ \"\$(docker compose ps -a --format '{{.ExitCode}}' person-migrations)\" = 0 ]"
  "alloy|http://localhost:12345/-/ready|curl -fsS http://localhost:12345/-/ready >/dev/null"
  "prometheus|http://localhost:9090/-/ready|curl -fsS http://localhost:9090/-/ready >/dev/null"
  "loki|http://localhost:3100/ready|curl -fsS http://localhost:3100/ready | grep -q ready"
  "tempo|http://localhost:3200/ready|curl -fsS http://localhost:3200/ready | grep -q ready"
  "grafana|http://localhost:3000/api/health|curl -fsS http://localhost:3000/api/health | grep -q '\"ok\"'"
)

is_created() {
  [ -n "$(docker compose ps -a -q "$1" 2>/dev/null)" ]
}

deadline=$((SECONDS + TIMEOUT))
status=()
while :; do
  pending=0
  for i in "${!CHECKS[@]}"; do
    IFS='|' read -r service target command <<<"${CHECKS[$i]}"
    if [ "${status[$i]:-}" = OK ]; then continue; fi
    if ! is_created "$service"; then status[$i]=SKIP; continue; fi
    if bash -c "$command" >/dev/null 2>&1; then status[$i]=OK; else status[$i]=FAIL; pending=1; fi
  done
  [ "$pending" = 0 ] || [ "$SECONDS" -ge "$deadline" ] && break
  sleep 3
done

failed=0
# Заголовок выровнен вручную: printf считает ширину в байтах, а кириллица занимает по два байта на символ
echo "СЕРВИС               СТАТУС ПРОВЕРКА"
for i in "${!CHECKS[@]}"; do
  IFS='|' read -r service target _ <<<"${CHECKS[$i]}"
  printf '%-20s %-6s %s\n' "$service" "${status[$i]}" "$target"
  [ "${status[$i]}" = FAIL ] && failed=1
done

if [ "$failed" = 1 ]; then
  echo
  echo "Есть неготовые сервисы: смотрите 'make logs s=<сервис>' или 'docker compose ps -a'."
  exit 1
fi
echo
echo "Стенд готов. Grafana: http://localhost:3000 (дашборды в папке Payment Platform)."
