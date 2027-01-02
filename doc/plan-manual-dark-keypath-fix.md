# plan: 輝度下げキーで Dark に戻らないバグ修正（2027-01-05）

## 目的

ユーザー実機報告「ライトモードにはなるけど、ダークモードに戻らない」を直す。

## 原因（実ログ 1803-1826 行とコードで確定）

`ManualBrightnessModule.onKeyEvent` の輝度再読が
`ManualBrightness.onBrightness(state, b).first` と**状態だけ採って切替指示を捨てている**。
輝度下げキーを押すと:

1. key event 内の再読で `onBrightness` が `(appearance=Dark の状態, Dark 指示)` を返す
2. `.first` だけで状態のみ Dark にコミット（osascript 実行なし・ログにも何も出ない）
3. 以後 pollTick は「状態は Dark」と判断し指示を出さない → システムは Light のまま永久固着

実測整合: 実稼働ログは `Light へ切替` のみ・`Dark へ切替` も `切替失敗` もゼロ。
selftest の偽駆動は輝度低下を `pollTick()` で入れており、この経路（key event 内の再読）を
通さないため検査盲区だった。

## 手順

1. `onKeyEvent` の再読を `applyStep(ManualBrightness.onBrightness(state, b))` に変更
   （指示も applyStep でコミット — pollTick と同じ扱い。失敗時は状態が飛ばないので
     連続失敗カウント・give-up も正しく効く）
2. 検査盲区を潰す: gui-selftest `manualBrightnessFake` に「**key event 経由**の輝度低下 →
   `set dark mode to true` が 1 回」ステップを追加（onKeyEvent(0x3, 0x0B) で駆動）
3. 標準ゲート（core/ui/contract テスト + shell link）→ バンドル → gui-selftest 全緑 →
   常駐再起動（`manualBrightnessEnabled=1` に復元 — 現 0。排他/窓操作で消えた経路は
   selftest 修正済のため再発しないはず・読み戻し確認）
4. kb-auto-appearance §5 に実測事実として追記、PROGRESS の M2 行に不具合修正の一行

## 完了条件

- gui-selftest 全緑（回帰ステップ込み）
- ユーザー実機で「輝度を下げる → Dark に戻る」「最大で離して再長押し → Light」が confirmed

## リスク

- key event 処理中に osascript（最大 5s タイムアウト）が走る可能性: pollTick/holdTick と
  同じ main runloop 上の同期実行で、既存の M1 と同じ挙動（新規の悪化なし）
- autorepeat 中の Down は phaseFor を通るが onBrightness の再読は毎回 — 指示は
  「現在外観と違うときだけ」なので連発しない（core 側でピン済み）
