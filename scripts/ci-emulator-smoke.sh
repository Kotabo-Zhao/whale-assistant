#!/usr/bin/env bash
# 模拟器冒烟：装上 debug APK，确认进程还在、没有 FATAL/ANR，
# 并且先关掉首次引导，再分别截到真正的聊天页和「我的」页。
# 引导层的英文按钮（Skip setup / Account）经常不出现在 uiautomator 里，
# 所以这里用调试包专用的启动参数让应用自己关掉引导，并在原生无障碍节点上留下 whale-page:*。
set -euo pipefail

APK_PATH="${1:?Usage: ci-emulator-smoke.sh <apk-path> <out-dir>}"
OUT_DIR="${2:-smoke-out}"
PKG="io.deepseekharness.mobile"
SKIP_EXTRA="io.deepseekharness.mobile.extra.SKIP_ONBOARDING"
PAGE_EXTRA="io.deepseekharness.mobile.extra.SMOKE_PAGE"
MARKER_CHAT="whale-page:chat"
MARKER_ACCOUNT="whale-page:account"
# 这些句子只出现在首次引导上。「设置桌宠」在「我的」页也有，不能拿来当引导还在的证据。
# 聊天页标题是 “Whale Assistant Chat”，也不能拿 “Whale Assistant” 单独当失败条件。
ONBOARDING_PHRASES="Welcome to Whale Assistant|欢迎使用鲸鱼助手|Skip setup|跳过引导|Set up AI chat|配置 AI 对话|Use the local library|先使用本地资料"

mkdir -p "$OUT_DIR"
REPORT="$OUT_DIR/smoke-test-report.txt"
LOGCAT="$OUT_DIR/smoke-logcat.txt"
TREE="$OUT_DIR/tmp_tree.xml"
visual_ok=1

dump_tree() {
  adb shell uiautomator dump /sdcard/window_dump.xml >/dev/null 2>&1 || return 1
  adb pull /sdcard/window_dump.xml "$TREE" >/dev/null 2>&1 || return 1
}

# 在无障碍树里找一段文字。找到打印一行，退出码 0；没有则退出码 1。
tree_find() {
  local patterns="$1"
  python3 - "$TREE" "$patterns" << 'PY'
import sys, xml.etree.ElementTree as ET
tree = ET.parse(sys.argv[1])
pats = [p.strip().lower() for p in sys.argv[2].split("|") if p.strip()]
for node in tree.iter("node"):
    txt = node.attrib.get("text") or ""
    desc = node.attrib.get("content-desc") or ""
    hay = f"{txt} {desc}".lower()
    for pat in pats:
        if pat in hay:
            print(pat)
            sys.exit(0)
sys.exit(1)
PY
}

tap_by_label() {
  local patterns="$1"
  dump_tree || return 1
  local coords tap_x tap_y
  coords="$(python3 - "$TREE" "$patterns" << 'PY'
import re, sys, xml.etree.ElementTree as ET
tree = ET.parse(sys.argv[1])
pats = [p.strip().lower() for p in sys.argv[2].split("|") if p.strip()]
for node in tree.iter("node"):
    txt = (node.attrib.get("text") or "").lower()
    desc = (node.attrib.get("content-desc") or "").lower()
    hay = f"{txt} {desc}".strip()
    if any(p in hay for p in pats):
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.attrib.get("bounds", ""))
        if m:
            x1, y1, x2, y2 = map(int, m.groups())
            if x2 > x1 and y2 > y1 and (x2 - x1) > 8 and (y2 - y1) > 8:
                print(f"{(x1+x2)//2} {(y1+y2)//2}")
                sys.exit(0)
sys.exit(1)
PY
  )" || return 1
  read -r tap_x tap_y <<<"$coords"
  echo "  [tap] matched ($patterns) -> $tap_x $tap_y" | tee -a "$REPORT"
  adb shell input tap "$tap_x" "$tap_y" || true
  return 0
}

