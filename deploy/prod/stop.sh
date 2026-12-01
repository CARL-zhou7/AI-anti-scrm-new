#!/usr/bin/env bash
# 备用停止方式（对应 start.sh）
set -euo pipefail
BASE="$(cd "$(dirname "$0")" && pwd)"
PID_FILE="$BASE/app.pid"

[ -f "$PID_FILE" ] || { echo "没有 PID 文件，可能未启动"; exit 0; }
PID="$(cat "$PID_FILE")"
if kill -0 "$PID" 2>/dev/null; then
  kill "$PID"
  for _ in $(seq 1 20); do kill -0 "$PID" 2>/dev/null || break; sleep 1; done
  kill -9 "$PID" 2>/dev/null || true
  echo "已停止 PID $PID"
else
  echo "进程 $PID 不存在"
fi
rm -f "$PID_FILE"
