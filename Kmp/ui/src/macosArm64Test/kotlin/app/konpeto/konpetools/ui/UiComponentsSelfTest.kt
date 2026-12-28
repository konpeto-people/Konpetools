// K23-4 T2: ui/demo SelfTest.kt（`--selftest`・P1 足場）の components 検査を移管したもの。
// 検査の意味（codepoint 期待値・呼び順・非採条件）は旧 SelfTest から 1 文字も変えていない。
// DemoLog.line + Boolean 返りのパターンは kotlin.test アサートに変換し、DemoLog 文言の期待値は
// アサート message に残した。デモメニュー/DemoSettings/DemoDelegate 経由でしか成り立たない
// 検査は移管せず、doc/k23-4-t2-coverage.md の対応表で shell gui-selftest の代替を宣言する。
// 旧検査は window server を触らない箇所のみ（dev shell の `--selftest` で緑の実績あり）で、
// ここでも NSApplication.run / 実窓 / shell 結線を必要としない形に留める。
@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.ui

import app.konpeto.konpetools.core.api.Tile
import app.konpeto.konpetools.ui.components.ArrowKeys
import app.konpeto.konpetools.ui.components.BatteryIcon
import app.konpeto.konpetools.ui.components.HistoryPanel
import app.konpeto.konpetools.ui.components.HistoryRowSource
import app.konpeto.konpetools.ui.components.HotKeyBackoff
import app.konpeto.konpetools.ui.components.KeyRecorder
import app.konpeto.konpetools.ui.components.KeySymbols
import app.konpeto.konpetools.ui.components.MenuController
import app.konpeto.konpetools.ui.components.MenuDivider
import app.konpeto.konpetools.ui.components.MenuEntry
import app.konpeto.konpetools.ui.components.MenuImageVisibility
import app.konpeto.konpetools.ui.components.MenuLiveEntry
import app.konpeto.konpetools.ui.components.MenuSubmenu
import app.konpeto.konpetools.ui.components.SettingsFormTarget
import app.konpeto.konpetools.ui.components.SettingsFormWindow
import app.konpeto.konpetools.ui.components.TERMINATE_SEL
import app.konpeto.konpetools.ui.components.TileIcons
import app.konpeto.konpetools.ui.components.installTargetAction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.cinterop.useContents
import platform.AppKit.*
import platform.Foundation.NSString
import platform.Foundation.NSStringFromSelector
import platform.darwin.NSObject
import platform.darwin.sel_registerName

/// codepoint 一覧（16 進・空白区切り）。ログ上で mojibake を文字でなく数値で確定する
/// （旧 SelfTest の codePoints と同一・アサート message 内で使う）。
private fun codePoints(s: String): String = s.map { it.code.toString(16) }.joinToString(" ")

/// NSMenu の直下から representedObject=id の項目を引く（旧 SelfTest の subItem(id) と同じ引き方）。
private fun NSMenu.childById(id: String): NSMenuItem? =
    (0L until numberOfItems).mapNotNull { itemAtIndex(it) }.firstOrNull { (it.representedObject as? String) == id }

/// 子に id=childId を持つ submenu を探す（旧 menucheck の「入れ子を子 id から引く」と同じ）。
private fun NSMenu.submenuHolding(childId: String): Pair<NSMenuItem, NSMenu>? {
    for (i in 0L until numberOfItems) {
        val it = itemAtIndex(i) ?: continue
        val sub = it.submenu ?: continue
        if (sub.childById(childId) != null) return it to sub
    }
    return null
}

/// 検査用ダミー履歴ソース（5 行・文言は旧 demo DummyHistorySource と同一。
/// 検索検査の期待件数（'2'→1 / 'KOTLIN'→5）はこの文言に依存する）。
private class InspectionHistorySource : HistoryRowSource {
    override fun rowCount(): Int = ROWS
    override fun textAt(index: Int): String = "ダミー履歴 ${index + 1} — Kotlin/Native × AppKit interop"

    private companion object {
        private const val ROWS = 5
    }
}

/// trampoline 検査対象（カスタムセレクタを生やすだけの NSObject・旧検査の DemoDelegate 相当の壁）。
private class TrampolineHost : NSObject()

