# M30-M2 明るさキー長押しで手動外観切替（輝度＝スイッチ・D-34）

## 目的（ユーザー裁定 2027-01-03: 元リポ Manual モード踏襲・M1 と排他）

- 画面**輝度そのもの**を外観スイッチにする: 輝度を下げれば Dark、MAX 長押しで Light。
  D-33 で「元リポの長押し判定は模擬実装」と確定済み → **キーイベント主軸の本物新規実装**
  （CGEventTap listen-only + DisplayServices 実輝度読み）

## 前提（プレフライト実測 2027-01-03・本機 MacBook Pro 13" 2021）

- `DisplayServicesGetBrightness` 実読成功: 内蔵ディスプレイ id=0x1・値 0.539（ctypes 検証）。
  記号は `DisplayServicesSetBrightness` も在るが**読み取り専用**運用（約束不変）
- 元リポ `autoDarkMode` StateStore の読み合わせ仕様: `NEAR_MAX=0.99` / `HOLD_SEC=0.35` /
  「最大付近で離す→再長押しで arm→満了で Light」「最大未満→即 Dark（現在外観と違えば）」

## 挙動仕様（core 状態機械 `ManualBrightness` が正）

- 入力: `Brightness(value)`（1s ポーリング実測）/ `KeyDown(dir)` / `KeyUp(dir)` / `nowSec`
- 出力: 外観切替指示（**現在外観と同一なら出さない**ゲート）
- 遷移（元リポ踏襲）:
  1. `brightness < 0.99` → **Dark 指示** + hold/要求リリース初期化
  2. `brightness ≥ 0.99`:
     - 最大到達後の**最初の押下中**（離す前）は arm しない（最大を跨いだだけの誤 Light 防止）
     - 最大付近で **KeyUp(UP)** → 「離した」確定 → 再長押し要求アーム
     - 要求ありで **KeyDown(UP)** かつ依然 near max → hold 開始（arm + 0.35s）
     - hold 中に輝度が 0.99 未満へ → キャンセル（→ルール 1 で Dark）
     - `nowSec - holdStart ≥ 0.35` の確認で依然 near max → **Light 指示** + リセット
- 監視キーは **UP キーのみ**（NX_KEYTYPE_BRIGHTNESS_UP=0xA0）。下げる側は輝度低下=ルール 1 で足りる
  （元リポも UP 主軸）。repeat イベントが立つかは demo 実測で確認、仕様は down/up+nowSec で完結させる
- **M1 と排他**: `AppSettings.manualBrightnessEnabled` を新規（既定 OFF）。両 setter が
  「片方 ON で他方 OFF」を強制（core 単一源・テスト）。排他 rationale=D-34

## 手順

1. **bind**（系呼び境界・AGENTS）:
   - `DisplayBrightness.kt`: dlopen DisplayServices + `CGGetActiveDisplayList`/`CGDisplayIsBuiltin`
     → `currentBrightness(): Double?`・`isAvailable`（内蔵ディスプレイ無し=安全側 OFF）
   - `BrightnessKeyTap.kt`: `CGEventTapCreate`(session・listen-only・mask=1<<systemDefined(14)) +
     CFMachPort→runloop 結線。systemDefined の data1 から `(keyCode=(d>>16)&0xFFFF, flags=d&0xFF)` を
     解釈し UP キーのみ (down|repeat|up) を呼出元へ。**press/repeat/release の実値は demo で確定**
   - 検査台 `demo-brightness.sh`（macosArm64Demo・K23-4 系譜）: 輝度値印字+イベントストリーム実測
     （**ユーザー実キー協力**）。tap が shell 起動で作れない場合、.app 経由（open）で再試行=TCC 実態確認
2. **core**: `ManualBrightness.kt`（commonMain 純ロジック+テスト）+ `AppSettings.manualBrightnessEnabled`
   （金庫キー・既定 OFF）+ 排他両 setter + 定数（NEAR_MAX/HOLD_SEC）