# 告诉已经在跑的调试轮询要看哪一页。singleTop 下这次 start 进 onNewIntent，不会重建页面。
request_smoke_page() {
  local page="$1"
  adb shell am start -n "$PKG/.MainActivity" -f 0x20000000 \
    --ez "$SKIP_EXTRA" true --es "$PAGE_EXTRA" "$page" >/dev/null 2>&1 || true
  echo "  [page] requested $page" | tee -a "$REPORT"
}

# 底栏真实点击。无障碍树里 “Account” 的中心点会掉进系统手势条，所以点进 WebView 底边内侧。
tap_nav() {
  local side="$1"
  local patterns="$2"
  local coords tap_x tap_y
  if dump_tree && coords="$(python3 - "$TREE" "$patterns" << 'PY'
import re, sys, xml.etree.ElementTree as ET
tree = ET.parse(sys.argv[1])
pats = [p.strip().lower() for p in sys.argv[2].split("|") if p.strip()]

def bounds(node):
    match = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.attrib.get("bounds", ""))
    if not match:
        return None
    box = tuple(map(int, match.groups()))
    if box[2] <= box[0] or box[3] <= box[1]:
        return None
    return box

web = None
for node in tree.iter("node"):
    if "WebView" not in node.attrib.get("class", ""):
        continue
    box = bounds(node)
    if box is None:
        continue
    if web is None or (box[2] - box[0]) * (box[3] - box[1]) > (web[2] - web[0]) * (web[3] - web[1]):
        web = box

best = None
for node in tree.iter("node"):
    desc = (node.attrib.get("content-desc") or "").strip()
    if desc.lower().startswith("whale-page:"):
        continue
    text = (node.attrib.get("text") or "").strip()
    box = bounds(node)
    if box is None or box[2] - box[0] <= 8 or box[3] - box[1] <= 8:
        continue
    exact = text.lower() in pats or desc.lower() in pats
    partial = any(pat in text.lower() or pat in desc.lower() for pat in pats)
    if not exact and not partial:
        continue
    clickable = node.attrib.get("clickable") == "true"
    rank = (0 if exact else 1, 0 if clickable else 1, (box[2] - box[0]) * (box[3] - box[1]))
    if best is None or rank < best[0]:
        best = (rank, box)
if best is None:
    sys.exit(1)
x1, y1, x2, y2 = best[1]
x = (x1 + x2) // 2
y = (y1 + y2) // 2
if web is not None:
    wx1, wy1, wx2, wy2 = web
    # 底栏大约 120px。无障碍中心常比可点区域低一截，贴着 WebView 底边会点进手势条。
    limit = wy2 - 72
    if y > limit:
        y = y1 + 8 if wy1 < y1 < limit else limit
    y = min(max(y, wy1 + 1), wy2 - 1)
    x = min(max(x, wx1 + 1), wx2 - 1)
else:
    y = y1 + max(1, (y2 - y1) // 4)
print(f"{x} {y}")
PY
  )"; then
    read -r tap_x tap_y <<<"$coords"
    echo "  [tap] nav ($patterns) -> $tap_x $tap_y" | tee -a "$REPORT"
    adb shell input tap "$tap_x" "$tap_y" || true
    return 0
  fi
  local width height x y
  if ! read -r width height < <(adb shell wm size | tr -d '\r' | python3 -c 'import sys,re; found=re.findall(r"(\d+)x(\d+)", sys.stdin.read()); print(found[-1][0], found[-1][1]) if found else sys.exit(1)'); then
    echo "  [tap] $side tab: window size unavailable" | tee -a "$REPORT"
    return 1
  fi
  if [ "$side" = "left" ]; then x=$((width / 4)); else x=$((width * 3 / 4)); fi
  y=$((height - height / 8))
  echo "  [tap] $side tab fallback -> $x $y (${width}x${height})" | tee -a "$REPORT"
  adb shell input tap "$x" "$y" || true
  return 0
}

capture() {
  local dest="$1"
  adb exec-out screencap -p > "$dest" || true
}

