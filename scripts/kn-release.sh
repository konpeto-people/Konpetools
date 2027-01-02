#!/usr/bin/env bash
# kn-release.sh — K/N 産 KonpeShell を**本番 bundle ID + 正式署名**でバンドルし、
# 配布 zip まで作る（P3-S2・doc/plan-kmp-p3-cutover.md）。
#
# ══ 使い方 ══
#   bash scripts/kn-release.sh --check     # 開発シェルで可: リンク+バンドル組立+検証のみ（署名しない）
#   bash scripts/kn-release.sh             # **GUI セッション（Terminal.app）でのみ可**: 正式署名 + dist/ zip
#
# ══ 不変の約束 ══
# - 版数は pbxproj の `MARKETING_VERSION` を単一ソースに読む（散在リテラル禁止・タグ/zip 名と一致させる）
# - 正式署名は login 鍵束の鍵が要る → 開発シェル（launchd System domain）では鍵束が見えないため
#   **署名 identity が見つかったときだけ署名を進める**（見つからなければ --check 相当で停止・
#   doc/kb-signing-tcc.md）。GUI セッションで再実行させる
# - 署名後は TeamIdentifier=5VYPKFVQYU / Identifier=app.konpeto.konpetools を**アサート**して
#   間違えた署名・ID のまま zip 化することを防ぐ
# - 成果物は dist/ のみ（`build/` の Swift 正式署名ビルドと demo バンドルには触れない）
# - このスクリプト自体はアプリを**起動しない**（本番 ID の実機確認は plan S3 の手順でやる）
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$SCRIPT_DIR/.." && pwd)"
KMP_DIR="$REPO/Kmp"
source "$SCRIPT_DIR/kn-app-identity.sh"   # 表示名・アイコンの単一ソース読み出し（M31）

BUNDLE_ID="app.konpeto.konpetools"          # 本番 ID（demo `…shell.demo` とは別物）
TEAM_ID="5VYPKFVQYU"
APP_NAME="KonpeTools"                        # 配布 .app 名は正と同じ（LaunchAgent は S4 でパス差し替え）
DIST_DIR="$REPO/dist"

MODE="release"
[ "${1:-}" = "--check" ] && MODE="check"

# --check は**検査専用 ID/名**で組む（本番 ID の無署名バンドルをディスクに残さないため。
# LaunchServices / TCC の解決を汚すと事故りがち — 実機確認は署名済み実体でのみ S3 で行う）
if [ "$MODE" = "check" ]; then
  BUNDLE_ID="app.konpeto.konpetools.check"
  APP_NAME="KonpeToolsCheck"
fi
APP="$DIST_DIR/$APP_NAME.app"

# --- 0a) release モードは署名 identity を先に確認（見つからないなら**本番 ID の無署名
# バンドルをディスクに残さず**早期停止。LaunchServices/TCC 解決の汚染防止）---
# 実測教訓（2026-12-27・GUI ターミナル初走）: 鍵のラベルは
# `Apple Development: <AppleIDメール> (<個人ID>)` で **team ID はラベルに入らない**
# （team は証明書の OU 欄。Xcode の Automatic 署名はそこで照合している）。
# therefore ラベルからは "Apple Development" だけ照会し、team 正しさは
# 署名後の `codesign -dv` TeamIdentifier アサートで保証する。
# 複数あるとき/別種鍵は KN_SIGN_IDENTITY=... で明示上書きできる。
IDENTITY=""
if [ "$MODE" = "release" ]; then
  if [ -n "${KN_SIGN_IDENTITY:-}" ]; then
    IDENTITY="$KN_SIGN_IDENTITY"
  else
    IDENTITY="$(security find-identity -p codesigning -v 2>/dev/null \
      | grep '"Apple Development:' | head -1 \
      | sed -E 's/^.*[0-9A-F]{40} "(.*)"$/\1/' || true)"
  fi
  if [ -z "$IDENTITY" ]; then
    echo "FAIL: codesigning 用 identity が見つからない（開発シェルでは login 鍵束が見えない想定・kb-signing-tcc）。" >&2
    # 鍵束が見えていて「証明書はあるのに identity に出ない」= 秘密鍵切れ/失効の可能性。
    # 証明書ラベルはパス明示 find-certificate でも見えるので切り分けヒントを出す
    CERTS="$(security find-certificate -a -c 'Apple Development' ~/Library/Keychains/login.keychain-db 2>/dev/null \
      | grep '"labl"' | sed 's/.*=//' || true)"
    if [ -n "$CERTS" ]; then
      echo "      証明書ラベルは見えるのに identity に出ない = 秘密鍵が見えない/失効の確認が必要:" >&2
      echo "$CERTS" | sed 's/^/        /' >&2
      echo "      （'security find-identity -p codesigning' で -v 無しも試す。鍵自体は Xcode 再発行 or .p12 インポート）" >&2
    else
      echo "      login 鍵束自体が見えていない可能性（このスクリプトを GUI ターミナルで実行中か確認）" >&2
    fi
    echo "      鍵ラベルの team 表記に依存したくないとき: KN_SIGN_IDENTITY=\"Apple Development: …\" bash scripts/kn-release.sh" >&2
    exit 1
  fi
