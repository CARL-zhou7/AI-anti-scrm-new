#!/usr/bin/env bash
# 查看状态：PID、端口、最近日志
BASE="$(cd "$(dirname "$0")" && pwd)"
if [ -f "$BASE/app.pid" ] && kill -0 "$(cat "$BASE/app.pid")" 2>/dev/null; then
  echo "运行中 PID $(cat "$BASE/app.pid")"
else
  echo "未运行（systemd 管理时请用 systemctl status anti-scam）"
fi
ss -lntp 2>/dev/null | grep 18088 || echo "18088 未监听"
echo "--- 最近日志 ---"
tail -n 20 "$BASE/logs/console.log" 2>/dev/null || true
