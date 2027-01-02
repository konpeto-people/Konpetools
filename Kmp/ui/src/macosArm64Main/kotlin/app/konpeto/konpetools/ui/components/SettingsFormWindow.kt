@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.ui.components

import app.konpeto.konpetools.core.api.AutoAppearance
import app.konpeto.konpetools.core.api.Tile
import kotlinx.cinterop.cValue
import kotlinx.cinterop.useContents
import platform.AppKit.*
import platform.CoreGraphics.CGRectMake
import platform.darwin.NSObject
import platform.Foundation.NSNotification
import platform.Foundation.NSRange
import platform.Foundation.NSTimer

/// 設定窓のタイルショートカット行の宣言（1 行 = 間取りミニ図 + ラベル + 録音 + 既定/解除）。
/// `TilingShortcuts.bindings`（Swift）/ shell のキー表（K/N）から結線側が組み立てる。
/// id は保存・ホットキー共通の安定識別子（表示名が変わっても変わらない）。
class SettingsTilingRow(
    val id: String,
    /// 行ラベル（例「左半分」）。窓側で「:」を添える。
    val label: String,
    /// 間取りミニ図の種別（[TileIcons] でアイコン化。null=アイコン無し）。
    val tile: Tile? = null,
    /// 既定キーの有無（D-15）。true=行ボタン「既定」/ false=「解除」（既定キーなし行）。
    val hasDefaultKey: Boolean = true,
    /// 既定キーの表示（例「⌘←」）。未録音・未登録時の行表示のフォールバック（nil→「未設定」）。
    val defaultDisplay: String? = null,
)

/// 設定窓が読み書きする対象の結線口（Swift 版 Utility の出稿思想に寄せた protocol 注入）。
/// 保存先（CFPreferences / NSUserDefaults / ダミー）はこの部品から見て不透明。
/// 値の即時反映（OK ボタンなし）前提で、get/set がそのまま保存の読み書きになること。
///
/// P2-V で 5 タブ化（Swift `SettingsWindow.swift` の正に一致）に伴い、タイル /
/// メニューバー表示 / プレゼンツール / ヘルプ の口を追加した。**既定実装付き**なので
/// 既存の結線側（`by settingsModule` 委譲を含む）は壊れない。
interface SettingsFormTarget {
    /// 履歴件数上限。書き込み側は必ず [clampCount] を通して渡す。
    var maxHistoryCount: Long

    /// ショートカットの表示文字列（例 "⌥⌘V"）。未設定フォールバックの既定値は
    /// 実装側が返す（部品はただ表示するだけ = D-11 の解釈境界）。
    val shortcutDisplay: String

    /// ログイン時起動トグルの値。実体（LaunchAgent）の適用は結線側（B）の責務。
    var autostartEnabled: Boolean

    /// 件数の clamp（散在リテラル防止: 実装は Core の範囲定数を通す）。
    fun clampCount(raw: Long): Long

    /// 録音確定の受け取り。`modifiers` は **NSEvent modifierFlags** の生値
    /// （Carbon 生値への換算は結線側の責務・KeyRecorder の KDoc 参照）。
    /// 返り値 false = 登録失敗（衝突等）→ 窓は表示を元へロールバックする（Swift
    /// `onShortcutChange` の Bool と同じ契約・P2-V）。
    fun commitShortcut(keyCode: Long, modifiers: ULong, display: String): Boolean

    /// ショートカットを「未設定（= 実装側既定）」へ戻す。
    fun resetShortcut()

    // MARK: - タブ「タイルショートカット」（P2-V・既定=行なしで旧結線はそのまま通る）

    /// タイル行の宣言（この順が表示順・単一のデータ源から結線側が渡す）。
    val tilingRows: List<SettingsTilingRow> get() = emptyList()

    /// 有効中のタイルキー表示（id → "⌘←"）。再表示とロールバック用（Swift
    /// `tilingDisplaysProvider` 相当）。
    fun tilingDisplays(): Map<String, String> = emptyMap()

    /// タイルキー録音確定（Swift `onTilingShortcutChange` 相当）。false=失敗→ロールバック。
    fun commitTilingShortcut(id: String, keyCode: Long, modifiers: ULong, display: String): Boolean = false

    /// タイルキーを既定に戻す / 既定キーなし行は解除（Swift `onTilingShortcutReset`）。
    fun resetTilingShortcut(id: String): Boolean = false

    /// 「ドラッグ時に元のウインドウサイズに戻す」切替（M10 相当）。
    var tilingDragRestoreEnabled: Boolean
        get() = false
        set(value) {}

    // MARK: - タブ「メニューバー表示」（M12 相当）

    /// バッテリー残量のメニューバー表示（チェック即保存・表示可否の判定は結線側）。
    var batteryMenuBarEnabled: Boolean
        get() = false
        set(value) {}

    // MARK: - タブ「こんぺっと」（M29・既定実装付きで旧結線はそのまま通る）

    /// こんぺっと（マウス追尾ペット）の表示トグル。即保存。
    /// ON/OFF の即反映（オーバーレイ窓の出し入れ）は結線側の責務。
    var konpettoEnabled: Boolean
        get() = false
        set(value) {}

    // MARK: - タブ「外観」（M30b・既定実装付きで旧結線はそのまま通る）

    /// 周囲光による Light/Dark 自動切替の ON/OFF。即保存。
    /// ON/OFF の即反映（ポーリング結線の張り剥がし）は結線側の責務。
    var autoAppearanceEnabled: Boolean
        get() = false
        set(value) {}

    /// Dark 候補 lux 閾値（上限）。窓はスライダー位置から core 対数写像で変換した実 lux を渡す。
    /// 保存域 clamp・暗い/明るい帯の政策は core `AppSettings`/`AutoAppearance`。
    var autoAppearanceDarkLux: Double
        get() = 0.0
        set(value) {}

    /// Light 候補 lux 閾値（下限）。即保存。
    var autoAppearanceLightLux: Double
        get() = 0.0
        set(value) {}

    /**
     * 画面輝度による手動外観切替（輝度＝スイッチ・M30-M2）の ON/OFF。即保存。
     * **[autoAppearanceEnabled] と排他**（core `AppSettings` setter が相互に OFF を強制・D-34）。
     * ON/OFF の即反映（tap 張り剥がし・輝度ポーリング）は結線側の責務。
     */
    var manualBrightnessEnabled: Boolean
        get() = false
        set(value) {}

    /// 現在 lux のライブ行文言（窓可視中に 1s で呼ばれる。**結線側はセンサー直読み**で
    /// OFF 中でも実値を返すこと・較正用途）。結線なしは null → 窓は「—」を出す。
    fun autoAppearanceStatusLine(): String? = null

    // MARK: - タブ「プレゼンツール」（M21・D-18。次回起動反映・結線口は保存のみ）

    /// サーバポート。書き込み側は [presentationPortRange] に clamp 済みで受ける。
    var presentationPort: Long
        get() = 0L
        set(value) {}

    /// ポートの許容域（結線側は core `PresentationDefaults.PORT_RANGE` を渡す・散在リテラル禁止）。
    val presentationPortRange: LongRange get() = 1024L..65535L

    /// base URL 上書き（空で自動=LAN IP へ戻る）。末尾 `/` の除去は結線側（AppSettings 側）。
    var presentationBaseURLOverride: String?
        get() = null
        set(value) {}

    /// メニュー起動時に司会画面を自動で開くか（localhost）。
    var presentationAutoOpenHost: Boolean
        get() = false
        set(value) {}

    /// autosave 保存先パス（注記ラベルに出す。core 定数の写しを結線側が渡す）。
    val presentationAutosavePath: String get() = ""

    // MARK: - タブ「ヘルプ」

    /// ヘルプタブの表示行（バージョン・モジュール・履歴件数・ホットキー）。開くたびに取得。
    fun helpLines(): List<String> = emptyList()

    /// デバッグログスイッチ（M11）。ON の間だけ diag.log に書く（書き可否の読取は結線側）。
    var debugLogEnabled: Boolean
        get() = false
        set(value) {}
}