/// SettingsFormWindow の protocol 露出検査用の最小ターゲット（デモ壁の代替・保存はメモリのみ）。
private class SimpleInspectionTarget : SettingsFormTarget {
    override var maxHistoryCount: Long = 50L
    override val shortcutDisplay: String = "\u2325\u2318U" // ⌥⌘U（KeySymbols と同じ \u 構築）
    override var autostartEnabled: Boolean = false
    override fun clampCount(raw: Long): Long = raw.coerceIn(1L, 100L)
    override fun commitShortcut(keyCode: Long, modifiers: ULong, display: String): Boolean = true
    override fun resetShortcut() {}
    override var tilingDragRestoreEnabled: Boolean = true
    override var batteryMenuBarEnabled: Boolean = true
    override var presentationPort: Long = 8765L
    override var presentationBaseURLOverride: String? = null
    override var presentationAutoOpenHost: Boolean = true
    override var debugLogEnabled: Boolean = false
}

/// 検査用メニュー宣言（旧 DemoDelegate.statusMenuSpecs の「部品の形」だけ抽出:
/// 実行項目・区切り・submenu（SF Symbol 親アイコン + tileIcon 子 + 矢印 keyEquivalent・⌘mask））。
/// デモ固有の行（キーカウンタ等）は検査対象でないので持たない。
private fun buildInspectionMenu(): MenuController = MenuController().apply {
    rebuild(
        listOf(
            MenuEntry(title = "検査: 実行項目", id = "check-entry") { },
            MenuDivider,
            MenuSubmenu(
                title = "タイル検査…",
                symbolName = "square.split.2x1", // 親アイコン（旧「タイルデモ…」と同じ SF Symbol 口）
                items = listOf(
                    MenuEntry(
                        title = "左半分", id = "tile-check-left",
                        image = TileIcons.tileIcon(Tile.LEFT_HALF),
                        keyEquivalent = ArrowKeys.LEFT,
                        keyEquivalentModifierMask = NSEventModifierFlagCommand,
                    ) { },
                    MenuEntry(
                        title = "右半分", id = "tile-check-right",
                        image = TileIcons.tileIcon(Tile.RIGHT_HALF),
                        keyEquivalent = ArrowKeys.RIGHT,
                        keyEquivalentModifierMask = NSEventModifierFlagCommand,
                    ) { },
                    MenuEntry(
                        title = "最大化", id = "tile-check-max",
                        image = TileIcons.tileIcon(Tile.MAXIMIZED),
                        keyEquivalent = ArrowKeys.UP, // R8: ↑=F700 の item 実値検証も兼ねる
                        keyEquivalentModifierMask = NSEventModifierFlagCommand,
                    ) { },
                ),
            ),
        ),
    )
}

/// 1 項目ぶんの selector 応答確認（旧 checkItem と同じ基準）。応答できない項目の
/// 記述（title・selector 名・target）を返す。サブメニュー親（action は AppKit 内部
/// submenuAction:）と action なし（情報行）は対象外。
private fun checkItemResponses(item: NSMenuItem, bad: MutableList<String>) {
    if (item.submenu != null) return // サブメニュー親（action は AppKit 内部 submenuAction:）
    val action = item.action ?: return // action なし = 情報行（対象外）
    val selName = NSStringFromSelector(action) ?: "?"
    val target = item.target
    val res = if (target == null) {
        // target nil = レスポンダチェーン想定。NSApplication で応答を確認できるものだけ見る
        NSApplication.sharedApplication.respondsToSelector(action)
    } else {
        (target as NSObject).respondsToSelector(action)
    }
    if (!res) {
        // 旧 SelfTest はここで class_copyMethodList ダンプを出していた（デバッグ専用・未移管）。
        // 応答なしの候補（selector 名・target クラス）を message に残す。
        bad += "item='${item.title}' action=$selName target=${target?.let { it::class.simpleName } ?: "nil"}"
    }
}

/// メニュー全項目（ submenu 直下含む）の target-action 応答を確認し、未応答一覧を返す。
private fun unansweredActionSelectors(menu: NSMenu): List<String> {
    val bad = mutableListOf<String>()
    for (i in 0L until menu.numberOfItems) {
        val item = menu.itemAtIndex(i) ?: continue
        checkItemResponses(item, bad)
        val sub = item.submenu ?: continue
        for (j in 0L until sub.numberOfItems) {
            checkItemResponses(sub.itemAtIndex(j) ?: continue, bad)
        }
    }
    return bad
}

/// ui components の自己検査群（旧 ui/demo `--selftest` の移管・K23-4 T2）。
/// 関数名は旧 DemoLog 行の識別子（r3/d11/d12・strcheck・datacheck・selcheck・menucheck・menuV）
/// を反映し、テストログで旧検査名と照合できるようにする。
class UiComponentsSelfTest {

