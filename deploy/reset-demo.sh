#!/usr/bin/env bash
# 公開展示用：清空訂單、庫存與點數，回到初始資料。可放進 crontab 每天跑一次：
#   0 4 * * * /path/to/debezium-demo/deploy/reset-demo.sh >> /var/log/debezium-demo-reset.log 2>&1
set -euo pipefail
cd "$(dirname "$0")/.."
files=(-f docker-compose.yml)
docker compose ps --services | grep -qx tunnel && files+=(-f deploy/compose.tunnel.yaml)
docker compose ps --services | grep -qx caddy && files+=(-f deploy/compose.caddy.yaml)
docker compose "${files[@]}" down -v
docker compose "${files[@]}" up -d
echo "$(date -Is) demo reset"
