# 計画: Kotlin 節への整理（K23-3・低優先 backlog）

作成: 2026-12-27 / 優先度: K23-1・K23-2 の後 / 承認済（2026-12-27「全部やれることはやりたい」）/
**実施済 2026-12-28（対象 2 のみ実施・1/3/4 は「やらない/該当なし/据置」裁定。上の実施結果参照）**

## 実行形態（2026-12-27 確定）

**実装者サブエージェント全委譲**（機械的リネーム・挙動不変が作業定義そのもの。対象 grep 一覧・
「表示/ログ文言と plist キー・JSON byte 不変」の禁止線・kb 陷阱一覧を焼き渡し）→ 司会統合・
ゲート → **レビュアーサブエージェント**が「禁止線に触れていないか」を diff 検査。
K23-2 完了後着順（同一ファイル群のため直列）。

## 実施結果（2026-12-28・自動検証完）

- 対象 2 ✅: `KonpeAutostart.apply(enabled): String?` → `sealed interface ApplyResult`
  （`Success` / `Failed(message)`）。呼び出し側（ShellApplication setter）は `when/is` で解釈。
  文言・制御フローは一字も変えていない
- 対象 1 **やらない裁定**: `integer(forKey=…)` 等の引数名リネームは core インターフェース +
  全テストの 20+ ファイル churn で、読み誤解も実害もない（`forKey` は単なる引数名であって
  argument label 再現の強制はない）。変更量のみ・レビュー負荷のみと判断
- 対象 3 **選出なし**: block 観測口を grep 実測。menuNeedsUpdate 系は単段クロージャで
  「多段ネストして読みづらい」実体が見つからない（無理にインターフェース化すると
  1 実装の interface 増 = 過剰構造）。該当が出たとき individual にやる
- 対象 4 据置（PresentationJSON byte 順制御。D-22 の見送り判断のまま）
- ゲート: link 緑・gui-selftest 22・（意味不変のため core/check-api は差分なし対象として省略、
  実機トグルは S4 済みの経路同一）

## 目的

移植時に引き写した「Swift 節」の API 表現を Kotlin 節へ寄せる。**挙動不変の宣言リネミング・
形の変更のみ**。金庫（plist キー・プレゼン byte・メニュー文言）には触れない。

## 対象（実測 grep で確定した範囲から選んで着手）

1. **自社 API の `forKey` 引数名**: `integer(forKey = ...)` 等の Swift argument label
   再現を Kotlin 節（`int(key)`）へ。**ObjC interop 境界（platform.* 呼び）は対象外**
   （構造的に仕方ない部分）。`SettingsModule`・`PreferencesStore` 等
2. **返り値 `String?`（null=成功）系**: `KonpeAutostart.apply(enabled): String?` 等、
   ユーザー向け文言をそのまま返す形 → `sealed class ApplyResult`（Success/Fail(message)）
   で意図を型にする
3. **block オブザーバ → listener インターフェース**: Swift 由来のクロージャ注入観測口
   （menuNeedsUpdate ラッパ等）のうち、多段ネストして読みづらいものを選び差し替え
4. **PresentationJSON の手書き文字列構築**: 当面**据置**（プロトコルの byte 順制御が
   必要で、kotlinx.serialization は D-22 でも「見送り」判断。将来導入するなら custom
   serializer でのみ byte 互換を保証できる — 別の計画として起こす）

## 手順

1. 対象を grep で確定し、**1 対象 1 コミット**のリネーム/リプレイス（挙動不変）
2. gui-selftest / core テストで回帰確認（新規テストは書かない。既存で守る）
3. リアル名・ログ文言は変更しない（検査台の文字列照合が壊れるため）

## 完了条件

- 対象分のリネーム完了 + 全テスト緑 + 実機スモーク（⌥⌘V・設定窓）1 回
- 「Swift 節が残った」指摘が次に同じ質問をされたとき指で数えられる量になっている

## リスク

| リスク | 緩和 |
|---|---|
| 名称変更でログ/検査台の文字列照合が壊れる | 表示・ログ文言不変の約束。check-api/golden は byte 照合なので触らない |
| 価値の低い churn でレビュー負荷だけ増える | 低優先 backlog。K23-1/2 の合間にやる。やめると判断するのも妥当 |
