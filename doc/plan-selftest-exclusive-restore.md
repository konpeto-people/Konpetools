# plan: gui-selftest の排他設定復元バグ修正（2027-01-04）

## 目的

`--gui-selftest` の `autoAppearanceWiring` 検査が**実金庫を壊す**バグを直す。
実測症状（重複調査第 2 ラウンドで顕在化・kb-duplicate-cleanup-2027 §既存の罠）:

1. `settings.autoAppearanceEnabled = true`（実ストア書き）が core 排他 setter
   （`AppSettings`・ON にすると相手を OFF）で **`manualBrightnessEnabled` を実 plist で 1→0** にする。
   戻しは auto キーのみで、manual は 0 のまま永続する（ユーザー設定の破損）
2. `manualBrightness.refresh()` を呼ばないため、ManualBrightnessModule の Timer だけが残り、
   後続の `manualBrightnessWiring` が `idle=false` で必ず失敗する（変更前ビルドで再現実証済）

対の `manualBrightnessWiring` ブロック（GuiSelfTest）は両キー保存・restore 順・両 refresh で
正しく実装済み。**auto 側を同じ型に揃えるのが本タスク**（新規設計なし）。

## 手順

1. GuiSelfTest `autoAppearanceWiring` run ブロックを `manualBrightnessWiring` と対称化する:
   - 開始時に `manualBrightnessEnabled` も保存（`manualBefore`）
   - ON 化後・戻し後に **両モジュール refresh**（実結線=窓ラッパと同じ同期順 auto→manual）
   - `restoredOk` にストア両キーの一致を含める（manual ブロックと同形）
2. 検証（標準ゲート）: core/ui/contract テスト + shell link → バンドル →
   `--gui-selftest` を **`manualBrightnessEnabled=1` の状態で**走らせ、
   - `manualBrightnessWiring ok=true`（idle=false が消えること）
   - selftest 終了後も `defaults read … manualBrightnessEnabled` が **1 のまま**
   - `shell-gui: PASS`（既存失敗 0 の状態へ）
3. kb-duplicate-cleanup-2027 の「既存の罠」を**犯人訂正**（uimodsSelfTest ではなく
   autoAppearanceWiring・uimods は Memory store で無罪）し、PROGRESS の関連ドキュメント整備。

## 完了条件

- gui-selftest 全項目緑（batteryConsistent の起動競合 1 発は観察継続・本タスク対象外）
- selftest 後に輝度モード設定が 1 のまま残る（= 実設定非破壊の实证）
- ✅ はユーザー実機確認後

## リスク

- refresh 追加で Timer の張り/剥がしが 1 往復増える → 検査末尾で両 refresh するため
  終態はストアと一致（manual ブロックで同型の安全性を実証済み）
- 検査項目数は不変（既存 check の中身変更のみ・`brightnessKeyTable` ピンは前回導入済み）