    // MARK: - R3 差分表是正（D-3 退避の対 / D-11 空白不採 / D-12 keySymbol）

    /** D-3 録音中ホットキー退避: `start()/stop()` の各経路で suspendAll/resumeAll が**必ず対**で
     * 走ることを呼び出し列そのもので示す（①通常対 ②二重 start 冪等 ③差し替え ④二重 stop
     * 無走査 ⑤窓 closure=cancelActiveRecording ⑥Esc。exception 経路は「stop が
     * onChange/onCancel より前」の構造で保証・KeyRecorder KDoc 参照）。 */
    @Test
    fun r3D3BackoffPairs() {
        val calls = mutableListOf<String>()
        val backoff = object : HotKeyBackoff {
            override fun suspendAll() { calls += "S" }
            override fun resumeAll() { calls += "R" }
        }
        val saved = KeyRecorder.backoff
        KeyRecorder.backoff = backoff
        try {
            val mk: () -> KeyRecorder = {
                KeyRecorder(NSButton(), onChange = { _, _, _ -> }, onCancel = {})
            }
            // ① 通常対 + ② 二重 start 冪等
            val r1 = mk()
            r1.start()
            r1.start() // 冪等（二重 suspend しない）
            assertTrue(calls.size == 1 && r1.isRecording, "r3 d3 二重start冪等（期待 calls=[S] 1本目・isRecording=true）calls=$calls")
            r1.stop()
            assertEquals(listOf("S", "R"), calls, "r3 d3 通常対（期待 [S, R]）")
            assertFalse(r1.isRecording, "r3 d3 通常対（stop 後 isRecording=false）")
            // ④ 二重 stop（resume 二重走査なし）
            r1.stop()
            assertEquals(listOf("S", "R"), calls, "r3 d3 二重stop無走査（二重 resume しない・期待 [S, R] のまま）")
            // ③ 差し替え: r2.start が r1 を stop（R）→ suspend（S）
            r1.start() // S R S
            val r2 = mk()
            r2.start() // r1 stop→R、r2 suspend→S
            assertEquals(listOf("S", "R", "S", "R", "S"), calls, "r3 d3 差し替え対（期待 [S, R, S, R, S]）")
            assertTrue(r2.isRecording && !r1.isRecording, "r3 d3 差し替え（r2 記録中・r1 は退いた）")
            // ⑤ 窓 closure 相当（cancelActiveRecording）+ 空スロットで無音
            KeyRecorder.cancelActiveRecording() // R
            KeyRecorder.cancelActiveRecording() // 対なし（active なし）
            assertEquals(listOf("S", "R", "S", "R", "S", "R"), calls, "r3 d3 closure対（2 回目 cancel は対なし・期待 [S,R,S,R,S,R]）")
            // ⑥ Esc 経路（processKey 直叩き・onCancel は発火するが recording は終わる）
            var cancels = 0
            val r3 = KeyRecorder(NSButton(), onChange = { _, _, _ -> }, onCancel = { cancels++ })
            r3.start()
            r3.processKey(53L, 0uL, null) // Esc
            assertEquals(1, cancels, "r3 d3 Esc対（onCancel 1 回発火）")
            assertFalse(r3.isRecording, "r3 d3 Esc対（Esc 後 recording 終わり）")
            assertEquals(
                calls.count { it == "S" }, calls.count { it == "R" },
                "r3 d3 suspend/resume 同数（期待 S と R の個数一致）calls=$calls",
            )
        } finally {
            KeyRecorder.cancelActiveRecording() // 他検査へ残さない（窓 closure と同じ掃除）
            KeyRecorder.backoff = saved // 検査の注入を残さない（製品結線は SettingsModule が登録）
        }
    }