/// 設定ウィンドウ部品（Swift 側 `SettingsWindow.swift` の K/N 版・P2-V で 5 タブ化 →
/// M29 で 6 タブ化 → M30b で 7 タブ化、「こんぺっと」「外観」追記）。
///
/// タブ構成は Swift の正に一致（追加順も同じ）+ M29 追記:
/// - 「クリップボード履歴」件数上限（field+stepper）/ 履歴ショートカット録音 /
///   ログイン時起動 / 注意ラベル
/// - 「タイルショートカット」キー表から生成的に組む行（アイコン+ラベル+録音+既定/解除）を
///   スクロールペイン（legacy バー常時表示）+ ドラッグ復元チェック
/// - 「メニューバー表示」バッテリー残量チェック + 注記
/// - 「プレゼンツール」ポート（field+stepper）/ base URL / 保存先注記 / 自動 open /
///   次回起動反映注記（**保存のみ・反映はプレゼンツール再起動**）
/// - 「こんぺっと」表示チェック + 注記（M29・即反映は結線側）
/// - 「外観」モード radio 3 態（オフ/周囲光センサー/画面輝度・M2 排他）+ lux 閾値スライダー
///   （対数写像は core `AutoAppearance`）+ 現在明るさライブ行（窓可視中 1s・直読みは結線側注入・
///   文言はモードに応じて結線側が選択・M30b）
/// - 「ヘルプ」情報行（helpLines）+ デバッグログスイッチ
/// 警告・報告はタブ共通の**最下行ラベル**（Swift の stack 最下 statusLabel と同じ）。
///
/// 値は変更即反映・OK ボタンなし（Swift と同じ設計）。保存先は [SettingsFormTarget] 注入。
///
/// ## レイアウトの約束（実機フィードバックラウンド 2/3 で確定した形・崩すな）
/// - NSGridView は **全行きっちり 4 列**（列数不一致が列幅の連動崩れを生む）。
///   空セルは NSView スペーサ。長いラベル行は `mergeCellsInHorizontalRange:verticalRange:`
///   で全列結合（truncation 防止）
/// - grid は **Auto Layout で tab 内左上に固定**（0 寸法 addSubview だと AppKit の
///   非クリップ挙動でフォームが tab 枠外へ零れる）
/// - tabView 自体は **frame + springs & struts**（NSTabView は isFlipped=true なので
///   非 flipped 親への Auto Layout top/bottom が内部 autoresizing 制約と合成されて
///   定数どおりの解にならない — ラウンド 3 の制約ダンプ実測）
/// - 窓は non-resizable（titled+closable のみ）なので frame 計算で tabView/最下行が
///   完全決定できる: tabView (16, 64, 540, 470)・statusLabel y=34（Swift の
///   stack top16 + spacing14 を frame で写した値）。M29 で 6 タブ化後はラベル短縮で
///   対応（tabPosition=left は現 macOS で**レイアウト無視**・実測は横 segmented control
///   1 本。知見 doc/kb-konpetto.md §7。ラベル一覧は selfTest で文言ピン）
/// - フィールドは幅制約明示 + `initialFirstResponder` を録音ボタンへ（自動フォーカスの
///   全選択リング防止）
class SettingsFormWindow(
    private val target: SettingsFormTarget,
    /// 窓タイトル（メニュー/タスクバー識別。Swift の "KonpeTools 設定" を結線側が渡す）。
    private val windowTitle: String = "設定",
    /// ヘルプタブのフォールバック文（target.helpLines() が空のときだけ出す。
    /// 結線済み運用では helpLines が正なので通常は出番なし）。
    private val aboutText: String = "",
    /// 終了ボタン文言。**P2-V で廃止表示**（Swift 正の設定窓に終了ボタンは無く、
    /// 終了はメニューのみ）。引数は結線互換のためKeeping・nil 判定のみ互換維持。
    private val quitButtonTitle: String? = null,
    /// 件数 stepper の可動域。既定はデモ域（製品域は Core の範囲定数を結線側が渡す）。
    private val countRange: LongRange = 1L..100L,
    /// ログイン時起動 checkbox の文言（LaunchAgent 実体は B の領域なので表示と値だけ）。
    private val autostartTitle: String = "ログイン時に起動",
) : NSObject(), NSWindowDelegateProtocol, NSTextFieldDelegateProtocol {

    private var window: NSWindow? = null

    // --- 部品（配置の意味は build() 側のコメント参照） ---
    private var countField: NSTextField? = null
    private var stepper: NSStepper? = null
    private var autostartCheck: NSButton? = null
    private var dragRestoreCheck: NSButton? = null
    private var batteryCheck: NSButton? = null
    private var konpettoCheck: NSButton? = null
    // 外観タブ（M30b・radio 3 態は M2）: モード radio + 対数 lux スライダー 2 本（値ラベル付き）+ ライブ行
    private var modeOffRadio: NSButton? = null
    private var modeSensorRadio: NSButton? = null
    private var modeBrightRadio: NSButton? = null
    private var darkLuxSlider: NSSlider? = null
    private var lightLuxSlider: NSSlider? = null
    private var darkLuxLabel: NSTextField? = null
    private var lightLuxLabel: NSTextField? = null
    private var appearanceLiveLabel: NSTextField? = null
    /** 窓可視中の 1s ライブ更新 Timer（非可視化・クローズで自己消滅）。 */
    private var luxTimer: NSTimer? = null
    private var debugLogCheck: NSButton? = null
    private var presPortField: NSTextField? = null
    private var presPortStepper: NSStepper? = null
    private var presBaseField: NSTextField? = null
    private var presAutoOpenCheck: NSButton? = null
    private var helpLabel: NSTextField? = null
    private var statusLabel: NSTextField? = null
    private var recorder: KeyRecorder? = null
    /// タイル tab の録音部品（id → 部品）。単一スロット管理は [activeRecorder] が担う。
    private val tilingRecorders = LinkedHashMap<String, KeyRecorder>()
    private val tilingRowById = LinkedHashMap<String, SettingsTilingRow>()
    /// 「録音は同時 1 本」（Swift ShortcutRecorder.recording static 相当・窓レベル枠）。
    private var activeRecorder: KeyRecorder? = null
    // レイアウト検証（--gui-selftest）とタイトル読み戻し用保持
    private var tabView: NSTabView? = null
    private var formGrid: NSGridView? = null
    private var menuBarGrid: NSGridView? = null
    private var presStack: NSStackView? = null // F1 再構築: grid→stack（正と同型）
    private var recButton: NSButton? = null
    /// タブ数（検証ログ用・7 固定のはずの実測値を出す。M29 こんぺっと/M30b 外観で追加）。
    val tabCount: Int get() = tabView?.numberOfTabViewItems?.toInt() ?: -1
    /// タブラベルの実値「a/b/c…」ラベルは横幅不足で短縮運用（M29・kb-konpetto §7）。
    /// 長名への逆戻り（segmented control で切り詰められる）を shell gate で防ぐため出す。
    val tabLabels: String
        get() {
            val tv = tabView ?: return "-"
            return (0L until tv.numberOfTabViewItems)
                .joinToString("/") { tv.tabViewItemAtIndex(it)?.label ?: "?" }
        }

    /// tab「タイルショートカット」のスクロール（検証と scroll-to-top 用保持）。
    private var tilingScroll: NSScrollView? = null
    private var tilingDocument: NSView? = null

    /// 現在表示中なら閉じる、無ければ開いて前面化。
    /// **D-9 の注記**: 正 SettingsWindow は `show()` のみ（再選択=前面化で閉じない）。
    /// 本 toggle は「開閉」を期待する結線（デモ・グローバル ⌥⌘S）用の追加口。
    /// メニュー「設定…」は正 semantics の [show] を使うこと（結線例は R3 報告/uimods 側コメント）。
    fun toggle() {
        val w = window ?: build().also { window = it }
        if (w.isVisible()) w.orderOut(null) else show(w)
    }

    /// 窓を開く（開き済みなら**閉じずに**前面に出すだけ・正 SettingsWindow.show 1:1・D-9）。
    /// ステータス行クリア→値再同期→center→activate→前面化。メニュー「設定…」の再選択で
    /// 窓が閉じる toggle 意味論からの是正。開閉トグルが必要な結線（ホットキー等）は
    /// [toggle] を使う。
    fun show() {
        val w = window ?: build().also { window = it }
        show(w)
    }

    /// キーウィンドウなら閉じる（Esc ハンドラから。他所がキーのときは何もしない）。
    fun closeIfKey() {
        val w = window ?: return
        if (NSApplication.sharedApplication.keyWindow == w) w.performClose(null)
    }

    /// 窓が今表示中か（検証・結線側から）。未構築なら false。
    fun isVisible(): Boolean = window?.isVisible() == true

    /// 開いている窓の設定値をフォームへ再同期する（外部から値が変わったとき用）。
    fun refresh() {
        if (window != null) refreshFromTarget()
    }

    /// 検証用（`--gui-selftest`・ラウンド 2/3 の機械検査を製品構成でも維持するため public）:
    /// 強制レイアウト後に「フォーム（履歴 tab の grid）が tab view のコンテンツ領域に
    /// 収まっているか」「tabView がタイトルバー下に収まり上部余白 ≥8px か（tabClip)」
    /// 「録音ボタン表示が設定値から不変か」を数値で返す。
    fun selfTestReport(): String {
        val w = window ?: return "settings: window 未構築"
        w.contentView?.layoutSubtreeIfNeeded() // 制約 → frame 反映を済ませてから読む
        val tv = tabView ?: return "settings: tabView 未構築"
        val grid = formGrid ?: return "settings: grid 未構築"
        val g = grid.convertRect(grid.bounds, toView = null) // 窓基準
        val c = tv.convertRect(tv.contentRect(), toView = null) // 同じく窓基準
        val gx = g.useContents { origin.x }
        val gy = g.useContents { origin.y }
        val gw = g.useContents { size.width }
        val gh = g.useContents { size.height }
        val cx = c.useContents { origin.x }
        val cy = c.useContents { origin.y }
        val cw = c.useContents { size.width }
        val ch = c.useContents { size.height }
        val inside = gw > 200.0 && gh > 40.0 &&
            gx >= cx - 1.0 && gy >= cy - 1.0 &&
            gx + gw <= cx + cw + 1.0 && gy + gh <= cy + ch + 1.0
        // ラウンド 3 検査: tabView がコンテンツ領域（タイトルバー下）に収まるか。
        // 非 flipped なので上端は maxY。判定 = `frame.maxY ≤ bounds.height` かつ
        // 上余白（bounds.height - maxY）≥ 8px。タイトルバーへ食い込んだら tabClip=true。
        val contentH = w.contentView?.bounds?.useContents { size.height } ?: 0.0
        val tvY = tv.frame.useContents { origin.y }
        val tvH = tv.frame.useContents { size.height }
        val tvMaxY = tvY + tvH
        val tabTopGap = contentH - tvMaxY
        val tabClip = tvMaxY > contentH + 0.5 || tabTopGap < 8.0 - 0.5
        val title = recButton?.title ?: ""
        val cps = title.map { it.code.toString(16) }.joinToString(" ")
        val unchanged = title == target.shortcutDisplay
        // タブストリップ幾何プローブ: tabView 直下の子（クラス+frame）を出す。
        // 「tabPosition を立てたのに横 segmented control のまま」を実測で暴いた口（§7）。
        // タブ帯の幅/位置が contentRect 推算だけでなく生の frame で追える
        val subs = tv.subviews.filterIsInstance<NSView>().joinToString("; ") { v ->
            // クラス名は description 先頭トークン（`<NSClipView 0x…>` 形式）から取る
            // （K/N に className 生 export がない実測）
            v.frame.useContents {
                val cls = v.description?.substringAfter("<")?.substringBefore(" ") ?: "?"
                "$cls(${origin.x.toInt()},${origin.y.toInt()} ${size.width.toInt()}x${size.height.toInt()})"
            }
        }
        return "form ${gw.toInt()}x${gh.toInt()} at(${gx.toInt()},${gy.toInt()}) " +
            "tabContent ${cw.toInt()}x${ch.toInt()} at(${cx.toInt()},${cy.toInt()}) " +
            "formInsideTab=$inside tabClip=$tabClip tab上余白=${tabTopGap.toInt()}px " +
            "tabViewFrame y=${tvY.toInt()} h=${tvH.toInt()} contentH=${contentH.toInt()} " +
            "subs=[$subs] " +
            "tabs=$tabCount labels=$tabLabels " +
            "録音ボタン='$title' cps=[$cps] 表示不変=$unchanged"
    }

    /**
     * F1 構造検査（`--gui-selftest`・実機フィードバックラウンド 2）:
     * - **全 7 タブを select して順に**主コンテンツ（履歴 grid / タイル documentView /
     *   メニューバー grid / プレゼン grid / ヘルプ ラベル）の右端を窓基準座標で測り、
     *   **tabContent（tile は clipView）の右端以内**かを比較。「枠に収まらない/正より広い」の
     *   機械検査で、実ピクセルの見えは実機目視。
     *   ※ NSTabView は非選択 item の view をレイアウトしない（frame=0・前ラウンド実測）。
     *   そのまま測ると履歴 tab 以外が空検査になるため、selectTabViewItemAtIndex で
     *   順にレイアウトさせてから測り、最後の tab を元へ戻す。
     * - ポート欄の整数表示: `8787` を (a) plain string 直書き (b) integerValue setter 経由
     *   の両方で書き、読み戻し stringValue をそのままログへ。実機 `8,787` の発生源は
     *   **integerValue setter（locale の桁区切り formatter 経由）**と実証済み（§18）—
     *   本家表示は plain 経路なので判定は「最終表示に区切りが無いこと」。検査後
     *   refreshFromTarget で実設定値へ復元する。
     */
    fun selfTestFitReport(): String {
        val w = window ?: return "fit: window 未構築"
        val tv = tabView ?: return "fit: tabView 未構築"
        val c = tv.convertRect(tv.contentRect(), toView = null)
        val tabRight = c.useContents { origin.x + size.width }
        fun rightEdge(v: NSView?): Double =
            v?.convertRect(v.bounds, toView = null)?.useContents { origin.x + size.width } ?: -1.0
        val selected0 = tv.selectedTabViewItem()
        val original = if (selected0 != null) tv.indexOfTabViewItem(selected0) else 0L
        val perTab = StringBuilder()
        var fitAll = true
        var presDetail = ""
        for (i in 0L until tv.numberOfTabViewItems) {
            tv.selectTabViewItemAtIndex(i)
            // 2 pass layout: 1 pass 目で NSTabView が選択 item view を contentRect
            // (520) にリサイズし、2 pass 目でその新しい trailing cap に stack/grid が
            // 追従する（1 pass だけだと生成時 frame 540 ベースの空測定になった・実測）。
            w.contentView?.layoutSubtreeIfNeeded()
            w.contentView?.layoutSubtreeIfNeeded()
            // 各 tab の「いちばん右に行くはずの主役」を 1 本ずつ測る（枠判定の対象 view）
            val probe: NSView?
            var cap = tabRight
            when (i.toInt()) {
                0 -> probe = formGrid                       // 件数欄+stepper 行を含む
                1 -> { probe = tilingDocument; cap = rightEdge(tilingScroll?.contentView()) } // doc=clip 幅
                2 -> probe = menuBarGrid
                3 -> {
                    probe = presStack // base URL 430 欄を含む行 stack（F1 再構築後）
                    // pres 詳細（F1 切り分け・trailing cap 作動中の生値）。
                    presDetail = presStack?.let { s ->
                        val f = s.convertRect(s.bounds, toView = null)
                            .useContents { "${origin.x.toInt()}+${size.width.toInt()}" }
                        "(stackxw=$f base右=${rightEdge(presBaseField).toInt()})"
                    } ?: ""
                }
                4 -> probe = konpettoCheck                  // こんぺっと tab（M29・チェック行）
                5 -> probe = appearanceLiveLabel            // 外観 tab（M30b・ライブ行は全列マージで枠内）
                else -> probe = helpLabel                   // 340 固定の折返しラベル
            }
            val r = rightEdge(probe)
            val ok = r >= 1.0 && r <= cap + 1.0 // 0/マイナス=未レイアウトは不合格（空検査防止）
            fitAll = fitAll && ok
            perTab.append("t$i=${r.toInt()}≤${cap.toInt()}:$ok ")
        }
        tv.selectTabViewItemAtIndex(original) // 元の tab へ復帰（検査の副作用を残さない）
        w.contentView?.layoutSubtreeIfNeeded()
        // ポート表示の桁区切り検査（8787 — 区切りが出やすい 4 桁値）。
        // 経路ログは参考情報、判定は**実際に表示される値**（refresh 後の読み戻し）
        // に区切りが無いこと。
        presPortField?.stringValue = "8787"
        val viaString = presPortField?.stringValue ?: ""
        presPortField?.integerValue = 8787L
        val viaInt = presPortField?.stringValue ?: ""
        refreshFromTarget() // 実設定値へ復元（検査の書き込みを残さない）
        val displayed = presPortField?.stringValue ?: "" // ユーザーの見る最終表示
        val displayedComma = displayed.contains(",")
        val routeComma = viaString.contains(",") || viaInt.contains(",")
        return "tab右=${tabRight.toInt()} 収まり=$fitAll $perTab$presDetail " +
            "ポート表記 plain='$viaString' integerValue='$viaInt' 経路区切り=$routeComma " +
            "最終表示='$displayed' 表示区切り=$displayedComma"
    }

    private fun show(w: NSWindow) {
        statusLabel?.stringValue = "" // 前回開いたときの報告を残さない（Swift show と同じ）
        refreshFromTarget()
        w.center()
        NSApplication.sharedApplication.activateIgnoringOtherApps(true)
        w.makeKeyAndOrderFront(null)
        scrollTilingToTop() // タイル tab の上詰め表示（非 flipped documentView の埋め合わせ）
    }

    /// 赤ボタンで閉じるときも録音中なら中止する（張りっぱなし monitor の取り残し防止・
    /// Swift 側 windowShouldClose と同じ理由）。外観ライブ Timer もここで確実に剥がす。
    override fun windowShouldClose(sender: NSWindow): Boolean {
        cancelActiveRecording()
        luxTimer?.invalidate()
        luxTimer = null
        return true
    }

    /// 窓がキーになったとき外観ライブ行の 1s Timer を張る（M30b・まだら張り防止に多重生成なし。
    /// 非可視化を検知した tick で自己消滅するため、メニュー操作で key を失っても走り続けて
    /// 閉じ忘れタイマーにならない）。
    override fun windowDidBecomeKey(notification: NSNotification) {
        if (luxTimer != null) return
        luxTimer = NSTimer.scheduledTimerWithTimeInterval(1.0, repeats = true, block = { _ ->
            if (this.window?.isVisible() != true) {
                luxTimer?.invalidate()
                luxTimer = null
            } else {
                appearanceLiveLabel?.stringValue = target.autoAppearanceStatusLine() ?: "現在の明るさ: —"
            }
        })
    }

    /// 録音中の部品があれば中止（履歴 tab とタイル tab を通した単一スロット・
    /// Swift `ShortcutRecorder.cancelActiveRecording` 相当）。
    private fun cancelActiveRecording() {
        activeRecorder?.stop()
        activeRecorder = null
    }

    /// 録音開始の共有口: 先に旧録音を中止してから新録音（二重 monitor で同じキーを
    /// 二度食べる事故防止・kb-hotkey-recorder）。状態行へ録音中メッセージ（録音ボタンは
    /// 列幅固定で全文が収まらないため・Swift recorderClicked と同じ意図）。
    private fun beginRecording(rec: KeyRecorder) {
        cancelActiveRecording()
        statusLabel?.stringValue = "キーを押してください…（Esc で中止）"
        rec.start()
        activeRecorder = rec
    }

    // MARK: - 組み立て

    private fun build(): NSWindow {
        // titled + closable の通常窓（設定はフォーカスして打ち込むもの。履歴窓と違う理由も
        // 手本 Sources/SettingsWindow.swift と同じ — miniaturizable も付けない）。
        val w = NSWindow(
            contentRect = CGRectMake(0.0, 0.0, 580.0, 550.0),
            styleMask = NSWindowStyleMaskTitled.toULong() or NSWindowStyleMaskClosable.toULong(),
            backing = NSBackingStoreBuffered,
            defer = false,
        )
        w.title = windowTitle
        w.setReleasedWhenClosed(false) // 閉じてもインスタンス保持（開閉再入でクラッシュ防止）
        w.delegate = this

        // --- タブ 1「履歴」: NSGridView で列ぞろえ（4 列固定・ラウンド 2 の教訓） ---
        // 列の役割: col0=ラベル / col1=主コントロール / col2=副コントロール / col3=余白（空セル）
        // （grid/録音ボタン等の部品参照はビルダー内で保持する・formGrid は検証用）
        val historyTab = buildHistoryTab()

        // --- タブ 2「タイル」: スクロールペイン + 4 列表組み（行は宣言から生成） ---
        val tilingScroll = buildTilingTab()

        // --- タブ 3「メニュー」/ タブ 4「プレゼン」/ タブ 5「こんぺっと」/ タブ 6「外観」/ タブ 7「ヘルプ」 ---
        val menuBarGrid = buildMenuBarTab()
        val presTab = buildPresentationTab()
        val konpettoTab = buildKonpettoTab()
        val appearanceTab = buildAppearanceTab()
        val helpStack = buildHelpTab()

        // --- NSTabView 本体（7 タブ・追加順は Swift build() と同じ + M29/M30b 追記）。
        // **ラベル短縮**（履歴/タイル/メニュー/プレゼン/こんぺっと/ヘルプ): 現 macOS の
        // NSTabView はタブを横 segmented control 等分描画し、6 本で長名（タイルショートカット
        // ≈10 字）は切り詰められる（ユーザー実測）。縦並び tabPosition=left を試みたが
        // **レイアウトに反映されない**ことを selfTest の subs 実測で確認（doc/kb-konpetto.md §7）。
        // 文言は shell gate（settingsTabLayout）で期待値ピン ---
        val tabView = NSTabView()
        tabView.addTabViewItem(tabItem("history", "履歴", historyTab))
        tabView.addTabViewItem(tabItem("tiling", "タイル", tilingScroll))
        tabView.addTabViewItem(tabItem("menubar", "メニュー", menuBarGrid))
        tabView.addTabViewItem(tabItem("presentation", "プレゼン", presTab))
        tabView.addTabViewItem(tabItem("konpetto", "こんぺっと", konpettoTab))
        tabView.addTabViewItem(tabItem("appearance", "外観", appearanceTab))
        tabView.addTabViewItem(tabItem("help", "ヘルプ", helpStack))

        // 警告・報告はタブ共通の最下行ラベル（Swift の stack 最下 statusLabel と同じ。
        // どちらのタブからでも見える）。
        val status = NSTextField.labelWithString("")
        status.font = NSFont.systemFontOfSize(11.0)
        status.textColor = NSColor.secondaryLabelColor

        val content = NSView(frame = CGRectMake(0.0, 0.0, 580.0, 550.0))
        // tabView の載せ方（ラウンド 3 最終形の続投・frame + springs & struts）。
        // Swift は NSStackView+Auto Layout だが、NSTabView の isFlipped と非 flipped 親の
        // 制約合成でズレた実測（§14）があるので frame 計算で完全決定する:
        //   stack top16 + tabView 高さ 470 → tabView frame y = 550 - 16 - 470 = 64
        //   stack spacing 14 + statusLabel(16) → status y = 64 - 14 - 16 = 34
        // 幅 540 据え置き: 6 タブ化（M29）の横幅不足は**ラベル短縮**で解消した。
        // tabPosition=left（縦並び）を試した実測、現 macOS の NSTabView は
        // **横 segmented control 1 本描画で tabPosition をレイアウトに反映しない**
        // （selfTest subs= に NSTabViewSegmentedControl 658x24 全幅・content 左寄せ — 
        // doc/kb-konpetto.md §7）。よって幅は F1 で調整済みの 540 に戻す。
        tabView.frame = CGRectMake(16.0, 64.0, 540.0, 470.0)
        tabView.autoresizingMask = (NSViewWidthSizable.toULong() or NSViewHeightSizable.toULong())
        content.addSubview(tabView)
        // 幅 540 = tabView と右端そろえ（旧 548 はタブ右縁を 8px 越えて「窓枠に近い」
        // 印象の原因・F1。正の stack は tabView と同じ幅で中央寄せ）
        status.frame = CGRectMake(16.0, 34.0, 540.0, 16.0)
        status.autoresizingMask = NSViewWidthSizable.toULong()
        content.addSubview(status)
        w.contentView = content

        // 初期フォーカス: 既定だと件数フィールドが選択状態で開き、青いフォーカスリングが
        // 全選択で伸びて「列が崩れた」ように見えた（ラウンド 2 指摘）。
        // 録音ボタンを initialFirstResponder にしてフィールドの自動フォーカスを止める。
        w.initialFirstResponder = recButton

        // 部品参照の保持（refresh・録音部品結線・検証用）
        statusLabel = status
        this.tabView = tabView
        return w
    }

    private fun tabItem(id: String, label: String, view: NSView): NSTabViewItem {
        val item = NSTabViewItem(identifier = id)
        item.label = label
        item.view = view
        return item
    }

    /// tab ページの入れ物（中は上部揃え・高さは tabView 側で決まる）。grid/stack を
    /// Auto Layout で左上に固定する（ラウンド 2/3 の教訓）。
    private fun tabContainer(): NSView =
        NSView(frame = CGRectMake(0.0, 0.0, 540.0, 430.0))

    // MARK: タブ 1「履歴」

    private fun buildHistoryTab(): NSView {
        val countLabel = NSTextField.labelWithString("履歴の件数上限:")
        val field = NSTextField().apply {
            alignment = NSTextAlignmentRight
            // grid 内は Auto Layout 管理。フィールドは intrinsic width を持たないので
            // 幅制約を明示する（無いと 0 幅〜可変幅になりフォーカスリングが伸びて見えた）。
            translatesAutoresizingMaskIntoConstraints = false
            widthAnchor.constraintEqualToConstant(56.0).active = true
            // D-10: 件数のみ入力中即時反映（正 controlTextDidChange の guard 対象）。
            delegate = this@SettingsFormWindow
            target = this@SettingsFormWindow
            action = installTargetAction(this@SettingsFormWindow, "konpeSettingsCountChanged:") {
                onCountFieldChanged(it)
            } // Enter / フォーカスアウトで発火
        }
        val step = NSStepper().apply {
            minValue = countRange.first.toDouble()
            maxValue = countRange.last.toDouble()
            increment = 1.0
            target = this@SettingsFormWindow
            action = installTargetAction(this@SettingsFormWindow, "konpeSettingsStepperChanged:") {
                onStepperChanged(it)
            }
        }
        val shortcutLabel = NSTextField.labelWithString("履歴のショートカット:") // Swift と同じ文言
        val recBtn = NSButton.buttonWithTitle(
            title = "ショートカットを記録",
            target = this@SettingsFormWindow,
            action = installTargetAction(this@SettingsFormWindow, "konpeSettingsRecorderClicked:") {
                recorder?.let { beginRecording(it) }
            },
        )
        recBtn.bezelStyle = NSBezelStyleRounded
        val check = NSButton.checkboxWithTitle(
            title = autostartTitle,
            target = this@SettingsFormWindow,
            action = installTargetAction(this@SettingsFormWindow, "konpeSettingsAutostartToggled:") {
                onAutostartToggled(it)
            },
        )
        val note = NSTextField.labelWithString("※ .app を移動したら、チェックを外して入れ直してください")
        note.font = NSFont.systemFontOfSize(10.0)
        note.textColor = NSColor.secondaryLabelColor

        val grid = NSGridView()
        grid.addRowWithViews(listOf(countLabel, field, step, NSView()))
        grid.addRowWithViews(listOf(shortcutLabel, recBtn, NSView(), NSView()))
        grid.addRowWithViews(listOf(check, NSView(), NSView(), NSView()))
        grid.addRowWithViews(listOf(note, NSView(), NSView(), NSView()))
        // 全列マージ行（checkbox・注意ラベル）: ラベル列幅に縛られず truncation が出ない。
        // 実 API は `mergeCellsInHorizontalRange:verticalRange:`（ラウンド 2 実測）。
        grid.mergeCellsInHorizontalRange(
            cValue<NSRange> { location = 0uL; length = 4uL },
            cValue<NSRange> { location = 2uL; length = 1uL }, // 2 行目（checkbox）
        )
        grid.mergeCellsInHorizontalRange(
            cValue<NSRange> { location = 0uL; length = 4uL },
            cValue<NSRange> { location = 3uL; length = 1uL }, // 3 行目（注意ラベル）
        )
        grid.rowSpacing = 14.0 // 正 NSStackView spacing 14（クリップボード履歴タブ）
        grid.columnSpacing = 8.0
        grid.columnAtIndex(0L).width = 128.0 // ラベル列（正の行頭ラベル hug 幅 ≈120 に寄せた）

        val tab = tabContainer()
        tab.addSubview(grid)
        grid.translatesAutoresizingMaskIntoConstraints = false
        // 正の container(with:) は stack を top12/leading12 に置く。trailing は gridTab と
        // 同じ leading+508 基準（stale trailing 回避・F1）。
        NSLayoutConstraint.activateConstraints(
            listOf(
                grid.leadingAnchor.constraintEqualToAnchor(tab.leadingAnchor, constant = 12.0),
                grid.topAnchor.constraintEqualToAnchor(tab.topAnchor, constant = 12.0),
                grid.trailingAnchor.constraintLessThanOrEqualToAnchor(tab.leadingAnchor, constant = 508.0),
            ),
        )

        // 部品参照の保持 + 録音部品結線（単一スロットは beginRecording/cancelActiveRecording）。
        countField = field
        stepper = step
        autostartCheck = check
        recButton = recBtn
        formGrid = grid
        recorder = KeyRecorder(
            button = recBtn,
            onChange = { keyCode, mods, display ->
                val ok = target.commitShortcut(keyCode, mods, display)
                if (!ok) {
                    // 登録失敗（衝突）は元に戻して警告表示（Swift onChange と同じ）。
                    recorder?.display = target.shortcutDisplay
                    statusLabel?.stringValue = "そのキーは登録できませんでした（衝突の可能性）。元に戻しました"
                } else {
                    statusLabel?.stringValue = ""
                }
            },
            onCancel = { statusLabel?.stringValue = "" }, // Esc 中止は状態行を空へ（Swift）
        )
        return tab
    }

    // MARK: タブ 2「タイル」

    /// 1 行 = 間取りミニ図 + ラベル + 録音 + 「既定/解除」の 4 列表組み（列幅固定で
    /// 録音・ボタンの x を全行そろえる・Swift tilingContent の正）。14 行は
    /// スクロールペイン（legacy バー常時表示・ユーザー指示）に入れる。
    private fun buildTilingTab(): NSView {
        val grid = NSGridView()
        tilingRecorders.clear()
        tilingRowById.clear()
        for ((index, row) in target.tilingRows.withIndex()) {
            tilingRowById[row.id] = row
            // 行頭の間取りミニ図 = メニュー項目と同じアイコン（単一の描画・TileIcons）。
            val iconView = NSImageView()
            if (row.tile != null) {
                iconView.image = TileIcons.tileIcon(row.tile)
                iconView.contentTintColor = NSColor.secondaryLabelColor // template 画の塗り色
            }
            val label = NSTextField.labelWithString("${row.label}:")
            val recBtn = NSButton.buttonWithTitle(
                title = row.defaultDisplay ?: "未設定",
                target = this@SettingsFormWindow,
                action = installTargetAction(
                    this@SettingsFormWindow,
                    "konpeSettingsTilingRec$index:",
                ) { tilingRecorders[row.id]?.let { beginRecording(it) } },
            )
            recBtn.bezelStyle = NSBezelStyleRounded
            val reset = NSButton.buttonWithTitle(
                title = if (row.hasDefaultKey) "既定" else "解除", // D-15: 既定キーなし行は解除
                target = this@SettingsFormWindow,
                action = installTargetAction(
                    this@SettingsFormWindow,
                    "konpeSettingsTilingReset$index:",
                ) { onTilingReset(it) },
            )
            reset.bezelStyle = NSBezelStyleRounded
            reset.identifier = row.id // sender.identifier で行を引く
            val rec = KeyRecorder(
                button = recBtn,
                onChange = { keyCode, mods, display ->
                    val ok = target.commitTilingShortcut(row.id, keyCode, mods, display)
                    if (!ok) {
                        // 失敗（衝突・他機能のキーと同一）は有効中の表示へ戻す（Swift 1:1）。
                        // 部品の直近表示も同期しないと次ロールバックがズレる（map 経由で引く）。
                        val back = target.tilingDisplays()[row.id] ?: row.defaultDisplay ?: "未設定"
                        tilingRecorders[row.id]?.display = back
                        statusLabel?.stringValue =
                            "そのキーは登録できませんでした（衝突・他機能割当済み）。元に戻しました"
                    } else {
                        statusLabel?.stringValue = ""
                    }
                },
                onCancel = { statusLabel?.stringValue = "" },
            )
            tilingRecorders[row.id] = rec
            grid.addRowWithViews(listOf(iconView, label, recBtn, reset))
        }
        grid.rowSpacing = 8.0
        grid.columnSpacing = 6.0
        // 列幅固定（録音・ボタンの x そろえ・Swift の保守値）。
        grid.columnAtIndex(1L).width = 115.0
        grid.columnAtIndex(2L).width = 105.0
        grid.columnAtIndex(3L).width = 76.0
        // 行ぞろえ: 列は左寄せ・行は中央（Swift xPlacement/yPlacement。NS_ENUM 列挙子は
        // トップレベル定数導出・実測。この SDK の列挙子に X/Y サフィックスは無く、
        // 行方向の中央は `NSGridCellPlacementCenter`（Swift の `.center` と同じ値））。
        for (i in 0L until grid.numberOfColumns) {
            grid.columnAtIndex(i).xPlacement = NSGridCellPlacementLeading
        }
        for (i in 0L until grid.numberOfRows) {
            grid.rowAtIndex(i).yPlacement = NSGridCellPlacementCenter
        }
        // 動作切替（M10・チェック切替即反映。実値の読取は結線側）。
        val dragCheck = NSButton.checkboxWithTitle(
            title = "ドラッグ時に元のウインドウサイズに戻す",
            target = this@SettingsFormWindow,
            action = installTargetAction(this@SettingsFormWindow, "konpeSettingsDragRestoreToggled:") {
                onDragRestoreToggled(it)
            },
        )
        dragRestoreCheck = dragCheck

        // grid + チェックを documentView へ。**K/N は NSView.flipped を final で override
        // 不能**（実測・Swift の FlippedDocumentView が作れない）ため、非 flipped の NSView を
        // 使い、開くたびに scrollTilingToTop() で上端へ送って「上詰め表示」を再現する
        // （Auto Layout で grid は documentView の視覚上端に固定されている）。
        val document = NSView()
        document.addSubview(grid)
        document.addSubview(dragCheck)
        document.translatesAutoresizingMaskIntoConstraints = false
        grid.translatesAutoresizingMaskIntoConstraints = false
        dragCheck.translatesAutoresizingMaskIntoConstraints = false
        // documentView の幅は scroll の可視幅−レガシーバーぶん（窓 non-resizable なので
        // 定数で確定できる。常時表示バー 15 + tab 内側の余白）。
        // documentView の幅は **clip view の可視幅に一致**（正 `scrollable()` の
        // `document.width == scroll.contentView.width` と同じ・F1）。旧 514 固定は
        // legacy スクロールバーぶん（15px）可視幅を下回り/超過する測り違いがあった。
        NSLayoutConstraint.activateConstraints(
            listOf(
                grid.topAnchor.constraintEqualToAnchor(document.topAnchor, constant = 8.0),
                grid.leadingAnchor.constraintEqualToAnchor(document.leadingAnchor, constant = 8.0),
                // 正 scrollable(): content.trailing ≤ document -8（doc=clip 幅なので枠内確定・F1）
                grid.trailingAnchor.constraintLessThanOrEqualToAnchor(document.trailingAnchor, constant = -8.0),
                dragCheck.topAnchor.constraintEqualToAnchor(grid.bottomAnchor, constant = 12.0),
                dragCheck.leadingAnchor.constraintEqualToAnchor(document.leadingAnchor, constant = 8.0),
                dragCheck.trailingAnchor.constraintLessThanOrEqualToAnchor(document.trailingAnchor, constant = -8.0),
                dragCheck.bottomAnchor.constraintEqualToAnchor(document.bottomAnchor, constant = -8.0),
            ),
        )

        val scroll = NSScrollView().apply {
            hasVerticalScroller = true
            autohidesScrollers = false
            scrollerStyle = NSScrollerStyleLegacy // 常時表示のレガシーバー（トップレベル定数）
            drawsBackground = false
            borderType = NSNoBorder
            documentView = document
        }
        // doc 幅 = clip 可視幅（正と同じ制約。scroll ContentView() は関数導出・§17 参照）
        scroll.contentView()?.widthAnchor?.let { clipWidth ->
            document.widthAnchor.constraintEqualToAnchor(clipWidth).active = true
        }
        tilingScroll = scroll
        tilingDocument = document
        return scroll
    }

    /// タイル tab を開いたときスクロールを上端へ（非 flipped documentView の埋め合わせ・
    /// 上のコメント参照）。レイアウト確定後の frame から計算する（窓は non-resizable）。
    private fun scrollTilingToTop() {
        val scroll = tilingScroll ?: return
        val doc = tilingDocument ?: return
        doc.layoutSubtreeIfNeeded()
        val clip: NSClipView? = scroll.contentView() // NSScrollView 側はプロパティでなく関数導出（実測）
        clip ?: return
        val clipH = clip.frame.useContents { size.height }
        val docH = doc.frame.useContents { size.height }
        val y = (docH - clipH).coerceAtLeast(0.0)
        clip.scrollToPoint(platform.CoreGraphics.CGPointMake(0.0, y))
        scroll.reflectScrolledClipView(clip)
    }

    // MARK: タブ 3「メニュー」

    private fun buildMenuBarTab(): NSView {
        val check = NSButton.checkboxWithTitle(
            title = "バッテリー残量",
            target = this@SettingsFormWindow,
            action = installTargetAction(this@SettingsFormWindow, "konpeSettingsBatteryMenuBarToggled:") {
                onBatteryMenuBarToggled(it)
            },
        )
        batteryCheck = check
        val note = NSTextField.labelWithString(
            "※ メニューバーにバッテリーアイコンと残り時間（不明時はパーセント）を出します",
        )
        note.font = NSFont.systemFontOfSize(10.0)
        note.textColor = NSColor.secondaryLabelColor

        val grid = NSGridView()
        grid.addRowWithViews(listOf(check, NSView(), NSView(), NSView()))
        grid.addRowWithViews(listOf(note, NSView(), NSView(), NSView()))
        grid.mergeCellsInHorizontalRange(
            cValue<NSRange> { location = 0uL; length = 4uL },
            cValue<NSRange> { location = 0uL; length = 1uL },
        )
        grid.mergeCellsInHorizontalRange(
            cValue<NSRange> { location = 0uL; length = 4uL },
            cValue<NSRange> { location = 1uL; length = 1uL },
        )
        grid.rowSpacing = 12.0 // 正 menuBarContent の stack spacing 12
        menuBarGrid = grid
        return gridTab(grid)
    }

    // MARK: タブ 5「こんぺっと」（M29）

    /// こんぺっと表示トグル（チェック即保存・即反映は結線側）。構成はメニューバー tab と
    /// 同じ「チェック+注記」の 4 列 grid（行は全列マージで truncation 防止）。
    private fun buildKonpettoTab(): NSView {
        val check = NSButton.checkboxWithTitle(
            title = "こんぺっとを表示（マウスについてくる）",
            target = this@SettingsFormWindow,
            action = installTargetAction(this@SettingsFormWindow, "konpeSettingsKonpettoToggled:") {
                onKonpettoToggled(it)
            },
        )
        konpettoCheck = check
        val note = NSTextField.labelWithString(
            "※ マウスカーソルの付近をマスコットが追尾します。クリックは素通しで操作の邪魔をしません",
        )
        note.font = NSFont.systemFontOfSize(10.0)
        note.textColor = NSColor.secondaryLabelColor

        val grid = NSGridView()
        grid.addRowWithViews(listOf(check, NSView(), NSView(), NSView()))
        grid.addRowWithViews(listOf(note, NSView(), NSView(), NSView()))
        grid.mergeCellsInHorizontalRange(
            cValue<NSRange> { location = 0uL; length = 4uL },
            cValue<NSRange> { location = 0uL; length = 1uL },
        )
        grid.mergeCellsInHorizontalRange(
            cValue<NSRange> { location = 0uL; length = 4uL },
            cValue<NSRange> { location = 1uL; length = 1uL },
        )
        grid.rowSpacing = 12.0 // メニューバー tab と同じ余白
        return gridTab(grid)
    }

    // MARK: タブ 6「外観」（M30b・M2 で radio 3 態）

    /**
     * 自動外観タブ: モード radio 3 態（オフ/周囲光センサー/画面輝度・M2 で排他裁定）+
     * Dark/Light 閾値 lux の対数スライダー（実値ラベル付き）+ ライブ行 + 注記。
     * スライダー↔lux の写像は core [AutoAppearance] の純関数（単一政策源・ui→core 直行は
     * D-9 境界で可）。ライブ行の読み取りは結線側注入（[SettingsFormTarget.autoAppearanceStatusLine]・
     * **モードに応じた文言を結線側が選ぶ**・OFF でも効く=較正用途）。
     */
    private fun buildAppearanceTab(): NSView {
        // 3 態 radio: 同一 selector を共有 → AppKit が同親の radio グループとして相互排他。
        // ハンドラは sender 看去（押された radio がどれかでモードを決定）
        val modeAction = installTargetAction(this@SettingsFormWindow, "konpeSettingsAppearanceMode:") {
            onAppearanceModeSelected(it)
        }
        val radioOff = NSButton().apply {
            setButtonType(NSRadioButton)
            title = "オフ"
            target = this@SettingsFormWindow
            action = modeAction
        }
        val radioSensor = NSButton().apply {
            setButtonType(NSRadioButton)
            title = "周囲光センサー"
            target = this@SettingsFormWindow
            action = modeAction
        }
        val radioBright = NSButton().apply {
            setButtonType(NSRadioButton)
            title = "画面輝度"
            target = this@SettingsFormWindow
            action = modeAction
        }
        modeOffRadio = radioOff
        modeSensorRadio = radioSensor
        modeBrightRadio = radioBright
        // K/N 導出形（本ファイル probe 実測の系譜）: `NSStackView()` + setOrientation/setSpacing 関数形
        val modeRow = NSStackView().apply {
            setOrientation(NSUserInterfaceLayoutOrientationHorizontal)
            setSpacing(14.0)
            addArrangedSubview(radioOff)
            addArrangedSubview(radioSensor)
            addArrangedSubview(radioBright)
        }
        val darkSlider = NSSlider().apply {
            minValue = 0.0
            maxValue = AutoAppearance.SLIDER_MAX_POS
            // 連続発火 off: ドラッグ終了時に 1 回だけ保存する（plist を引中に殴らない・値ラベルも確定表示）
            continuous = false
            target = this@SettingsFormWindow
            action = installTargetAction(this@SettingsFormWindow, "konpeSettingsDarkLuxSlider:") {
                onAutoDarkLuxSlider(it)
            }
            translatesAutoresizingMaskIntoConstraints = false
            widthAnchor.constraintEqualToConstant(280.0).active = true
        }
        darkLuxSlider = darkSlider
        val lightSlider = NSSlider().apply {
            minValue = 0.0
            maxValue = AutoAppearance.SLIDER_MAX_POS
            continuous = false
            target = this@SettingsFormWindow
            action = installTargetAction(this@SettingsFormWindow, "konpeSettingsLightLuxSlider:") {
                onAutoLightLuxSlider(it)
            }
            translatesAutoresizingMaskIntoConstraints = false
            widthAnchor.constraintEqualToConstant(280.0).active = true
        }
        lightLuxSlider = lightSlider
        // 値ラベルは幅固定: lux の桁数変化（44→19953）で列が揺れないようにする（grid 列ぞろえの約束）
        val darkValue = NSTextField.labelWithString("-")
        darkValue.widthAnchor.constraintEqualToConstant(64.0).active = true
        darkLuxLabel = darkValue
        val lightValue = NSTextField.labelWithString("-")
        lightValue.widthAnchor.constraintEqualToConstant(64.0).active = true
        lightLuxLabel = lightValue
        val live = NSTextField.labelWithString("現在の明るさ: —")
        live.font = NSFont.systemFontOfSize(11.0)
        live.textColor = NSColor.secondaryLabelColor
        appearanceLiveLabel = live
        val note = NSTextField.labelWithString(
            "※ センサー: 設定 lux を連続 3 サンプル（約 9 秒）超えで切り替わり、切替後 30 秒は待ちます。" +
                "輝度: 下げれば Dark、最大のまま一度離して再長押し（0.35 秒以上）で Light。" +
                "どちらのモードも切替失敗 3 回で停止しライブ行に「停止中」と出ます。" +
                "輝度モードはシステム設定「明るさを自動調整」を OFF にしておくと予測どおり動きます",
        )
        note.font = NSFont.systemFontOfSize(10.0)
        note.textColor = NSColor.secondaryLabelColor

        // 4 列固定の grid（行ぞろえの約束はクラスコメントどおり。radio 行/ライブ/注記は全列マージ）
        val grid = NSGridView()
        grid.addRowWithViews(listOf(modeRow, NSView(), NSView(), NSView()))
        grid.addRowWithViews(listOf(NSTextField.labelWithString("暗い: ≤"), darkSlider, darkValue, NSView()))
        grid.addRowWithViews(listOf(NSTextField.labelWithString("明るい: ≥"), lightSlider, lightValue, NSView()))
        grid.addRowWithViews(listOf(live, NSView(), NSView(), NSView()))
        grid.addRowWithViews(listOf(note, NSView(), NSView(), NSView()))
        for (row in listOf(0uL, 3uL, 4uL)) {
            grid.mergeCellsInHorizontalRange(
                cValue<NSRange> { location = 0uL; length = 4uL },
                cValue<NSRange> { location = row; length = 1uL },
            )
        }
        grid.rowSpacing = 12.0
        grid.columnSpacing = 8.0
        grid.columnAtIndex(0L).width = 56.0
        return gridTab(grid)
    }

    // MARK: タブ 4「プレゼン」

    /// すべて**次回起動時に反映**（ポートは稼働中に移設しない・D-18）。保存先パスは
    /// 結線側が core 定数の写しを [SettingsFormTarget.presentationAutosavePath] で渡す。
    ///
    /// **構成は正 presentationContent と同型の NSStackView 行**（F1・実機フィードバックラウンド 2）。
    /// 以前は NSGridView の混合行（430 欄と 70 欄が同列）+注記マージで、注記ラベルの
    /// intrinsic 幅が列幅 required に繰り込まれて trailing cap が効かず枠外へ出ていた
    /// （実測 grid=554>546・col3 が merged span ぶん風船化）。正の vertical stack は
    /// 行ごとの幅が独立で、長い注記は trailing -12 に押されて truncation される —
    /// 同じ構造なら同じ挙動になる（grid 側は列共有の制約代数が正と違う構造的負債）。
    private fun buildPresentationTab(): NSView {
        val portField = NSTextField().apply {
            alignment = NSTextAlignmentRight
            translatesAutoresizingMaskIntoConstraints = false
            widthAnchor.constraintEqualToConstant(70.0).active = true // 正 70 と同値
            target = this@SettingsFormWindow
            action = installTargetAction(this@SettingsFormWindow, "konpeSettingsPresPortChanged:") {
                onPresPortChanged(it)
            }
        }
        presPortField = portField
        val portStep = NSStepper().apply {
            // apply ブロック内では `target` が NSStepper 自身のプロパティに解決されるため、
            // 結線口は明示的に this@SettingsFormWindow.target（遮蔽回避・実測罠）。
            minValue = this@SettingsFormWindow.target.presentationPortRange.first.toDouble()
            maxValue = this@SettingsFormWindow.target.presentationPortRange.last.toDouble()
            increment = 1.0
            target = this@SettingsFormWindow
            action = installTargetAction(this@SettingsFormWindow, "konpeSettingsPresStepperChanged:") {
                val v = (it as? NSStepper)?.integerValue
                    ?: presPortField?.integerValue ?: return@installTargetAction
                presPortField?.stringValue = v.toString() // plain 戻し（F1）
                onPresPortChanged(null)
            }
        }
        presPortStepper = portStep
        val baseField = NSTextField().apply {
            placeholderString = "空欄で自動（LAN IP）。例 https://your-name.ts.net"
            translatesAutoresizingMaskIntoConstraints = false
            widthAnchor.constraintEqualToConstant(430.0).active = true // 正 430 と同値
            target = this@SettingsFormWindow
            action = installTargetAction(this@SettingsFormWindow, "konpeSettingsPresBaseChanged:") {
                onPresBaseChanged(it)
            }
        }
        presBaseField = baseField
        val autoOpen = NSButton.checkboxWithTitle(
            title = "メニューから起動とき司会画面を自動で開く（localhost）",
            target = this@SettingsFormWindow,
            action = installTargetAction(this@SettingsFormWindow, "konpeSettingsPresAutoOpenToggled:") {
                onPresAutoOpenToggled(it)
            },
        )
        presAutoOpenCheck = autoOpen
        val pathNote = NSTextField.labelWithString(
            "※ 保存は手動（メニュー「保存」）と停止時のみ。保存先 ~/${target.presentationAutosavePath}",
        )
        pathNote.font = NSFont.systemFontOfSize(10.0)
        pathNote.textColor = NSColor.secondaryLabelColor
        val applyNote = NSTextField.labelWithString("※ 変更はプレゼンツールの次回起動時に効きます")
        applyNote.font = NSFont.systemFontOfSize(10.0)
        applyNote.textColor = NSColor.secondaryLabelColor

        // 横 1 行（正 row(leading:trailing:) 相当）。
        // K/N 導出形（probe 実測）: `NSStackView()` + `setOrientation(...)`/`setSpacing(...)`
        // 関数形 + `addArrangedSubview`（`orientation=`/`spacing=` プロパティ形と
        // `NSStackView(views=)` は未導出）。hugging 設定は NSView レシーバーで未導出のため
        // 省略 — 行幅は intrinsic 合計で確定するためラベル引き伸ばしは起きない。
        fun row(label: NSTextField, controls: List<NSView>): NSStackView {
            val r = NSStackView()
            r.setOrientation(NSUserInterfaceLayoutOrientationHorizontal)
            r.alignment = NSLayoutAttributeCenterY
            r.setSpacing(8.0) // 正 row の spacing 8
            (listOf(label) + controls).forEach { r.addArrangedSubview(it) }
            return r
        }
        val stack = NSStackView()
        stack.setOrientation(NSUserInterfaceLayoutOrientationVertical)
        stack.alignment = NSLayoutAttributeLeading // 正 stack.alignment = .leading
        stack.setSpacing(14.0) // 正 presentationContent spacing 14
        listOf(
            row(NSTextField.labelWithString("ポート:"), listOf(portField, portStep)),
            row(NSTextField.labelWithString("base URL:"), listOf(baseField)),
            pathNote,
            autoOpen,
            applyNote,
        ).forEach { stack.addArrangedSubview(it) }
        stack.translatesAutoresizingMaskIntoConstraints = false

        val tab = tabContainer()
        tab.addSubview(stack)
        NSLayoutConstraint.activateConstraints(
            listOf(
                // 正 container(with:) と同じ top12/leading12。trailing は gridTab と同じ
                // leading+508 基準（tabContainer の frame 管理由来の stale trailing 回避・F1）。
                stack.leadingAnchor.constraintEqualToAnchor(tab.leadingAnchor, constant = 12.0),
                stack.topAnchor.constraintEqualToAnchor(tab.topAnchor, constant = 12.0),
                stack.trailingAnchor.constraintLessThanOrEqualToAnchor(tab.leadingAnchor, constant = 508.0),
            ),
        )
        presStack = stack
        return tab
    }

    // MARK: タブ 6「ヘルプ」

    /// ステータスメニュー由来の情報表示（読み取り専用・開くたび更新）+ デバッグログ
    /// スイッチ（M11）。helpLines が空のときだけ aboutText をフォールバック表示する。
    private fun buildHelpTab(): NSView {
        val help = NSTextField.wrappingLabelWithString("")
        help.font = NSFont.systemFontOfSize(12.0)
        help.textColor = NSColor.secondaryLabelColor
        help.translatesAutoresizingMaskIntoConstraints = false
        help.widthAnchor.constraintEqualToConstant(340.0).active = true // wrapping に幅が必要
        helpLabel = help
        val debugCheck = NSButton.checkboxWithTitle(
            title = "デバッグログを書く（diag.log）",
            target = this@SettingsFormWindow,
            action = installTargetAction(this@SettingsFormWindow, "konpeSettingsDebugLogToggled:") {
                onDebugLogToggled(it)
            },
        )
        debugLogCheck = debugCheck
        debugCheck.translatesAutoresizingMaskIntoConstraints = false

        val tab = tabContainer()
        tab.addSubview(help)
        tab.addSubview(debugCheck)
        NSLayoutConstraint.activateConstraints(
            listOf(
                help.leadingAnchor.constraintEqualToAnchor(tab.leadingAnchor, constant = 16.0),
                help.topAnchor.constraintEqualToAnchor(tab.topAnchor, constant = 16.0),
                debugCheck.leadingAnchor.constraintEqualToAnchor(tab.leadingAnchor, constant = 16.0),
                debugCheck.topAnchor.constraintEqualToAnchor(help.bottomAnchor, constant = 12.0),
            ),
        )
        return tab
    }

    /// grid を tab 内左上へ Auto Layout 固定した入れ物（3 タブ共用）。
    /// 余白は正の container(with:) と同じ top12/leading12。trailing は**tab の
    /// leading 基準 +508（=tabContent 520−右12）**に抑える。tabContainer の trailing
    /// に張ると stale な 540 frame（NSTabView は item view を frame 管理・非 constraint）
    /// を見て cap が 566 になり枠外を許す（F1 実測）→ leading 基準の固定幅で回避。
    private fun gridTab(grid: NSGridView): NSView {
        val tab = tabContainer()
        tab.addSubview(grid)
        grid.translatesAutoresizingMaskIntoConstraints = false
        NSLayoutConstraint.activateConstraints(
            listOf(
                grid.leadingAnchor.constraintEqualToAnchor(tab.leadingAnchor, constant = 12.0),
                grid.topAnchor.constraintEqualToAnchor(tab.topAnchor, constant = 12.0),
                grid.trailingAnchor.constraintLessThanOrEqualToAnchor(tab.leadingAnchor, constant = 508.0),
            ),
        )
        return tab
    }

    /// 現在の設定をフォームへ写す。開くたび同期（Swift 側 refreshFromSettings と同じ走順）。
    ///
    /// **数値表示は plain string 直書き**（F1・実機でポートが `8,787` の桁区切り表示に
    /// なった対策。正 Swift は `integerValue = n` の素の整数表示なので、K/N 側も
    /// `stringValue = n.toString()` で locale 非依存の同一表示に寄せる。stepper 側は
    /// 自前テキスト表示が無いので integerValue のまま）。
    private fun refreshFromTarget() {
        countField?.stringValue = target.maxHistoryCount.toString()
        stepper?.integerValue = target.maxHistoryCount
        autostartCheck?.state =
            if (target.autostartEnabled) NSControlStateValueOn else NSControlStateValueOff
        recorder?.display = target.shortcutDisplay
        dragRestoreCheck?.state =
            if (target.tilingDragRestoreEnabled) NSControlStateValueOn else NSControlStateValueOff
        debugLogCheck?.state =
            if (target.debugLogEnabled) NSControlStateValueOn else NSControlStateValueOff
        batteryCheck?.state =
            if (target.batteryMenuBarEnabled) NSControlStateValueOn else NSControlStateValueOff
        konpettoCheck?.state =
            if (target.konpettoEnabled) NSControlStateValueOn else NSControlStateValueOff
        // 外観タブ（M30b）: スライダー位置は core 対数写像で置く。数値ラベルは plain 文字列（F1 続投）
        // 外観タブ（M30b・M2 radio 化）: 3 態は target の 2 真偽値から決定的に復元
        //（manual 優先 → sensor → off。core setter の排他で不整合状態は作れない）
        modeOffRadio?.state = if (!target.autoAppearanceEnabled && !target.manualBrightnessEnabled) {
            NSControlStateValueOn
        } else {
            NSControlStateValueOff
        }
        modeSensorRadio?.state =
            if (target.autoAppearanceEnabled) NSControlStateValueOn else NSControlStateValueOff
        modeBrightRadio?.state =
            if (target.manualBrightnessEnabled) NSControlStateValueOn else NSControlStateValueOff
        darkLuxSlider?.doubleValue = AutoAppearance.luxToSlider(target.autoAppearanceDarkLux)
        darkLuxLabel?.stringValue = "${target.autoAppearanceDarkLux.toLong()} lux"
        lightLuxSlider?.doubleValue = AutoAppearance.luxToSlider(target.autoAppearanceLightLux)
        lightLuxLabel?.stringValue = "${target.autoAppearanceLightLux.toLong()} lux"
        appearanceLiveLabel?.stringValue = target.autoAppearanceStatusLine() ?: "現在の明るさ: —"
        presPortField?.stringValue = target.presentationPort.toString() // plain 表示（F1）
        presPortStepper?.integerValue = target.presentationPort
        presBaseField?.stringValue = target.presentationBaseURLOverride ?: ""
        presAutoOpenCheck?.state =
            if (target.presentationAutoOpenHost) NSControlStateValueOn else NSControlStateValueOff
        // タイル行: 未登録（既定なし・未録音）は「未設定」（空表示だと録音ボタンと
        // 区別がつかない・Swift refreshFromSettings のコメントと同じ理由）。
        val displays = target.tilingDisplays()
        for ((id, rec) in tilingRecorders) {
            rec.display = displays[id] ?: tilingRowById[id]?.defaultDisplay ?: "未設定"
        }
        val lines = target.helpLines()
        helpLabel?.stringValue =
            if (lines.isEmpty()) aboutText else lines.joinToString(separator = "\n")
    }

    // MARK: - アクション（installTargetAction 経由で呼ばれる口・変更即反映）

    /// 件数フィールド**入力中**のリアルタイム反映（正 SettingsWindow.controlTextDidChange 1:1・
    /// D-10）。件数のみ（プレゼン系は Enter/FO 確定で意味がある。base URL の途中値を毎回
    /// 当てにいく意味がない・正コメント同様）。`delegate = this` を張るのは件数欄だけだが、
    /// 正と同じく対象フィールドの同一性で guard する。
    override fun controlTextDidChange(obj: NSNotification) {
        // `object` は Kotlin 予約語 → バッククォート（K/N 導出プロパティ名は正 NSNotification.object）
        applyCountLive(obj.`object` as? NSTextField)
    }

    /// controlTextDidChange の本体（NSEvent/Notification から切り出した検査可能な核）。
    /// true = 設定へ反映した。
    internal fun applyCountLive(src: NSTextField?): Boolean {
        val field = src ?: return false
        val count = countField ?: return false
        if (field != count) return false // 正 `=== countField` guard 相当。**`==` で書くこと**
        // （回帰レビュー R1・2026-12-27: `!==` だと F5 と同型のブリッジラッパ罠で常に不発
        // →controlTextDidChange の即時反映が黙って死ぬ。kb-kotlin-native-appkit.md §6、
        // `==` は isEqual: 写像＝ポインタ同一。自己検査は保持ラッパ直行では見えないため、
        // selfTestCountLive に「Getter 読み戻し新ラッパ」ケースを追加）
        val raw = field.integerValue
        // 正 1:1: 下限未満は「無視」して現在の設定を保つだけ。ここで **clamp もフィールド
        // 書き換えもしない**（打鍵中に自分の入力を書き換えるとキャレットが飛ぶため・
        // 正 controlTextDidChange は settings へ当てるだけで return する）。上限超過値が
        // 設定へ一瞬乗っても core [AppSettings.maxHistoryCount] の setter が clamp する
        // （正 AppSettings 側でも clamp と同構成）。確定時の正規化は [onCountFieldChanged]。
        if (raw < countRange.first) return false
        target.maxHistoryCount = raw
        return true
    }

    /// `--gui-selftest` 検査（D-10）: 件数欄への直接入力で controlTextDidChange 相当の
    /// 即時反映が効くか + 打鍵中にフィールド本文を書き換えないか + 下限未満が無視されるか。
    /// 検査後は refreshFromTarget で実設定へ復元する。
    fun selfTestCountLive(): String {
        val field = countField ?: return "countLive pass=false（窓未構築）"
        val before = target.maxHistoryCount
        field.stringValue = "33"
        val applied = applyCountLive(field)
        val mid = target.maxHistoryCount
        val untouched = field.stringValue == "33" // 打鍵中、本文はそのまま（正 1:1）
        // R1 回帰ケース（実機と同型）: AppKit の controlTextDidChange は `object` に
        // **新造ブリッジラッパ**を載せて返す。view 階層の Getter から同一 ObjC
        // インスタンスを読み戻して新ラッパを作り、それが guard を通ることを検証する
        // （保持ラッパ直行ケースだけでは `!==` 罠を検出できない—F5 の教訓・kb-appkit §6）
        val fresh = field.superview?.subviews?.firstOrNull { it == field && it !== field }
        val freshIsTrap = fresh !== field // 新ラッパであること（=== なら false）
        field.stringValue = "44"
        val appliedFresh = applyCountLive(fresh as? NSTextField)
        val afterFresh = target.maxHistoryCount
        val beforeLow = target.maxHistoryCount // 新ラッパ適用後の状態から下限テストへ入る
        field.stringValue = "0"
        val rejectedLow = !applyCountLive(field)
        val kept = target.maxHistoryCount == beforeLow
        refreshFromTarget() // UI 書き込みを残さない
        val pass = applied && mid == 33L && untouched && rejectedLow && kept &&
            freshIsTrap && appliedFresh && afterFresh == 44L
        return "countLive before=$before '33'→applied=$applied after=$mid " +
            "欄不変=$untouched '0'→無視=$rejectedLow 保持=$kept " +
            "新ラッパ=${fresh != null && freshIsTrap} 新ラッパ適用=$appliedFresh($afterFresh) pass=$pass"
    }

    /// `--gui-selftest` 検査（実機不良②調査・2026-12-27）: 件数欄へ 5000 を入れて
    /// **実 AppKit の Enter と同形の `sendAction` 経路**（target-action ラッパが Enter で
    /// 黙って死んでいないか）を叩き、clamp 確定がフィールドへ戻るか検証する。
    /// 戻り値は確定後の欄表示（期待 "2000"）。検査後は refreshFromTarget で実設定へ復元。
    fun selfTestCountEnter(): String {
        val field = countField ?: return ""
        field.stringValue = "5000"
        val a = field.action
        val t = field.target
        if (a != null && t != null) field.sendAction(a, t)
        // 確定フィードバック（D-37・正超越）: 状態行の確定文言も同じ発火で出るはず
        val status = statusLabel?.stringValue ?: ""
        val shown = field.stringValue
        refreshFromTarget() // 検査の書き込みを残さない
        return "$shown|$status"
    }

    /// `--gui-selftest` 検査（実機不良①調査・2026-12-27）: 録音ボタンを
    /// **実クリックと同形の `sendAction` 経路**で発火させ、録音状態機械が動くか
    /// （= `beginRecording` → `KeyRecorder.start()` → backoff の suspendAll まで到達）を
    /// 返す。退避の実体は bind facade なので、状態確認は呼び出し側（shell）の責務
    /// （ui は bind を import しない・D-7 境界）。呼び出し側は必ず
    /// `KeyRecorder.cancelActiveRecording()` で後始末すること（monitor 張りっぱなし防止）。
    fun selfTestRecorderClick(): Boolean {
        val btn = recButton ?: return false
        val a = btn.action
        val t = btn.target
        if (a == null || t == null) return false
        btn.sendAction(a, t)
        return recorder?.isRecording == true
    }

    /**
     * `--gui-selftest` 検査（M30b）: 既知 lux（60）を設定 → 対数スライダー位置 → 表示文言の
     * **窓内往復**が ±1 lux に収まるか（写像が core↔窓でずれていないことの機械門）。
     * 実設定を一時的に書き換えてから元へ戻す（autoAppearanceWiring と同じ戻し運用）。
     *
     * @return 検査報告（`pass=` を含む 1 行。呼び出し側は `pass=true` を部分一致で門にする）。
     */
    fun selfTestAppearanceReport(): String {
        val slider = darkLuxSlider ?: return "appearance slider 未構築 pass=false"
        val before = target.autoAppearanceDarkLux
        target.autoAppearanceDarkLux = 60.0
        refreshFromTarget()
        val pos = slider.doubleValue
        val backLux = AutoAppearance.sliderToLux(pos)
        val label = darkLuxLabel?.stringValue
        target.autoAppearanceDarkLux = before
        refreshFromTarget()
        val ok = kotlin.math.abs(backLux - 60.0) <= 1.0 && label == "60 lux"
        return "appearance 60lux→pos=${pos.toInt()}→$backLux label='$label' pass=$ok"
    }

    /**
     * `--gui-selftest` 検査（M2）: 外観モード radio 3 態の**窓→target 往復**。
     * 画面輝度→`manualBrightnessEnabled` 単一 ON、周囲光→`autoAppearanceEnabled` 単一 ON、
     * オフ→両 OFF が実設定に届くこと（排他は core setter が強制しているが、窓の書き込み順でも
     * 壊れないことを実経路で見る）。実設定は最後に元へ復元する。
     *
     * @return 検査報告（`pass=` を含む 1 行。呼び出し側は `pass=true` を部分一致で門にする）。
     */
    fun selfTestModeRadioReport(): String {
        val off = modeOffRadio ?: return "mode radios 未構築 pass=false"
        val sensor = modeSensorRadio ?: return "mode radios 未構築 pass=false"
        val bright = modeBrightRadio ?: return "mode radios 未構築 pass=false"
        val autoBefore = target.autoAppearanceEnabled
        val manualBefore = target.manualBrightnessEnabled
        onAppearanceModeSelected(bright)
        val okBright = target.manualBrightnessEnabled && !target.autoAppearanceEnabled
        onAppearanceModeSelected(sensor)
        val okSensor = target.autoAppearanceEnabled && !target.manualBrightnessEnabled
        onAppearanceModeSelected(off)
        val okOff = !target.autoAppearanceEnabled && !target.manualBrightnessEnabled
        // 復元（radio 状態も refreshFromTarget でぞろえ直す）
        target.autoAppearanceEnabled = autoBefore
        target.manualBrightnessEnabled = manualBefore
        refreshFromTarget()
        val okRestore = target.autoAppearanceEnabled == autoBefore && target.manualBrightnessEnabled == manualBefore
        val pass = okBright && okSensor && okOff && okRestore
        return "modeRadio bright=$okBright sensor=$okSensor off=$okOff restore=$okRestore pass=$pass"
    }

    /// 件数フィールド Enter / フォーカスアウト（clamp 結果をフィールドと stepper へ戻す）。
    private fun onCountFieldChanged(sender: Any?) {
        val raw = countField?.integerValue ?: return
        val value = target.clampCount(raw)
        target.maxHistoryCount = value
        refreshFromTarget()
        // 正超越の意図的改善（D-37・ユーザー実機要求 2026-12-27）: 正（Swift）は件数確定時
        // 欄の正規化のみで状態行を出さないが、「確定した旨」を状態行に出す。
        // 文案は既存状態行（「ポート N：…」等）の文体に合わせた。
        statusLabel?.stringValue = "履歴の件数上限を ${value} 件にしました"
    }

    /// stepper 上下。selector: `konpeSettingsStepperChanged…`
    private fun onStepperChanged(sender: Any?) {
        val v = stepper?.integerValue ?: return
        countField?.stringValue = v.toString() // plain 戻し（F1）
        onCountFieldChanged(null)
    }

    /// タイル「既定/解除」。Swift tilingResetClicked の文言 1:1。
    /// selector: `konpeSettingsTilingReset…`（sender.identifier で行を照会）
    private fun onTilingReset(sender: Any?) {
        val id = (sender as? NSButton)?.identifier?.toString() ?: return
        val row = tilingRowById[id] ?: return
        val ok = target.resetTilingShortcut(id)
        statusLabel?.stringValue = when {
            ok && !row.hasDefaultKey -> "「${row.label}」のキーを解除しました（未設定）"
            ok -> "「${row.label}」を既定のキーに戻しました"
            else -> "既定に戻せませんでした（既定キーが他機能に割当済みの可能性）"
        }
        refreshFromTarget()
    }

    /// ドラッグ復元チェック（M10）。書き込みのみ・反映は結線側の読取で済む（Swift 同様）。
    private fun onDragRestoreToggled(sender: Any?) {
        target.tilingDragRestoreEnabled = dragRestoreCheck?.state == NSControlStateValueOn
    }

    /// バッテリー残量チェック（M12）。即保存 → 反映口で結線側が読み直す（判定一箇所は結線側）。
    private fun onBatteryMenuBarToggled(sender: Any?) {
        val on = batteryCheck?.state == NSControlStateValueOn
        target.batteryMenuBarEnabled = on
        statusLabel?.stringValue = if (on) {
            "メニューバーにバッテリー残量を表示します（バッテリーが無い機械では出ません）"
        } else {
            "メニューバーのバッテリー残量を隠しました"
        }
    }

    /// こんぺっとチェック（M29）。即保存 → 結線側がここで窓の出し入れを即反映する
    /// （[SettingsFormTarget.konpettoEnabled] の setter が結線の鉤）。
    private fun onKonpettoToggled(sender: Any?) {
        val on = konpettoCheck?.state == NSControlStateValueOn
        target.konpettoEnabled = on
        statusLabel?.stringValue = if (on) {
            "こんぺっとを表示します（バンドルに素材が無い環境では出ません）"
        } else {
            "こんぺっとを隠しました"
        }
    }

    /// デバッグログスイッチ（M11）。書き込み可否は結線側が呼ばれる度読むので即反映。
    /// ファイルは消さない（残した方が後で読める・Swift debugLogToggled の文言）。
    private fun onDebugLogToggled(sender: Any?) {
        val on = debugLogCheck?.state == NSControlStateValueOn
        target.debugLogEnabled = on
        statusLabel?.stringValue = if (on) "デバッグログを書き始めます（diag.log）" else "デバッグログを止めました（既存の diag.log はそのまま残ります）"
    }

    /// プレゼンポート確定（Enter / フォーカスアウト・clamp 結果を戻す・0 や特権ポート不可）。
    private fun onPresPortChanged(sender: Any?) {
        val range = target.presentationPortRange
        val raw = presPortField?.integerValue ?: return
        val value = raw.coerceIn(range.first, range.last)
        presPortField?.stringValue = value.toString() // plain 戻し（F1・桁区切りを入れない）
        presPortStepper?.integerValue = value
        target.presentationPort = value
        statusLabel?.stringValue = "ポート $value：プレゼンツールの次回起動時に効きます"
    }

    /// base URL 上書き。空で自動（LAN IP）へ戻る。末尾 `/` は結線側（AppSettings）で落ちる。
    private fun onPresBaseChanged(sender: Any?) {
        val raw = (sender as? NSTextField)?.stringValue ?: presBaseField?.stringValue ?: ""
        target.presentationBaseURLOverride = raw
        presBaseField?.stringValue = target.presentationBaseURLOverride ?: ""
        statusLabel?.stringValue = if (presBaseField?.stringValue.isNullOrEmpty()) {
            "base URL: 自動（LAN IP）に戻しました。次回起動時に効きます"
        } else {
            "base URL: ${presBaseField?.stringValue} に設定。次回起動時に効きます"
        }
    }

    /// 司会画面の自動 open（保存のみ・ステータス行なし・Swift と同じ）。
    private fun onPresAutoOpenToggled(sender: Any?) {
        target.presentationAutoOpenHost = presAutoOpenCheck?.state == NSControlStateValueOn
    }

    /// 外観モード radio（M2・3 態）。sender がどれだったかで書き込む保存値を決める
    ///（AppKit の radio 排他＋core setter の相互排他で「両 ON」は作れない）。
    /// 即保存 → ラッパ結線が両モジュールの `refresh()` を叩いて Timer/tap を即張り剥がしする。
    private fun onAppearanceModeSelected(sender: Any?) {
        val manual = sender === modeBrightRadio
        val sensor = sender === modeSensorRadio
        if (sensor) {
            target.autoAppearanceEnabled = true
            target.manualBrightnessEnabled = false // setter 排他と同じ結果だが意図を明示
        } else if (manual) {
            target.manualBrightnessEnabled = true
            target.autoAppearanceEnabled = false
        } else {
            target.autoAppearanceEnabled = false
            target.manualBrightnessEnabled = false
        }
        statusLabel?.stringValue = when {
            sensor -> "周囲光センサーモード（センサー無い機械では動きません）"
            manual -> "画面輝度モード（下げて Dark・最大のまま離して再長押しで Light）"
            else -> "自動外観を止めました"
        }
    }

    /// Dark 閾値スライダー確定（ドラッグ終了・continuous off）。位置→lux は core 対数写像。
    private fun onAutoDarkLuxSlider(sender: Any?) {
        val pos = darkLuxSlider?.doubleValue ?: return
        val lux = AutoAppearance.sliderToLux(pos)
        target.autoAppearanceDarkLux = lux
        refreshFromTarget() // clamp 結果を実値ラベルへ反映（F1 の plain 戻しと同方針）
        val warn = if (lux >= target.autoAppearanceLightLux) "（注意: 明るい閾値以上です）" else ""
        statusLabel?.stringValue = "暗い閾値: ≤ ${lux.toLong()} lux $warn"
    }

    /// Light 閾値スライダー確定。
    private fun onAutoLightLuxSlider(sender: Any?) {
        val pos = lightLuxSlider?.doubleValue ?: return
        val lux = AutoAppearance.sliderToLux(pos)
        target.autoAppearanceLightLux = lux
        refreshFromTarget()
        val warn = if (lux <= target.autoAppearanceDarkLux) "（注意: 暗い閾値以下です）" else ""
        statusLabel?.stringValue = "明るい閾値: ≥ ${lux.toLong()} lux $warn"
    }

    /// ログイン時起動チェック。selector: `konpeSettingsAutostartToggled…`
    private fun onAutostartToggled(sender: Any?) {
        target.autostartEnabled = autostartCheck?.state == NSControlStateValueOn
        // 実体適用の成否は結線側（Swift は失敗文言を返して押し戻すが、本結線口は
        // 意図フラグ保存のみ・§17 正直記録）。表示は読み戻しで決める。
        autostartCheck?.state =
            if (target.autostartEnabled) NSControlStateValueOn else NSControlStateValueOff
        statusLabel?.stringValue =
            if (target.autostartEnabled) "ログイン時起動: ON（実体適用は結線側）" else "ログイン時起動: OFF"
    }
}

/// tab「タイルショートカット」の documentView は非 flipped の NSView（K/N は
/// `flipped` を final で override 不能・実測）。上詰め表示は
/// `SettingsFormWindow.scrollTilingToTop()` で実現する。