# 等到原生标记出现，并且引导文案已经不在树上。超时返回 1，但不让 set -e 提前退出。
wait_for_page() {
  local marker="$1"
  local attempt=0
  local seen=""
  while [ "$attempt" -lt 20 ]; do
    attempt=$((attempt + 1))
    if dump_tree; then
      if seen="$(tree_find "$ONBOARDING_PHRASES" 2>/dev/null)"; then
        echo "  [ui] onboarding still visible ($seen, attempt $attempt)" | tee -a "$REPORT"
      elif tree_find "$marker" >/dev/null 2>&1; then
        echo "  [ui] saw $marker" | tee -a "$REPORT"
        return 0
      else
        echo "  [ui] waiting for $marker (attempt $attempt)" | tee -a "$REPORT"
      fi
    else
      echo "  [ui] accessibility dump failed (attempt $attempt)" | tee -a "$REPORT"
    fi
    sleep 2
  done
  echo "  [ui] timed out waiting for $marker" | tee -a "$REPORT"
  cp "$TREE" "$OUT_DIR/smoke-ui-timeout-${marker##*:}.xml" 2>/dev/null || true
  return 1
}

echo "=== Whale Assistant Cloud Emulator Smoke & Visual Audit ===" | tee "$REPORT"
echo "Time (UTC): $(date -u '+%Y-%m-%d %H:%M:%S')" | tee -a "$REPORT"
echo "APK: $APK_PATH" | tee -a "$REPORT"
echo "Device: $(adb shell getprop ro.product.model | tr -d '\r') (Android $(adb shell getprop ro.build.version.release | tr -d '\r'), API $(adb shell getprop ro.build.version.sdk | tr -d '\r'))" | tee -a "$REPORT"

adb shell input keyevent KEYCODE_WAKEUP || true
adb shell wm dismiss-keyguard || true
adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null 2>&1 || true
adb logcat -c || true

echo "[1/6] Installing Lite APK..." | tee -a "$REPORT"
adb install -r -g "$APK_PATH" | tee -a "$REPORT"

echo "[2/6] Granting overlay & notification permissions..." | tee -a "$REPORT"
adb shell appops set "$PKG" SYSTEM_ALERT_WINDOW allow || true
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true

echo "[3/6] Launching $PKG with the debug-only onboarding skip..." | tee -a "$REPORT"
# 冷启动就把 extra 带上。singleTop 下再次 start 会进 onNewIntent，调试包才会开始跳过引导。
adb shell am start -W -n "$PKG/.MainActivity" \
  -a android.intent.action.MAIN -c android.intent.category.LAUNCHER \
  --ez "$SKIP_EXTRA" true | tee -a "$REPORT" || true
LAUNCHED_AT=$SECONDS
sleep 14

if tap_by_label "Wait|Close app" >/dev/null 2>&1; then
  sleep 2
fi

PID="$(adb shell pidof "$PKG" | tr -d '\r' || true)"
echo "App PID after 14s: ${PID:-<NOT RUNNING>}" | tee -a "$REPORT"

echo "[4/6] Waiting until onboarding is gone, then capturing chat and 我的..." | tee -a "$REPORT"
if ! wait_for_page "$MARKER_CHAT"; then
  echo "Chat page was not reachable, or the onboarding sheet is still up." | tee -a "$REPORT"
  visual_ok=0
fi
capture "$OUT_DIR/smoke-home.png"
capture "$OUT_DIR/visual-cute-chat.png"

request_smoke_page account
tap_nav right "我的|Account" || echo "  [tap] account coordinate unavailable; the debug page request still runs" | tee -a "$REPORT"

if ! wait_for_page "$MARKER_ACCOUNT"; then
  echo "Account page (我的) was not reachable, or the onboarding sheet is still up." | tee -a "$REPORT"
  visual_ok=0
fi
capture "$OUT_DIR/smoke-after-tap.png"
capture "$OUT_DIR/visual-cute-me.png"

