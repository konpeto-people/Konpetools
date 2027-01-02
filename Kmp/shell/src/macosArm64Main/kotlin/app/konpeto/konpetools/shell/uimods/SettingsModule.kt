@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.shell.uimods

import app.konpeto.konpetools.bind.facade.BindHotKeys
import app.konpeto.konpetools.core.api.AppSettings
import app.konpeto.konpetools.core.api.PresentationDefaults
import app.konpeto.konpetools.core.api.Tile
import app.konpeto.konpetools.ui.components.HotKeyBackoff
import app.konpeto.konpetools.ui.components.KeyRecorder
import app.konpeto.konpetools.ui.components.KeySymbols
import app.konpeto.konpetools.ui.components.SettingsFormTarget
import app.konpeto.konpetools.ui.components.SettingsTilingRow
import platform.AppKit.NSEventModifierFlagCommand
import platform.AppKit.NSEventModifierFlagControl
import platform.AppKit.NSEventModifierFlagOption
import platform.AppKit.NSEventModifierFlagShift

/**
 * 設定窓（`ui/components` の [SettingsFormWindow]）と core の [AppSettings] を結線するモジュール
 * （P2-R1・C）。Swift 版 Utility の「出稿」思想どおり、設定窓は部品で、値の行き先はここ。
 *
 * 結線方針:
 * - **件数上限**: [AppSettings.maxHistoryCount]（1..2000 clamp・既定 200）へ直行。
 *   窓が渡す値は必ず [clampCount] を通る（散在リテラル防止・core の範囲定数を使用）
 * - **ショートカット**: 録音部品は **NSEvent modifierFlags** を渡す（KeyRecorder の契約）。
 *   ここ [AppSettings.shortcutModifiers] に保存するのは **Carbon 生値**
 *   （`RegisterEventHotKey` が欲しい形・Swift 側 `HistoryToggleShortcut.carbonModifiers` と同一体系）。
 *   NSEvent→Carbon の換算は結線側（= ここ）の責務で、UI 部品も core もビットの意味を知らない（D-11）
 * - **ログイン時起動**: 「意図」フラグは core [AppSettings.loginLaunchEnabled]（K23-2 でキーを
 *   core codec へ集約）。実体（LaunchAgent 登録）は shell/system（B）の領域で、**状態源は
 *   実体（plist 実在）基準**（S4）。ここは意図の読み書きだけを型付きプロパティで行う
 *
 * @param settings 実設定（core AppSettings。穴は製品 = [PreferencesKeyValueStore]、
 *                 自己検証 = [MemoryKeyValueStore] を注入して実設定を汚さない）
 * @param tilingRowsOverride タイル行のキー表注入（司会結線用・既定 null=内蔵ミラー表）。
 *              B の `TilingModule` 表を渡すと表示の単一データ源がそちらへ寄る（§17 の
 *              重複負債を解消する口。司会結線は 1 引数構築なので既定で作動）
 */
