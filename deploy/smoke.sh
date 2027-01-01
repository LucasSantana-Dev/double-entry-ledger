#!/usr/bin/env bash
# Smoke test of a running deployment (ADR 0024): two users and accounts, a deposit, a transfer, the
# balances over HTTP, then the transfer's statement lines in the database, which arrive
# asynchronously through the outbox, Kafka and the statement consumer.
#
#   BASE_URL   where the API answers (default http://localhost:8080)
#   SQL_CMD    a command that runs one SQL statement given as its last argument and prints the
#              bare result (default: psql inside the postgres pod of the kind deployment)
#   STATEMENT_TIMEOUT_SECONDS  how long to wait for the statement lines (default 60)
#   CURL_MAX_TIME  how long one HTTP call may take, in seconds (default 10)
{ set +x; } 2>/dev/null
set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:8080}"
SQL_CMD="${SQL_CMD:-kubectl -n ledger exec postgres-0 -- psql -U ledger -d ledger -tAc}"
STATEMENT_TIMEOUT_SECONDS="${STATEMENT_TIMEOUT_SECONDS:-60}"
CURL_MAX_TIME="${CURL_MAX_TIME:-10}"
RUN_ID="smoke-$(date +%s)-$RANDOM"

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

# Prints the string value of a top-level JSON field.
field() {
  sed -n "s/.*\"$1\":\"\([^\"]*\)\".*/\1/p"
}

# Send credentials and authorization headers over pipes to keep them out of process arguments.
post() {
  local path="$1" expected="$2" body="$3" session_token="${4:-}" key="${5:-}" response status
  local headers=(-H 'Content-Type: application/json')
  if [ -n "$key" ]; then
    headers+=(-H "Idempotency-Key: $key")
  fi
  response=$(printf '%s' "$body" | curl -sS --max-time "$CURL_MAX_TIME" -w '\n%{http_code}' \
    -X POST "$BASE_URL$path" "${headers[@]}" \
    -H @<(if [ -n "$session_token" ]; then printf 'Authorization: Bearer %s\n' "$session_token"; fi) \
    --data-binary @-)
  status="${response##*$'\n'}"
  [ "$status" = "$expected" ] || fail "POST $path returned $status, expected $expected"
  printf '%s\n' "${response%$'\n'*}"
}

new_session() {
  local username="$RUN_ID-$1" password credentials session_token
  password=$(od -An -N 24 -tx1 /dev/urandom | tr -d '[:space:]')
  credentials=$(printf '{"username":"%s","password":"%s"}' "$username" "$password")
  post /users 201 "$credentials" > /dev/null
  session_token=$(post /sessions 200 "$credentials" | field token)
  [ -n "$session_token" ] || fail "session token missing"
  printf '%s\n' "$session_token"
}

balance() {
  printf 'Authorization: Bearer %s\n' "$2" | curl -sS -f --max-time "$CURL_MAX_TIME" \
    -H @- "$BASE_URL/accounts/$1" | field balance
}

alice_session=$(new_session alice)
bob_session=$(new_session bob)
a=$(post /accounts 201 '' "$alice_session" | field id)
b=$(post /accounts 201 '' "$bob_session" | field id)
[ -n "$a" ] && [ -n "$b" ] || fail "account ids missing"
echo "accounts: $a $b"

post /deposits 201 "{\"accountId\":\"$a\",\"amount\":\"100.00\"}" "$alice_session" "$RUN_ID-deposit" > /dev/null
transfer=$(post /transfers 201 "{\"fromAccountId\":\"$a\",\"toAccountId\":\"$b\",\"amount\":\"30.00\"}" \
  "$alice_session" "$RUN_ID-transfer" | field id)
[ -n "$transfer" ] || fail "transfer id missing"
echo "transfer: $transfer"

[ "$(balance "$a" "$alice_session")" = "70.00" ] || fail "balance of $a should be 70.00"
[ "$(balance "$b" "$bob_session")" = "30.00" ] || fail "balance of $b should be 30.00"
echo "balances: 70.00 and 30.00"

query="select count(*) from statement.statement_lines where transfer_id = '$transfer'"
deadline=$((SECONDS + STATEMENT_TIMEOUT_SECONDS))
while true; do
  lines=$($SQL_CMD "$query" | tr -d '[:space:]')
  [ "$lines" = 2 ] && break
  [ "$SECONDS" -lt "$deadline" ] || fail "transfer $transfer has $lines statement lines after ${STATEMENT_TIMEOUT_SECONDS}s, expected 2"
  sleep 2
done
echo "statement: 2 lines for transfer $transfer"
echo "smoke test passed"