3. **shell**: `ManualBrightnessModule.kt`（注入形・keyTap/brightness/runCmd/nowSec。ON 中のみ
   輝度 1s `.common` Timer + tap 通知 → step → 指示時 osascript set（M30 と同じ口）。
   連続失敗 3 で停止）。`ShellApplication` 結線・statusLine は輝度%+状態文言
4. **ui**: 外観タブの**単一チェック→モード radio 3 態**（オフ/周囲光センサー/画面輝度・
   同一セル内横並び）。target に `manualBrightnessEnabled` と `manualBrightnessStatusLine()`。
   ライブ行は結線側がモードに応じて lux 行/輝度行を切替。注記に「自動輝度は OFF を推奨」
5. **検査**: gui-selftest 追加 — `manualBrightnessWiring`（`polling == (enabled && builtin && tap)` の
   不変条件）・`manualBrightnessFake`（偽 tap/輝度/osascript で Dark 発火と 0.35s Long→Light 発火の
   決定的検証）・`settingsModeRadio`（排他往復+radio 戻し）/ uimods selftest 往復+金庫ピン+排他ピン。
   ゲート: core/ui/contract/link・gui-selftest・syscalls 監査・serve drift（読み取りのみ）

## 完了条件

- 自動: 上記ゲート全緑
- 実機（✅ はユーザー確認後）: radio「画面輝度」ON → 輝度キーで実輝度が動き → 最大未満で Dark、
  MAX で一度離して再長押し ≥0.35s で Light の**実切替**。tap 許可（listen-only の TCC 実態）を初実測
- 知見（data1 の press/repeat/release 実値・tap 許可挙動・auto-brightness 干渉）は `doc/kb-auto-appearance.md` §5

## 実施記録（2027-01-03）

- 実装完了・自動ゲート全緑（core/ui/contract/link・gui-selftest **33 項目**・syscalls 監査・serve drift 無）
  - bind: `DisplayBrightnessReader`（dlopen・読み取り専用）/ `BindBrightnessKeys`（session tap・
    listen-only・`staticCFunction` トランポリンは HotKeys 系譜）/ 検査台 `demo-brightness.sh`
  - core: `ManualBrightness` 純状態機械（NEAR_MAX 0.99・HOLD_SEC 0.35・テスト 7 本）+
    `manualBrightnessEnabled`（既定 OFF・`autoAppearanceEnabled` と**相互排他 setter**）
  - shell: `ManualBrightnessModule`（注入形・時刻源注入可。**tap 両輪揃わなければ張らない**安全側）
  - ui: 外観タブのチェック→**radio 3 態**（オフ/周囲光センサー/画面輝度・同一 selector でグループ化）
- **TCC 実測**（kb §5・訂正込）: dev shell kexe も **.app も tap 作成成功**（本機では追加許可なしで張れた）。
  最初に「.app は拒否」と書いたのは selftest 細部が teardown 後レポートを読んでいた**誤読**だった
- 残: ①`bash Kmp/bind/scripts/demo-brightness.sh 20` の実押し実測で subType 位相/ keyCode 実値確定
  ②入力監視許可後の実切替（ユーザー実機確認）

## リスク

- **listen-only CGEventTap の TCC**: Accessibility か Input Monitoring が必要になりうる
  （demo 実行の実機ゲート）。作れなければ `isAvailable=false` 安全側（M1 のセンサー無しと同じ思想）
- システムの自動輝度補正（本機 `Automatically Adjust Brightness: Yes` 実測）が輝度を動かすと
  Manual モードの判定と喧嘩する → 注記で案内（アプリ側では制御しない）
- tap コールバックは C トampoline（K/N で C 関数ポインタに渡す callback の生存とモード選択は
  kb-kotlin-native §7 系譜の実証を踏む）。RunLoop source 結線先はメイン runloop・`.common` モード
- 輝度 1s ポーリングは DisplayServices 読み 1 回/秒で軽量（CPU ゲート ≤0.2% 再確認）

## 対象外（明示）

- 外部ディスプレイ輝度（DDC/CI）と輝度そのものへの**書き込み**（読み取り専用）
- Brightness Down キーの長押し（Down は輝度低下=Dark ルールで表現済み）
- メニュー出稿（M30b 不変: 外観の出入りは設定窓のみ）
