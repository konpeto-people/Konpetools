# K23-4 T2 カバレッジ対応表: ui/demo SelfTest → `:ui:macosArm64Test` 移管

作成: 2026-12-28 / 計画: `doc/plan-kmp-source-structure.md` T2 / 移管先: `Kmp/ui/src/macosArm64Test/…/ui/UiComponentsSelfTest.kt`（22 @Test）

旧 `Kmp/ui/src/macosArm64Main/…/ui/demo/SelfTest.kt`（`--selftest`・518 行）の
**DemoLog.line 印字箇所 29 個（grep 機械数え上げ・行番号左列）を全行数**対応させた表。
demo 削除後もこの表が「減り 0」の根拠になる。行番号は削除前に `grep -n "DemoLog.line" SelfTest.kt`
で再現できる（48 66 79 92 98 108 114 123 138 160 235 239 243 283 308 324 351 364 382 409 426 431 436 445 454 477 485 497 511）。

凡例:
- **@Test** = `UiComponentsSelfTest.kt` の新テスト関数（`:ui:macosArm64Test` で緑・23/23 PASS）。
  検査の意味（codepoint 期待値・呼び順・非採条件）は旧と不変。DemoLog 文言の期待値はアサート message に残した
- **gsx** = 既存 shell `--gui-selftest` 項目（`Kmp/shell/…/shell/GuiSelfTest.kt`・24 項目）での代替宣言
- **足場** = 旧ログの運用行（検査ではない）。判定合格は gradle テスト結果そのものが対応物

