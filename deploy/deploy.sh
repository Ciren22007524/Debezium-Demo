#!/usr/bin/env bash
# 在主機上部署或更新（第一次也用這支）：
#   ./deploy/deploy.sh tunnel   # Cloudflare Tunnel（預設）
#   ./deploy/deploy.sh caddy    # 自己的網域 + 自動 HTTPS
#   ./deploy/deploy.sh local    # 只在本機
set -euo pipefail
cd "$(dirname "$0")/.."
mode=${1:-tunnel}
files=(-f docker-compose.yml)
case "$mode" in
  tunnel) files+=(-f deploy/compose.tunnel.yaml) ;;
  caddy)  files+=(-f deploy/compose.caddy.yaml) ;;
  local)  ;;
  *) echo "用法：$0 [tunnel|caddy|local]"; exit 1 ;;
esac
if [ "$mode" != local ] && [ ! -f .env ]; then
  echo "找不到 .env，先執行：cp .env.example .env 並填入設定"; exit 1
fi
git pull --ff-only || true
docker compose "${files[@]}" up -d --build --remove-orphans
docker image prune -f >/dev/null
docker compose "${files[@]}" ps
