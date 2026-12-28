# 計画: ソースセット・階層・データ構造の最適化（K23-4・構造監査ラウンド）

作成: 2026-12-27 / 起源: 「データ構造的・ソースセット的にやれそうなところを再調査」の実測結果 /
承認待ち → K23-1〜3 とまとめて承認なら ⬜→🚧

## 調査で実測した現状

- **検査台が main ソースセット同居**: bind の demo/selftest（実検 10 executable・1,653 行）と
  ui/demo（1,276 行）が `*/src/macosArm64Main` に在籍。製品リンクには出ないが、
  「製品のみ」監査がソースセット単位でできない／ビルド・IDE 対象が混ざる
- **ui/demo は P1 足場の名残**: `konpeUiDemo` executable 専用で shell からの import は **0 件**
  （実測）。ただし `SelfTest.kt`(518 行) は components の検査を含み、shell gui-selftest と
  役割が一部重複
- **ShellApplication.kt 801 行**に gui-selftest ≈300 行が同居（K23-1 でさらに UpdateModule
  結線に触るファイル）。他に SettingsFormWindow 1,125 行・TilingModule 883 行・HistoryPanel 714 行
- **非 UI の系プリミ生呼びが shell に散在**（実測 10+ ファイルが platform.posix/darwin を直接）:
  `PresentationSupport.kt` の `getifaddrs`（バインド層筋）、`KonpeAutostart` の popen
  （**core `Process.macosArm64` に既存プリミティブあり**）、タイマー群の CoreFoundation
- **良い前例（据置）**：core の expect/actual 5 点（Gzip/HttpServerEngine/Platform/Process/QR）は
  健全。`PresentationTheme(rawValue:)` 等の enum+rawValue パターンが定着済み。
  `defaultShortcuts()` 単一データ源も達成済み

## 作業項目

> **進捗（2026-12-28）**: T1 完了（ gui-selftest/clip-selftest/mem-probe を同 package の
> `GuiSelfTest.kt`(256 行) / `MemProbe.kt`(216 行) へ抽出。検査項目・順序不変で gui 24 項目緑、
> ShellApplication 1117→673 行。自己検証アクセス用に一部 private→internal 化）。
> T4 基準文を AGENTS 設計規則に追加済。**T2 完了**（ui/demo 足場 6 ファイル退役・
> `konpeUiDemo` executable 削除・SelfTest 検査は `:ui:macosArm64Test` 22 移植 + gui-selftest
> 代替宣言。対応表 `doc/k23-4-t2-coverage.md` で減り 0 機械確認。P0 スタブ konpeCoreDemo と
> `scripts/kn-bundle.sh` も退役）。**T3 完了**（bind 検査台 9 executable を `demo`
> カスタムコンパイル `macosArm64Demo` へ隔離。`bind/build.gradle.kts` の `compilations.create`+
> `Executable.compilation` 付け替え・`associateWith(main)` で internal と cinterop klib が
> 伝播（KGP 2.4 実測可）。binary 名・kexe 経路・link タスク名は不変で demo-*.sh 全門無修正緑。
> main compilation は製品 facade のみ）。残=**T4 実体**（getifaddrs→bind NetworkInfo、
> runLaunchctl popen→core Process、posix/darwin 直呼び grep 監査と例外宣言）。

| # | 内容 | 実行形態 |
|---|---|---|
| T1 | gui-selftest を `ShellApplication.kt` から同パッケージ `GuiSelfTest.kt` へ抽出（検査項目は不変・22 個維持） | 実装者体（機械的）→ 司会 |
| T2 | ui/demo 足場退役: SelfTest の components 検査を shell gui-selftest（または ui 内部 API）へ移管し、`DemoSettings`/`DemoDelegate`/`konpeUiDemo` を削除（≈750 行削減見込） | 司会（検査の引き継ぎ判断あり） |
| T3 | bind の demo/selftest executable を専用ソースセット（`macosArm64Demo`）または `:tools` モジュールへ隔離。KMP のカスタムソースセット×executable 関連付けは罠ありそうなので**司会が 1 個で型を確認してから実装者体へ委譲** | 司会型確認→実装者体 |
| T4 | 非 UI 系プリミの一元化: `getifaddrs` → bind facade（`NetworkInfo`）、`runLaunchctl` の popen → core `Process` actual 既存口へ寄せる。**基準=「UI (AppKit/Cocoa) は shell/ui 直呼び可・非 UI の系呼びは bind/core 経由」**を AGENTS 設計規則に一文追加 | 司会（K23-1 と同居ファイルあり・直列） |
| T5 | `Shortcut` の id を enum 化（`rawValue` で plist 文字列互換維持。前例: PresentationTheme）。**K23-2 の codec と同時でないとキー互換検査が二重管理になるため、K23-2 の手順 1 に吸収** | K23-2 内 |

## 手順（順序）

1. K23-1（司会直）の合間に **T4 の AGENTS 一文**を確定（判断基準を先に書く）
2. K23-1 完了後 → **T1 → T2**（ShellApplication/ui が空いてから）
3. **T3** は K23-2（core/shell uimods 触る）とディレクトリ非重複のため**実装者体と並列可**
4. **T5** は K23-2 手順に組み込み（本 plan からは参照のみ）

## 完了条件

- `macosArm64Main` が「製品のみ」になる（demo/selftest が専用ソースセット／`:tools`／削除で消える）
- gui-selftest は項目数維持（T2 移管分を含め **22 項目以上**）で緑
- shell 製品コードからの `platform.posix`/`darwin` 直呼びが「AppKit 周辺と既知の例外一覧」以外 0 件
  （例外は grep 検査で宣言列出）
- 全ゲート回帰（core 246・gui・clip・check-api・--check・drift）+ 実機スモーク 1 周

## リスク

| リスク | 緩和 |
|---|---|
| T3 のカスタムソースセット×executable が KMP 2.4 で嵌まる | 司会が 1 executable で先行検証。失敗したら `:tools` モジュール案に切替（どちらでも製品コードは同じ） |
| T2 で検査の網羅が細る | 移管前后で gui-selftest 項目数と検査名の一覧を diff（減り 0 を機械確認） |
| T4 で LaunchAgent 実体化の挙動が変わる（S4 資産） | runLaunchctl は戻り値・順序の不変を selftest `autostartState` + 実機で確認 |