| 旧印字行 | 旧検査名（DemoLog 識別子） | 新 @Test 関数 **または** gsx 項目 | 備考 |
|---|---|---|---|
| L48 | `selftest: begin log=` | —（足場） | 実行口は gradle `:ui:macosArm64Test` 自体。ログ先は DemoLog → gradle テストレポート |
| L426,L431 | `selcheck item='<title>' action=<sel>`（全項目ループ・target-nil/on-target 2 経路） | @Test `selcheckMenuItemsRespondToAction` | 結線機構（MenuController+installTargetAction）を**検査用宣言**で同基準検査。**デモ実メニューの行内容**は demo 退役で消える → gsx `menuItems>=4`/`submenuNoRebuild`（shell 実メニュー）が代替 |
| L66 | `selcheck terminate: on NSApplication` | @Test `selcheckTerminateOnNSApplication` | 旧 `--selftest` と同じ「NSApp.run() 前に sharedApplication を触る」前提（dev shell 緑実績）。実発火（終了経路）は gsx `launch`（selftest 終了の terminate:） |
| L79 | `selcheck trampoline respondsToSelector= roundTrip=` | @Test `selcheckTrampolineRoundTrip` | 対象は test-local NSObject（旧 DemoDelegate）。機構=installTargetAction のため検査対象として等価。selector 名は衝突回避のため `uiTestTrampolineAction:`（名のみ変更・意味不変） |
| L92(1) | `selcheck applicationDidFinishLaunching:` | **gsx `launch`** | 旧対象 DemoDelegate は退役して消える。shell 実アプリの起動が ShellApplication delegate の同 protocol selector 露出を実発火で担保 |
| L92(2) | `selcheck applicationWillTerminate:` | **gsx `launch`**（終了経路） | 同上・同一メカニズム（同一クラスの protocol selector 露出）。gsx は quit()→terminate: で実際に発火する（アサートではない・正直記録） |
| L92(3) | `selcheck windowShouldClose:` | @Test `selcheckWindowShouldCloseExposed` | SettingsFormWindow + test-local SettingsFormTarget（デモ壁の代替） |
| L98 | `datacheck history rows (期待 5)` | @Test `datacheckHistoryRows` | ダミー 5 行の文言は旧 DummyHistorySource と同一（検索期待件数の前提） |
| L108 | `datacheck history rows(empty) (期待 0)` | @Test `datacheckHistoryRowsEmpty` | |
| L114 | `datacheck clampCount` | **gsx `uimodsSelfTest`** | 旧対象 `DemoSettings.clampCount`（1..100）は**デモの壁**で、テスト側で同じ値を assert するのは同語反復。製品 clamp（1..2000・field Enter/stepper 全経路+確定文言）は gsx `uimodsSelfTest`（旧 `countEnterClamp` 含む）が本体 |
| L123 | `datacheck choose(window未構築)=no-op` | @Test `datacheckChooseWithoutWindowNoop` | |
| L138 | `datacheck search filter '2'→1 'zzz'→0 'KOTLIN'→5 クリア→5` | @Test `datacheckSearchFilter` | 4 期待値とも同一（applyFilter 同一経路・headless） |
| L477 | `strcheck 定数埋め込み literal/escaped 期待[2325 2318 55]` | @Test `strcheckConstantEmbedding` | |
| L485 | `strcheck 実定数 recordedShortcut/symbols[2303 2325 21e7 2318]` | @Test `strcheckRealConstants` | 旧 `DemoSettings().recordedShortcut` は `KeySymbols.OPTION+COMMAND+"U"` の同一構築（DEMO_DEFAULT_SHORTCUT）なので単一データ源 KeySymbols を直接組む。期待 codepoint 不変 |
| L497 | `strcheck NSString length= kotlinUtf8= 期待[e2 8c a5 e2 8c 98 55]` | @Test `strcheckNsStringUtf8RoundTrip` | |
| L511 | `strcheck 部品往復 label/button/menuItem/recorder` | @Test `strcheckComponentRoundTrip` | 録音ボタン title setter 経路（実機で壊れた箇所）含む |
| L283 | `menucheck submenu title= items=(期待3) 親アイコン=` | @Test `menuR7SubmenuStructure` | 部品形（MenuSubmenu→実 NSMenu・items 数・子 id=representedObject で入れ子を引く引き方・SF Symbol 親アイコン）を検査用宣言で。**デモ「タイルデモ…」行の*内容*** → gsx `menuItems>=4` |
| L308 | `menucheck arrow keyEquivalent ←(期待f702) →(期待f703) ↑ 定数↑(期待f700) len mask⌘ 子アイコン=` | @Test `menuR7ArrowKeyEquivalentCodePoints` | ArrowKeys 定数（F700〜F703・R8 訂正）→MenuKit→NSMenuItem 生値不変+⌘mask+len を移管。**shell 実メニュー行の codepoint 実値（⌘← 結線データ）は shell 側データなので ui テストでは持てない** → gsx `menuItems>=4`/`submenuNoRebuild` 側で代替（正直宣言） |
| L324 | `menucheck liveRow 空→hidden 非空→表示` | @Test `menuR7LiveRowHiddenWhenEmpty` | 機構（MenuLiveEntry+menuNeedsUpdate 同一経路）を test-local 状態で移管。**デモ battery 行**は demo とともに退役。shell 実バッテリー行の状態整合は gsx `batteryConsistent`/`batteryStatusItem` |
| L351 | `menuV tileIcon 22x15 template 格子(半分2/隅2x2/max1x1/2of3=3col)` | @Test `menuVTileIconStructure` | 実ピクセルの見えは実機目視（自己宣言範囲も旧と同じ） |
| L364 | `menuV batteryIcon 充電(期待44x20) 非充電(期待34x20) template` | @Test `menuVBatteryIconStructure` | |
| L382 | `menuV kvc supported= readBack=(期待1・setter無しOSはn/a) item画像=` | @Test `menuVKvcVisibleReadBack` | setter 無し OS の n/a 分岐も旧と同じ正直分岐 |
| L409 | `menuV liveClick action付与= 発火→反転= 再評価タイトル''= 原状復帰=` | @Test `menuVLiveClickTitleFollowsAction` | 機構（action 発火→Kotlin 到達→反転→再評価タイトル追従→原状復帰）を test-local 状態で移管。shell 側の貼付権限行相当の実結線は gsx `clipboardRunning` 側 |
| L235 | `r3 d3 退避の対 通常対/二重start冪等/二重stop無走査/差し替え対/closure対/Esc対 calls=` | @Test `r3D3BackoffPairs` | 呼び出し列 `[S,R,S,R,S,R]` を同一経路順で。**backoff 注入は finally で復元**（旧と同じ）。finally で `cancelActiveRecording()` 掃除を追加（他検査へ残さない） |
| L239 | `r3 d11 空白不採 Tab/CR/SP/修飾なし/採る onChange=(期待1)` | @Test `r3D11WhitespaceNotAccepted` | keyCode・flags・chars・採否・録音継続/終了の期待値すべて同一 |
| L243 | `r3 d12 keySymbol ⌦ ␣ utf8= 期待[e2 8c a6 e2 90 a3]` | @Test `r3D12KeySymbolDeleteAndSpace` | NSString 2 unit（mojibake でない）検証含む |
| L436 | `→ '<sel>' 未登録。installTargetAction で…` | @Test `selcheckMenuItemsRespondToAction` 失敗時 message | 直す手を残す案内行。未応答項目の selector 名+target クラスを message に保持 |
| L445,L454 | `methods of <cls>:` / `sel: <name>`（dumpObjCMethods） | **未移管**（デバッグ専用） | 失敗時の class_copyMethodList ダンプは印字補助で独立検査ではない。失敗しても selector 名は上記 message に出る |
| L160 | `selftest: PASS/FAIL` | —（足場） | 合否判定は gradle テスト結果（`UiComponentsSelfTest` 22 + `ComponentsSmokeTest` 1 = 23 件）。1 つでも落ちれば gradle が赤＝非 0 終了と同じ意味 |

