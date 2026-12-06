#!/usr/bin/env bash
# 在全新的 Ubuntu / Debian 主機（VPS、Oracle Cloud、家用 Linux）安裝 Docker。
#   curl -fsSL https://raw.githubusercontent.com/Ciren22007524/debezium-demo/main/deploy/install-docker.sh | bash
set -euo pipefail
if command -v docker >/dev/null 2>&1; then
  echo "Docker 已安裝：$(docker --version)"
else
  curl -fsSL https://get.docker.com | sh
fi
if [ "$(id -u)" -ne 0 ]; then
  sudo usermod -aG docker "$USER"
  echo "已把 $USER 加入 docker 群組，請重新登入後再執行 docker 指令。"
fi
