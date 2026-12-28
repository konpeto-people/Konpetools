#!/bin/zsh
# Kotlin/Native（Kmp/）ビルド口（plan-kotlin-native-migration P0・司会専用）。
# 開発シェルでそのまま実行できる（ad-hoc な kexe 生成まで。正式署名の .app 化は
# GUI セッション制約が従来どおり残る — doc/kb-signing-tcc.md）。demo 用バンドルは kn-bundle-shell.sh、本番は kn-release.sh。
#
# 使い方:
#   ./scripts/kn-build.sh                      # = `./gradlew build`（3 モジュール compile+link+test）
#   ./scripts/kn-build.sh :core:build          # モジュール指定（agent は自分の :module: だけをビルドする）
#   ./scripts/kn-build.sh run-stubs            # P0 のスタブ 3 本を起動して終了することを確認
#   追加引数はそのまま gradle へ渡す（agent は `--no-daemon` を付けること — plan のビルド競合）
#
# 成果物: Kmp/<mod>/build/bin/macosArm64/<binary名>{Debug,Release}Executable/<binary名>.kexe
set -e
cd "$(dirname "$0")/.."
cd Kmp

if [ "${1:-}" = "run-stubs" ]; then
  # K23-4: P0 スタブ 3 本（konpeCoreDemo/konpeBindDemo/konpeUiDemo）は退役済。
  # link 検証は :shell:linkKonpeShell* で実製品経路として常時行われる。
  # 検査は gui-selftest / :core:macosArm64Test / Kmp/bind/scripts/demo-*.sh を使うこと。
  echo "run-stubs は退役（stub 削除済・K23-4）。検査口: gui-selftest / macosArm64Test / bind demo スクリプト"
  exit 0
fi

./gradlew "${@:-build}"
