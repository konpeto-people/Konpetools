# M30 自動外観 M1 — 周囲光センサーで Light/Dark 自動切替

## 目的

- MacAutoDarkMode（`../MacAutoDarkMode`）の**周囲光取得だけ流用**し、KonpeTools に
  「暗い→Dark / 明るい→Light」の自動切替モジュールを載せる。UI（設定窓・状態窓）は流用しない。
- 裁定（D-33）: 同リポジトリの「明るさキー長押し判定」は**元実装が模擬**
  （`StateStore.nextBrightnessEvent()` が `simulatedManualBrightness` をでたらめ加算する疑似シーケンス。
  CGEventTap も実画面輝度読みも存在せず）ため**流用対象は無い**。
  Manual 長押しは本物新規実装として **M2 に切り出し**（キーイベント主軸・ユーザー裁定済）。
  本 plan は M1=Auto のみ。

## 前提（索敵実測・2027-01-02）

- 明るさ取得 reader は本物: `NativeAmbientLightReader.kt` が BezelServices（非公開 framework）を
  dlopen し `ALCALSCopyALSServiceClient` / `IOHIDServiceClientCopyEvent` / `IOHIDEventGetFloatValue` を
  解決、ambient light event type 12（field = `12 shl 16`）から lux を読む。约190 行で自己完結。
  **新規 cinterop 不要**（`platform.IOKit` 型 + posix dlopen のみ。元リポの `ambientlight.def` は未使用の遺物）
- 判定の参考値（元リポ既定）: Dark ≤ 180 lux / Light ≥ 420 lux・連続 3 サンプル・クールダウン 30s。
  プリセット DimRoom 40/80・BrightRoom 140/260
- 外観切替の実行口は元リポと同じ osascript（System Events）。KonpeTools には汎用 fork/exec
  プリミティブ core `presentationRun` が既にあり、新依存ゼロで組める

## 手順

0. **プレフライト（中止ゲート）**: bind reader 移植 + demo 検査台で実 lux を印字し、**この機械に
   ALS が実在するか**を測る。バッテリー無し＝デスクトップ機の疑いがあり、mini 等だと sensor が無い。
   sensor 不在なら以降を中断してユーザーに報告（閾値較正が実機でできないため）
1. **bind**: `bind/facade/AmbientLight.kt` に reader を移植（dlopen/dlsym/close 契約そのまま・
   ログは KonpeShell 流・`currentLux(): Double?` と `isAvailable()`）。
   検査台は `macosArm64Demo` 隔離ソースセット + `Kmp/bind/scripts/demo-ambientlight.sh`（K23-4 T3 の続投）
2. **core**: `AutoAppearance.kt` 純ロジック（commonMain・テスト可能）:
   状態機械 `step(lux, nowSec, config)` → 切替指示 or 据え置き。
   ヒステリシシ（Dark ≤ darkLux / Light ≥ lightLux / 中間は保持）+ 連続 N サンプル + クールダウン。
   `AppSettings` に `autoAppearanceEnabled`（既定 **OFF**）・`autoAppearanceDarkLux`/`autoAppearanceLightLux`
   （clamp 域つき。プリセット 2 段から書く）追加。既定値・ポーリング間隔（5s）は core 集約（AGENTS）
3. **切替実行**: `osascript -e 'tell application "System Events" to set dark mode to <bool>'` を
   core `presentationRun` 経由で叩く（失敗は警告ログで安全側・常駐は落とさない）。
   ponytail: 専用 abstraction 層は作らず shell モジュールから直呼び
4. **shell**: `AutoAppearanceModule.kt`（`KonpettoModule` のパターン続投: enabled 注入・
   `.common` Timer・`refresh()`・`selfTestReport()`）。`ShellApplication` 結線:
   メニューに「外観の自動切替」チェック項目 + プリセット submenu（暗い部屋 40/80 / 明るい部屋 140/260）。
   OFF にした瞬間は Timer を剥がす（OS 切替もしない）
5. **検査**: `GuiSelfTest` に項目追加（注入 lux での判定分岐網羅・設定永続化・Timer 同期・
   sensor 不在時は `sensor=absent` と明記してロジック経路だけ通す）
6. **検証ゲート**: `:core:macosArm64Test` / `:ui:macosArm64Test` / `:shell:link` / gui-selftest /
   `scripts/audit-shell-syscalls.sh`（BezelServices dlopen は bind 内のみで通る）。
   新規依存は足さない（足したら同起動で `build --write-locks`）

## 完了条件

- 自動: 上記ゲート全緑
- 実機（ユーザー確認後に ✅）: 初回トグル ON で **Automation TCC ダイアログ**が出て許可 →
  センサーを暗く/明るくして実際に外観が切り替わる / 既定 OFF・再起動後も OFF / トグル即反映
- 知見（実 lux 実測値・較正・TCC 挙動）は `doc/kb-auto-appearance.md` へ

## リスク

- **この機械に ALS が無い可能性**（バッテリー無し=デスクトップ疑い）→ 手順 0 でゲート
- **Automation TCC が新規に出る**（System Events 制御は既存のアクセシビリティとは別許可）。
  bundle ID + 署名 ID 不変の約束は維持（kb-signing-tcc）
- **BezelServices は非公開 framework**: OS アップグレードでシンボルが消えうる。
  reader は null を返しモジュールは警告で停止する安全側契約（クラッシュ・無限リトライ禁止）
- lux 閾値の較正未知: 既定 180/420 から実機で調整（実測値は kb へ記録）
- osascript の連発で System Events が起動し続けること: クールダウン 30s で spawn 頻度を抑制
  （CPU footprint gate ≤0.2% を再確認）

## 対象外（明示）

- **M2 へ切り出し**: 明るさキー長押し（CGEventTap listen-only で NX_KEYTYPE_BRIGHTNESS_UP/DOWN の
  下り/上り + DisplayServices dlopen で画面輝度。キーイベント主軸・内蔵ディスプレイのみ）
- 外部ディスプレイ輝度（DDC/CI）・輝度値そのものの制御（読み取り専用）
- 設定窓タブ（メニューのプリセット 2 段で足りる。足りなくなったら足す）
