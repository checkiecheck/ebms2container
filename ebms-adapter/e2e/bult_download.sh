#!/usr/bin/env bash
# Haalt een ontvangen bijlage op bij de orchestrator (GET /api/payloads?ref=...).
#
# De ref staat in attachments[] van het inkomende AMQP-bericht, samen met contentType, size en sha256.
# Het script controleert de SHA-256 als die als tweede argument wordt meegegeven.
#
# Gebruik:  e2e/bult_download.sh <ref> <uitvoerbestand> [sha256-hex]
set -euo pipefail

REF="${1:?gebruik: $0 <ref> <uitvoerbestand> [sha256-hex]}"
OUT="${2:?gebruik: $0 <ref> <uitvoerbestand> [sha256-hex]}"
EXPECTED_SHA="${3:-}"
ORCH="${ORCH_URL:-http://localhost:8080}"

curl -fsS -G "$ORCH/api/payloads" --data-urlencode "ref=$REF" -o "$OUT"
actual=$(sha256sum "$OUT" | cut -d' ' -f1)
echo "opgehaald: $OUT ($(stat -c %s "$OUT") bytes, sha256 $actual)"

if [ -n "$EXPECTED_SHA" ] && [ "${EXPECTED_SHA,,}" != "$actual" ]; then
  echo "SHA-256 komt niet overeen: verwacht $EXPECTED_SHA" >&2
  exit 1
fi
