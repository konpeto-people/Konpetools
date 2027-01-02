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

## 第 2 ラウンド（同日・「今回追加したソース」限定・新番号 #1〜#5）

第 1 ラウンドで新建/変更した 21 ファイルを再スキャン。解消先:

- **bind 警告 1 回** → `DlLibrary.kt` 同ファイルの `OneTimeWarn(prefix)`（Ambient/Display 共有・
  印字形式は統合元と同一 `println("$prefix $message")`）
- **「停止中: 切替失敗…」ライブ行** → `AppearanceApplier.statusLineStopped()`（適用ロジックは
  第 1 ラウンドで一本化したのに**文言だけ 2 箇所に残っていた**のが今回の主眼）
- **輝度キー表の層跨ぎ二重定義（#3）** → **据え置き+公開+テストピン**（ユーザー裁定①）。
  合算集合を両経路に使い回すと **raw 経路の keyCode 2/3 = D/E キーが輝度キー誤発火**する。
  bind に `NX_BRIGHTNESS_KEY_CODES`(2/3) と `RAW_BRIGHTNESS_KEY_CODES`(144/145) を**経路別公開**し、
  gui-selftest `brightnessKeyTable` が core 集合との一致をピン止め（実測 bind=core=[2,3,144,145]）
- **lux スライダー/値ラベル** → `SettingsFormWindow.luxSlider(selectorName, onCommit)` + `luxValueLabel()`
  （selector 名 `konpeSettingsDarkLuxSlider:` 等は installTargetAction の再利用名なので一字不変）
- **偽 System Events（gui-selftest）** → ファイル末 `fakeSystemEvents(calls)` ファクトリ

## 第 3 ラウンド（2027-01-05・「第 2 ラウンド以降の追加ソース」限定・#1/#2 解消）

- **#1 wiring 検査ブロック対** → `wiringRoundTrip(...)`（GuiSelfTest ファイル末）に集約。
  auto/manual の 2 ブロックは plan-selftest-exclusive-restore で同型化した結果「両キー保存 →
  不変条件 ×3 時点 → 主キー先・相手後の復元 → 両 refresh」の契約が完全一致になり、**そもそも
  片手実装の漂移が構造的に起きない**形にした（実バグ化の実証済みリスク）。印字文言は従来どおり
  （`sensor=`/`inputsOn=` は detail lambda 側で維持）。復元 refresh 順だけ auto→manual に統一
  （終態は同一）
- **#2 偽 Light 長押し手順** → run 内 `driveLightHold(t0, afterArm)`（arm 直後の計測口つき）。
  回帰ステップで 2 度必要になった手順の 6 行コピーを一点化
- **#3 bind `ensureLoaded()` 骨格は据え置き**（ユーザー承認）: シンボル数 3 vs 1・型付き
  CPointer フィールドをやめると Map 検索+キャストでコンパイル時担保を失う。DlLibrary/OneTimeWarn
  で共有部は既に集約済みで、残りは意味のある近似
- jscpd（60 tok・対象 9 ファイル）は KDoc 2 行一致 1 件（`selfTest*Report` の `@return` 文）のみ。
  本文は別物で実害なしとして切り捨て

## 同時に見つかったバグ（→ `doc/plan-selftest-exclusive-restore.md` で同日修正）

- **gui-selftest `autoAppearanceWiring` の片手復元が実金庫を壊す**（初見時 uimodsSelfTest と誤帰属、
  訂正: uimods は MemoryKeyValueStore 基で無罪）。実ストアへ `autoAppearanceEnabled=true` を書くと
  core 排他 setter が `manualBrightnessEnabled` を 1→0 に消すのに、戻しは auto キーのみ・
  `manualBrightness.refresh()` なし。結果 ①**輝度モード設定が selftest ごとに実 plist で消失**
  ②ManualBrightnessModule の Timer だけ残り次検査 `manualBrightnessWiring idle=false` が必ず失敗。
  対の manualBrightnessWiring ブロック（両キー保存・restore 順・両 refresh）が既に正しかったので、
  auto 側を同型に揃えて解決。**修正実測**: gui-selftest 34 項目全緑・selftest 後も金庫 manual=1 不変
- `batteryConsistent` は 100% 充電時に 1 回失敗→以降成功（visible=true・buttonText 空の起動競合の疑い）。要継続観察
- **`:web:compileKotlinWasmJs` はこの機械で既存不通**: catalog は konpetolin 0.2.5 指定だが
  `~/.m2` に 0.6.0 のみ（0.2.5 の publish 忘れか、m2 掃除で消えた）。web の変更は
  Gradle では検証不能 — konpetolin を 0.2.5 で再 publish するか、catalog bump + `--write-locks`
  （D-31 手順）が先。今回の `decodeSharedFrame` 抽出はレビュー保証のみでコミットした
