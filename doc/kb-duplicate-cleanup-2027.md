# kb: 重複調査 2027-01-04（duplicate-code-cleanup・#1〜#6/#8 解消）

目的: 22.7k 行（Kmp main source set）の重複を jscpd + 目視で洗い、ユーザー選択の
#1〜#6・#8 を挙動不変で解消した。意図的な重複 #7（`Evt` 定数表）は保持。

## 解消の形（正の置き場所）

- **外観 osascript + 連続失敗停止 + 単調増加秒** → shell `AppearanceApplier.kt`
  （`applyAppearance`/`readCurrentAppearance`/`monotonicSec`/`MAX_APPLY_FAILURES` の単一ソース）。
  M1/M2 モジュールは `AppearanceApplier(label, onGiveUp)` 経由。**ログ印字は統合元と 1 文字違わず**
  （gui-selftest と実機ログ読みが対象のため、リファクタでも文言は動かさない）
- **dlopen/dlsym 定型** → bind `DlLibrary`（開く・引くだけ。安全側契約と「dlclose しない」教訓はここ 1 箇所）
- **kAXWindows 走査** → `Accessibility.mapAxWindows`（M24-c の所有権契約が 1 箇所になったのが主眼）
- **sharedFrame デコード** → web `SharedFrameDecode.decodeSharedFrame`
- **「チェック+注記」フルマージ grid** → `SettingsFormWindow.checkNoteGrid`
- **block 形 .common タイマー** → `CommonTimers.repeatingCommonTimer`

## 検出で分かったこと

- jscpd（strict/70tok）は import ブロックを.clone として大量に出す（ノイズ）。**実害のある重複は
  「同じ外部システム文字列（AppleScript）を持つコピー」**で、これは token 一致でなく意味一致
  （M2 が M1 のコピー起点・コメントに「M1 と同一文」と自認が残っていた）
- bind demo 検査台同士の末尾一致はテスト系譜 → 既定スコープ外として切り捨て

## 同時に見つかった既存の罠（今回未修正・要対応）

- **gui-selftest の `uimodsSelfTest`（排他检查）が輝度モード設定を refresh なしで OFF にする副作用**
  （「両 OFF 復元」が輝度 ON を復元しない）。そのため **manual ON + 入力監視許可済の機械では
  `manualBrightnessWiring idle=false` が必ず失敗する**（uimods 後に ManualBrightnessModule の
  pollTimer だけ残り、`isPolling == (before && inputsReady)` の不変条件が壊れる）。
  **変更前ビルドでも同一失敗を再現済み（=今回のリファクタ起因でない）**。対応案: uimods 排他检查を
  外観タブ radio と同じ setter 経由（両モジュール refresh 付き）にする
- `batteryConsistent` は 100% 充電時に 1 回失敗→以降成功（visible=true・buttonText 空の起動競合の疑い）。要継続観察
- **`:web:compileKotlinWasmJs` はこの機械で既存不通**: catalog は konpetolin 0.2.5 指定だが
  `~/.m2` に 0.6.0 のみ（0.2.5 の publish 忘れか、m2 掃除で消えた）。web の変更は
  Gradle では検証不能 — konpetolin を 0.2.5 で再 publish するか、catalog bump + `--write-locks`
  （D-31 手順）が先。今回の `decodeSharedFrame` 抽出はレビュー保証のみでコミットした
