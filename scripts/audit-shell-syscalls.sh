#!/usr/bin/env bash
# K23-4 T4 常設監査: shell 製品コードの「非 UI のシステム呼び」直呼びを宣言済み例外と照合する。
# 基準（AGENTS 設計規則「系呼びの境界」）: UI (AppKit/Cocoa) は shell/ui 直呼び可。
# 非 UI の系呼び（socket/net・プロセス・launchctl・IOKit 等）は bind/core facade 経由。
# 例外は「AppKit ループ機構・ログ・プロセス寿命・UI 隣接入力合成」に限定し理由付きで宣言する。
# 新しい系呼びを製品コードへ足したら、bind/core へ寄せるか、ALLOW に理由コメント付きで追加すること。
#
# 使い方: bash scripts/audit-shell-syscalls.sh   （違反 0 で exit 0・違反があれば exit 1）
set -u
cd "$(dirname "$0")/.."

# 自己検証ファイルは product 経路でないので監査対象外（K23-4 T1 で分離済・
# TileTimingMain はタイル計測 bench main（--tile-timing 自走検査））
EXCLUDE='GuiSelfTest\.kt|MemProbe\.kt|TileTimingMain\.kt'

# 宣言済み例外（UI/Cocoa 以外で許容する系呼び・順不同）:
#  dispatch_* / DISPATCH_*  … GCD main queue 予定（D-4・AppKit ループ機構と同型）
#  NSObject / sel_registerName … ObjC runtime 接着（target-action selector・AppKit 機構）
#  fflush / stdout          … ログ stdout 配管
#  freopen / setvbuf / _IOLBF / fstat / S_IF / mkdir … Main.kt のログ freopen 寿命配管
#  posix.write              … 診断 stderr 生出力（fd 直書き・`posix.write` で文脈限定）
#  getenv                   … 環境変数（HOME/PORT/PUBLIC_BASE_URL）
#  usleep                   … 終了フックの有界待ち
#  signal / SIGTERM / SIGINT … プロセス寿命ハンドラ（SIGTERM autosave・所有者は shell）
#  getpid                   … AX 自己照射ガードの pid 比較（TilingModule・実測前提の安全側）
#  proc_ / PROC_            … 常駐 footprint 計測（TilingModule selftest companion・製品経路外）
#  CGEvent / kCG            … 自動 ⌘V の入力合成（AppKit 入力機構と同経路・UI 隣接）
#  CFRunLoop / kCFRunLoop   … RunLoop wait（AppKit ループ機構・UpdateModule 待受/終了ドレイン）
#  isatty / posix.stat       … Main.kt stdout 種別判定（ログ freopen 配管の続き）
ALLOW='dispatch_|DISPATCH_|NSObject|sel_registerName|fflush|freopen|setvbuf|_IOLBF|fstat|S_IF|mkdir|stdout|posix\.write|posix\.stat|isatty|getenv|usleep|signal|SIGTERM|SIGINT|getpid|proc_|PROC_|CGEvent|kCG|CFRunLoop|kCFRunLoop'

FOUND=$(grep -rn "^import platform\.\|platform\.\(posix\|darwin\|osx\|IOKit\|CoreGraphics\)\." \
  Kmp/shell/src/macosArm64Main --include='*.kt' \
  | grep -vE "$EXCLUDE" \
  | grep -vE "platform\.(AppKit|Foundation)")

VIOL=$(printf '%s\n' "$FOUND" | grep -vE "$ALLOW" || true)

if [ -n "$VIOL" ]; then
  echo "audit-shell-syscalls: 未宣言の系呼び直呼び（bind/core へ寄せるか ALLOW に理由付きで追加）:"
  printf '%s\n' "$VIOL"
  exit 1
fi
echo "audit-shell-syscalls: OK（製品コードの非 UI 系呼び直呼び = 宣言済み例外のみ）"