    /** D-11 空白系（Tab/Return/Space）は修飾キーがあっても不採・かつ確定で recording が
     * 終わらない（正 guard → return nil 1:1）。修飾なし単発も不採。⌘U で採る・onChange 1 回。 */
    @Test
    fun r3D11WhitespaceNotAccepted() {
        var changes = 0
        val r4 = KeyRecorder(NSButton(), onChange = { _, _, _ -> changes++ }, onCancel = {})
        val cmd = NSEventModifierFlagCommand
        try {
            r4.start()
            assertTrue(r4.processKey(48L, cmd, "\u0009") && r4.isRecording, "r3 d11 空白不採 Tab（消費・不採・keyCode=48 char=U+0009）")
            assertTrue(r4.processKey(36L, cmd, "\u000D") && r4.isRecording, "r3 d11 空白不採 Return（消費・不採・keyCode=36 char=U+000D）")
            assertTrue(r4.processKey(49L, cmd, "\u0020") && r4.isRecording, "r3 d11 空白不採 Space（消費・不採・keyCode=49 char=U+0020）")
            assertTrue(r4.processKey(20L, 0uL, "u") && r4.isRecording, "r3 d11 修飾なし単発 消費・不採（keyCode=20 flags=0）")
            assertTrue(r4.processKey(34L, cmd, "u") && !r4.isRecording, "r3 d11 ⌘U 採る・録音終了（keyCode=34）")
            assertEquals(1, changes, "r3 d11 onChange 発火（期待 1）")
        } finally {
            KeyRecorder.cancelActiveRecording() // 失敗経路でも録音スロットを残さない
        }
    }

    /** D-12: keySymbol の ⌦(U+2326)/␣(U+2423)（正 ShortcutRecorder.keySymbol と一字一致・
     * `\u` エスケープ往復・UTF-8 バイト確認）。 */
    @Test
    fun r3D12KeySymbolDeleteAndSpace() {
        assertEquals("\u2326", KeySymbols.keySymbol('\uF728'), "r3 d12 keySymbol ⌦（U+F728→U+2326・期待 codepoint 2326）")
        assertEquals("\u2423", KeySymbols.keySymbol(' '), "r3 d12 keySymbol ␣（U+0020→U+2423・期待 codepoint 2423）")
        val cmd = NSEventModifierFlagCommand
        val ns = (KeySymbols.displayString(cmd, '\uF728') as Any) as NSString
        assertEquals(2L, ns.length.toLong(), "r3 d12 ⌘⌦ が NSString 往復で 2 unit（mojibake でない）")
        val d12Utf8 = ("\u2326\u2423").encodeToByteArray().joinToString(" ") { (it.toInt() and 0xff).toString(16) }
        assertEquals("e2 8c a6 e2 90 a3", d12Utf8, "r3 d12 ⌦␣ UTF-8（期待 e2 8c a6 e2 90 a3）")
    }

    // MARK: - strcheck 表示文字列の符号化往復（ラウンド 2「⌥⌘U」→「で発U」mojibake 再発検査）

    /** a) ソースリテラル vs `\u` エスケープ。ここで不一致ならコンパイル時定数埋め込み段階で壊れている。 */
    @Test
    fun strcheckConstantEmbedding() {
        val literal = "⌥⌘U" // ソース生リテラル（コンパイル時に UTF-8 バイトとして埋め込まれる経路）
        val escaped = "\u2325\u2318U" // エスケープ表記（ソース符号化と無関係な基準値）
        val expected = "2325 2318 55" // ⌥=2325 / ⌘=2318 / U=55
        assertEquals(expected, codePoints(literal), "strcheck 定数埋め込み source 生リテラル（期待[$expected]）")
        assertEquals(escaped, literal, "strcheck 定数埋め込み リテラル=\\u エスケープ（表示はエスケープ構築に統一済み）")
    }

    /** 実表示に使う定数（既定ショートカット・components の記号表）の実体を同じ基準で見る。
     * 旧検査の `DemoSettings().recordedShortcut` は KeySymbols からの同一構築（DEMO_DEFAULT_SHORTCUT）
     * なので、単一データ源の KeySymbols を直接組んで同じ期待値を見る。 */
    @Test
    fun strcheckRealConstants() {
        val display = KeySymbols.OPTION + KeySymbols.COMMAND + "U"
        val symbols = KeySymbols.modifierSymbols.joinToString("") { it.first }
        assertEquals("2325 2318 55", codePoints(display), "strcheck 実定数 既定ショートカット表示（期待[2325 2318 55]=$display")
        assertEquals("2303 2325 21e7 2318", codePoints(symbols), "strcheck 実定数 記号表（Apple HIG 順 ⌃⌥⇧⌘・期待[2303 2325 21e7 2318]）")
    }

