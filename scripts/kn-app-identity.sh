#!/usr/bin/env bash
# kn-app-identity.sh — アプリ表示名・アイコンの単一ソース読み出し（M31・doc/plan-app-name-icon-bake.md）。
# kn-bundle-shell.sh / kn-release.sh から source する。値の正は **Kmp/gradle.properties の
# konpetolin オプション名**（`konpetolin.icon` / `konpetolin.pwa.name`・konpetolin 0.8.0 と同名）。
# bash 側は「同じ名前のプロパティを読む」だけで、名前・画像の複製を持たない。

# gradle.properties から 1 キーを読む（Properties 形・前後空白と CR を落とす）。
kn_gradle_prop() { # $1=properties ファイル $2=key
  [ -f "$1" ] && sed -n "s/^[[:space:]]*$2[[:space:]]*=[[:space:]]*//p" "$1" \
    | head -1 | sed 's/[[:space:]]*$//' | tr -d '\r' || true
}

# `\uXXXX` エスケープを復号する。gradle.properties は ISO-8859-1 読み（java.util.Properties 仕様）で
# 日本語値はエスケープで書くのが正のため（そのままの生文字で書くと文字化けして焼かれる実測・M31）。
kn_unescape_unicode() {
  printf '%s' "$1" | perl -CSD -pe 's/\\u([0-9a-fA-F]{4})/chr hex $1/ge'
}

# バンドルへ表示名・アイコンを配る: AppIcon.icns を組んで $1/Contents/Resources へ置き、
# Info.plist heredoc に挿入する 2 キーを PLIST_IDENTITY_KEYS に組む。
# 未指定・元画像不在は**警告してキー無し**（ビルドは落とさない・アイコンプラグインと同じ作法）。
# @in  $1=.app バンドルパス（Contents/Resources が存在すること）
# @out DISPLAY_NAME / PLIST_IDENTITY_KEYS
kn_bundle_identity() { # $1=bundle path (.app)
  local props="$KMP_DIR/gradle.properties" icon icon_dir icon_abs s d iconset
  DISPLAY_NAME="$(kn_unescape_unicode "$(kn_gradle_prop "$props" konpetolin.pwa.name)")"
  icon="$(kn_gradle_prop "$props" konpetolin.icon)"
  PLIST_IDENTITY_KEYS=""
  if [ -n "$DISPLAY_NAME" ]; then
    PLIST_IDENTITY_KEYS="	<key>CFBundleDisplayName</key>
	<string>${DISPLAY_NAME}</string>"
  fi
  if [ -n "$icon" ]; then
    # 相対は :web（Kmp/web）プロジェクト dir 基準（konpetolin.icon プラグイン規約と同じ解決先）
    icon_dir="$(cd "$KMP_DIR/web/$(dirname "$icon")" 2>/dev/null && pwd || true)"
    icon_abs="${icon_dir:+$icon_dir/$(basename "$icon")}"
    if [ -n "$icon_abs" ] && [ -f "$icon_abs" ]; then
      iconset="$(mktemp -d)/AppIcon.iconset"
      mkdir -p "$iconset"
      for s in 16 32 128 256 512; do
        d=$((s * 2))
        # -s format png 必須: sips は元画像の形式を保持するため、.png 名前でも JPEG データに
        # なって iconutil が失敗した（実測・M31）
        sips -s format png -z "$s" "$s" "$icon_abs" --out "$iconset/icon_${s}x${s}.png" >/dev/null
        sips -s format png -z "$d" "$d" "$icon_abs" --out "$iconset/icon_${s}x${s}@2x.png" >/dev/null
      done
      iconutil -c icns "$iconset" -o "$1/Contents/Resources/AppIcon.icns"
      rm -rf "$(dirname "$iconset")"
      PLIST_IDENTITY_KEYS="${PLIST_IDENTITY_KEYS}
	<key>CFBundleIconFile</key>
	<string>AppIcon</string>"
      echo "-- AppIcon.icns: ${icon_abs} → Contents/Resources/AppIcon.icns"
    else
      echo "WARN: konpetolin.icon の元画像がありません（アイコン無しで組みます）: $icon" >&2
    fi
  fi
}
