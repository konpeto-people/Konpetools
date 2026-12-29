#!/usr/bin/env bash
# コミット済みフロント成果物の再ビルド検証（レビュー#9 系譜・M26 P4 で Kotlin/Wasm 版へ・2026-12-29〜）。
#
# `Resources/PresentationWeb`（.app に同梱される実体）は**コミットされたビルド成果物**で、
# ソースとのズレを守る口はこのスクリプト（旧 bun 版の Gradle 版置換。bun 不要になった）。
# 前提条件:
#  - wasm-dom 0.3.0 が mavenLocal に在ること（D-26 exact 固定。~/github/wasm-dom を
#    kotlin 2.4.21 で ./gradlew publishToMavenLocal 済み。無いと Gradle 解決で落ちる）
#  - 決定的ビルド（M26 P1 実測: 再ビルド差分ゼロ）。差分が出たら**勝手に上書きせず**、
#    なぜズレたかをレビューすること（来歴 SOURCE.txt が崩れている）
#
# 実行: bash scripts/check-web-artifact.sh   （署名不要。開発シェルで可）
set -euo pipefail
cd "$(dirname "$0")/.."
cd Kmp
./gradlew --no-daemon :web:wasmJsBrowserDistribution
DIST=web/build/dist/wasmJs/productionExecutable
[ -f "$DIST/web.js" ] || { echo "ビルド成果物が無い: $DIST"; exit 2; }
# dist はフラット（index.html + web.js + styles.css + *.wasm）、PresentationWeb は
# サーバの静的配付レイアウト（index.html 直下 + assets/**）。同じ形へ正規化して差分を取る
TMP="$(mktemp -d /tmp/rt-web-artifact-XXXXXX)"
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$TMP/assets"
cp "$DIST/index.html" "$TMP/"
cp "$DIST/web.js" "$DIST/styles.css" "$DIST"/*.wasm "$TMP/assets/"
# SOURCE.txt は来歴メモ（ビルド成果物ではない）なので diff から除外
if diff -r --exclude=SOURCE.txt "$TMP" ../Resources/PresentationWeb; then
  echo "OK: コミット済み成果物は Kotlin/Wasm ビルドと一致（wasm-dom 0.3.0 exact・決定的ビルド）"
else
  echo "不一致: Resources/PresentationWeb がビルド結果と違う。"
  echo "上書きする前にズレの理由を確認すること（Kmp/web の変更に対する再コピー漏れか、"
  echo "wasm-dom / kotlin ツールの漂移。SOURCE.txt の来歴を更新して再コミット）"
  exit 1
fi
