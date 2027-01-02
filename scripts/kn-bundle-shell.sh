#!/usr/bin/env bash
# kn-bundle-shell.sh — konpeShell.kexe を .app バンドル化する（P2・司会所有）。
#
# 用途: 常駐 GUI / クリップボード結線の検証は **.app にして open 起動が必須**。
# 開発シェル（launchd System domain）は GUI のペーストボードセッションに繋がらず
# NSPasteboard.general が空・changeCount 常に 0（実測）。AX デモと同じ教訓
# （bundling しないと OS のセッションに乗らない — doc/kb-kotlin-native.md §7）。
#
# 使い方:
#   bash scripts/kn-bundle-shell.sh          # Debug + ad-hoc 署名（開発シェルで可）
#
# ══ TCC 保護の絶対ルール（D-2 / kb-signing-tcc）══
# bundle ID は **app.konpeto.konpetools.shell.demo 固定**。
# 本番 ID `app.konpeto.konpetools` を流用すると現役アプリの TCC 許可が壊れる。改変禁止。
# （設定 plist の suiteName はコード側で明示的に本番 suite を指すため、
#  この demo ID とは独立に Swift 版設定/履歴を参照してよい）
#
# 成果物: Kmp/shell/build/bundle/KonpeShell.app
# ログ:   ~/Library/Logs/KonpeShell/konpeShell.log（open 起動でも追えるよう
#         konpeShell 側で tty でない stdout をファイルへ差し替え済み）
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$SCRIPT_DIR/.." && pwd)"
KMP_DIR="$REPO/Kmp"
source "$SCRIPT_DIR/kn-app-identity.sh"   # 表示名・アイコンの単一ソース読み出し（M31）
CONFIG="${CONFIG:-Debug}"
KEXE="$KMP_DIR/shell/build/bin/macosArm64/konpeShell${CONFIG}Executable/konpeShell.kexe"

APP_NAME="KonpeShell"
BUNDLE_ID="app.konpeto.konpetools.shell.demo"   # ← 本番 ID 流用禁止（TCC 破壊）
VERSION="0.0.1-demo"
OUT_DIR="$KMP_DIR/shell/build/bundle"
APP="$OUT_DIR/$APP_NAME.app"

# --- 0) ビルド（無ければ作る）---
if [ ! -x "$KEXE" ]; then
  echo "-- kexe が無いのでビルド: :shell:linkKonpeShell${CONFIG}ExecutableMacosArm64"
  ( cd "$KMP_DIR" && ./gradlew ":shell:linkKonpeShell${CONFIG}ExecutableMacosArm64" --no-daemon ) | tail -n 3
fi

# --- 1) バンドル骨格 + 実行ファイル ---
rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
cp "$KEXE" "$APP/Contents/MacOS/$APP_NAME"
chmod +x "$APP/Contents/MacOS/$APP_NAME"

# --- 1b) フロント成果物（コミット済み Resources/PresentationWeb・Swift .app と同経路）---
# 無いと --lt-serve で /p /m /d /h が 501（missingBuild）になる。署名前にコピーすること（A R2 引き継ぎ）
[ -d "$REPO/Resources/PresentationWeb" ] && ditto "$REPO/Resources/PresentationWeb" "$APP/Contents/Resources/PresentationWeb"

# --- 1c) こんぺっと素材（M29・Resources/Konpetto/konpetto.png 差し替えだけで差し替わる）---
# 無いとこんぺっと機能だけ黙って OFF（KonpettoModule がログを出す）。PresentationWeb と同じ作法
[ -d "$REPO/Resources/Konpetto" ] && ditto "$REPO/Resources/Konpetto" "$APP/Contents/Resources/Konpetto"

# --- 2) Info.plist（LSUIElement 常駐型。キー構成は本番 Resources/Info.plist 踏襲）---
# 表示名・アイコンは gradle.properties 出し（M31・AppIcon.icns はここで組む）
kn_bundle_identity "$APP"
cat > "$APP/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
	<key>CFBundleDevelopmentRegion</key>
	<string>ja</string>
	<key>CFBundleExecutable</key>
	<string>${APP_NAME}</string>
	<key>CFBundleIdentifier</key>
	<string>${BUNDLE_ID}</string>
	<key>CFBundleInfoDictionaryVersion</key>
	<string>6.0</string>
	<key>CFBundleName</key>
	<string>${APP_NAME}</string>
	<key>CFBundlePackageType</key>
	<string>APPL</string>
	<key>CFBundleShortVersionString</key>
	<string>${VERSION}</string>
	<key>CFBundleVersion</key>
	<string>1</string>
	<key>LSMinimumSystemVersion</key>
	<string>12.0</string>
	<key>LSUIElement</key>
	<true/>
	<key>NSPrincipalClass</key>
	<string>NSApplication</string>
${PLIST_IDENTITY_KEYS}
</dict>
</plist>
PLIST
plutil -lint "$APP/Contents/Info.plist"
printf 'APPL????' > "$APP/Contents/PkgInfo"

# --- 3) 署名（hardened runtime・**正署名優先**: Apple Development identity が使えれば
#     TeamIdentifier 付きで署名する。ad-hoc だと TCC（入力監視など）が cdhash 照合になり
#     再ビルドのたび許可が剥がれる（kb-auto-appearance §5 の教訓）。identity 不在環境だけ
#     ad-hoc にフォールバック ---
SIGN_IDENTITY="$(security find-identity -v -p codesigning 2>/dev/null |
  grep 'Apple Development' | grep -v 'REVOKED' | head -1 | awk '{print $2}' || true)"  # 0 件は grep 非検出→|| true で ad-hoc Fallback へ（pipefail との合わせ技・M31 実測）
if [ -n "$SIGN_IDENTITY" ]; then
	codesign --force --sign "$SIGN_IDENTITY" --options runtime "$APP" &&
		echo "-- codesign: Apple Development ${SIGN_IDENTITY:0:12}…（identity 照合・再ビルドで TCC 不変）"
else
	codesign --force --sign - --options runtime "$APP" &&
		echo "-- codesign: ad-hoc フォールバック（再ビルドのたび入力監視の入れ直しが必要）"
fi
codesign --verify --strict "$APP" && echo "-- codesign --verify: OK"
codesign -dv "$APP" 2>&1 | grep -E "Identifier|flags" | sed 's/^/   /'

echo ""
echo "bundled: $APP"
echo "常駐起動:  open \"$APP\""
echo "検査:      open \"$APP\" --args --clip-selftest   # then: cat ~/Library/Logs/KonpeShell/konpeShell.log"
echo "           open \"$APP\" --args --gui-selftest"