    /** b) NSString 往復: K/N は String を `Any`（= ObjC の id）へ入れる瞬間に NSString 化する。
     * この明示 cast は title setter 等と同一のブリッジ経路。UTF-16 長（3 unit）と UTF-8 バイト列を検証。 */
    @Test
    fun strcheckNsStringUtf8RoundTrip() {
        val display = KeySymbols.OPTION + KeySymbols.COMMAND + "U"
        val ns = (display as Any) as NSString
        assertEquals(3L, ns.length.toLong(), "strcheck NSString UTF-16 長（期待 3 unit）")
        val kotlinUtf8 = display.encodeToByteArray().joinToString(" ") { (it.toInt() and 0xff).toString(16) }
        assertEquals("e2 8c a5 e2 8c 98 55", kotlinUtf8, "strcheck kotlinUtf8（期待[e2 8c a5 e2 8c 98 55]）")
    }

    /** c) 実部品往復（実機で壊れて見えたのは録音ボタンの title。同じ部品・同じ setter を通す）。 */
    @Test
    fun strcheckComponentRoundTrip() {
        val display = KeySymbols.OPTION + KeySymbols.COMMAND + "U"
        val label = NSTextField.labelWithString(display)
        val btn = NSButton.buttonWithTitle(title = display, target = null, action = null)
        val mi = NSMenuItem(title = display, action = null, keyEquivalent = "")
        val recButton = NSButton()
        val rec = KeyRecorder(recButton, onChange = { _, _, _ -> }, onCancel = {})
        rec.display = display // 実際の表示経路（button.title への setter）を通す
        assertEquals(display, label.stringValue, "strcheck 部品往復 label（codepoints=[${codePoints(label.stringValue ?: "")}]）")
        assertEquals(display, btn.title, "strcheck 部品往復 button（codepoints=[${codePoints(btn.title ?: "")}]）")
        assertEquals(display, mi.title, "strcheck 部品往復 menuItem（codepoints=[${codePoints(mi.title ?: "")}]）")
        assertEquals(display, recButton.title, "strcheck 部品往復 recorder（codepoints=[${codePoints(recButton.title ?: "")}]）")
    }

    // MARK: - datacheck 履歴データソース（HistoryPanel・headless）

    /** 履歴データソース（NSArrayDataSource 相当: ダミー 5 行）。 */
    @Test
    fun datacheckHistoryRows() {
        val rows = HistoryPanel(InspectionHistorySource()).selfTestRowCount()
        assertEquals(5L, rows, "datacheck history rows（ダミー 5 行数え上がるか・期待 5）")
    }

    /** 空データソースは 0 行（空状態表示に切り替わる前提）。 */
    @Test
    fun datacheckHistoryRowsEmpty() {
        val emptyRows = HistoryPanel(
            object : HistoryRowSource {
                override fun rowCount(): Int = 0
                override fun textAt(index: Int): String = ""
            },
        ).selfTestRowCount()
        assertEquals(0L, emptyRows, "datacheck history rows(empty)（空状態表示への前提・期待 0）")
    }

    /** 選択受け口: 窓未構築の choose は no-op（クラッシュせず・onSelect 呼ばれず）。 */
    @Test
    fun datacheckChooseWithoutWindowNoop() {
        var chosenText: String? = null
        val hp = HistoryPanel(InspectionHistorySource())
        hp.onSelect = { chosenText = it }
        hp.choose(0L)
        assertEquals(null, chosenText, "datacheck choose(window未構築)=no-op（呼ばれず・閉じず）")
    }

    /** 検索フィルタ（表示配列基準・Swift applyFilter と同じ期待値）:
     * ダミー5件 → "2" で 1 件 → "zzz" で 0 件 → 大文字小文字無視で全件 → クリアで 5 件。
     * 窓なし（headless）でも setQuery→applyFilter 経路が壊れないことの検査を兼ねる。 */
    @Test
    fun datacheckSearchFilter() {
        val hs = HistoryPanel(InspectionHistorySource())
        hs.setQuery("2")
        assertEquals(1, hs.displayedRowCount(), "datacheck search filter '2'→1 件")
        hs.setQuery("zzz")
        assertEquals(0, hs.displayedRowCount(), "datacheck search filter 'zzz'→0 件")
        hs.setQuery("KOTLIN") // 小文字混在データの大文字検索 = 大小無視の実証
        assertEquals(5, hs.displayedRowCount(), "datacheck search filter 'KOTLIN'→5 件（大小無視）")
        hs.setQuery("")
        assertEquals(5, hs.displayedRowCount(), "datacheck search filter クリア→5 件")
    }

    // MARK: - selcheck selector 露出・trampoline（K/N target-action の唯一の口）

