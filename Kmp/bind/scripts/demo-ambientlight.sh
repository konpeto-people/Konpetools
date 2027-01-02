#!/usr/bin/env bash
# M30 検査台（周囲光センサー）: ビルド → 1 回読み（available/lux 実測印字）→ 1000 回リークループ。
# 使い方: bash Kmp/bind/scripts/demo-ambientlight.sh
# プレフライト判断: `available=true` と実 lux がこの機械の ALS 実在の根拠（M30 plan 手順 0）。
# センサー非搭載機は available=false lux=null が正常系（demo-ps のバッテリー無し機と同じ）。
# GREEN 門 = シンボルロード成立（symbols ok=true）+ イベント +1 解放の leakcheck PASS。
set -euo pipefail

BIND_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KMP_DIR="$(cd "$BIND_DIR/.." && pwd)"
KEXE="$BIND_DIR/build/bin/macosArm64/bindAmbientDemoDebugExecutable/bindAmbientDemo.kexe"
LOG_DIR="$BIND_DIR/build/p1-logs"
LOG="$LOG_DIR/demo-ambientlight.log"
mkdir -p "$LOG_DIR"
: >"$LOG"

log() { echo "$@" | tee -a "$LOG"; }

log "== build =="
( cd "$KMP_DIR" && ./gradlew :bind:linkBindAmbientDemoDebugExecutableMacosArm64 --no-daemon ) 2>&1 |
  tail -n 3 | tee -a "$LOG"

log ""
log "== ALS 読み + リーク検査（1000 回） =="
"$KEXE" 1000 2>&1 | tee -a "$LOG"

log ""
grep -q "symbols ok=true" "$LOG" && grep -q "leakcheck PASS" "$LOG" &&
  { log "demo-ambientlight: GREEN（available はログの available= 行で判定）"; exit 0; }
log "demo-ambientlight: RED"; exit 1
