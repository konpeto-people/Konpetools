// konpeShell 常駐本体の結線（所有: 司会・P2）。
// NSApplication(.accessory) の GUI セッション接続の上で、3 体の部品を登録する:
//   StatusItemHost/MenuController（C components）+ SettingsModule（C uimods・実 plist）
//   + HistoryPanel（C components・データソースは clipboard 結線まで空）
//   + BatteryModule（B system・:core BatteryDisplay + :bind reader）
//   + BindHotKeys（B facade・HotKeyCenter 相当の一元管理）
// 教訓（kb-kotlin-native §7）: ホットキーの投递には NSApplication 起動が前提。
// 登録は applicationDidFinishLaunching 以降（本番 Swift と同じタイミング）。
package app.konpeto.konpetools.shell

import app.konpeto.konpetools.bind.facade.BindAccessibility
import app.konpeto.konpetools.bind.facade.BindHotKeys
import app.konpeto.konpetools.bind.facade.HotKeyRegisterResult
import app.konpeto.konpetools.core.api.AppSettings
import app.konpeto.konpetools.core.api.PASTEBOARD_PLAIN_TEXT_UTI
import app.konpeto.konpetools.core.api.HistoryStore
import app.konpeto.konpetools.core.api.Tile
import app.konpeto.konpetools.shell.presentation.PresentationMenuSpec
import app.konpeto.konpetools.shell.presentation.PresentationToolModule
import app.konpeto.konpetools.shell.system.AlertCopy
import app.konpeto.konpetools.shell.system.BatteryModule
import app.konpeto.konpetools.shell.system.MainQueueDispatcher
import app.konpeto.konpetools.shell.system.TilingModule
import app.konpeto.konpetools.shell.system.UpdateModule
import app.konpeto.konpetools.shell.uimods.PreferencesKeyValueStore
import app.konpeto.konpetools.shell.uimods.SettingsModule
import app.konpeto.konpetools.shell.uimods.settingsModuleSelfTest
import app.konpeto.konpetools.ui.components.BatteryIcon
import app.konpeto.konpetools.ui.components.HistoryPanel
import app.konpeto.konpetools.ui.components.KeyRecorder
import app.konpeto.konpetools.ui.components.MenuController
import app.konpeto.konpetools.ui.components.MenuDivider
import app.konpeto.konpetools.ui.components.MenuEntry
import app.konpeto.konpetools.ui.components.MenuLiveEntry
import app.konpeto.konpetools.ui.components.MenuNode
import app.konpeto.konpetools.ui.components.MenuSubmenu
import app.konpeto.konpetools.ui.components.SettingsFormTarget
import app.konpeto.konpetools.ui.components.SettingsFormWindow
import app.konpeto.konpetools.ui.components.StatusItemHost
import app.konpeto.konpetools.ui.components.TileIcons
import app.konpeto.konpetools.ui.components.installTargetAction
// K23-1: coroutine 導入（D-22）。スコープ拡張形しか通らない（全局 launch(scope) は deprecated 実測）。
// Dispatchers.Main は不使用（NSApplication 手起動で発火しない実測 → MainQueueDispatcher を使う）
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.value
import kotlinx.cinterop.asStableRef
import platform.AppKit.NSAlert
import platform.AppKit.NSAlertFirstButtonReturn
import platform.AppKit.NSApplication
import platform.AppKit.NSApplicationActivationPolicy
import platform.AppKit.NSApplicationDelegateProtocol
import platform.AppKit.NSEventModifierFlagCommand
import platform.AppKit.NSEventModifierFlagOption
import platform.AppKit.NSImageLeft
import platform.AppKit.NSImageOnly
import platform.AppKit.NSMenu
import platform.AppKit.NSMenuItem
import platform.AppKit.NSPasteboard
import platform.AppKit.NSStatusItem
import platform.Foundation.NSBundle
import platform.Foundation.NSNotification
import platform.Foundation.NSTimer
import platform.darwin.NSObject
import platform.darwin.dispatch_after
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time
import platform.darwin.sel_registerName
import platform.posix.fflush

private const val TAG = "konpe-shell"