fi

# --- 0) 版数: pbxproj MARKETING_VERSION を単一ソースに ---
VER="$(grep -m1 'MARKETING_VERSION = ' "$REPO/KonpeTools.xcodeproj/project.pbxproj" \
  | sed -E 's/.*MARKETING_VERSION = ([^;]+);.*/\1/' | tr -d ' ')"
if [ -z "$VER" ]; then
  echo "FAIL: pbxproj から MARKETING_VERSION を読めない" >&2
  exit 1
fi
echo "-- version=${VER}（pbxproj MARKETING_VERSION）"

# --- 1) kexe（Release を**必ず再リンク**・教訓: kn-bundle-shell は Debug kexe を積む）---
( cd "$KMP_DIR" && ./gradlew ":shell:linkKonpeShellReleaseExecutableMacosArm64" --no-daemon -q )
KEXE="$KMP_DIR/shell/build/bin/macosArm64/konpeShellReleaseExecutable/konpeShell.kexe"
[ -x "$KEXE" ] || { echo "FAIL: kexe が無い: $KEXE" >&2; exit 1; }

# --- 2) バンドル骨格（Info.plist キー構成は本番 Resources/Info.plist / demo と踏襲）---
rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources" "$DIST_DIR"
cp "$KEXE" "$APP/Contents/MacOS/$APP_NAME"
chmod +x "$APP/Contents/MacOS/$APP_NAME"
# プレゼン前端（無いと --lt-serve の /p /m /d /h が 501 になる・署名前にコピー）
[ -d "$REPO/Resources/PresentationWeb" ] && ditto "$REPO/Resources/PresentationWeb" "$APP/Contents/Resources/PresentationWeb"
# こんぺっと素材（M29・無いとこんぺっとだけ黙って OFF・demo バンドルと同じ作法）
[ -d "$REPO/Resources/Konpetto" ] && ditto "$REPO/Resources/Konpetto" "$APP/Contents/Resources/Konpetto"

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
	<string>${VER}</string>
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
plutil -lint "$APP/Contents/Info.plist" >/dev/null
printf 'APPL????' > "$APP/Contents/PkgInfo"
echo "-- bundled: ${APP}（CFBundleShortVersionString=${VER}）"

# --- 3) 署名（identity は 0a で解決済み。check モードでは署名しない）---
if [ "$MODE" = "check" ]; then
  echo "OK(--check): バンドル組立まで成功（検査専用 ID ${BUNDLE_ID}・署名・zip は未実施）"
  echo "   正式署名: bash scripts/kn-release.sh   # GUI セッション（Terminal.app）・zip まで"
  exit 0
fi

# --- 4) 正式署名 + アサート ---
echo "-- codesign: $IDENTITY"
codesign --force --options runtime --timestamp --sign "$IDENTITY" "$APP"
codesign --verify --strict "$APP"
INFO="$(codesign -dv "$APP" 2>&1)"
echo "$INFO" | grep -E "Identifier=|TeamIdentifier=|flags=" | sed 's/^/   /'
echo "$INFO" | grep -q "Identifier=$BUNDLE_ID" || { echo "FAIL: Identifier が本番 ID でない" >&2; exit 1; }
echo "$INFO" | grep -q "TeamIdentifier=$TEAM_ID" || { echo "FAIL: TeamIdentifier が本番 team でない" >&2; exit 1; }
echo "$INFO" | grep -q "Identifier=app.konpeto.konpetools.shell.demo" && { echo "FAIL: demo ID が混入" >&2; exit 1; } || true

# --- 5) 配布 zip（ditto — zip/Finder 圧縮は署名・メタデータを壊す・build.sh と同じ作法）---
ZIP="$DIST_DIR/$APP_NAME-$VER-Release.zip"
if [ -e "$ZIP" ]; then
  # Swift 産の過去 zip を上書きしない（S5 の人運用で正式差し替えするまで退避名で出す）
  ZIP="$DIST_DIR/$APP_NAME-$VER-Release-kn.zip"
  echo "-- 同名 zip が既存のため退避名: ${ZIP}（正式な差し替えは S5 の手順で）"
fi
ditto -c -k --keepParent "$APP" "$ZIP"
echo "OK: $ZIP"
echo "次の手（S3 実機確認 → S4 LaunchAgent → S5 添付）:"
echo "  1) 実機確認: open \"$APP\"（本番 ID・**Swift 版は先に終了**・TCC 継承の観察）"
echo "  2) tag 確定後: gh release upload v$VER \"$ZIP\" --clobber"