screens_differ() {
  local left="$1"
  local right="$2"
  local same_message="$3"
  local status=0
  cmp -s "$left" "$right" || status=$?
  if [ "$status" -eq 0 ]; then
    echo "$same_message" | tee -a "$REPORT"
    visual_ok=0
  elif [ "$status" -ne 1 ]; then
    echo "Could not compare $left and $right (cmp status $status)." | tee -a "$REPORT"
    visual_ok=0
  fi
}
screens_differ "$OUT_DIR/visual-cute-chat.png" "$OUT_DIR/visual-cute-me.png" \
  "Chat and 我的 screenshots are byte-identical; the tab change did not land."
screens_differ "$OUT_DIR/visual-cute-chat.png" "$OUT_DIR/smoke-after-tap.png" \
  "smoke-after-tap.png is still the chat frame; the 我的 capture did not happen."

# 主题截图是附加材料。点不中不影响上面的聊天 / 我的结论。
if tap_by_label "外观|Appearance|主题|Theme"; then
  sleep 2
  capture "$OUT_DIR/visual-appearance.png"

  if tap_by_label "怪盗|Phantom"; then
    sleep 2
    adb shell input keyevent KEYCODE_BACK || true
    sleep 2
    request_smoke_page chat
    tap_nav left "对话|Conversation" || true
    sleep 3
    capture "$OUT_DIR/visual-phantom-chat.png"
  fi

  request_smoke_page account
  tap_nav right "我的|Account" || true
  sleep 2
  if tap_by_label "外观|Appearance|主题|Theme"; then
    sleep 2
    if tap_by_label "极简|Minimal|Grok"; then
      sleep 2
      adb shell input keyevent KEYCODE_BACK || true
      sleep 2
      request_smoke_page chat
      tap_nav left "对话|Conversation" || true
      sleep 3
      capture "$OUT_DIR/visual-simple-chat.png"
    fi
  fi
fi

dump_tree || true
cp "$TREE" "$OUT_DIR/smoke-ui-tree.xml" 2>/dev/null || true

echo "[5/6] Checking process health..." | tee -a "$REPORT"
PID_AFTER="$(adb shell pidof "$PKG" | tr -d '\r' || true)"
echo "App PID after visual audit: ${PID_AFTER:-<NOT RUNNING>}" | tee -a "$REPORT"
echo "Seconds since launch: $((SECONDS - LAUNCHED_AT))" | tee -a "$REPORT"

echo "[6/6] Inspecting logcat for crashes/ANRs..." | tee -a "$REPORT"
adb logcat -d -v time > "$LOGCAT" || true

FATAL_COUNT="$(grep -E "FATAL EXCEPTION|ANR in ${PKG}|SIGSEGV.*${PKG}|UnsatisfiedLinkError" "$LOGCAT" | grep -vc "FATAL EXCEPTION: UiAutomation" || true)"
JS_ERR_COUNT="$(grep -cE "Capacitor/Console:.*(Uncaught|TypeError|ReferenceError)" "$LOGCAT" || true)"

echo "Fatal/ANR matches: $FATAL_COUNT" | tee -a "$REPORT"
echo "WebView JS error matches: $JS_ERR_COUNT" | tee -a "$REPORT"

if [ "$FATAL_COUNT" -gt 0 ]; then
  echo "--- Fatal/ANR excerpt ---" | tee -a "$REPORT"
  grep -n -C 5 -E "FATAL EXCEPTION|ANR in ${PKG}|SIGSEGV.*${PKG}|UnsatisfiedLinkError" "$LOGCAT" | head -n 60 | tee -a "$REPORT"
fi

if [ "$JS_ERR_COUNT" -gt 0 ]; then
  echo "--- WebView JS error excerpt ---" | tee -a "$REPORT"
  grep -n -E "Capacitor/Console:.*(Uncaught|TypeError|ReferenceError)" "$LOGCAT" | head -n 30 | tee -a "$REPORT"
fi

if [ -z "$PID" ] || [ -z "$PID_AFTER" ] || [ "$FATAL_COUNT" -gt 0 ] || [ "$visual_ok" -ne 1 ]; then
  echo "RESULT: FAILED" | tee -a "$REPORT"
  exit 1
fi

echo "RESULT: PASSED" | tee -a "$REPORT"