    /** AppKit 標準 `terminate:`（メニュー「終了」・情報タブボタンが叩く selector）が
     * NSApplication に存在するか。旧 `--selftest` は NSApp.run() 前に同じ呼び出しを
     * dev shell で通しており、テストバイナリでも同じ前提（window server を触らない）。 */
    @Test
    fun selcheckTerminateOnNSApplication() {
        assertTrue(
            NSApplication.sharedApplication.respondsToSelector(TERMINATE_SEL),
            "selcheck terminate: on NSApplication（AppKit 標準・ビルドでは検証できない実行時解決の穴）",
        )
    }

    /** trampoline 往復: 登録済み action を performSelector で実際に叩いて呼び出しを確認する
     * （K/N はカスタムメソッドを ObjC 側へ出さないため、installTargetAction が唯一の口。
     * ここを通る＝メニュークリックと同じ経路が実在することになる）。 */
    @Test
    fun selcheckTrampolineRoundTrip() {
        val host = TrampolineHost()
        val invoked = mutableListOf<String>()
        val trampolineSel = installTargetAction(host, "uiTestTrampolineAction:") { arg ->
            invoked += "called:$arg"
        }
        assertTrue(host.respondsToSelector(trampolineSel), "selcheck trampoline respondsToSelector（class_addMethod で露出）")
        host.performSelector(trampolineSel, withObject = "ping")
        assertEquals("called:ping", invoked.firstOrNull(), "selcheck trampoline roundTrip（performSelector=クリックと同経路・期待 called:ping）invoked=$invoked")
    }

    /** メニュー全項目の target が action selector に応答するか（components の MenuController
     * 結線・ submenu 直下含む。旧検査は demo メニュー経由だったが、結線機構自体の検査なので
     * 検査用宣言に置き換えて同基準で回る。デモ/実メニューの*内容*は gui-selftest 側）。 */
    @Test
    fun selcheckMenuItemsRespondToAction() {
        val menu = buildInspectionMenu().menu
        val unanswered = unansweredActionSelectors(menu)
        assertTrue(unanswered.isEmpty(), "selcheck item 全項目 target が action selector に応答（未応答=$unanswered・installTargetAction で生成箇所に selector 名を書いていること）")
    }

    /** protocol 準拠が ObjC runtime に出ているか（Kotlin override の selector 露出・
     * 対象は components の窓部品）。applicationDidFinishLaunching:/applicationWillTerminate:
     * はシェル実アプリの gui-selftest `launch` が実発火で担保（対応表参照）。 */
    @Test
    fun selcheckWindowShouldCloseExposed() {
        val window = SettingsFormWindow(SimpleInspectionTarget())
        assertTrue(
            window.respondsToSelector(sel_registerName("windowShouldClose:")),
            "selcheck windowShouldClose: SettingsFormWindow（NSWindowDelegate 露出・閉じる経路の前提）",
        )
    }

    // MARK: - menucheck MenuKit R7（submenu 構造 / 矢印 keyEquivalent / ライブ行 hidden）

    /** a) `MenuSubmenu` が実 NSMenu として items=3 + 親項目にアイコン（旧「タイルデモ…」行の
     * 部品形・id から入れ子を引く引き方も含む）。実メニューの行内容は gui-selftest `menuItems` 側。 */
    @Test
    fun menuR7SubmenuStructure() {
        val menu = buildInspectionMenu().menu
        val (tileParent, tileSub) = assertNotNull(
            menu.submenuHolding("tile-check-left"),
            "menucheck submenu 入れ子を子 id（representedObject）から引けるか",
        )
        assertEquals(3L, tileSub.numberOfItems.toLong(), "menucheck submenu items（期待 3）")
        assertTrue(tileParent.image != null, "menucheck submenu 親アイコン（SF Symbol 口→NSImage 非 null）")
    }

