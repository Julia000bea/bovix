#!/usr/bin/env bash
# Sobe a API com um Postgres vazio (Flyway cria as tabelas) e confere, com o Open-Meteo de verdade:
# cadastro de uma fazenda em Chapecó/SC, previsão de 7 dias com ITU, histórico de clima e Quadro do dia.
set -euo pipefail

java -jar target/*.jar > api.log 2>&1 &
API_PID=$!
trap 'kill $API_PID 2>/dev/null || true' EXIT

for i in $(seq 1 60); do
  if curl -sf http://localhost:8080/api/health > /dev/null; then break; fi
  if ! kill -0 $API_PID 2>/dev/null; then echo "A API não subiu:"; cat api.log; exit 1; fi
  sleep 2
done
curl -sf http://localhost:8080/api/health || { echo "A API não respondeu:"; tail -100 api.log; exit 1; }
echo

RESP=$(curl -sf -X POST http://localhost:8080/api/auth/registrar -H 'Content-Type: application/json' \
  -d '{"nome":"Teste CI","email":"ci@exemplo.com","senha":"senha-do-ci-123","fazendaNome":"Fazenda CI","cidade":"Chapecó","estado":"SC"}')
TOKEN=$(echo "$RESP" | jq -r .token)
FAZ=$(echo "$RESP" | jq -r '.fazendas[0].id')
AUTH="Authorization: Bearer $TOKEN"
echo "Fazenda $FAZ criada"

echo "== Previsão"
PREV=$(curl -sf -H "$AUTH" "http://localhost:8080/api/fazendas/$FAZ/clima/previsao")
echo "$PREV" | jq '{local, latitude, longitude, atual, dias: [.dias[] | {data, tempMax, tempMin, ituMax, nivel, horaItuMax}]}'
test "$(echo "$PREV" | jq '.dias | length')" -ge 7
test "$(echo "$PREV" | jq '[.dias[] | select(.ituMax != null)] | length')" -ge 6

echo "== Histórico (últimos 40 dias: arquivo + previsão)"
INI=$(date -d '-40 days' +%F); FIM=$(date +%F)
SERIE=$(curl -sf -H "$AUTH" "http://localhost:8080/api/fazendas/$FAZ/clima?inicio=$INI&fim=$FIM")
echo "$SERIE" | jq '[.[] | {data, tempMax, ituMax, horasItuAcima72, fonte, estacao}] | .[0:3], .[-3:]'
DIAS=$(echo "$SERIE" | jq 'length')
echo "dias com clima: $DIAS"
test "$DIAS" -ge 35
test "$(echo "$SERIE" | jq '[.[] | select(.fonte == "open-meteo")] | length')" -eq "$DIAS"

echo "== Segunda consulta usa o banco (sem baixar de novo)"
curl -sf -H "$AUTH" "http://localhost:8080/api/fazendas/$FAZ/clima?inicio=$INI&fim=$FIM" | jq length

echo "== Quadro do dia"
curl -sf -H "$AUTH" "http://localhost:8080/api/fazendas/$FAZ/alertas" | jq '[.[] | {tipo, urgencia, texto}]'

echo "== Localização gravada pela cidade"
curl -sf -H "$AUTH" "http://localhost:8080/api/fazendas/minhas" | jq '.[0] | {cidade, estado, latitude, longitude, estacaoInmet}'

echo "== Log da API (clima)"
grep -i "clima" api.log || true
echo "OK"
