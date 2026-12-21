#!/bin/sh
set -eu

max_attempts="${KEYCLOAK_BOOTSTRAP_MAX_ATTEMPTS:-30}"
case "$max_attempts" in ''|*[!0-9]*|0) echo 'KEYCLOAK_BOOTSTRAP_MAX_ATTEMPTS must be a positive integer' >&2; exit 1 ;; esac
attempt=1
until response="$(curl -fsS --connect-timeout 2 --max-time 5 \
  --request POST http://keycloak:8080/realms/master/protocol/openid-connect/token \
  --data-urlencode grant_type=password \
  --data-urlencode client_id=admin-cli \
  --data-urlencode "username=${KEYCLOAK_ADMIN_USERNAME}" \
  --data-urlencode "password=${KEYCLOAK_ADMIN_PASSWORD}")"; do
  if [ "$attempt" -ge "$max_attempts" ]; then
    echo "Keycloak admin authentication failed after ${attempt} attempts; check availability and credentials." >&2
    exit 1
  fi
  attempt=$((attempt + 1))
  sleep 2
done

access_token="$(printf '%s' "$response" | sed -n 's/.*"access_token":"\([^"]*\)".*/\1/p')"
test -n "$access_token"

clients="$(curl -fsS --connect-timeout 2 --max-time 10 --get --url http://keycloak:8080/admin/realms/microservices-lab/clients \
  --data-urlencode 'clientId=e2e-tests' --header "Authorization: Bearer ${access_token}")"
client_id="$(printf '%s' "$clients" | jq -er 'map(select(.clientId == "e2e-tests")) | if length == 1 then .[0].id else error("expected one client") end')"
test -n "$client_id"
mapper_url="http://keycloak:8080/admin/realms/microservices-lab/clients/${client_id}/protocol-mappers/models"
mappers="$(curl -fsS --connect-timeout 2 --max-time 10 --url "$mapper_url" --header "Authorization: Bearer ${access_token}")"
if ! printf '%s' "$mappers" | jq -e 'any(.[]; .name == "microservices-api-audience")' >/dev/null; then
  curl -fsS --connect-timeout 2 --max-time 10 --request POST --url "$mapper_url" \
    --header "Authorization: Bearer ${access_token}" --header 'Content-Type: application/json' \
    --data '{"name":"microservices-api-audience","protocol":"openid-connect","protocolMapper":"oidc-audience-mapper","consentRequired":false,"config":{"included.custom.audience":"microservices-api","access.token.claim":"true","id.token.claim":"false"}}'
fi

password_json="$(jq -cn --arg password "$E2E_TEST_USER_PASSWORD" '{type:"password",value:$password,temporary:false}')"
curl -fsS --connect-timeout 2 --max-time 10 --request PUT \
  --url http://keycloak:8080/admin/realms/microservices-lab/users/2ce84134-91c3-4f20-b4f3-46f77eab5d58/reset-password \
  --header "Authorization: Bearer ${access_token}" \
  --header "Content-Type: application/json" \
  --data "$password_json"
