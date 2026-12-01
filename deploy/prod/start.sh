#!/usr/bin/env bash
# 备用启动方式（不注册 systemd 时使用）：nohup 后台启动，PID 写入 app.pid
set -euo pipefail
BASE="$(cd "$(dirname "$0")" && pwd)"
cd "$BASE"
JAVA="$BASE/jdk21/bin/java"
PID_FILE="$BASE/app.pid"

if [ -f "$PID_FILE" ] && kill -0 "$(cat "$PID_FILE")" 2>/dev/null; then
  echo "已在运行，PID $(cat "$PID_FILE")"
  exit 0
fi

mkdir -p "$BASE/logs"
nohup "$JAVA" -Xms256m -Xmx1g -Duser.timezone=Asia/Shanghai \
  -jar "$BASE/app.jar" \
  --spring.config.additional-location="file:$BASE/config/" \
  > "$BASE/logs/console.log" 2>&1 &
echo $! > "$PID_FILE"
echo "启动中，PID $(cat "$PID_FILE")"
echo "查看日志: tail -f $BASE/logs/console.log"
