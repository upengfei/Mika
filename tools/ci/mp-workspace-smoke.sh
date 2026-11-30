#!/usr/bin/env bash
set -euo pipefail

apk=${1:?Expected the path to the MP workspace APK}
package=${2:-com.wangzan101.mika.test}
activity="$package/com.wangzan101.mika.ui.MainActivity"
dump=$(mktemp)
trap 'rm -f "$dump"' EXIT

adb install -r "$apk"
adb shell am start -W -n "$activity"
for attempt in {1..8}; do
  if adb shell uiautomator dump /data/local/tmp/mp-workbench-smoke.xml >/dev/null &&
      adb exec-out cat /data/local/tmp/mp-workbench-smoke.xml > "$dump" &&
      grep -q 'text="当前项目"' "$dump" &&
      grep -q 'text="测试用例"' "$dump" &&
      grep -q 'text="测试报告"' "$dump"; then
    echo "MP 测试首页包含项目、用例和报告入口。"
    exit 0
  fi
  sleep 2
done
echo "MP 测试首页入口未显示。" >&2
exit 1
