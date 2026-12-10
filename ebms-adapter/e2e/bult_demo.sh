#!/usr/bin/env bash
# Bult-demo: een bestand als bijlage aanbieden voor verzending via de orchestrator.
#
#   1. POST /api/payloads            -> bestand (binair) naar de payload-store van de orchestrator
#   2. publish op ebms.exchange/outbound -> JSON-bericht met header + bijlage-verwijzing
#   3. status volgen via /api/admin/messages
#
# Gebruik:  [FILE_NAME=<naam>] e2e/bult_demo.sh <bestand> [content-type]
# FILE_NAME is de herkenbare naam in de admin-UI; zonder wordt <bestandsnaam> uit een XML-payload afgeleid.
# Vereist:  curl, jq. Een draaiende stack met een actieve CPA (zie run_e2e.py voor een lokale opzet).
#
# Stap 2 gebruikt de RabbitMQ management-API zodat het script geen AMQP-client nodig heeft;
# een echte backoffice publiceert dezelfde JSON met zijn eigen AMQP-client
# (exchange ebms.exchange, routing key outbound, content_type application/json).
set -euo pipefail

FILE="${1:?gebruik: $0 <bestand> [content-type]}"
CONTENT_TYPE="${2:-text/xml; charset=UTF-8}"

ORCH="${ORCH_URL:-http://localhost:8080}"
RMQ="${RMQ_URL:-http://localhost:15672}"
RMQ_AUTH="${RMQ_AUTH:-ebms_amqp:secret_amqp}"
VHOST="${RMQ_VHOST:-ebms}"

CPA_ID="${CPA_ID:-CPA-BULT-ILENT-MAIN-001}"
FROM_OIN="${FROM_OIN:-00000000000101010101}"      # Bult
TO_OIN="${TO_OIN:-00000001851407742000}"          # ILT
SERVICE="${SERVICE:-http://test.ilent.nl/services/TestService}"
SERVICE_TYPE="${SERVICE_TYPE:-string}"
ACTION="${ACTION:-TestUnsignedWithAck}"
CONTENT_ID="${CONTENT_ID:-$(cat /proc/sys/kernel/random/uuid)-0}"
WAIT_SECONDS="${WAIT_SECONDS:-30}"

[ -f "$FILE" ] || { echo "bestand niet gevonden: $FILE" >&2; exit 1; }

echo "1. upload $FILE ($(stat -c %s "$FILE") bytes)"
name_header=()
[ -z "${FILE_NAME:-}" ] || name_header=(-H "X-Filename: $FILE_NAME")
upload=$(curl -fsS -X POST "$ORCH/api/payloads" \
  -H "Content-Type: $CONTENT_TYPE" ${name_header[@]+"${name_header[@]}"} --data-binary @"$FILE")
echo "   $upload"

MESSAGE_ID="$(cat /proc/sys/kernel/random/uuid)@bult"
CONVERSATION_ID="$(cat /proc/sys/kernel/random/uuid)"
NOW="$(date -u +%Y-%m-%dT%H:%M:%SZ)"

message=$(jq -n \
  --arg mid "$MESSAGE_ID" --arg conv "$CONVERSATION_ID" --arg cpa "$CPA_ID" \
  --arg from "$FROM_OIN" --arg to "$TO_OIN" \
  --arg service "$SERVICE" --arg stype "$SERVICE_TYPE" --arg action "$ACTION" \
  --arg now "$NOW" --arg cid "$CONTENT_ID" --argjson upload "$upload" '
  {messageId: $mid,
   header: {cpaId: $cpa, conversationId: $conv,
            from: [{value: $from, type: "urn:osb:oin"}],
            to:   [{value: $to,   type: "urn:osb:oin"}],
            service: {value: $service, type: $stype}, action: $action,
            messageInfo: {messageId: $mid, timestamp: $now}},
   attachments: [$upload + {contentId: $cid}]}')

echo "2. publish messageId=$MESSAGE_ID"
publish=$(jq -n --arg payload "$message" \
  '{properties: {content_type: "application/json", delivery_mode: 2},
    routing_key: "outbound", payload: $payload, payload_encoding: "string"}' |
  curl -fsS -u "$RMQ_AUTH" -H 'Content-Type: application/json' \
    -X POST "$RMQ/api/exchanges/$VHOST/ebms.exchange/publish" -d @-)
echo "   $publish"
[ "$(jq -r .routed <<<"$publish")" = "true" ] || { echo "bericht is niet gerouteerd" >&2; exit 1; }

echo "3. status (max ${WAIT_SECONDS}s)"
status=""
for _ in $(seq 1 "$WAIT_SECONDS"); do
  status=$(curl -fsS "$ORCH/api/admin/messages?size=50&direction=OUTBOUND" |
    jq -r --arg mid "$MESSAGE_ID" '.content[] | select(.messageId == $mid) | .status' | head -n1)
  case "$status" in
    SENT|DELIVERED|FAILED) break ;;
  esac
  sleep 1
done
echo "   status: ${status:-onbekend}"
[ "$status" != "FAILED" ] || {
  curl -fsS "$ORCH/api/admin/messages?size=50&direction=OUTBOUND" |
    jq --arg mid "$MESSAGE_ID" '.content[] | select(.messageId == $mid)' >&2
  exit 1
}
