# kb-auto-appearance — 自動外観（周囲光→Light/Dark）の落とし穴

出典タスク: M30（2027-01-02・`doc/plan-auto-appearance.md` / DESIGN D-33）

## 1. MacAutoDarkMode 流用範囲の読み合わせ実測（2027-01-02）

- 周囲光 reader（`NativeAmbientLightReader`）は**本物**: BezelServices（非公開 framework）を
  dlopen し `ALCALSCopyALSServiceClient` / `IOHIDServiceClientCopyEvent` /
  `IOHIDEventGetFloatValue` の 3 シンボルで lux を読む。新規 cinterop 不要
  （`platform.IOKit.IOHIDServiceClientRef` と posix のみ。元リポの `ambientlight.def` は
  **未使用の遺物**だった）
- 「明るさキー長押し判定」は**模擬実装**（`StateStore.nextBrightnessEvent()` が
  `simulatedManualBrightness` を tick ででたらめ加算する疑似シーケンス。CGEventTap も
  IOHID キー監視も実画面輝度読みも存在せず、Accessibility 権限判定まで env 変数の模擬）。
  流用対象は無く、状態機械の仕様（最大付近→離す→再長押し N 秒）だけ参考にした。
  判定材料はキーイベント主軸（CGEventTap listen-only・NX systemdefined の下り/上り）に裁定
- 元リポ既定値: Dark ≤ 180 lux / Light ≥ 420 lux・連続 3 サンプル・クールダウン 30s。
  プリセット DimRoom 40/80・BrightRoom 140/260（いずれも元リポ実測値として採用）

## 2. 本番機（Mac Studio）に ALS は無い

- `hw.model=Mac17,14`（Mac Studio）は**周囲光センサー非搭載**。bind demo 実測:
  `symbols ok=true`（dlopen・シンボル解決は成功）なのに `available=false`
  （`ALCALSCopyALSServiceClient` が null）。「シンボルは生きているがクライアント取れず」が
  センサー無しの signature。**无しも結果**（バッテリー無し機の電源 facade と同じ思想）で、
  ON でも polling を張らない安全側結線にした
- 実 lux 較正・実切替検証は MacBook で行う（バッテリー検証と同じ「MacBook 実機基準」）

## 3. 参照管理と実行口

- event は読みごと Copy +1 → `CFRelease`（M24-c 契約）。demo の 1000 回リークループが門
  （実測 diff=-48KB PASS）。ALS クライアント +1 は生命間 1 個保持（close 口を作らない裁定）
- 外観 read/set は `osascript -e 'tell application "System Events" to tell appearance
  preferences to (get|set) dark mode'` を core `presentationRun` 経由。**Automation TCC**
  （System Events 制御）は既存アクセシビリティとは別許可で初回にダイアログが出る
- NSObject 派生クラスの companion object はフィールドを持てない（K/N 実測・
  「Fields are not supported for Companion of subclass of ObjC type」）。定数はファイルスコープへ
- gui-selftest の偽注入（センサー有偽+偽 osascript）で「センサー有り世界」の結線を
  本機（センサー無し）でも決定的に通せる。`polling == (enabled && sensor)` を
  両機で成り立つ不変条件として検査している（autoAppearanceWiring/autoAppearanceFake）
