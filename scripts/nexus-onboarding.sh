#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."

if curl -fsS -u admin:admin http://localhost:8091/service/rest/v1/system/eula | grep -q '"accepted"[[:space:]]*:[[:space:]]*true'; then
  exit 0
fi

curl -fsS -u admin:admin \
  -H 'Content-Type: application/json' \
  --data-binary @infra/nexus/eula.json \
  http://localhost:8091/service/rest/v1/system/eula