class SettingsModule(
    val settings: AppSettings,
    private val tilingRowsOverride: List<SettingsTilingRow>? = null,
) : SettingsFormTarget, HotKeyBackoff {

    init {
        // D-3 結線: 録音部品の「録音中はグローバルホットキーを退避」を bind facade へ接続する。
        // 正 ShortcutRecorder は startRecording/stopRecording の中で
        // HotKeyCenter.shared.suspendAll()/resumeAll() を呼んでおり、退避の**対の保証は
        // KeyRecorder 側のスロット機構**にある（こことは役割分担）。ui は bind を
        // import しない（D-7 境界）ため、実装本体である本モジュールが [KeyRecorder.backoff]
        // へ自分自身を登録する — **構築 side effect**（ShellApplication 無修正で結線が効く）。
        // 複数インスタンス（uimods selftest の検証用含む）は互いを上書きするが、実体は
        // 同じ BindHotKeys 単一 object なので挙動は同一・無害。
        KeyRecorder.backoff = this
    }

    // MARK: - HotKeyBackoff（D-3・正 startRecording/stopRecording の退避/復帰の受け皿）

    /// 録音開始時の全ホットキー退避（Carbon の登録解除・facade へ直行）。
    override fun suspendAll() = BindHotKeys.suspendAll()

    /// 退避からの復帰。facade は再登録に失敗した id（他所に取られた分）を返すが、
    /// **正も stopRecording 側で戻り値を使わない**ため同様に捨てる（録音 UX を複雑に
    /// しない）。他機衝突の可視化はホットキー再登録結線（D-13・R4 候補）の領分。
    override fun resumeAll() {
        BindHotKeys.resumeAll()
    }

    /// 件数上限（core の clamp に委ね、UI には Long で受け渡し）。
    override var maxHistoryCount: Long
        get() = settings.maxHistoryCount.toLong()
        set(value) {
            settings.maxHistoryCount = value.toInt()
        }

    /// 保存済み表示文字列。未設定なら本番既定 ⌥⌘V（Swift `HistoryToggleShortcut` と同じ既定）。
    override val shortcutDisplay: String
        get() = settings.shortcutDisplay ?: DEFAULT_SHORTCUT_DISPLAY

    /// ログイン時起動の「意図」フラグ（実体適用と状態表示は B の LaunchAgent 実体基準・既定 OFF）。
    override var autostartEnabled: Boolean
        get() = settings.loginLaunchEnabled
        set(value) {
            settings.loginLaunchEnabled = value
        }

    /// core の範囲定数を通す（下限 1・上限 2000・M3 実機で下限 10 クランプが不評だった経緯）。
    override fun clampCount(raw: Long): Long =
        raw.coerceIn(
            AppSettings.MAX_HISTORY_COUNT_RANGE.first.toLong(),
            AppSettings.MAX_HISTORY_COUNT_RANGE.last.toLong(),
        )

    /// 録音確定: keyCode はそのまま（kVK は NSEvent/Carbon 共通）、modifiers は
    /// NSEvent → Carbon 換算して生値保存。表示文字列は再表示用（意味は持たせない）。
    /// 返り値 true=保存完了。**グローバルホットキーへの再登録は B の HotKeyCenter
    /// facade が未結線**のため、発火は結線側の再読取（起動/reload）待ち（§17 正直記録）。
    /// 衝突時の false 返却（ロールバック経路）は facade 結線後にここで実装する。
    override fun commitShortcut(keyCode: Long, modifiers: ULong, display: String): Boolean {
        settings.shortcutKeyCode = keyCode.coerceIn(0L, UInt.MAX_VALUE.toLong()).toUInt()
        settings.shortcutModifiers = toCarbonModifiers(modifiers)
        settings.shortcutDisplay = display
        return true
    }

    /// 「既定に戻す」= 保存を消してシェル既定（⌥⌘V）へ（Swift の removeObject と同じ意味）。
    override fun resetShortcut() {
        settings.clearShortcut()
    }

    /// 履歴窓タイトルに添える注記。**D-14 で廃止（正 HistoryPanel はヘッダ「履歴」のみで
    /// 件数注記なし）**。旧「（上限 N）」は §11 の「Swift 構成から移植」という根拠が
    /// 正と矛盾していた（F4 差分表 H-6 で意図的改善から格上げ）。ShellApplication が
    /// 窓に渡す口は残す（空を渡すと窓は windowTitle のみを出す＝正と一字一致になる）。
    /// ※ windowTitle 側の「貼付履歴」→「履歴」変換は司会結線（ShellApplication 所有外）なので
    ///   報告の結線例で示す。
    fun historyTitleSuffix(): String = ""

    // MARK: - タブ「タイルショートカット」（P2-V）

    /// デフォルトで内蔵するキー表行（Swift `TilingShortcuts.bindings` 12 行の写し・順も同じ）。
    /// **注記（単一データ源の負債・§17）**: 既定キーの実体は B の `TilingModule` キー表に
    /// あり、ここはラベル/既定表示の表示用ミラー。司会が `tilingRowsOverride` で
    /// B 表を注入したら内蔵表は使われない（注入口を用意して重複を局所化してある）。
    override val tilingRows: List<SettingsTilingRow> = tilingRowsOverride ?: BUILTIN_TILING_ROWS

    /// 有効中のタイルキー表示（id → 表示）。ユーザー上書き（AppSettings per-id）が優先、
    /// 無ければ既定表示、既定キーなし行は「未設定」（Swift refreshFromSettings と同じ優先順）。
    override fun tilingDisplays(): Map<String, String> = LinkedHashMap<String, String>().apply {
        for (row in tilingRows) {
            val user = settings.userShortcut(row.id)
            put(row.id, user?.display ?: row.defaultDisplay ?: "未設定")
        }
    }

    /// タイルキー録音確定: per-id ユーザー上書きとして保存（D-11・Carbon 生値）。
    /// 返り値 true=保存完了（ホットキー再登録 facade は未結線・[commitShortcut] と同じ注記）。
    override fun commitTilingShortcut(id: String, keyCode: Long, modifiers: ULong, display: String): Boolean {
        if (tilingRows.none { it.id == id }) return false
        settings.setUserShortcut(
            id = id,
            keyCode = keyCode.coerceIn(0L, UInt.MAX_VALUE.toLong()).toUInt(),
            modifiers = toCarbonModifiers(modifiers),
            display = display,
        )
        return true
    }

    /// 「既定」= ユーザー上書きを消す（Swift resetTilingShortcut の保存側。既定キーでの
    /// 再登録は B facade 待ち）。既定キーなし行の「解除」= 上書き消去で未設定へ戻るため常成功。
    override fun resetTilingShortcut(id: String): Boolean {
        if (tilingRows.none { it.id == id }) return false
        settings.clearUserShortcut(id)
        return true
    }

    override var tilingDragRestoreEnabled: Boolean
        get() = settings.tilingDragRestoreEnabled
        set(value) {
            settings.tilingDragRestoreEnabled = value
        }

    // MARK: - タブ「メニューバー表示」/「プレゼンツール」/「ヘルプ」（core AppSettings 直行）

    override var batteryMenuBarEnabled: Boolean
        get() = settings.batteryMenuBarEnabled
        set(value) {
            settings.batteryMenuBarEnabled = value
        }

    /// こんぺっと表示トグル（M29・core直行）。窓の出し入れの即反映は結線側
    /// （ShellApplication の target ラッパが setter 経由で `KonpettoModule.refresh()` を叩く）。
    override var konpettoEnabled: Boolean
        get() = settings.konpettoEnabled
        set(value) {
            settings.konpettoEnabled = value
        }

    // MARK: - タブ「外観」（M30b・core 直行。ON/OFF の即反映は ShellApplication ラッパの鉤）

    /// 自動外観 ON/OFF（保存のみ。Timer の即張り剥がしはラッパが `refresh()` で行う）。
    override var autoAppearanceEnabled: Boolean
        get() = settings.autoAppearanceEnabled
        set(value) {
            settings.autoAppearanceEnabled = value
        }

    /// Dark 候補 lux 閾値（窓は core 対数写像変換済みの実 lux を渡す。clamp は core setter）。
    override var autoAppearanceDarkLux: Double
        get() = settings.autoAppearanceDarkLux
        set(value) {
            settings.autoAppearanceDarkLux = value
        }

    /// Light 候補 lux 閾値。
    override var autoAppearanceLightLux: Double
        get() = settings.autoAppearanceLightLux
        set(value) {
            settings.autoAppearanceLightLux = value
        }

    /// 画面輝度モード ON/OFF（M2・保存のみ。core setter が autoAppearanceEnabled を排他 OFF。
    /// tap/ポーリングの即反映は ShellApplication ラッパの鉤）。
    override var manualBrightnessEnabled: Boolean
        get() = settings.manualBrightnessEnabled
        set(value) {
            settings.manualBrightnessEnabled = value
        }

    /// 現在 lux ライブ行の基盤実装は null（センサー読みは結線側の領域・D-7 境界）。
    /// 本番結線では ShellApplication のラッパが `AutoAppearanceModule.statusLine()`（直読み）へ差し替える。
    override fun autoAppearanceStatusLine(): String? = null

    override var presentationPort: Long
        get() = settings.presentationPort.toLong()
        set(value) {
            settings.presentationPort = value.toInt()
        }

    override val presentationPortRange: LongRange
        get() = PresentationDefaults.PORT_RANGE.first.toLong()..PresentationDefaults.PORT_RANGE.last.toLong()

    override var presentationBaseURLOverride: String?
        get() = settings.presentationBaseURLOverride
        set(value) {
            settings.presentationBaseURLOverride = value
        }

    override var presentationAutoOpenHost: Boolean
        get() = settings.presentationAutoOpenHost
        set(value) {
            settings.presentationAutoOpenHost = value
        }

    /// 保存先パス注記（core 定数の写し・散在リテラル禁止）。
    override val presentationAutosavePath: String
        get() = PresentationDefaults.AUTOSAVE_RELATIVE_PATH

    override var debugLogEnabled: Boolean
        get() = settings.debugLogEnabled
        set(value) {
            settings.debugLogEnabled = value
        }

    /// ヘルプタブの表示行（Swift helpLinesProvider 相当）。モジュールの稼働状態の完全な
    /// 写しは ShellApplication（司会）の領域なので、**設定から言える行**を出す
    /// （司会が差し替えるまでの暫定・§17 正直記録）。
    override fun helpLines(): List<String> = listOf(
        "履歴: 上限 ${settings.maxHistoryCount} 件 / ショートカット ${shortcutDisplay}",
        "タイル: ドラッグ復元=${if (settings.tilingDragRestoreEnabled) "ON" else "OFF"}" +
            "（ユーザー設定キー ${tilingRows.count { settings.userShortcut(it.id) != null }} 件）",
        "メニューバー: バッテリー残量=${if (settings.batteryMenuBarEnabled) "表示" else "非表示"}",
        "こんぺっと=${if (settings.konpettoEnabled) "表示" else "非表示"}",
        "自動外観=${if (settings.autoAppearanceEnabled) "ON" else "OFF"}" +
            "（閾値 ${settings.autoAppearanceDarkLux.toLong()}/${settings.autoAppearanceLightLux.toLong()} lux）",
        "プレゼン: ポート ${settings.presentationPort}" +
            " / base URL=${settings.presentationBaseURLOverride ?: "自動（LAN IP）"}" +
            " / 自動open=${if (settings.presentationAutoOpenHost) "ON" else "OFF"}",
        "デバッグログ=${if (settings.debugLogEnabled) "ON（diag.log）" else "OFF"}",
    )

    // MARK: - NSEvent ⇔ Carbon 換算（解釈境界はシェル・D-11）

    /**
     * NSEvent modifierFlags → Carbon modifiers（`RegisterEventHotKey` の要求形）。
     * 対応は ⌃⌥⇧⌘ の 4 つだけ（Carbon のショートカットで使える実用域）。
     * 値は Carbon HITypes の cmdKey/shiftKey/optionKey/controlKey（Swift 側
     * `HistoryToggleShortcut.carbonModifiers` が使っているのと同体系）。
     */
    fun toCarbonModifiers(nseventFlags: ULong): UInt {
        var carbon = 0u
        if (nseventFlags and NSEventModifierFlagCommand != 0uL) carbon = carbon or CARBON_COMMAND_KEY
        if (nseventFlags and NSEventModifierFlagShift != 0uL) carbon = carbon or CARBON_SHIFT_KEY
        if (nseventFlags and NSEventModifierFlagOption != 0uL) carbon = carbon or CARBON_OPTION_KEY
        if (nseventFlags and NSEventModifierFlagControl != 0uL) carbon = carbon or CARBON_CONTROL_KEY
        return carbon
    }

    companion object {
        // 表示グリフ（記号は `\u` エスケープ構築・mojibake 対策 §8 の作法に従う）
        private const val ARROW_LEFT = "\u2190"
        private const val ARROW_RIGHT = "\u2192"
        private const val ARROW_UP = "\u2191"

        /// 内蔵タイル行ミラー表（Swift `TilingShortcuts.bindings` 12 行・順/ラベル/既定表示 1:1。
        /// 実データ源は B の TilingModule キー表 — 表示用ミラーである旨の注記は [tilingRows] 参照）。
        internal val BUILTIN_TILING_ROWS: List<SettingsTilingRow> = run {
            val cmd = KeySymbols.COMMAND
            val ctrl = KeySymbols.CONTROL
            val shift = KeySymbols.SHIFT
            listOf(
                SettingsTilingRow("tile-left", "左半分", Tile.LEFT_HALF, true, cmd + ARROW_LEFT),
                SettingsTilingRow("tile-right", "右半分", Tile.RIGHT_HALF, true, cmd + ARROW_RIGHT),
                SettingsTilingRow("tile-max", "最大化", Tile.MAXIMIZED, true, cmd + ARROW_UP),
                SettingsTilingRow("tile-top-left", "左上 1/4", Tile.TOP_LEFT, true, cmd + ctrl + ARROW_LEFT),
                SettingsTilingRow("tile-top-right", "右上 1/4", Tile.TOP_RIGHT, true, cmd + ctrl + ARROW_RIGHT),
                SettingsTilingRow("tile-bottom-left", "左下 1/4", Tile.BOTTOM_LEFT, true, cmd + shift + ARROW_LEFT),
                SettingsTilingRow("tile-bottom-right", "右下 1/4", Tile.BOTTOM_RIGHT, true, cmd + shift + ARROW_RIGHT),
                // 縦 1/3・2/3（D-15 既定キーなし行=ボタンは「解除」）
                SettingsTilingRow("tile-left-third", "左 1/3", Tile.LEFT_THIRD, false, null),
                SettingsTilingRow("tile-center-third", "中央 1/3", Tile.CENTER_THIRD, false, null),
                SettingsTilingRow("tile-right-third", "右 1/3", Tile.RIGHT_THIRD, false, null),
                SettingsTilingRow("tile-left-two-thirds", "左 2/3", Tile.LEFT_TWO_THIRDS, false, null),
                SettingsTilingRow("tile-right-two-thirds", "右 2/3", Tile.RIGHT_TWO_THIRDS, false, null),
            )
        }

        /// 本番既定ショートカットの表示（⌥⌘V。記号は `\u` エスケープ・mojibake 対策済み）。
        val DEFAULT_SHORTCUT_DISPLAY: String = KeySymbols.OPTION + KeySymbols.COMMAND + "V"

        /// 本番既定の keyCode（kVK_ANSI_V = 9。B 側が shortcutKeyCode 未設定時に使う基準）。
        const val DEFAULT_SHORTCUT_KEY_CODE: Long = 9L

        // Carbon HITypes の修飾キー生値（cmdKey/shiftKey/optionKey/controlKey）
        const val CARBON_COMMAND_KEY = 0x0100u
        const val CARBON_SHIFT_KEY = 0x0200u
        const val CARBON_OPTION_KEY = 0x0800u
        const val CARBON_CONTROL_KEY = 0x1000u
    }
}

