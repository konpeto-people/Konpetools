# 計画: Settings のデータクラス化（K23-2・型で守る設定モデル）

作成: 2026-12-27 / 背景: 「stringly-typed KeyValueStore は Swift UserDefaults 節の持ち込み」
（2026-12-27 議論）/ **実装未着手**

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