/// 常駐アプリ本体。NSApplication の delegate として、GUI セッション接続が確立した
/// 直後（applicationDidFinishLaunching）にメニュー・ホットキー・窓を構築する。
/// `--gui-selftest` では構築結果を自己検査して 2.5s 後に自動終了する（司会・HEADLESS 検証口）。
@OptIn(ExperimentalForeignApi::class)
class ShellApplication(
    private val guiSelfTest: Boolean,
    private val clipSelfTest: Boolean = false,
    /** M24 局所化の一時的 probe（`--mem-probe`・常駐運用にはしない）。 */
    private val memProbe: Boolean = false,
) : NSObject(), NSApplicationDelegateProtocol {

    // --- 結線するモジュール群（生成順: store → settings → 各部品） ---
    private val prefs = PreferencesKeyValueStore()
    private val settingsModule = SettingsModule(AppSettings(prefs))
    private val settings: AppSettings get() = settingsModule.settings
    private val battery = BatteryModule()

    // AX タイル（B・shell/system）。既定キー ⌘←→↑・4 隅を BindHotKeys 一元管理に登録する
    // （Swift AppDelegate.TilingShortcuts と同じ既定・同じ「常に登録」）。設定 OFF ゲートは
    // R3（core に tilingEnabled キーが無い — Swift も常時登録なので既定 true で一致）。
    private val tiling = TilingModule(dragRestoreEnabled = { settings.tilingDragRestoreEnabled })

    // 更新チェック（B UpdateModule）。demo/dev 版数は checkOnce の guard で fetch 前に no-op。
    // 本番版数での実行は当面 Swift Updater 続投（K/N 側に本番書き換え経路なし・21ed1fd の設計決定）。
    // 同期 checkOnce をメイン RunLoop で呼ぶのは dev で no-op のため当面可（UI ストールしうる
    // 本番運用時はスレッド境界を R4/本番結線で分離 — B report §F の推奨どおり）。
    /** 更新確認（P3-S5 裁定: チェックまで）。現行版数は Bundle の CFBundleShortVersionString
     *  を供給する（既定 provider は "development" のまま構築すると、本番ビルドでも永久に
     *  「dev=fetch 前 no-op」で手動確認が失敗ダイアログになっていた・2026-12-28 実機で露見）。
     *  バンドル外 kexe 実行はBundle 版数が読めず "development" のまま=正しく更新対象外。 */
    private val update = UpdateModule(currentVersionProvider = {
        NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String
            ?: "development"
    })

    // プレゼンツール常駐操作盤（A の PresentationToolModule・正 PresentationModule 対応）。
    // アラート口は司会が NSAlert に差し替え（既定 println のまま据置かない）
    private val presentation = PresentationToolModule(settings).also { m ->
        m.onNotice = { message, informative ->
            showNoticeAlert(message, informative) // 二択/単独の装配は共有ヘルパ（重複調査 #2）
        }
        m.onStartDialog = { d ->
            // 正「起動のしおり」NSAlert。司会 URL は出さない運用（A の KDoc 準拠）
            if (
                runAlertFirstChoice(
                    "プレゼンツール 起動（port ${d.port}）",
                    d.lines.joinToString("\n"),
                    "参加者 URL をコピー",
                    AlertCopy.BUTTON_OK,
                )
            ) d.copyParticipantURL()
        }
    }
    private var updateFirstTimer: NSTimer? = null
    private var updateDailyTimer: NSTimer? = null

    // ドラッグ復帰の監視 Timer（.common mode・armed の間だけ張る。B R4 §E の sync 形）
    private var dragTimer: NSTimer? = null

    // バッテリー独立ステータスアイテム（P2-V V2・正 BatteryCenter の対応口）
    private val batteryHost = StatusItemHost()
    private var batteryStatusItem: NSStatusItem? = null
    private var batteryInfoHealth: NSMenuItem? = null
    private var batteryInfoPower: NSMenuItem? = null
    private var batteryLastKey: String? = null
    private var batteryFallbackTimer: NSTimer? = null

    // クリップボード記録（P2 移植順の先頭）。既定ディレクトリ = Swift 版と同じ
    // Application Support/KonpeTools で、**history.json を共有する**（移行期間の連続性重視。
    // Swift 版と同時起動すると last-writer-wins で競合するため同時運用しないこと）。
    // --clip-selftest ときだけ /tmp の使い捨て store（本番履歴を汚さない）
    private val clipboard = ClipboardModule(
        bridge = MacPasteboardBridge,
        store = HistoryStore(
            directory = if (clipSelfTest) "/tmp/konpe-clip-selftest"
                else if (memProbe) "/tmp/konpe-mem-probe"
                else HistoryStore.defaultDirectory(),
            maxCount = settingsModule.settings.maxHistoryCount,
        ),
        settings = settingsModule.settings,
    )

    private val menuController = MenuController()
    private val statusHost = StatusItemHost()

    /** `--mem-probe` だけが見る宣言ビルダの捕縛（通常運用では未使用・常駐動作に影響なし）。 */
    private var menuNodesSource: (() -> List<app.konpeto.konpetools.ui.components.MenuNode>)? = null

    /**
     * 設定窓から見た結線先。SettingsModule へ全部委譲するが、**ログイン時起動は
     * 状態源も適用も実体に寄せる**（P3-S4・S1 送り分）:
     * - getter: .app 稼働時は **plist 実在（LaunchAgent 実体）** を返す（正
     *   `LaunchAgent.isInstalled` と同じ基準。意図フラグは .app 外実行のフォールバック）
     * - setter: 意図フラグ保存 → KonpeAutostart.apply（本番 ID 稼働時だけ facade の
     *   allowProduction が有効になり、本番 label に bootout→書込→bootstrap する）
     */
    private val settingsFormTarget = object : SettingsFormTarget by settingsModule {
        override var autostartEnabled: Boolean
            get() {
                val st = KonpeAutostart.currentState()
                return if (st.label != null) st.installed else settingsModule.autostartEnabled
            }
            set(value) {
                settingsModule.autostartEnabled = value // 意図フラグは先に保存（Swift と同じ）
                val result = KonpeAutostart.apply(value)
                val note = if (result is KonpeAutostart.ApplyResult.Failed) result.message else "ok"
                println("$TAG autostart apply enabled=$value -> $note（label=${KonpeAutostart.currentState().label ?: "-"}）")
                fflush(null)
            }
    }

    private val historyPanel = HistoryPanel(
        source = clipboard.rowSource, // 実データ供給（0 件なら部品側の空状態表示）
        windowTitle = "履歴", // D-14（R3・C）: 正 HistoryPanel.swift:144 のヘッダ「履歴」一字一致（件数注記なし）
        titleSuffix = settingsModule.historyTitleSuffix(),
    )
    private val settingsWindow = SettingsFormWindow(
        target = settingsFormTarget,
        windowTitle = "KonpeTools 設定",
        aboutText = "KonpeTools Kotlin/Native shell（M22・P2 結線中）",
        quitButtonTitle = "KonpeTools を終了",
        // 件数 stepper の可動域は core の範囲定数から（散在リテラル禁止）
        countRange = AppSettings.MAX_HISTORY_COUNT_RANGE.let { it.first.toLong()..it.last.toLong() },
        // LaunchAgent 実体は settingsFormTarget ラッパで即適用（KonpeAutostart・demo label のみ）
        autostartTitle = "ログイン時に起動（LaunchAgent・demo ラベルのみ実体化）",
    )

    private var statusItem: NSStatusItem? = null
    private var launchError: String? = null

    override fun applicationDidFinishLaunching(notification: NSNotification) {
        println("$TAG NSApp launched (Accessory) — GUI セッション接続確立")
        try {
            buildMenuAndStatusItem()
            registerGlobalShortcut()
            registerTilingShortcuts()
            // クリップボード記録開始（メイン RunLoop Timer・D-5 のポーリング）
            clipboard.onHistoryChanged = { historyPanel.refresh() }
            // 選択確定→貼り出し（閉じる処理は部品内。Swift と同じ順序:
            // selectAndSend（書込+⌘V 小遅延）→ 部品 orderOut → 遅延切れ ⌘V が前面アプリへ）
            historyPanel.onSelect = { text -> clipboard.selectAndSend(text) }
            clipboard.start()
            startUpdateChecks()
            configureBatteryStatusItem()
            checkPresentationFunnelLeak() // 正 launch 同名（funnel を開いたまま死亡した痕跡の警告）
        } catch (t: Throwable) {
            launchError = t.message ?: t.toString()
            println("$TAG FAIL: 結線に失敗: $launchError")
        }
        fflush(null)

        if (guiSelfTest) {
            // 2.5s 後に自己検査 → 自動終了（terminate: は run() に戻らないので結果はここで印字）
            val whenNano = dispatch_time(0uL, 2_500_000_000L)
            dispatch_after(whenNano, dispatch_get_main_queue()) { runGuiSelfTestAndQuit() }
        } else if (clipSelfTest) {
            // 記録タイマーを 1 周走らせてから検査（0.5s 周期 + 余裕）
            dispatch_after(dispatch_time(0uL, 900_000_000L), dispatch_get_main_queue()) {
                runClipSelfTestAndQuit()
            }
        } else if (memProbe) {
            // M24 probe: 結線が落ち着いた 1.2s 後に駆動→印字→終了
            dispatch_after(dispatch_time(0uL, 1_200_000_000L), dispatch_get_main_queue()) {
                runMemProbeAndQuit()
            }
        } else {
            println("$TAG ready: メニュー常駐。履歴=⌥⌘V / 設定=⌘, / 終了はメニューから")
            fflush(null)
        }
    }

    // MARK: - 構築

    /**
     * バッテリー独立ステータスアイテム（正 BatteryCenter・P2-V V2）。**メニュー内の行ではなく
     * メニューバーに separate なアイテム**として出す（正と同じ形。先のメニュー内ライブ行は廃止）。
     * - variableLength・電池アイコン（% 焼込・C の BatteryIcon が正 1:1 移植）+ " 3:09" 形式 text
     * - クリックで**情報メニュー**（健康度/充電電力の 2 行のみ・操作項目なし・nil 行は hidden）
     * - 更新: 正と同型 IOPS 通知（B PowerNotifications）+ 5s フォールバック Timer（B 推奨）。
     *   changeKey ガードで同一状態の再描画を避ける（正 lastShownKey と同じ役割）
     */
    private fun configureBatteryStatusItem() {
        // 情報メニューの 2 行は直管理（MenuKit のライブ行でなく、正と同じ専用料。nil→hidden）
        val health = NSMenuItem(title = "", action = null, keyEquivalent = "")
        val power = NSMenuItem(title = "", action = null, keyEquivalent = "")
        health.hidden = true
        power.hidden = true
        val infoMenu = NSMenu()
        infoMenu.addItem(health)
        infoMenu.addItem(power)
        batteryInfoHealth = health
        batteryInfoPower = power
        batteryStatusItem = batteryHost.install(
            title = "",
            symbolName = null,
            accessibilityDescription = "バッテリー",
            menu = infoMenu,
        )
        refreshBatteryStatus()
        // 正の通知駆動（K/N でも同型が効く実測・B）+ フォールバックポーリング。
        // D-6（R3）: 間隔は散在リテラルではなく core 既定値（正 AppSettings の 1s と同値）。
        // ※ 正のフォールバックは 1s（B の「5s 推奨」は実測根拠なしの誤記と訂正済・E-3）
        val notified = battery.startPowerNotifications { refreshBatteryStatus() }
        val sel = installTargetAction(this, "konpeBatteryFallback:") { refreshBatteryStatus() }
        batteryFallbackTimer = NSTimer.scheduledTimerWithTimeInterval(
            AppSettings.DEFAULT_BATTERY_POLL_INTERVAL, this, sel, null, true,
        )
        println("$TAG battery status item installed・notify=${if (notified) "IOPS" else "poll-only"} fallback=${AppSettings.DEFAULT_BATTERY_POLL_INTERVAL}s")
    }

    /** バッテリー表示の再評価（正 refresh の対応口・changeKey で無変化時なにもしない）。 */
    private fun refreshBatteryStatus() {
        val item = batteryStatusItem ?: return
        val state = battery.currentMenuState(settingsEnabled = settings.batteryMenuBarEnabled)
        if (!state.visible) {
            item.visible = false
            batteryLastKey = null
            return
        }
        val key = state.changeKey
        if (key == batteryLastKey) return
        batteryLastKey = key
        item.visible = true
        val button = batteryHost.button ?: return
        button.image = BatteryIcon.icon(state.percent, state.isCharging)
        val text = state.buttonText
        button.imagePosition = if (text.isEmpty()) NSImageOnly else NSImageLeft
        button.title = if (text.isEmpty()) "" else " $text" // 先頭空白は結線側の演出（正と同じ）
        batteryInfoHealth?.title = state.healthLine ?: ""
        batteryInfoHealth?.hidden = state.healthLine == null
        batteryInfoPower?.title = state.chargePowerLine ?: ""
        batteryInfoPower?.hidden = state.chargePowerLine == null
    }

    /** メニュー宣言（C の MenuKit に流すだけ。部品の作り込みは ui/components）。
     *  P2-V 見た目一致: ラベル・並び・キー表示方針を Swift AppDelegate と一致させた。
     *  タイル項目は **keyEquivalent 表示なし**（正「実効キー表示をやめた」AppDelegate:201・
     *  実発火はグローバルホットキー）。アイコン（間取りミニ図）は C の TileIcons+KVC 着地後に
     *  司会が別コミットで結線（宣言口 image を待つ）。 */
    private fun buildMenuAndStatusItem() {
        val optCmd = NSEventModifierFlagOption or NSEventModifierFlagCommand
        // 開く直前の組み替え（正 menuNeedsUpdate→presentation.refresh 相当）で同じ宣言を
        // 使い回すため、ノード生成はローカル関数にまとめてある
        fun menuNodes(): List<MenuNode> = buildList<MenuNode> {
            // タイル（Swift と同じ構成: 1/3・2/3 系は既定キー無しで行き着けるよう最上位、
            // 残り 7 個は「その他…」submenu=D-15・親にアイコンなし）。間取りミニ図は
            // C の TileIcons（正 tileIcon の 1:1 移植・KVC visible 焼込みは MenuKit 側）
            add(MenuEntry("左 1/3", "menu.tile.leftThird", { applyTileFromMenu(Tile.LEFT_THIRD) },
                image = TileIcons.tileIcon(Tile.LEFT_THIRD)))
            add(MenuEntry("中央 1/3", "menu.tile.centerThird", { applyTileFromMenu(Tile.CENTER_THIRD) },
                image = TileIcons.tileIcon(Tile.CENTER_THIRD)))
            add(MenuEntry("右 1/3", "menu.tile.rightThird", { applyTileFromMenu(Tile.RIGHT_THIRD) },
                image = TileIcons.tileIcon(Tile.RIGHT_THIRD)))
            add(MenuEntry("左 2/3", "menu.tile.leftTwoThirds", { applyTileFromMenu(Tile.LEFT_TWO_THIRDS) },
                image = TileIcons.tileIcon(Tile.LEFT_TWO_THIRDS)))
            add(MenuEntry("右 2/3", "menu.tile.rightTwoThirds", { applyTileFromMenu(Tile.RIGHT_TWO_THIRDS) },
                image = TileIcons.tileIcon(Tile.RIGHT_TWO_THIRDS)))
            add(
                MenuSubmenu(
                    title = "その他…",
                    items = listOf(
                        MenuEntry("左半分", "menu.tile.left", { applyTileFromMenu(Tile.LEFT_HALF) },
                            image = TileIcons.tileIcon(Tile.LEFT_HALF)),
                        MenuEntry("右半分", "menu.tile.right", { applyTileFromMenu(Tile.RIGHT_HALF) },
                            image = TileIcons.tileIcon(Tile.RIGHT_HALF)),
                        MenuEntry("最大化", "menu.tile.max", { applyTileFromMenu(Tile.MAXIMIZED) },
                            image = TileIcons.tileIcon(Tile.MAXIMIZED)),
                        MenuEntry("左上 1/4", "menu.tile.topLeft", { applyTileFromMenu(Tile.TOP_LEFT) },
                            image = TileIcons.tileIcon(Tile.TOP_LEFT)),
                        MenuEntry("右上 1/4", "menu.tile.topRight", { applyTileFromMenu(Tile.TOP_RIGHT) },
                            image = TileIcons.tileIcon(Tile.TOP_RIGHT)),
                        MenuEntry("左下 1/4", "menu.tile.bottomLeft", { applyTileFromMenu(Tile.BOTTOM_LEFT) },
                            image = TileIcons.tileIcon(Tile.BOTTOM_LEFT)),
                        MenuEntry("右下 1/4", "menu.tile.bottomRight", { applyTileFromMenu(Tile.BOTTOM_RIGHT) },
                            image = TileIcons.tileIcon(Tile.BOTTOM_RIGHT)),
                    ),
                ),
            )
            add(MenuDivider)
            // 正「履歴を表示… ⌥⌘V」（ローカル表示。実運用は Carbon グローバルと同値）
            add(
                MenuEntry("履歴を表示…", "history", { historyPanel.toggle() },
                    keyEquivalent = "v", keyEquivalentModifierMask = optCmd),
            )
            // 正は ⚙ が OS 自動注入。K/N では SF gearshape を明示（表示は C の KVC visible 待ち）。
            // D-9（R3・C）: 正 SettingsWindow は show() のみ（開き済みは前面化するだけで閉じない）。
            // メニューは show()、グローバル開閉ホットキー（:639 付近）は toggle のまま
            add(
                MenuEntry("設定…", "settings", { settingsWindow.show() },
                    keyEquivalent = ",", symbolName = "gearshape"),
            )
            // 貼付権限の状態行（正 pastePermissionItem・menuNeedsUpdate で毎回更新=MenuLiveEntry）。
            // クリックは正 openPastePermissionSettings と同一口（許可済なら内部で no-op）
            add(
                MenuLiveEntry("pastePermission",
                    onClick = { BindAccessibility.openPastePermissionSettings() }
                ) { BindAccessibility.pastePermissionMenuTitle() },
            )
            add(MenuEntry("アップデートを確認…", "update.check") { runManualUpdateCheck() })
            // プレゼンツール… submenu（正: 開く直前に実態で組み替え=上の onMenuNeedsUpdate フック）
            add(MenuSubmenu(title = "プレゼンツール…", items = presentationMenuNodes()))
            add(MenuDivider)
            add(
                MenuEntry("終了", "quit", { quit() },
                    keyEquivalent = "q"),
            )
        }
        // プレゼンツール項目はメニューを開く直前に実態へ組み替える（onMenuNeedsUpdate は
        // MenuKit のライブ行再評価「後」に走る・P2-V 司会結線）
        menuNodesSource = { menuNodes() } // --mem-probe 用捕縛（local fun を静的再構築試験に渡す口）
        // M24-b rebuild ゲート: プレゼン署名が変わったときだけ rebuild する（開くたび全項目
        // 作り直しは AppKit が捨て項目を内部保持して ~30KB/回 高水位になる・M24 元凶②）。
        // ライブ行（貼付権限など）は MenuKit の menuNeedsUpdate でゲートより先に再評価されるため、
        // ゲートとは無関係に毎回更新される。menuNodes() の可変要素増＝menuSignature() 更新（契約）。
        val menuGate = MenuRebuildGate(
            signature = { menuSignature() },
            rebuild = { menuController.rebuild(menuNodes()) },
        )
        menuController.onMenuNeedsUpdate = { menuGate.tick() }
        menuGate.tick() // 起動時初回構築（署名のシードを兼ねる）
        statusItem = statusHost.install(
            // 正: wrench.and.screwdriver template の画像のみ（squareLength・title なし）。
            // StatusItemHost は variableLength のため title="" で画像のみに寄せる
            title = "",
            symbolName = "wrench.and.screwdriver",
            accessibilityDescription = "KonpeTools",
            menu = menuController.menu,
        )
        println("$TAG status item installed・menuItems=${menuController.menu.numberOfItems}")
        installEditMenu() // LSUIElement の ⌘C/⌘V 穴埋め（正 installEditMenu 対応・設定窓のテキスト欄対策）
    }

    /** グローバルホットキー（履歴トグル）。設定の Carbon 生値、未設定ならシェル既定 ⌥⌘V。 */
    private fun registerGlobalShortcut() {
        val keyCode = settings.shortcutKeyCode ?: SettingsModule.DEFAULT_SHORTCUT_KEY_CODE.toUInt()
        val modifiers = settings.shortcutModifiers
            ?: (SettingsModule.CARBON_OPTION_KEY or SettingsModule.CARBON_COMMAND_KEY)
        val display = settings.shortcutDisplay ?: SettingsModule.DEFAULT_SHORTCUT_DISPLAY
        when (val r = BindHotKeys.register("paste-history", keyCode, modifiers) { historyPanel.toggle() }) {
            is HotKeyRegisterResult.Registered -> println("$TAG hotkey REGISTERED $display（一元管理 registeredCount=${BindHotKeys.registeredCount}）")
            is HotKeyRegisterResult.Failed -> {
                // 衝突等: 履歴トグル無しでも常駐は継続（メニューからは開ける）。FAIL 行で検査可能に
                println("$TAG FAIL: hotkey 登録失敗 $display status=${r.status}（${r.reason}）")
            }
        }
    }

    /**
     * タイル既定キー（⌘←/⌘→/⌘↑・4 隅）を一元管理に登録（B TilingModule・Swift と同じ既定）。
     * 書き込みはアクセシビリティ許可が要る（無い環境では applyTile 内 note で静かな no-op）。
     * 既存のアプリ（Swift KonpeTools や他タイルmanager）とキー衝突しうるので失敗も FAIL 行で可視化。
     */
    private fun registerTilingShortcuts() {
        // 既定キーは TilingModule.defaultShortcuts()（単一データ源）を司会が一周登録する。
        // applyTile 直後に syncDragTimer() を叩くため、モジュール内登録（registerShortcuts）で
        // なくここで BindHotKeys に張る（ホットキー起因のタイルでもドラッグ復帰が即監視に入る）。
        val results = tiling.defaultShortcuts().map { sc ->
            BindHotKeys.register(sc.id, sc.keyCode, sc.modifiers) {
                tiling.applyTile(sc.tile)
                syncDragTimer()
            }
        }
        val failed = results.filterIsInstance<HotKeyRegisterResult.Failed>()
        println("$TAG tiling hotkeys registered=${results.size - failed.size}/${results.size}（一元管理 registeredCount=${BindHotKeys.registeredCount}）")
        failed.forEach { println("$TAG FAIL: tiling hotkey 登録失敗 id=${it.id} status=${it.status}（${it.reason}）") }
    }

    /**
     * メニュー「アップデートを確認…」（正 `Updater.checkFromMenu`）。NSAlert の装配は司会、
     * 文案と結果構造化は B の UpdateModule.manualCheck/AlertCopy（一字 golden）。
     * 「今アップデート」は **dryRun 既定**（本番適用は Swift Updater 続投の設計決定・21ed1fd）で、
     * demo では適用スクリプトの計画表示にとどまる。appName は demo 名（本番装い回避・報告正直）。
     */
    private fun runManualUpdateCheck() {
        // D-4（R3・B）: 同期 manualCheck は診断/selftest 専用へ。メニュー経路は
        // **バックグラウンド fetch → メイン復帰 callback**（funnel と同一の GCD 型）。
        // onResult はメインで届くので NSAlert はそのまま出せる。実行中の再トリガーは
        // 正 `guard !isBusy` と同一の「無視」（callback なし・二重ダイアログなし）
        update.manualCheckAsync(appName = "KonpeTools") { r ->
            when (r) {
                is UpdateModule.ManualCheckResult.Busy -> Unit // 正 guard !isBusy: 何も出さない
                is UpdateModule.ManualCheckResult.Notice -> showNoticeAlert(r.messageText)
                is UpdateModule.ManualCheckResult.ConfirmUpdate ->
                    if (
                        runAlertFirstChoice(
                            r.messageText, r.informativeText,
                            AlertCopy.BUTTON_UPDATE_NOW, AlertCopy.BUTTON_LATER,
                        )
                    ) {
                        // demo: 自 bundle への dryRun（本番名は BindUpdate が常時拒否）。適用結果は
                        // 正と同じ分岐で Failed/Rejected は「アップデートに失敗…」文面。
                        // busy は callback 開期中マーク→applyUpdate の handoff gate で握り継ぎ（正 U-2 と同区間）
                        val selfPath = NSBundle.mainBundle.bundlePath ?: ""
                        when (val a = update.applyUpdate(r.target, selfPath)) {
                            is UpdateModule.ApplyResult.Failed ->
                                showNoticeAlert(AlertCopy.applyFailed(a.reason))
                            is UpdateModule.ApplyResult.Rejected ->
                                showNoticeAlert(AlertCopy.applyFailed(a.reasons.joinToString("\n")))
                            else -> println("$TAG update apply(dryRun): $a")
                        }
                        fflush(null)
                    } else {
                        update.markDeclined(r.target.version) // 「あとで」= 同一プロセス中は再通知しない
                    }
            }
        }
    }

    /** 単一「OK」告知（正 NSAlert runModal の対応口・informative 付きは空なら書かない＝見かけ同一。重複調査 #2 集約）。 */
    private fun showNoticeAlert(message: String, informative: String = "") {
        val alert = NSAlert()
        alert.messageText = message
        if (informative.isNotEmpty()) alert.informativeText = informative
        alert.addButtonWithTitle(AlertCopy.BUTTON_OK)
        alert.runModal()
    }

    /**
     * 二択 NSAlert。**第一ボタン選択で true**（ボタン順は第一→第二で `NSAlertFirstButtonReturn`
     * 判定＝旧自前装配と同一。重複調査 #2 集約・文案一字不変）。
     */
    private fun runAlertFirstChoice(
        message: String,
        informative: String,
        first: String,
        second: String,
    ): Boolean {
        val alert = NSAlert()
        alert.messageText = message
        if (informative.isNotEmpty()) alert.informativeText = informative
        alert.addButtonWithTitle(first)
        alert.addButtonWithTitle(second)
        return alert.runModal() == NSAlertFirstButtonReturn
    }

    /**
     * 「編集」メインメニュー（正 AppDelegate.installEditMenu）。LSUIElement は放置だと
     * テキストフィールドで **⌘C/⌘V が効かない**（実機指摘 2026-12-22）ため、設定窓フォーカス中に
     * 出る最小の編集メニューを張る。target=nil = レスポンダチェーンでテキスト側が受ける。
     */
    private fun installEditMenu() {
        val mainMenu = NSMenu()
        val editItem = NSMenuItem(title = "編集", action = null, keyEquivalent = "")
        val edit = NSMenu(title = "編集")
        // undo:/redo: は NSResponder に公開定数が無い（正と同じ Selector 文字列）
        val items = listOf(
            Triple("取り消す", "undo:", "z"),
            Triple("やり直す", "redo:", "Z"),
            Triple("カット", "cut:", "x"),
            Triple("コピー", "copy:", "c"),
            Triple("ペースト", "paste:", "v"),
            Triple("すべて選択", "selectAll:", "a"),
        )
        for ((title, selName, key) in items) {
            // K/N 生成名の揺れ（addItemWithTitle）を避け、MenuKit と同じコンストラクタ経由で積む
            edit.addItem(NSMenuItem(title = title, action = sel_registerName(selName), keyEquivalent = key))
        }
        editItem.submenu = edit
        mainMenu.addItem(editItem)
        NSApplication.sharedApplication.mainMenu = mainMenu
    }

    /** プレゼンツール submenu のノード生成（A の素データ→MenuKit 写像・正 refresh と同じ位置で再取得）。 */
    private fun presentationMenuNodes(): List<MenuNode> =
        presentation.menuItems().map { spec ->
            when (spec) {
                is PresentationMenuSpec.Item -> MenuEntry(spec.title, spec.id) { spec.action() }
                PresentationMenuSpec.Separator -> MenuDivider
            }
        }

    /**
     * `menuNodes()` の構造的可変部=プレゼンのみを映す署名（M24-b・rebuild ゲート用）。
     * プレゼンの構造は `runtime.isRunning / funnelURL / resumeAvailable` の 3 状態が
     * spec の **id 集合と title** としてのみ表面化する（`menuItems()` 実読で確認済）。
     * **menuNodes() に可変要素を増やしたら必ずここも更新すること** — 取り逃すとゲートが
     * 変更を無視し続ける。迷ったら「含める」方向（過検出=余剰 rebuild のコストで正しさは
     * 保たれるが、過検出漏れは表示の劣化になる）。
     */
    private fun menuSignature(): String = presentation.menuItems().joinToString(";") { spec ->
        when (spec) {
            is PresentationMenuSpec.Item -> "${spec.id}|${spec.title}"
            PresentationMenuSpec.Separator -> "-"
        }
    }

    /**
     * 起動時の funnel 死亡証跡チェック（正 checkFunnelLeak）。開いたまま終了した痕跡があれば
     * 「reset する / あとで」NSAlert — reset は**閉じ確認が取れたときだけ**証跡を消す（A の口）。
     */
    private fun checkPresentationFunnelLeak() {
        val leak = presentation.funnelLeakNotice() ?: return
        if (runAlertFirstChoice(leak.messageText, leak.informativeText, "reset する", "あとで")) {
            leak.reset()
        }
    }

    /** アプリ終了（終了メニュー/⌘Qterminate: 経路）。正 applicationWillTerminate と同じ shutdown。 */
    override fun applicationWillTerminate(notification: NSNotification) {
        update.cancelPendingChecks() // K23-1: 取り越し中の更新チェック coroutine を破棄（scope 収束）
        presentation.shutdown() // 稼働中なら 保存→停止→funnel 閉じ確認（有界・A の契約）
    }

    /** メニューからのタイル適用（Swift makeTileItem→applyTile と同じ。「その他…」経由の実行口）。 */
    private fun applyTileFromMenu(tile: Tile) {
        val rep = tiling.applyTile(tile)
        syncDragTimer() // アームされていればドラッグ復帰 Timer を張る（B §E の sync 形）
        println("$TAG menu tile ${tile} -> target=${rep.target} landed=${rep.landed} write=${rep.write} note=${rep.note}")
        fflush(null)
    }

    /**
     * ドラッグ復帰 Timer の張り/剥がし（B R4 報告 §E の sync 形・正 Swift の
     * 「記録がある間だけ RunLoop .common に 0.1s」構造）。Timer 生成は呼び出し側責務で、
     * モジュールは [TilingModule.dragWatchTick] の純状態機械のみ。set 系イベント（サイズ即
     * 復帰/フル復元）は tick 内で AX 実行済み、ここでは終了系のときだけ張り直し判定して
     * 不要 Timer を常駐させない。
     */
    private fun syncDragTimer() {
        if (tiling.isDragWatchArmed() && dragTimer == null) {
            val t = NSTimer.timerWithTimeInterval(TilingModule.DRAG_WATCH_TICK_SEC, repeats = true, block = { _ ->
                val ev = tiling.dragWatchTick()
                when (ev) { // 終了系イベントで張り直し＝不要なら剥がす（毎ティック正常系はログ無し）
                    is TilingModule.DragWatchEvent.TargetReleased,
                    is TilingModule.DragWatchEvent.RestoreComplete,
                    is TilingModule.DragWatchEvent.FullRestore,
                    is TilingModule.DragWatchEvent.OutOfScope,
                    is TilingModule.DragWatchEvent.StoppedBySetting -> {
                        println("$TAG drag-watch end: $ev")
                        fflush(null)
                        syncDragTimer()
                    }
                    else -> Unit
                }
            })
            // .common mode = Swift RunLoop.main.add(.common) と同 mode（マウストラッキング中も飛ぶ・
            // K/N 実測効くことを B がプローブ確認）。登録は共有ヘルパ（重複調査 #3）
            addCommonModeTimer(t)
            dragTimer = t
        } else if (!tiling.isDragWatchArmed() && dragTimer != null) {
            dragTimer?.invalidate()
            dragTimer = null
        }
    }

    /**
     * 更新チェックの Timer 結線（B UpdateModule・Swift と同じ周期: 起動 10s → 以後 1 日）。
     * 開発ビルド（版数 "development"）は checkOnce の現行版数 guard で**fetch 前に no-op**
     （デモで GitHub を叩かない）。auto=true の失敗は静か（Swift と同じ）。
     * 適用（NSAlert 等 UI）は当面 Swift Updater 続投のため未結線・B の R4 枠。
     */
    private fun startUpdateChecks() {
        // selector は名前同一でよいため handler 内からも sel_registerName で引く
        // （installTargetAction は名前キーのハンドラ表に再登録するだけ・冪等）
        val name = "konpeUpdateCheck:"
        installTargetAction(this, name) { _ ->
            // D-4（R3・B）: 同期 checkOnce を呼ばない（curl max-time 30s でメインが固まる
            // 経路を無くす）。背景 fetch/decide → メイン復帰 callback。auto の失敗は無言は
            // 正と同じ（同期版 checkOnce は selftest/診断専用として UpdateModule に残置）
            update.autoCheckAsync { r ->
                when (r) {
                    is UpdateModule.CheckResult.Failed -> Unit // dev 版数/通信失敗 — auto は無言
                    else -> println("$TAG update check: $r")
                }
                fflush(null)
            }
            if (updateDailyTimer == null) {
                // S2（回帰レビュー 2026-12-27）: 正 Updater.swift:31-38 は first/daily とも
                // `.common` 登録（メニュー開閉中・モーダル開期中も発火）。scheduledTimer は
                // default mode なので ClipboardModule（D-1）と同じ明示登録形 = 共有ヘルパ（重複調査 #3）
                updateDailyTimer = scheduleRepeatingCommonTimer(
                    UpdateModule.CHECK_INTERVAL_SEC.toDouble(), this, name,
                )
            }
        }
        updateFirstTimer = scheduleRepeatingCommonTimer(
            UpdateModule.STARTUP_DELAY_SEC.toDouble(), this, name, repeats = false,
        )
        println("$TAG update checks scheduled（10s 後初回・以後 1 日。dev 版数は fetch 前に no-op）")
    }

    // MARK: - --mem-probe（M24 一時的局所化 probe・実履歴は触らない・終了自動）

    /**
     * インタラクション経路をプロセス内で駆動し、経路ごとに **GC.collect 前後**の resident を
     * 取って per-回 増分を印字する（`memprobe <phase>: before→after (Δ/回=KB)`）。
     * GC 後 Δ≈0 → その経路は GC 回収可のごみ（高水位のみ）。GC 後も残る → **retention 源**
     * で確定、当該経路の保持構造（クロージャ/表）を深掘りする。
     * メニュー駆動は本番 menuNeedsUpdate と同一経路（`onMenuNeedsUpdate` フック）、
     * 記録は /tmp/konpe-mem-probe の使い捨て store、battery は読み取りのみ、窓は refresh のみ。
     */
    @OptIn(kotlin.native.runtime.NativeRuntimeApi::class)
    private fun runMemProbeAndQuit() {
        fun residentMB(): Double = memScoped {
            val info = alloc<platform.osx.proc_taskinfo>()
            val rc = platform.osx.proc_pidinfo(
                platform.posix.getpid(), platform.osx.PROC_PIDTASKINFO, 0uL,
                info.ptr, sizeOf<platform.osx.proc_taskinfo>().toInt(),
            )
            if (rc <= 0) -1.0 else info.pti_resident_size.toDouble() / 1048576.0
        }
        /** phys_footprint（footprint -p と同じ口径。malloc の自由済み未返却ページを除外できる）。
         *  task_vm_info の field 名は klib 実測に従う（無ければ resident のみで判定）。 */
        fun footprintMB(): Double = memScoped {
            val info = alloc<platform.darwin.task_vm_info_data_t>()
            val count = alloc<platform.darwin.mach_msg_type_number_tVar>()
            // TASK_VM_INFO_COUNT マクロは klib に生成されないため natural(4B) 数で等価計算
            count.value = (sizeOf<platform.darwin.task_vm_info_data_t>() / 4).toUInt()
            val kr = platform.darwin.task_info(
                platform.darwin.mach_task_self_, platform.darwin.TASK_VM_INFO.toUInt(),
                info.ptr.reinterpret(), count.ptr,
            )
            if (kr != 0) -1.0 else info.phys_footprint.toDouble() / 1048576.0
        }
        /** Kotlin ヒープ使用量 API は 2.4.21 に不在（実測）。fp/rss 分離で代替判定する。 */
        kotlin.native.runtime.GC.collect()
        var prev = footprintMB()
        fun mark(label: String, times: Int) {
            kotlin.native.runtime.GC.collect()
            val now = footprintMB()
            val kbPer = ((now - prev) * 1024.0 / times).toLong()
            println("$TAG memprobe $label: fp ${prev.toLong()}MB -> ${now.toLong()}MB / rss ${residentMB().toLong()}MB (GC後 Δ/回=${kbPer}KB)")
            prev = now
        }

        // A) メニュー開閉相当: 本番 menuNeedsUpdate と同一の rebuild 経路。
        //    **1 回ごとに Autoreleasepool で囲む**（本番は 1 runloop 反復=1 回でプールが空く。
        //    囲まない probe はプール溜め込みで線形増になる実測アリ=アーティファクト）
        //    3 バッチの Δ が線形 → **retention（無界リーク）**、収束 → ヒープ高水位（ページ返却問題）
        fun rebuildOnce() = kotlinx.cinterop.autoreleasepool { menuController.onMenuNeedsUpdate?.invoke() }
        repeat(5) { rebuildOnce() } // 暖機
        mark("warmup", 1)

        // A0) NSMenuItem 寿命の局所化: action 無し item を作って add→removeAll（AppKit/K-N 間
        //     item の alloc/free が返っているか。これが線形なら rebuild 全経路は読む必要が無い）
        val scratch = NSMenu()
        repeat(300) {
            kotlinx.cinterop.autoreleasepool {
                repeat(14) { i -> scratch.addItem(NSMenuItem(title = "t$i", action = null, keyEquivalent = "")) }
                scratch.removeAllItems()
            }
        }
        mark("nsMenuPlain×300", 300)

        // A1) target-action 機構の局所化: item 無し・installTargetAction の再登録 churn のみ
        //     （handler 表の同一名差し替えと class_addMethod スキップが本当に有界か）
        repeat(300) {
            kotlinx.cinterop.autoreleasepool {
                for (i in 1..14) installTargetAction(this@ShellApplication, "konpeProbe$i:") { }
            }
        }
        mark("installAction×300", 300)

        // A0b) representedObject 添付の局所化: Kotlin String を `id` プロパティに強参照で貼る
        //     （K/N の逆ブリッジ被覆が item 解放後も table に残る疑いの確認）
        repeat(300) {
            kotlinx.cinterop.autoreleasepool {
                repeat(14) { i ->
                    val mi = NSMenuItem(title = "t$i", action = null, keyEquivalent = "")
                    mi.representedObject = "id$i"
                    scratch.addItem(mi)
                }
                scratch.removeAllItems()
            }
        }
        mark("representedObject×300", 300)

        // A0c) submenu 付けの局所化: NSMenu(title:) 新造→submenu 添付→removeAll の churn
        //     （本番 rebuild は submenu NSMenu を毎回新造する・MenuKit:234）
        repeat(300) {
            kotlinx.cinterop.autoreleasepool {
                val parentItem = NSMenuItem(title = "s", action = null, keyEquivalent = "")
                val sub = NSMenu(title = "s")
                repeat(8) { j -> sub.addItem(NSMenuItem(title = "q$j", action = null, keyEquivalent = "")) }
                parentItem.submenu = sub
                scratch.addItem(parentItem)
                scratch.removeAllItems()
            }
        }
        mark("submenuChurn×300", 300)

        // A0d) tileIcon churn: 本番 rebuild は 12 個の lazy drawingHandler NSImage を毎回新造する
        //     （TileIcons.tileIcon → +imageWithSize:drawingHandler:。ブロック付き NSImage の
        //     生成→item 添付→removeAll で fp が上がるか＝元凶の本体確認）
        val tileVals = app.konpeto.konpetools.core.api.Tile.entries
        repeat(300) {
            kotlinx.cinterop.autoreleasepool {
                for (t in tileVals) {
                    val mi = NSMenuItem(title = "tile", action = null, keyEquivalent = "")
                    mi.image = app.konpeto.konpetools.ui.components.TileIcons.tileIcon(t)
                    scratch.addItem(mi)
                }
                scratch.removeAllItems()
            }
        }
        mark("tileIconChurn×300", 300)

        // A2) 本番 menuNeedsUpdate と同一の rebuild 経路（A0/A1 が清白なら MenuKit/宣言側の残部件）
        repeat(300) { rebuildOnce() }
        mark("menuHookGated batch1×300（ゲート後 Δ≈0 が目標）", 300)
        repeat(300) { rebuildOnce() }
        mark("menuHookGated batch2×300", 300)
        repeat(300) { rebuildOnce() }
        mark("menuHookGated batch3×300", 300)

        // F) leaks 窓: churn 直後・GC 済みの定常状態で 45s 寝る。この間に司会が
        //    `leaks <pid>` を実行し、retained クラスと本数を直接読む（B/C/D のAttribution
        //    ノイズを跨がず、menuRebuild の保持本体を名指しする決定的一手）
        kotlin.native.runtime.GC.collect()
        println("$TAG memprobe LEAK-WINDOW pid=${platform.posix.getpid()}（25s・CF 修正後の leaks 再検査）")
        fflush(null)
        platform.posix.sleep(25u)
        mark("post-leak-window", 1)

        // A3) 宣言側 vs MenuKit 側の切り分け: menuNodes() を呼ばず、**同一リストを 300 回
        //     rebuild だけ**する。Δ≈0 → menuNodes() 構築（宣言・クロージャ・画像）側が元凶、
        //     Δ≈フルと同量 → MenuKit.rebuild の AppKit 接触面（removeAll/add/trampoline）側。
        val staticNodes = menuNodesSource?.invoke() ?: emptyList()
        repeat(300) { kotlinx.cinterop.autoreleasepool { menuController.rebuild(staticNodes) } }
        mark("rebuildStaticNodes×300", 300)

        // B) コピー記録相当: add ごとに history.json 全再エンコード+保存（正と同動作）
        val probeStore = HistoryStore(directory = "/tmp/konpe-mem-probe")
        probeStore.load()
        val junk = "x".repeat(300)
        repeat(200) { kotlinx.cinterop.autoreleasepool { probeStore.add("$junk-p$it") } }
        mark("record+save×200", 200)

        // C) 履歴窓 refresh（開いていなくても再結線される窓側更新経路）
        repeat(200) { kotlinx.cinterop.autoreleasepool { historyPanel.refresh() } }
        mark("historyRefresh×200", 200)

        // D) battery 表示更新（1s フォールバックと同経路）
        repeat(200) { kotlinx.cinterop.autoreleasepool { refreshBatteryStatus() } }
        mark("batteryRefresh×200", 200)

        // H) AX 経路 churn（タイル/ドラッグの高频面）: focusedWindowHandle+frame を自进程で
        //    回す。Δ が KB 台なら Create/Copy ルール参照が漏れている（= platform klib の
        //    注釈が効いていない）ので手動解放が必要。Δ≈0 なら自動管理が効いていて不要
        //    （安易な CFRelease は over-release クラッシュなので、この実測が判定ゲート）。
        val ownPid = platform.posix.getpid().toInt()
        // 対象は TextEdit（窓を持つ確定対象・`open -g -e` で用意）→ 無ければ frontmost → 自进程。
        // 注意: demo bundle は TCC アクシビリティ未許可のためヒット 0 になりうる（成功 path の
        // 実測は権限を持つ本番 bundle で行う・TCC は bundle ID+署名 紐付）。
        val textEdit = platform.AppKit.NSRunningApplication
            .runningApplicationsWithBundleIdentifier("com.apple.TextEdit")
            .filterIsInstance<platform.AppKit.NSRunningApplication>().firstOrNull()
        val axPid = textEdit?.processIdentifier?.toInt()
            ?: platform.AppKit.NSWorkspace.sharedWorkspace.frontmostApplication?.processIdentifier?.toInt()
            ?: ownPid
        var hits = 0
        repeat(50) { BindAccessibility.focusedWindowHandle(axPid)?.frame()?.let { hits++ } }
        println("$TAG memprobe axPid=$axPid 窓取得ヒット=$hits/50（0 なら権限/対象エラー・判定不可）")
        mark("axFocused+frame warmup×50", 1)
        repeat(400) { kotlinx.cinterop.autoreleasepool { BindAccessibility.focusedWindowHandle(axPid)?.frame() } }
        mark("axFocused+frame×400", 400)

        // E) idle: GC 後に 3s 置いて fp が下がるか（K/N のページ返却の実挙動確認）
        kotlin.native.runtime.GC.collect()
        platform.posix.sleep(3u)
        mark("idle3s(after GC)", 1)

        // G) 段階 idle: GC を 1s ごとに繰り返して fp を毎秒追う。「GC.collect() 直後は高いが
        //     数秒で大幅に下がる」なら **ObjC 解放の遅延実行（cleaner 後追い）**が確定し、
        //     churn 中の mark は全部見かけ上盛れる（= mark 直後測定のアーティファクト）。
        println("$TAG memprobe idle-track start fp=${footprintMB().toLong()}MB")
        repeat(12) { i ->
            kotlinx.cinterop.autoreleasepool { }
            kotlin.native.runtime.GC.collect()
            platform.posix.usleep(1_000_000u)
            println("$TAG memprobe idle-track t+${i + 1}s fp=${footprintMB().toLong()}MB")
        }
        fflush(null)

        fflush(null)
        quit()
    }

    // MARK: - --clip-selftest（記録ループの自走検査・本番 history.json は触らない）

    /**
     * 同じプロセス（= 同じペーストボードセッション）で
     * 「書き込み → ポーリング記録 → 書き戻し（self 目印）→ 再記録されない」までを検証する。
     * 開発シェルから叩く `pbcopy` は別セッションのペーストボードに当たるため、
     * 記録ループ自体の検査はプロセス内完結が確実（GUI 実機 E2E はユーザー確認項目のまま残す）。
     */
    private fun runClipSelfTestAndQuit() {
        // 実行ごとに一意マーカー（/tmp store の残数据での偽 PASS を防ぐ）
        val marker = "kotlin-clip-selftest-${platform.posix.time(null)}"
        val results = mutableListOf<Pair<String, Boolean>>()
        fun check(label: String, ok: Boolean, detail: String = "") {
            results += label to ok
            println("$TAG selfcheck $label ok=$ok${if (detail.isNotEmpty()) " ($detail)" else ""}")
        }
        // 1) 目印なしの素の書き込み → タイマーポーリング（0.5s）で記録されるはず
        val pb = NSPasteboard.generalPasteboard
        val cc0 = pb.changeCount
        pb.clearContents()
        pb.writeObjects(listOf(marker))
        val cc1 = pb.changeCount
        val direct = pb.stringForType(PASTEBOARD_PLAIN_TEXT_UTI)
        println("$TAG clipdiag cc:$cc0->$cc1 direct=$direct record=${MacPasteboardBridge.stringForRecord()} bridgeCc=${MacPasteboardBridge.changeCount}")
        clipboard.pollOnce() // 周期を待てない場合の保険（timer 周りと二重でも add は冪等）
        val timerFired = clipboard.rowSource.rowCount()
        val recorded = clipboard.store.items.any { it.text == marker }
        check("clipRecorded", recorded, "rows=$timerFired")
        // 2) 書き戻し（self 目印付き）→ 直後のポーリングで**再記録されない**こと（ループ防止）
        val before = clipboard.rowSource.rowCount()
        clipboard.returnToPasteboard(marker)
        clipboard.pollOnce()
        check("clipNoSelfLoop", clipboard.rowSource.rowCount() == before, "before=$before")
        val failed = results.count { !it.second }
        println(if (failed == 0) "$TAG clip-selftest: PASS (${results.size} 項目)" else "$TAG clip-selftest: FAIL failed=$failed")
        fflush(null)
        quit()
    }

    /** 終了 1 経路: 記録停止・ホットキー全解除 → terminate（メニュー項目と同一経路）。 */
    private fun quit() {
        clipboard.stop()
        BindHotKeys.unregisterAll()
        NSApplication.sharedApplication.terminate(null)
    }

    /** 自己検査ログ用: 保存先ファイルの表示（Swift 版と同じ history.json を共有していることの確認口）。 */
    private fun clipboardStoreFileNote(): String = clipboard.store.fileURL

    // MARK: - --gui-selftest（司会 HEADLESS 検証口）

    private fun runGuiSelfTestAndQuit() {
        val results = mutableListOf<Pair<String, Boolean>>()
        fun check(label: String, ok: Boolean, detail: String = "") {
            results += label to ok
            println("$TAG selfcheck $label ok=$ok${if (detail.isNotEmpty()) " ($detail)" else ""}")
        }
        check("launch", launchError == null, launchError ?: "")
        check("statusItem", statusItem != null)
        check("menuItems>=4", menuController.menu.numberOfItems >= 4, "n=${menuController.menu.numberOfItems}")
        // 履歴トグル 1 + タイル既定 7 = 8（Swift TilingShortcuts と同じ全数登録）
        check("hotkey", BindHotKeys.registeredCount == 8, BindHotKeys.statusSummary())
        // タイル: 計算一致 golden（読み取り/計算のみ・書き込みなし。B selftest の軽量版が
        // 内部で画面幾何を使うため、ここでは「モジュール生成済み＋キー全数登録」で担保し、
        // 計算 golden 本体は bind の tiling-module-selftest（HEADLESS 緑）に委ねる）
        check("tilingWired", tiling.id == "window-tiling", tiling.displayName)
        // ドラッグ復帰: 初期状態は「未アーム＝Timer なし」が正（張るのはタイル適用後だけ）
        check(
            "dragWatchIdle", dragTimer == null && !tiling.isDragWatchArmed(),
            "armed=false timer=null（タイル適用時のみ .common 0.1s を張る sync 形・設定=${settings.tilingDragRestoreEnabled}）",
        )
        // Updater: 結線のみ（dev 版数で checkOnce は fetch 前に no-op・Timer 手配済み）
        check(
            "updateWired", update.id == "self-update" && updateFirstTimer != null,
            "first=${updateFirstTimer != null} daily=${updateDailyTimer != null}（dev 版数=fetch 前 no-op）",
        )
        // 窓の開閉（accessory でも makeKeyAndOrderFront は効う — ui デモ実測の挙動）
        settingsWindow.toggle()
        val sv = settingsWindow.isVisible()
        settingsWindow.toggle()
        check("settingsOpenClose", sv && !settingsWindow.isVisible())
        // P3-S3 陷阱回帰: `NSUserDefaults(suiteName:)` は**自分の bundle ID を渡すと nil**
        // （本番 ID 起動で起動直 NPE した実測・2026-12-27）。実ストアに自己テストキー
        // 往復 — demo ID 稼働では suite 経路、本番稼働では standard 経路。どちらでも捕まえる
        val prefsProbe = PreferencesKeyValueStore()
        prefsProbe.setInteger(forKey = "selftest.prefsRoundTrip", value = 7L)
        val prefsOk = prefsProbe.integer(forKey = "selftest.prefsRoundTrip") == 7L
        prefsProbe.remove(forKey = "selftest.prefsRoundTrip")
        check(
            "prefsRoundTrip", prefsOk,
            "bundle=${platform.Foundation.NSBundle.mainBundle.bundleIdentifier}（nil store ならここで落ちる）",
        )
        // uimods selftest（MemoryKeyValueStore 基・実設定を汚さない）— 設定保存/clamp/
        // Carbon 換算/タイル上書き/P3-S1 金庫ピンまで一括。従来司会の手動口だったものを
        // gate に組み込み（ピンを発火させる口を持つ意味を持たせる）
        check("uimodsSelfTest", settingsModuleSelfTest())
        // 実機不良調査（2026-12-27）①録音退避: 結線の各段を実アプリの窓で sendAction 実経路
        // ごと検証する — SettingsModule 構築で backoff 登録済み → 録音ボタン発火 → 録音状態
        // → facade suspend（Carbon 全解除）→ cancel で resume（全数再登録）。
        check("backoffWired", KeyRecorder.backoff != null, "backoff=${KeyRecorder.backoff != null}")
        val recording = settingsWindow.selfTestRecorderClick()
        val suspended = recording && BindHotKeys.isSuspended()
        KeyRecorder.cancelActiveRecording()
        check(
            "recorderBackoff", suspended && !BindHotKeys.isSuspended() && BindHotKeys.registeredCount == 8,
            "recording=$recording suspended=$suspended after=${BindHotKeys.statusSummary()}",
        )
        // 実機不良調査②件数 Enter: sendAction（実 Enter 同形）で clamp 確定が欄へ戻るか +
        // 確定文言が状態行へ出るか（D-37・正超越の改善。期待 "2000|履歴の件数上限を 2000 件にしました"）
        val entered = settingsWindow.selfTestCountEnter()
        check(
            "countEnterClamp", entered == "2000|履歴の件数上限を 2000 件にしました",
            "結果=$entered（期待 2000|確定文言）",
        )
        check("clipboardRunning", clipboard.isRunning, "store=${clipboard.rowSource.rowCount()}件 file=${clipboardStoreFileNote()}")
        historyPanel.toggle()
        val hv = historyPanel.isVisible()
        historyPanel.toggle()
        check("historyOpenClose", hv && !historyPanel.isVisible())
        if (settings.batteryMenuBarEnabled) {
            val st = battery.currentMenuState()
            // AC 給電フル充電などで Swift 版も非表示になる状態は normal。
            // visible=true なら文言が入っていること、が整合性の検査（なし機/満充電は visible=false）
            check(
                "batteryConsistent", if (st.visible) st.buttonText.isNotEmpty() else true,
                "visible=${st.visible} via=${st.reading.via} percent=${st.percent ?: "-"}",
            )
            // P2-V V2: バッテリーは**独立 status item**（正 BatteryCenter）。装配済みで、
            // item.visible が状態と一致していること（バッテリー無し機は false が正常）
            check(
                "batteryStatusItem", batteryStatusItem != null && batteryStatusItem!!.visible == st.visible,
                "item=${batteryStatusItem != null} itemVisible=${batteryStatusItem?.visible} state=${st.visible}",
            )
            // プレゼンツール: 結線済み・selftest 中は停止状態（submenu は停止中の項目数）
            check(
                "presentationIdle", !presentation.isRunning && presentation.menuItems().isNotEmpty(),
                "running=${presentation.isRunning} submenu=${presentation.menuItems().size} 項目",
            )
            // F3/F5 回帰検査（使い捨てコントローラで機構のみ検証）:
            // ① submenu の menuNeedsUpdate では rebuild を発火しない（開いた submenu が壊れない）
            // ② main でも**発火する** — しかも AppKit と同じ状況、つまり「ObjC 側から
            //    作り直されたブリッジラッパ」で呼んだとき。external class は `===` が
            //    保証されないので、`==`（isEqual: 写像）でないとここで落ちる（F5 実機陷阱:
            //    === ガードだとプレゼンの稼働状態反映が黙って死んだ。2026-12-26）
            run {
                var fired = 0
                val probe = MenuController()
                probe.onMenuNeedsUpdate = { fired++ }
                probe.rebuild(
                    listOf(
                        MenuEntry("a", "probe.a") {},
                        MenuSubmenu("s", items = listOf(MenuEntry("b", "probe.b") {})),
                    ),
                )
                val sub = probe.menu.itemAtIndex(1)?.submenu
                probe.menuNeedsUpdate(sub ?: probe.menu)
                val submenuSafe = fired == 0 && sub != null
                // probe.menu を別メニューにぶら下げて Getter で読み戻す = 同一 ObjC
                // インスタンスの**新ラッパ**（AppKit が menuNeedsUpdate に渡す状況と同型）
                val holder = NSMenu()
                val holderItem = NSMenuItem()
                holderItem.submenu = probe.menu
                holder.addItem(holderItem)
                val rebound = holder.itemAtIndex(0)?.submenu
                val freshWrapper = rebound != null && rebound !== probe.menu
                probe.menuNeedsUpdate(rebound ?: probe.menu)
                check(
                    "submenuNoRebuild", submenuSafe && fired == 1,
                    "submenu発火=${!submenuSafe} main(新ラッパ=$freshWrapper)発火=${fired == 1}",
                )
                // S1 回帰検査（selector 蓄積）: rebuild を繰り返しても同一項目の action
                // selector が**名前再利用で収束**すること（tag+seq リセット方式・2026-12-27）。
                // sel_registerName は intern されるので、名前が同じなら SEL ポインタも一致
                probe.rebuild(listOf(MenuEntry("a", "probe.s1") {}))
                val sel1 = probe.menu.itemAtIndex(0)?.action
                probe.rebuild(listOf(MenuEntry("a", "probe.s1") {}))
                val sel2 = probe.menu.itemAtIndex(0)?.action
                check("selectorReuse", sel1 != null && sel1 == sel2, "sel再利用=${sel1 != null && sel1 == sel2}")
                // M24-b rebuild ゲート: 偽 sig で決定的検証（本番ゲートはプレゼン実態が必要で
                // 自己検証から決定的に切り替えられないため、同一実装を注入驱动で検査する）。
                var gateSig = "a"
                var gateFires = 0
                val gate = MenuRebuildGate(
                    signature = { gateSig },
                    rebuild = { probe.rebuild(listOf(MenuEntry("g", "probe.g") {})); gateFires++ },
                )
                val firstBuild = gate.tick()
                val skippedTwice = !gate.tick() && !gate.tick()
                check(
                    "rebuildGateSameSigSkips", firstBuild && skippedTwice && gateFires == 1,
                    "初回構築=$firstBuild スキップ=$skippedTwice 発火=$gateFires",
                )
                gateSig = "b"
                val rebuilt = gate.tick() && gateFires == 2
                check("rebuildGateChangedSigRebuilds", rebuilt, "発火=$gateFires（署名変化で 2 回目）")
            }
        }
        // ログイン時起動: 読み取りのみ（実体化はしない）。.app 起動なら label が見えること
        // （demo ラベル or **本番 label = 本番 ID 稼働の証拠・P3-S4**）。
        // kexe 直実行は label=null = noop の証
        val auto = KonpeAutostart.currentState()
        check(
            "autostartState",
            auto.label == null || auto.label == app.konpeto.konpetools.bind.facade.PRODUCTION_LAUNCH_LABEL ||
                auto.label.startsWith("app.konpeto.konpetools."),
            "label=${auto.label ?: "-"} installed=${auto.installed} ${auto.note}",
        )
        // K23-1 スモーク（D-22 初導入・二段構成）: MainQueueDispatcher 上で delay する
        // coroutine を launch し、**別の** main queue コールバック（400ms 後の dispatch_after）
        // で判定する。
        // 【実測陷阱 2026-12-27】同期ポンプでは検証不能 — 本 selftest 自身が
        // dispatch_after(main queue) のコールバック中に走っており、main queue の drain は
        // 現在のコールバックに占有される。入れ子の CFRunLoopRunInMode では新規 item が
        // 絶対に空かない（素の dispatch_async_f ですら ticks 満了で false 実測）。
        // コンソール probe（切り分け後・用済みで削除）ではコールバック外なので
        // MainQueueDispatcher も Dispatchers.Main も即発火した（切り分けの証）。
        // 教訓: **main queue 上の検証は「同じコールバックの中」では絶対にできない**。
        // 判定は必ず後続の独立コールバックに譲る（kb-kotlin-native §12）。
        var smokeRan = false
        CoroutineScope(MainQueueDispatcher).launch {
            delay(20)
            smokeRan = true
        }
        dispatch_after(dispatch_time(0uL, 400_000_000L), dispatch_get_main_queue()) {
            check("coroutinesSmoke", smokeRan, "phase2@400ms（独立 drain 下の GCD 橋渡し）")
            val failed = results.count { !it.second }
            if (failed == 0 && launchError == null) {
                println("$TAG shell-gui: PASS (${results.size} 項目)")
            } else {
                println("$TAG shell-gui: FAIL failed=$failed")
            }
            fflush(null)
            quit() // 判定は独立コールバックの中完結（run() に戻らない terminate 経路）
        }
    }
}

/**
 * 署名が変わったときだけ rebuild するゲート（M24-b・`doc/plan-kn-menu-rebuild-gate.md`）。
 * メニューを開くたびの全項目再構築は、捨てた NSMenuItem 等を AppKit が内部保持して
 * ~30KB/回 高水位を押し上げる（heap 実測・解放の口は無い）ため、**構造が変わったときだけ**
 * 作り直す。呼び出し側（本番=menuNeedsUpdate フック / 自己検証=偽 sig）で比較対象を注入する。
 * 初回 [tick] は必ず rebuild（署名未初期化=構築前）。
 */
internal class MenuRebuildGate(
    private val signature: () -> String,
    private val rebuild: () -> Unit,
) {
    private var lastSig: String? = null

    /** rebuild を走らせたなら true。署名不変なら false（rebuild せず）。 */
    fun tick(): Boolean {
        val sig = signature()
        if (sig == lastSig) return false
        lastSig = sig
        rebuild()
        return true
    }
}
