#!/usr/bin/env bash
# =============================================================
#  手表进程管家 - 纯 ADB 备选方案（无需安装任何 App）
#  适用：三星 Galaxy Watch 4/5/6/7/Ultra（Wear OS）
#  用法示例：
#    ./watch_manage.sh connect 192.168.1.23:5555   # 连接手表
#    ./watch_manage.sh status                      # 查看后台进程
#    ./watch_manage.sh clean                       # 一键清理后台（安全）
#    ./watch_manage.sh kill com.example.app        # 结束某应用后台
#    ./watch_manage.sh stop com.example.app        # 强制停止某应用
# =============================================================
set -e

cmd="${1:-help}"
arg="$2"

case "$cmd" in
  connect)
    adb connect "$arg" || true
    adb devices
    ;;
  status)
    echo "== 内存概况 =="
    adb shell cat /proc/meminfo | head -3
    echo ""
    echo "== 第三方后台进程（按内存排序）=="
    adb shell "pm list packages -3" | sed 's/package://' > /tmp/wpm_pkgs.txt
    adb shell "ps -A -o PID,RSS,NAME" | tail -n +2 > /tmp/wpm_ps.txt
    echo "包名 | PID | 内存(MB)"
    while read -r pkg; do
      while read -r pid rss name; do
        base="${name%%:*}"
        if [ "$base" = "$pkg" ]; then
          echo "$pkg | $pid | $((rss/1024))"
        fi
      done < /tmp/wpm_ps.txt
    done < /tmp/wpm_pkgs.txt | sort -t'|' -k3 -rn | head -30
    ;;
  clean)
    echo "正在结束所有后台缓存进程（不影响前台应用）..."
    adb shell am kill-all
    echo "完成 ✅"
    ;;
  kill)
    [ -z "$arg" ] && { echo "用法: ./watch_manage.sh kill <包名>"; exit 1; }
    adb shell am kill "$arg" && echo "已结束后台: $arg ✅"
    ;;
  stop)
    [ -z "$arg" ] && { echo "用法: ./watch_manage.sh stop <包名>"; exit 1; }
    adb shell am force-stop "$arg" && echo "已强制停止: $arg ✅"
    ;;
  *)
    grep '^#' "$0" | tail -n +2
    ;;
esac
