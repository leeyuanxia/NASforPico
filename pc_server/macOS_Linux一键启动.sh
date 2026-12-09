#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
if command -v python3 >/dev/null 2>&1; then
  exec python3 ./homenas_server.py
else
  echo "未检测到 python3，请先安装 Python 3 (macOS 可运行 xcode-select --install 或 brew install python)"
  exit 1
fi
