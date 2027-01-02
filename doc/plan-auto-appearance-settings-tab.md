# M30 M1b — 自動外観をメニューゼロ化し設定窓「外観」タブへ

## 目的（ユーザー要望 2027-01-03・M1 実機 OK の続投）

- メニューバーの「自動外観…」submenu を**撤去**し、自動外観の出入りを設定窓の
  **「外観」タブ**へ移す（メニュー項目を一つも出さない）
- タブの内容: 機能 **ON/OFF チェック** / **Dark・Light 両閾値 lux をスライダー指定** /
  **現状 lux のライブ行**（較正用に、OFF でも窓を開けている間の実測値が出る）

## 設計裁定

- 設定キーは M1 の 3 キーをそのまま使用（移行不要・既定値も不変）
- スライダーは**対数スケール**: lux 域 1..20000 を線形スライダーだと低 lux
  （机上前 44 lux 実測・プリセット域 40..420）で 1px が数十 lux に相当し較正不能。
  `lux = 10^(pos/250)`（pos 0..1075 → lux 1..≈20000）の写像を **core `AutoAppearance`**
  の純関数に置く（単一政策源・テスト可）。ui は core を直接 import してよい（D-9 境界は shell→ui→core）
- スライダー確定はドラッグ終了時（`continuous=false`）— ドラッグ中に plist を殴らない。
  値ラベルは「180 lux」の実値表示（F1 の plain 文字列方針の続投）
- ライブ行は**窓が表示中の間だけ 1s Timer でセンサーを直読み**（結線の Timer とは無関係、
  OFF でも効く=較正用途）。センサー不可・停止中は文言で出す —
  M1 実測の教訓（停止後の凍結値表示が「センサー故障」と誤読された・kb-auto-appearance §4）
- プリセット 2 段はスライダーに吸収され**廃止**（core `Preset`・module `setPreset`・メニュー経路を削除。
  実 lux は設定キーに焼かれるので既存の保存値はそのまま有効）

## 手順

1. **core**: `AutoAppearance` に対数写像 `sliderToLux(pos)` / `luxToSlider(lux)`（境界 clamp・
   四捨五入）と位置域定数を追加 + 往返テスト。`Preset` 列挙を削除（テスト含む）
2. **ui**: `SettingsFormTarget` に `autoAppearanceEnabled / autoAppearanceDarkLux /
   autoAppearanceLightLux / autoAppearanceStatusLine()`（既定実装付きで旧結線非破壊）。
   `SettingsFormWindow` に tab「外観」（4 列 grid: チェック / Dark スライダー+値 /
   Light スライダー+値 / ライブ行 / 注記）+ 窓可視中 1s Timer（非可視で自己 invalidate）+
   `selfTestAppearanceReport()`（60 lux→スライダー→表示の往返）+ `selfTestFitReport` の
   probe を 7 タブ化。タブ順は …プレゼン/こんぺっと/**外観**/ヘルプ
3. **shell**: `SettingsModule` に 4 オーバライド（core 直行・StatusLine は null 基盤）+
   selftest往返/金庫ピン。`ShellApplication`: submenu 撤去、`settingsFormTarget` ラッパで
   ON/OFF 直後に `autoAppearance.refresh()`（konpetto と同じ鉤）、StatusLine を module へ。
   `AutoAppearanceModule`: メニュー専用口（toggle/toggleTitle/setPreset/lastLux）削除、
   `statusLine()` は**直読み版**へ作り替え
4. **検査**: gui-selftest `settingsTabLayout` を 7 タブ/新ラベルへ + 新項目
   `settingsAppearance`。ゲート: core/ui/contract テスト・:shell:link・gui-selftest・
   syscalls 監査・serve drift（読み取りのみ）

## 完了条件

- 自動: 上記ゲート全緑（gui-selftest 30 項目）
- 実機（ユーザー確認後に ✅）: メニューに外観項目が無い / 設定窓「外観」タブで
  ON/OFF 即反映・スライダーが次回 tick から効く・現在 lux が窓で動く /
  **7 タブの横幅でラベルが切り詰められていない**（M29 の教訓・kb-konpetto §7）

## 実施記録（2027-01-03）

- **ユーザー実機 OK**（タブ見切れ無し/スライダー反映/ライブ lux 連動）→ PROGRESS M30b ✅
- 同日ユーザー要望で **ポーリング 5s→3s**（core `POLL_SEC` 単一源。切替体感=連続 3 サンプルで約 9 秒、
  外観タブ注記も追従）。クールダウン 30s は不変（System Events 連発抑制の政策はそのまま）

## リスク

- **7 タブ幅**（M29 で 6 本でも長名切り詰め実測あり）。ラベルは 2〜4 字に短縮済みで
  7 本 ≈77px/本 に収まる見込みだが実機目視+labels ピンで確認。切り詰まったら
  「こんぺっと」短縮等の見直し（その場合 selftest ピンも更新）
- 窓を開けている間の 1s 直読み: BezelServices の CopyEvent+CFRelease のみで軽量
  （bind demo の 1000 往復リーク検査が門）。窓を閉じれば Timer は自己消滅
- `statusLine()` の意味が「メニュー行」→「窓のライブ行」へ変わる（呼び出し元は設定窓のみ）。
  gui-selftest の autoAppearanceWiring 不変（polling==(enabled&&sensor) の不変条件は維持）
