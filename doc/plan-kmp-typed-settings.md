# 計画: Settings のデータクラス化（K23-2・型で守る設定モデル）

作成: 2026-12-27 / 背景: 「stringly-typed KeyValueStore は Swift UserDefaults 節の持ち込み」
（2026-12-27 議論）/ 承認済（2026-12-27）/ **実施済 2026-12-28（実態は型モデル既存・残 2 キーの
codec 集約と生 store 依存除去が実際の差分。上の実施結果参照）**

## 実行形態（2026-12-27 確定）

**分割**: ①司会が codec + 型モデルの契約（キー表・寛容読み込み・既定値）を design & 実装
②**実装者サブエージェント**が呼び出し側の機械的置換（shell/ui の forKey 直叩き → 型付き
プロパティ。対象ファイル一覧と「キー文字列リテラルを codec 以外に書かない」制約と kb 陷阱一覧を
プロンプトに焼き渡し）③司会統合・ゲート ④**レビュアーサブエージェント**が diff を見て
「キー綴り/既定値/寛容性のドリフト」を洗う。K23-3 と同一ファイルを触るため**本タスク→K23-3
の順**（並列禁止・コンフリクト確定圏）。

## 実施結果（2026-12-28・自動検証完）

**実測で判明した実態**: 計画時の前提（stringly 散在）は古かった。型モデルは
`AppSettings`（core・clamp/既定値/寛容読み込み込み）として**既に存在し**、
SettingsModule もほぼ委譲済みだった。残っていた実体は次の 2 キー + αだけで、それを解消した:

1. `loginLaunchEnabled`（旧 SettingsModule の私有キー）→ core `AppSettings.loginLaunchEnabled` へ
   集約。**SettingsModule から生 `KeyValueStore` 引数を削除**（型のみで結線）
2. `presentationFunnelAttempted`（旧 PresentationSupport の `NSUserDefaults` 直叩き）→
   core `AppSettings.presentationFunnelAttempted` 経由へ。同一 plist 到達を `defaults read` で確認
3. 金庫ピンを**動作ピン化**: `autostartEnabled=true` の実書き込みが生キー
   `loginLaunchEnabled` に届くことを raw read で検証（定数比較より強い）
4. **完了条件の grep ゲート実測**: 製品コード（shell/ui・demo/selftest 除く）で
   plist キー文字列リテラルは `selftest.prefsRoundTrip`（自己検査プローブ・意図的）の 1 件だけ。
   `shortcut.<id>.<field>` テンプレート・全素キーは core codec のみ

ゲート: core 246/0（golden 表そのまま緑）・gui-selftest 22（型付き経路の往復検査含む）・
check-api 180/0（funnel 証跡の plist 到達含む）・drift OK。
data class 化（AppSettings のスナップショット化）は**見送り**: 現状の「読み時 live 参照」が
件数上限の即时反映（D-37・pollOnce 反映）の仕組みそのもので、意味変更になる（据置裁定）。

## 目的

`string(forKey:)` / `integer(forKey:)` の文字列キー散在を廃し、**型付き Settings モデル**
（data class + property delegate）で全アクセスを表す。ただし** plist のキー・形式は
現状のまま**（本番 plist の実データ・S1 の設定移行・`.prev` 時代の Swift 産値をそのまま
読めることが絶対条件）。分離するのは「型モデル」と「plist codec」であって、
互換を捨てるのではない。

- 現状: `Kmp/core/.../api/KeyValueStore.kt`（インターフェース）・`AppSettings.kt`（core）
  ・`shell/uimods/PreferencesStore.kt`（NSUserDefaults 実装 + `konpePreferences()`）・
  `shell/uimods/SettingsModule.kt`（get/set 集約）・呼び出し側散在（ShellApplication 等）
- 目標: 呼び出し側は `settings.historyLimit`（Int）等の型付きプロパティのみを見る。
  文字列キーは **codec 1 層にのみ**住む

## 手順

1. core/commonMain に `SettingsCodec`（`KeyValueStore` ⇄ 型モデルの唯一の境界）と
   型モデル（`HistorySettings`/`TileSettings`/`PresentationSettings`…分割は実装時）を定義。
   **キー表は `SettingsKeyGoldenTests` を codec 境界へ移設**してガード継続（キー一字一致は
   不変の検査として緑のままにする）
2. `SettingsModule` を codec 経由の型付きプロパティへ。`remove()`（未設定戻し）は
   codec 側の `unset` 表現で維持
3. shell/ui の呼び出し側を置換（`forKey` 直接呼びの全滅）。gui-selftest
   `settingsModuleSelfTest`/`prefsRoundTrip`/`countEnterClamp` は型付き経路で再結線
4. 型強制の差異を codec テストで潰す（`integerValue` 桁区切り・string 数値・bool の
   0/1 など、実 plist にありうる混在値の読み戻し表）
5. 検証: core テスト（golden 含む）→ gui-selftest → check-api → **実機設定 1 周**
   （件数上限確定表示 D-37・ホットキー変更・ログイン時起動 ON/OFF・プレゼン設定）

## 完了条件

- 製品コードから `"shortcut.` 等の**リテラルキー参照が codec 以外に 0 件**（grep 検査）
- core 246/0（golden 表は件数維持）・gui-selftest 21・check-api 180/0 回帰緑
- 実機: 現行 plist をそのまま引いて設定 1 周 OK（✅ はユーザー確認後）

## リスク

| リスク | 緩和 |
|---|---|
| キー綴り・既定値のドリフト（移行中の書き損じ） | golden 表を codec に移設して不変ガード。実 plist での読み戻しテスト追加 |
| 実 plist の型混在（昔の Swift が書いた値） | codec の寛容読み込み表で吸収（integerValue 系の実測知見をテスト化） |
| 設定窓（ui）との結線変更で即時反映が壊れる | `settingsModuleSelfTest` の Getter 読み戻し検査を型付き版で維持 |
