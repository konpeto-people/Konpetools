#!/usr/bin/env bash
# コミット済みフロント成果物の再ビルド検証（レビュー#9 系譜・M26 P4 で Kotlin/Wasm 版へ・2026-12-29〜）。
#
# `Resources/PresentationWeb`（.app に同梱される実体）は**コミットされたビルド成果物**で、
# ソースとのズレを守る口はこのスクリプト。2026-12-29 の konpetolin 参入（P8）で
# **検証の中身は konpetolin の規約プラグイン `checkEmbeddedDist` に委譲**した
# （正規化レイアウト・SOURCE.txt 除外・差分報告はプラグインの唯一の定義。使い方の契約は
# konpetolin `doc/kb-embed-mode.md`）。
# 前提条件:
#  - konpetolin 0.2.4 が mavenLocal に在ること（D-26 改訂・../konpetolin で
#    ./gradlew build publishToMavenLocal 済みであること。無いと Gradle 解決で落ちる）
#  - 決定的ビルド（M26 P1 実測: 再ビルド差分ゼロ）。差分が出たら**勝手に上書きせず**、
#    なぜズレたかをレビューすること（来歴 SOURCE.txt が崩れている）
#
# 実行: bash scripts/check-web-artifact.sh   （署名不要。開発シェルで可）
set -euo pipefail
cd "$(dirname "$0")/.."
cd Kmp
./gradlew --no-daemon :web:checkEmbeddedDist
