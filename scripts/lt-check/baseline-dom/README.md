# P0-5 React 版 DOM ベースライン（M26・doc/plan-presentation-wasm-dom.md）

React 版（旧 `Web/presentation`・M26 P5 で退役。**来歴は git 履歴・タグ `web-wasm-cutover-2026-12-29` 以前**）を
headless Chrome で 4 ルート描画した outerHTML スナップショット。この HTML 自体が契約の実測基準として残る（再取得不要）。
P2-8「DOM スナップショット照会」の照合基準（**契約一致が必須・完全一致は努力目標** — reconciler 不在で
属性順・余白 class・input の value **属性**（React は属性として描画 / wasm は property 設定で outerHTML に
出ない）などの構造的差は分類して `doc/web-dom-contract.md` 側へ反映する）。

- 撮影: 2026-12-29（P0-5）/ 状態は撮影時の座談会状態（議題 1・onair・コメント 2 など）—
  **動的な件数・時刻・トークンは照合時に正規化して比較する**
- `/tmp/rt-dom-snapshot-*.html` の残骸は消えうるためリポジトリへ永続化（2026-12-29）