    /** b) 矢印 keyEquivalent: **Apple 正式マッピング ↑=U+F700 / ↓=U+F701 / ←=U+F702 / →=U+F703**
     * （R8 訂正。当初 F702〜F705 並べで → が F1 表示になった実機フィードバックうけ）が NSMenuItem の
     * 生文字列として不変（codepoint 検証・mojibake チェーン非依存）。mask=⌘。
     * **表示（⌘← グリフ）は AppKit の描画仕事**なので実機目視（自己宣言できるのは
     * 「生値が不変に渡っている」まで・正直記録）。shell 実メニューのコードポイント実値は
     * データが shell 側 → gui-selftest `menuItems`/`submenuNoRebuild` 側で代替（対応表参照）。 */
    @Test
    fun menuR7ArrowKeyEquivalentCodePoints() {
        val (_, tileSub) = assertNotNull(buildInspectionMenu().menu.submenuHolding("tile-check-left"), "menucheck submenu 取得")
        val left = assertNotNull(tileSub.childById("tile-check-left"), "menucheck ← 項目取得")
        val right = assertNotNull(tileSub.childById("tile-check-right"), "menucheck → 項目取得")
        val up = assertNotNull(tileSub.childById("tile-check-max"), "menucheck ↑ 項目取得")
        val cmdMask = NSEventModifierFlagCommand
        val ke = left.keyEquivalent ?: ""
        assertEquals("f702", codePoints(ke), "menucheck arrow ← item 実値（期待 f702・NSLeftArrowFunctionKey）")
        assertEquals("f703", codePoints(right.keyEquivalent ?: ""), "menucheck arrow → item 実値（期待 f703・R8 訂正）")
        assertEquals("f700", codePoints(up.keyEquivalent ?: ""), "menucheck arrow ↑ item 実値（期待 f700）")
        assertEquals("f700", codePoints(ArrowKeys.UP), "menucheck arrow 定数↑（期待 f700）")
        assertEquals(1, ke.length, "menucheck arrow keyEquivalent 1 文字（私的領域 1 codepoint）")
        assertEquals(cmdMask, left.keyEquivalentModifierMask, "menucheck arrow ← mask=⌘")
        assertEquals(cmdMask, right.keyEquivalentModifierMask, "menucheck arrow → mask=⌘")
        assertEquals(cmdMask, up.keyEquivalentModifierMask, "menucheck arrow ↑ mask=⌘")
        assertTrue(left.image != null, "menucheck arrow 子アイコン（tileIcon 画像口）")
    }

    /** c) `MenuLiveEntry` の空→hidden 切替（Swift battery visible=false 相当・
     * menuNeedsUpdate = メニュー開直前と同一経路）。 */
    @Test
    fun menuR7LiveRowHiddenWhenEmpty() {
        var visible = true
        val ctrl = MenuController()
        ctrl.rebuild(
            listOf(MenuLiveEntry(id = "battery-check", titleProvider = { if (visible) "バッテリー 87%（検査）" else "" })),
        )
        val menu = ctrl.menu
        val batt = assertNotNull(menu.childById("battery-check"), "menucheck liveRow 項目（representedObject=id）取得")
        val delegate = ctrl.menu.delegate as? MenuController
        assertNotNull(delegate, "menucheck liveRow MenuController が NSMenuDelegate")
        visible = false
        delegate!!.menuNeedsUpdate(menu)
        assertTrue(batt.isHidden(), "menucheck liveRow 空→hidden（menuNeedsUpdate 同一経路）")
        visible = true
        delegate.menuNeedsUpdate(menu)
        assertTrue(!batt.isHidden() && batt.title?.contains("バッテリー") == true, "menucheck liveRow 非空→表示・タイトル追従")
    }

    // MARK: - menuV P2-V（自作アイコン / KVC visible 焼込み / クリック口付きライブ行）

    /** a) 自作アイコン構造: [TileIcons] は lazy drawingHandler 版なので描画コンテキスト無しで
     * 生成できる。非 null・template・キャンバスサイズ（22×15）と格子割り対応
     * （半分2列・4隅2×2・最大化1×1・2/3 系3列）。**実ピクセルの見えは実機目視**。 */
    @Test
    fun menuVTileIconStructure() {
        val tile = TileIcons.tileIcon(Tile.LEFT_TWO_THIRDS)
        val (w, h) = tile.size.useContents { Pair(width, height) }
        assertTrue(tile.template, "menuV tileIcon template 画像（ハイライトで自動反転）")
        assertEquals(TileIcons.WIDTH, w, "menuV tileIcon キャンバス幅（期待 22）")
        assertEquals(TileIcons.HEIGHT, h, "menuV tileIcon キャンバス高（期待 15）")
        assertEquals(2 to 1, TileIcons.tileGrid(Tile.LEFT_HALF), "menuV 格子 半分=2列")
        assertEquals(2 to 2, TileIcons.tileGrid(Tile.TOP_LEFT), "menuV 格子 4隅=2x2")
        assertEquals(1 to 1, TileIcons.tileGrid(Tile.MAXIMIZED), "menuV 格子 最大化=1x1")
        assertEquals(3 to 1, TileIcons.tileGrid(Tile.LEFT_TWO_THIRDS), "menuV 格子 2of3=3col")
    }

