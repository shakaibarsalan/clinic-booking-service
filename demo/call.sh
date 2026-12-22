#!/usr/bin/env bash
# Plays the requests of two phone calls against the demo. Needs curl and jq.
set -euo pipefail
api=http://localhost:8080/clinics/downtown

ask() { # ask <what is happening> <path> [json]
  echo "- $1"
  curl -sS "$api$2" -H 'X-Api-Key: demo-key' ${3:+-H 'Content-Type: application/json' -d "$3"} | tee /tmp/answer.json | jq -r '
    if type == "array" then (map("  " + .say) | join("\n")) elif .alternatives then "  \(.say) Next: \(.alternatives[0].say)" else "  \(.say)" end'
}

ask "Call 1 asks for a checkup" "/slots?reason=checkup"
slot=$(jq '.[0].slotId' /tmp/answer.json)
ask "Call 1 likes the first one, so it is held" /holds "{\"slotId\": $slot, \"callId\": \"call-1\"}"
ask "Call 2 wants the same time" /holds "{\"slotId\": $slot, \"callId\": \"call-2\"}"
other=$(jq '.alternatives[0].slotId' /tmp/answer.json)
book="{\"slotId\": $slot, \"callId\": \"call-1\", \"patientName\": \"Dana Whitfield\", \"phone\": \"+12125550123\"}"
ask "Call 1 says yes" /appointments "$book"
first=$(jq -r .appointmentId /tmp/answer.json)
ask "The line was slow, so the same request arrives again" /appointments "$book"
[ "$first" = "$(jq -r .appointmentId /tmp/answer.json)" ] && echo "  (same appointment, not a second one)"
ask "The next day Dana calls again and wants to move it" /appointments/search '{"phone": "+12125550123"}'
ask "It moves" "/appointments/$first/move" "{\"slotId\": $other, \"callId\": \"call-3\"}"