## 集計

- **移管（@Test）: 22 件** — 上表 @Test 行は新テスト関数 22 個と 1:1。関数名が旧検査名を反映
  （`r3D3*/r3D11*/r3D12*`・`strcheck*`・`datacheck*`・`selcheck*`・`menuR7*`・`menuV*`）
- **gsx 代替宣言: 3 件**（`launch`×2・`uimodsSelfTest`×1）+ **内容レベル代替 5 箇所**
  （demo メニュー行・submenu 内容・arrow 実メニュー実値・battery 行・liveClick 実結線 →
  gsx `menuItems>=4`/`submenuNoRebuild`/`batteryConsistent`/`batteryStatusItem`/`clipboardRunning`）
- **足場行: 2 件**（begin・PASS/FAIL → gradle 実行/結果が対応物）
- **未移管: 1 件**（dumpObjCMethods の失敗時ダンプ 2 印字行・デバッグ専用・理由上表）
- 減り 0 の機械確認: 旧 `DemoLog.line` 29 印字行すべてが上表の「旧印字行」列のいずれかに出現
  （grep 再実行で照合可）

## 正直記録（変えた点・持てないもの）

1. **DemoDelegate 経由の検査は「機構」だけ test-local 宣言へ置き換えた**。デモ実メニューの
   行内容（タイトル・行構成）そのものは ui テストに持たない — demo 退役後は shell 実メニューが
   実体で、その検査は gsx（`menuItems>=4`/`submenuNoRebuild`）が既に持つ。shell 実メニューの
   矢印 keyEquivalent codepoint 実値（U+F700..F703 の結線）はデータが shell 側にあり
   ui テストでは持てない（gsx 側で代替・虚偽なし）。
2. **`datacheck clampCount` は移管せず gsx `uimodsSelfTest` 宣言**（旧対象がデモの壁 1..100 で、
   テスト側で同じ値を再実装して assert するのは同語反復になるため。製品 clamp 全経路は
   `uimodsSelfTest`/`countEnterClamp` が本体）。
3. delegate protocol selector（applicationDidFinishLaunching:/applicationWillTerminate:）は
   旧対象 DemoDelegate の退役で検査対象自体が消える → gsx `launch` が実発火で担保。
4. 保存先ファイル/temp dir を使う検査は SelfTest に存在しなかった（HistoryPanel 系は全て
   メモリ上のダミーソース・DemoLog 自体は移管しない）。従って `/tmp` 検査用ディレクトリも不要。
5. r3 の `KeyRecorder.backoff` 注入は finally で復元 + `cancelActiveRecording()` で残留掃除
   （旧 finally + 追加掃除）。trampoline selector 名は衝突回避で `uiTestTrampolineAction:` に変更
   （登録機構・意味不変）。
