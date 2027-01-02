#!/usr/bin/env bash
# M2 検査台（画面輝度 + 明るさキー tap）: ビルド → 輝度実読 → tap 作成 → N 秒間 イベント実測。
# 使い方: bash Kmp/bind/scripts/demo-brightness.sh [secs]（既定 20・実行中に brightness キーを実押し）
# 判断材料:
#   - `symbols ok=true builtin=true brightness=<0..1>` … DisplayServicesGetBrightness 実読（GREEN 門）
#   - `tap ok=true|false`    … CGEventTap 作成の TCC 実態（false でも落ちない=安全側確認）
#   - `event ...` 行          … press/repeat/release の subType/flags 実値（M2 状態機械の仕様確定用）
# 注意: dev shell の kexe は TCC 帰属が端末（Terminal）側。tap ok=false のときは
#       端末のプライバシー設定（入力監視/アクセシビリティ）か、.app 経由の実機確認へ進む。
set -euo pipefail

BIND_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KMP_DIR="$(cd "$BIND_DIR/.." && pwd)"
KEXE="$BIND_DIR/build/bin/macosArm64/bindBrightnessDemoDebugExecutable/bindBrightnessDemo.kexe"
LOG_DIR="$BIND_DIR/build/p1-logs"
LOG="$LOG_DIR/demo-brightness.log"
mkdir -p "$LOG_DIR"
: >"$LOG"

log() { echo "$@" | tee -a "$LOG"; }

log "== build =="
( cd "$KMP_DIR" && ./gradlew :bind:linkBindBrightnessDemoDebugExecutableMacosArm64 --no-daemon ) 2>&1 |
  tail -n 3 | tee -a "$LOG"

log ""
log "== 輝度実読 + tap ${1:-20} 秒（この間 brightness up/down キーを実押ししてください） =="
"$KEXE" "${1:-20}" 2>&1 | tee -a "$LOG"

log ""
grep -q "symbols ok=true builtin=true" "$LOG" &&
  { log "demo-brightness: GREEN（reader 実読 OK。tap ok= と event 行はログで人手判定）"; exit 0; }
log "demo-brightness: RED（symbols/内蔵ディスプレイ確認）"; exit 1