// MARK: - save/load 往復自己検証（facade public・main 結線は司会）

/**
 * [SettingsModule] の save/load 往復を **メモリストアで**検証する口（実設定を汚さない）。
 *
 * 検査内容:
 * 1. 件数上限の保存→再読込と clamp（0 → 下限 1 / 5000 → 上限 2000）
 * 2. ショートカット保存（⌥⌘V 相当）→ Carbon 生値（cmdKey|optionKey = 0x900）と
 *    表示文字列が保存され、**新しい AppSettings インスタンス**（= 再読込）でも同じ値
 * 3. `resetShortcut` で未設定に戻り、表示が既定（⌥⌘V）へフォールバック
 * 4. autostart フラグの OFF→ON→OFF 往復
 *
 * 司会向け結線例（Main.kt・1 行級）:
 * ```kotlin
 * val module = SettingsModule(AppSettings(PreferencesKeyValueStore()))
 * val settingsWindow = SettingsFormWindow(target = module, /* ... */)
 * ```
 * 検証だけ走らせるなら:
 * ```kotlin
 * println(settingsModuleSelfTest())
 * ```
 */
fun settingsModuleSelfTest(): Boolean {
    val store = MemoryKeyValueStore()
    val module = SettingsModule(AppSettings(store))
    var ok = true

    fun check(label: String, condition: Boolean) {
        println("uimods-selftest $label = $condition")
        ok = ok && condition
    }

    // 1) 件数上限: 保存→再読込 + clamp 境界
    module.maxHistoryCount = 123L
    val reloaded = SettingsModule(AppSettings(store))
    check("件数上限 保存/再読込 123", reloaded.maxHistoryCount == 123L)
    check("件数上限 clamp 0→1", reloaded.clampCount(0L) == 1L)
    check("件数上限 clamp 5000→2000", reloaded.clampCount(5000L) == 2000L)

    // 2) ショートカット: NSEvent(⌥⌘) → Carbon 0x900 + 表示 + keyCode。再読込でも維持
    val optionCommand = platform.AppKit.NSEventModifierFlagOption or
        platform.AppKit.NSEventModifierFlagCommand
    module.commitShortcut(keyCode = 9L, modifiers = optionCommand, display = "⌥⌘V")
    check("Carbon 換算 ⌥⌘→0x900", reloaded.settings.shortcutModifiers == 0x900u)
    check("keyCode 保存 9", reloaded.settings.shortcutKeyCode == 9u)
    check("表示 保存 ⌥⌘V", reloaded.shortcutDisplay == "⌥⌘V")

    // 3) reset で未設定 → 既定表示フォールバック
    reloaded.resetShortcut()
    val afterReset = SettingsModule(AppSettings(store))
    check("reset で shortcutModifiers 消滅", afterReset.settings.shortcutModifiers == null)
    check("reset で既定表示 ⌥⌘V", afterReset.shortcutDisplay == SettingsModule.DEFAULT_SHORTCUT_DISPLAY)

    // 4) autostart 意図フラグ往復（実体は B。保存だけ）
    check("autostart 初期 OFF", !afterReset.autostartEnabled)
    afterReset.autostartEnabled = true
    check("autostart ON 再読込", SettingsModule(AppSettings(store)).autostartEnabled)
    afterReset.autostartEnabled = false
    check("autostart OFF 再読込", !SettingsModule(AppSettings(store)).autostartEnabled)
    // P3-S1 金庫ピン（K23-2 で **動作ピン**化）: 型付きプロパティへの書き込みが
    // 生キー `loginLaunchEnabled` に届くこと — core の golden 表転写リテラルと一字一致を
    // 定数比較でなく**経路ごと**検証する（このキーは正に無い K/N 専用。逸脱すると
    // 移行手順・運用 docs と食い違う）
    afterReset.autostartEnabled = true
    check("金庫ピン loginLaunchEnabled（型付き→生キー実書き込み）", store.boolean(forKey = "loginLaunchEnabled") == true)
    afterReset.autostartEnabled = false

    // 5) P2-V: タイル per-id ユーザー上書きの保存/再読込/解除 + 表示優先順
    val mod5 = SettingsModule(AppSettings(store))
    check("タイル行 12 行（Swift bindings 写し）", mod5.tilingRows.size == 12)
    check(
        "タイル既定表示 tile-left",
        mod5.tilingDisplays()["tile-left"] == SettingsModule.BUILTIN_TILING_ROWS[0].defaultDisplay,
    )
    check("タイル既定キーなし行は「未設定」", mod5.tilingDisplays()["tile-left-third"] == "未設定")
    val okCommit = mod5.commitTilingShortcut("tile-left-third", 14L, optionCommand, "⌥⌘T")
    check("タイル既定キーなし行の録音保存", okCommit)
    check(
        "タイル上書き 再読込表示",
        SettingsModule(AppSettings(store)).tilingDisplays()["tile-left-third"] == "⌥⌘T",
    )
    check("タイル解除（既定なし行）", mod5.resetTilingShortcut("tile-left-third"))
    check(
        "解除で「未設定」復帰",
        SettingsModule(AppSettings(store)).tilingDisplays()["tile-left-third"] == "未設定",
    )
    check("タイル不明 id は拒否", !mod5.resetTilingShortcut("tile-nope"))

    // 6) P2-V: プレゼン系（core 直行）と flag 往復
    mod5.presentationPort = 9001L
    check("プレゼンポート 再読込", SettingsModule(AppSettings(store)).presentationPort == 9001L)
    mod5.presentationBaseURLOverride = "https://example.ts.net"
    check(
        "base URL 再読込",
        SettingsModule(AppSettings(store)).presentationBaseURLOverride == "https://example.ts.net",
    )
    mod5.batteryMenuBarEnabled = false
    mod5.debugLogEnabled = true
    mod5.tilingDragRestoreEnabled = false
    val flagsReload = SettingsModule(AppSettings(store))
    check("battery/debugLog/dragRestore 往復", !flagsReload.batteryMenuBarEnabled && flagsReload.debugLogEnabled && !flagsReload.tilingDragRestoreEnabled)
    check("autosave パス注記（core 定数写し）", mod5.presentationAutosavePath.isNotEmpty())
    check("helpLines 行数>0", mod5.helpLines().isNotEmpty())

    // 7) M29 こんぺっと: フラグ往復 + 金庫ピン（K/N 専用キー `konpettoEnabled` を
    //    型付きプロパティ経由で生キー一字一致へ実書き込み — loginLaunchEnabled と同じ作法）
    mod5.konpettoEnabled = true
    check("こんぺっと ON 再読込", SettingsModule(AppSettings(store)).konpettoEnabled)
    check("金庫ピン konpettoEnabled（型付き→生キー実書き込み）", store.boolean(forKey = "konpettoEnabled") == true)
    mod5.konpettoEnabled = false
    check("こんぺっと OFF 再読込", !SettingsModule(AppSettings(store)).konpettoEnabled)

    // 8) M30b 外観: 3 キー往復 + 金庫ピン（型付き→生キー一字一致の実書き込み・
    //    konpettoEnabled と同じ作法）。lux は core setter の clamp 域内なら素通し
    mod5.autoAppearanceEnabled = true
    mod5.autoAppearanceDarkLux = 40.0
    mod5.autoAppearanceLightLux = 80.0
    val aaReload = SettingsModule(AppSettings(store))
    check(
        "自動外観 3キー往復",
        aaReload.autoAppearanceEnabled && aaReload.autoAppearanceDarkLux == 40.0 && aaReload.autoAppearanceLightLux == 80.0,
    )
    check("金庫ピン autoAppearanceEnabled（型付き→生キー実書き込み）", store.boolean(forKey = "autoAppearanceEnabled") == true)
    check("金庫ピン autoAppearanceDarkLux（生キー実書き込み）", store.double(forKey = "autoAppearanceDarkLux") == 40.0)
    mod5.autoAppearanceEnabled = false

    // 9) M2 輝度モード: 往復 + 金庫ピン + 排他（core setter 側は ManualBrightnessTests でピン済み。
    //    ここでは「窓結線経由でも壊れない」を見る）
    mod5.manualBrightnessEnabled = true
    check("輝度モード ON で周囲光が排他 OFF", !SettingsModule(AppSettings(store)).autoAppearanceEnabled)
    check("金庫ピン manualBrightnessEnabled（型付き→生キー実書き込み）", store.boolean(forKey = "manualBrightnessEnabled") == true)
    mod5.autoAppearanceEnabled = true
    check("周囲光 ON で輝度モードが排他 OFF", !SettingsModule(AppSettings(store)).manualBrightnessEnabled)
    mod5.autoAppearanceEnabled = false
    mod5.manualBrightnessEnabled = false
    check("両 OFF 復元", !SettingsModule(AppSettings(store)).manualBrightnessEnabled)

    println("uimods-selftest: ${if (ok) "PASS" else "FAIL"}")
    return ok
}
