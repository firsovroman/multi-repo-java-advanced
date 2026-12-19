#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."

: "${NEXUS_USERNAME:?set NEXUS_USERNAME in .env}"
: "${NEXUS_PASSWORD:?set NEXUS_PASSWORD in .env}"

if curl -fsS -u "${NEXUS_USERNAME}:${NEXUS_PASSWORD}" http://localhost:8091/service/rest/v1/system/eula | grep -q '"accepted"[[:space:]]*:[[:space:]]*true'; then
  exit 0
fi

curl -fsS -u "${NEXUS_USERNAME}:${NEXUS_PASSWORD}" \
  -H 'Content-Type: application/json' \
  --data-binary @infra/nexus/eula.json \
  http://localhost:8091/service/rest/v1/system/eula
