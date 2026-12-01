#!/usr/bin/env bash
set -euo pipefail

apk=${1:?Expected the path to the MP workspace APK}
package=${2:-com.wangzan101.mika.test}
activity="$package/com.wangzan101.mika.ui.MainActivity"
dump=$(mktemp)
remote_dump=/data/local/tmp/mp-workbench-smoke.xml
trap 'rm -f "$dump"' EXIT

adb install -r "$apk"
adb shell rm -f "$remote_dump"
adb shell am start -W -n "$activity"
display_size=$(adb shell wm size | tail -n 1 | tr -d '\r')
if [[ ! "$display_size" =~ ([0-9]+)x([0-9]+)$ ]]; then
  echo "无法读取模拟器屏幕尺寸：$display_size" >&2
  exit 1
fi
center_x=$((BASH_REMATCH[1] / 2))
height=${BASH_REMATCH[2]}

missing=("当前项目" "测试用例" "测试报告")
home_visible=false
for attempt in {1..12}; do
  if adb shell uiautomator dump "$remote_dump" >/dev/null &&
      adb exec-out cat "$remote_dump" > "$dump"; then
    remaining=()
    for label in "${missing[@]}"; do
      if ! grep -Fq "text=\"$label\"" "$dump"; then
        remaining+=("$label")
      fi
    done
    if (( ${#remaining[@]} == 0 )); then
      echo "MP 测试首页包含项目、用例和报告入口。"
      exit 0
    fi
    missing=("${remaining[@]}")
    if grep -Fq 'text="当前项目"' "$dump"; then
      home_visible=true
    fi
    # 等首页就绪再滑动，查找首屏以下的入口。
    if "$home_visible"; then
      adb shell input swipe "$center_x" "$((height * 4 / 5))" "$center_x" "$((height * 2 / 5))" 300
    fi
  fi
  sleep 1
done
echo "MP 测试首页入口未显示：${missing[*]}" >&2
if [[ -s "$dump" ]]; then
  echo "最后一次界面检查可见的文字：" >&2
  grep -Eo '(text|content-desc)="[^"]+"' "$dump" >&2 || true
fi
exit 1
