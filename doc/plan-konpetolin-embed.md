# plan-konpetolin-embed — 基盤を konpetolin へ切り替え、内蔵成果物配りを規約化する（M27）

立案: 2026-12-29（ユーザー依頼「konpetools も konpetolin を用いたプロジェクトとしたい。
プレゼン機能も konpetolin 化したい。内蔵用途なので追加開発が必要かも」）。
**親計画は konpetolin 側 `doc/plan-p8-konpetools-embed.md`**（D-P8a〜d 承認済）。本書は本リポジトリ側の实施計画。

## 目的

- `:web` の基盤依存を **wasm-dom 0.3.0（ブランチ feature/present-bridge-apis の mavenLocal
  ローカルリリース）→ konpetolin-dom 0.2.4** に切り替える。橋 9 文件は konpetolin-dom と
  バイト一致（konpetolin `doc/kb-present-bridge-parity.md`）で、移植は package 読替だけ
- 内蔵成果物（`Resources/PresentationWeb`）の配りを **konpetolin の規約プラグイン
  `app.konpetolin.embed`** に委譲する（`syncEmbeddedDist` / `checkEmbeddedDist`。
  契約は konpetolin `doc/kb-embed-mode.md`）。`check-web-artifact.sh` は照合専用へ痩せる
- wasm-dom への最後の依存を消す（wasm-dom 退役の最終障害がここで閉じる）

## 手順と実績（2026-12-29）

1. catalog: `wasm-dom` 削除 → `konpetolin = "0.2.4"`（`app.konpeto.konpetolin:konpetolin-dom`）。
   settings pluginManagement に `includeBuild("../../konpetolin/embed-gradle")` ✅
2. `:web` import 読替 `app.konpeto.konpetomoide.webapp.*` → `app.konpetolin.*`（15 文件・機械的）✅
3. `konpetolinEmbed` 配線（outputDir=`Resources/PresentationWeb`・excludes=`*.map`・provenance）✅
4. 成果物再生成（`syncEmbeddedDist`）→ 来歴 SOURCE.txt 更新。**想定どおりの漂移**:
   wasm の content-hash 名が変わり（`aedaf…`→`98489…`）、サイズ -1411B
   （座標文字列 `app.konpetolin.*` が旧 `app.konpeto.konpetomoide.webapp.*` より短い＝実体同一の根拠）✅
5. ゲート: `:contract`/`:core`/`:ui` macosArm64Test 緑 ✅・`check-web-artifact`（= `checkEmbeddedDist`）
   決定的一致 ✅・`check-api` **pass=180 fail=0** ✅・`check-browser` **pass=51 skip=0 fail=0** ✅
   （本書下の「実測」参照）
6. **ユーザー実機（F-KJS §5-5 の 10 項目相当）** — ここで ✅（progress-flow 準拠）

## 完了条件

- `Kmp/` に wasm-dom 座標が残らない（catalog・lockfile・コメント）
- 上のゲート全緑 + **ユーザー実機 OK**
- DESIGN D-30（供給元 konpetolin・D-26 改訂）と AGENTS の検査台記述が実態と一致

## リスク

- wasm の content-hash 名は毎回変わる前提でホスト側を見る（静的提供者は `assets/<hash>.wasm` を
  そのまま配る設計で名前に依存しない。`web.js` が同じビルドの名前を指すので不変）
- `--lt-webroot` の検査が本次の実機ゲートと同じ成果物を配る（本番 bundle 経路との差は
  webroot の出所だけで、その diff は plugin の check が保証）