    /** a) バッテリーアイコン構造: 充電キャンバス 34(+10)×20 / 非充電 34×20・template。
     * （充電=`BASE_WIDTH+BOLT_ZONE`×`HEIGHT`・**実描画は実機目視**） */
    @Test
    fun menuVBatteryIconStructure() {
        val battCharging = BatteryIcon.icon(87, isCharging = true)
        val cSize = battCharging.size.useContents { Pair(width, height) }
        val battIdle = BatteryIcon.icon(null, isCharging = false)
        val iSize = battIdle.size.useContents { Pair(width, height) }
        assertTrue(battCharging.template && battIdle.template, "menuV batteryIcon template（充電/非充電）")
        assertEquals(
            Pair(BatteryIcon.BASE_WIDTH + BatteryIcon.BOLT_ZONE, BatteryIcon.HEIGHT), cSize,
            "menuV batteryIcon 充電キャンバス（期待 44x20）",
        )
        assertEquals(Pair(BatteryIcon.BASE_WIDTH, BatteryIcon.HEIGHT), iSize, "menuV batteryIcon 非充電キャンバス（期待 34x20）")
    }

    /** b) KVC visible 焼込み read-back: image 口経由で `preferredImageVisibility=1` が
     * NSMenuItem に届いているか（NSInvocation 発火 → KVC `valueForKey:` 読み戻し）。
     * setter を持たない旧 OS では焼込み不要なので n/a（旧 DemoLog の正直分岐と同じ）。 */
    @Test
    fun menuVKvcVisibleReadBack() {
        val (_, tileSub) = assertNotNull(buildInspectionMenu().menu.submenuHolding("tile-check-left"), "menuV kvc submenu 取得")
        val tileChild = assertNotNull(tileSub.childById("tile-check-left"), "menuV kvc 画像付き項目（image 口で組み立てた項目）")
        val supported = MenuImageVisibility.supported
        val readBack = MenuImageVisibility.readBack(tileChild)
        if (supported) {
            assertEquals(1L, readBack, "menuV kvc readBack（期待 1・macOS 27 の既定隠しへの runtime 焼込み口）")
        }
        // setter 無し OS（macOS 26 以前）は焼込み不要なので readBack==1 を要求しない（n/a 分岐）
        assertTrue(tileChild.image != null, "menuV kvc item 画像非 null")
    }

    /** c) クリック口付きライブ行: `action 発火 → Kotlin コールバック到達 → 状態反転 →
     * menuNeedsUpdate 再評価でタイトル追従`（司会結線要件・貼付権限行相当・原状復帰まで）。 */
    @Test
    fun menuVLiveClickTitleFollowsAction() {
        var granted = false
        val before = granted
        val ctrl = MenuController()
        ctrl.rebuild(
            listOf(
                MenuLiveEntry(
                    id = "permission-check",
                    titleProvider = { if (granted) "貼付権限: 許可済" else "貼付権限: 未許可（クリックで設定）" },
                    onClick = { granted = !granted },
                ),
            ),
        )
        val menu = ctrl.menu
        val perm = assertNotNull(menu.childById("permission-check"), "menuV liveClick 項目取得")
        val hasAction = perm.action != null
        assertTrue(hasAction, "menuV liveClick action 付与（MenuLiveEntry.onClick のクリック口）")
        // trampoline は id 返り（@@:@）。performSelector は object 返り前提なので安全
        //（void 返り performSelector の SIGSEGV 教訓 §5-3 とは別枠・TargetAction 参照）
        (perm.target as? NSObject)?.performSelector(perm.action!!, withObject = perm)
        assertTrue(granted != before, "menuV liveClick 発火→コールバック到達→状態反転")
        (menu.delegate as? MenuController)?.menuNeedsUpdate(menu)
        val wantText = if (granted) "許可済" else "未許可"
        assertTrue(perm.title?.contains(wantText) == true, "menuV liveClick 再評価タイトル'$wantText'（action とタイトル再評価の両立）")
        // 検査で反転した状態は戻す（汚染を残さない）
        (perm.target as? NSObject)?.performSelector(perm.action!!, withObject = perm)
        assertEquals(before, granted, "menuV liveClick 原状復帰（反転状態を残さない）")
    }
}
