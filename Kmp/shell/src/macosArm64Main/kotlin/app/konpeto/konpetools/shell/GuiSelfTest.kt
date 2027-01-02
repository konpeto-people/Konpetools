// 自己検証口 `--gui-selftest` / `--clip-selftest`（K23-4 T1 で ShellApplication.kt から移出。
// 検査項目・文言・順序は不変 — 24 項目維持が完了条件）。ShellApplication の自己検証専用
// internal メンバー（menuController/clipboard/settingsWindow 等）を同 package extension で参照する。
@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.shell

import app.konpeto.konpetools.bind.facade.BindBrightnessKeys
import app.konpeto.konpetools.bind.facade.BindHotKeys
import app.konpeto.konpetools.core.api.AppSettings
import app.konpeto.konpetools.core.api.AutoAppearance
import app.konpeto.konpetools.core.api.Konpetto
import app.konpeto.konpetools.core.api.ManualBrightness
import app.konpeto.konpetools.core.api.PASTEBOARD_PLAIN_TEXT_UTI
import app.konpeto.konpetools.core.api.PresentationCmdResult
import app.konpeto.konpetools.core.api.PresentationCmdRun
import app.konpeto.konpetools.shell.system.MainQueueDispatcher
import app.konpeto.konpetools.shell.uimods.MemoryKeyValueStore
import app.konpeto.konpetools.shell.uimods.PreferencesKeyValueStore
import app.konpeto.konpetools.shell.uimods.settingsModuleSelfTest
import app.konpeto.konpetools.ui.components.KeyRecorder
import app.konpeto.konpetools.ui.components.MenuController
import app.konpeto.konpetools.ui.components.MenuEntry
import app.konpeto.konpetools.ui.components.MenuSubmenu
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import platform.AppKit.NSMenu
import platform.AppKit.NSMenuItem
import platform.AppKit.NSPasteboard
import platform.Foundation.NSBundle
import platform.darwin.dispatch_after
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time
import platform.posix.fflush

/** 自己検査ログ用: 保存先ファイルの表示（Swift 版と同じ history.json を共有していることの確認口）。 */
private fun ShellApplication.clipboardStoreFileNote(): String = clipboard.store.fileURL


// MARK: - --clip-selftest（記録ループの自走検査・本番 history.json は触らない）

/**
 * 同じプロセス（= 同じペーストボードセッション）で
 * 「書き込み → ポーリング記録 → 書き戻し（self 目印）→ 再記録されない」までを検証する。
 * 開発シェルから叩く `pbcopy` は別セッションのペーストボードに当たるため、
 * 記録ループ自体の検査はプロセス内完結が確実（GUI 実機 E2E はユーザー確認項目のまま残す）。
 */
internal fun ShellApplication.runClipSelfTestAndQuit() {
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

// MARK: - --gui-selftest（司会 HEADLESS 検証口）

internal fun ShellApplication.runGuiSelfTestAndQuit() {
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
    // M29/M30b タブレイアウト: 7 タブ + 短縮ラベル文言。現 macOS の NSTabView は横
    // segmented control 等分描画で tabPosition=left も無視（selfTest subs 実測・
    // doc/kb-konpetto.md §7）なので、横幅不足は短名で解消する運用。長名への逆戻り
    // （切り詰められる）を防ぐため文言そのものをピン留めする。
    // 詳細の selfTestReport に tabView subs の実測（segmented control の幅）も出る。
    settingsWindow.toggle()
    val expectedLabels = "履歴/タイル/メニュー/プレゼン/こんぺっと/外観/ヘルプ"
    check(
        "settingsTabLayout", settingsWindow.tabCount == 7 && settingsWindow.tabLabels == expectedLabels,
        "tabs=${settingsWindow.tabCount} labels=${settingsWindow.tabLabels}（期待 $expectedLabels） " +
            settingsWindow.selfTestReport(),
    )
    settingsWindow.toggle()
    // M30b 外観タブ: lux→対数スライダー→表示の窓内往復（実設定は報告内で一時書き→復元）。
    // ライブ行の 1s Timer は窓が可視でないと走らないためここでは発火させない（直読み自体は
    // 下の autoAppearanceWiring/偽注入が結線として担保）
    val appearanceReport = settingsWindow.selfTestAppearanceReport()
    check("settingsAppearance", appearanceReport.contains("pass=true"), appearanceReport)
    // M2 外観モード radio（オフ/周囲光/画面輝度）: 窓→target の排他書き込みと復元。
    // 実設定を一時的に回す（autoAppearanceWiring と同じ戻し運用。結線 refresh も実経路）
    val modeRadioReport = settingsWindow.selfTestModeRadioReport()
    check("settingsModeRadio", modeRadioReport.contains("pass=true"), modeRadioReport)
    // P3-S3 罠回帰: `NSUserDefaults(suiteName:)` は**自分の bundle ID を渡すと nil**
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
        //    保証されないので、`==`（isEqual: 写像）でないとここで落ちる（F5 実機罠:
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
            // 自己検証から決定的に切り替えられないため、同一実装を注入駆動で検査する）。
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
    // こんぺっと（M29）①純ロジック決定的検査: 偽マウス注入で収束→スナップ静止→端クランプ。
    // 実際の「追尾の見え」は実機目視（headless では窓の描画もマウス移動も確認できない）
    run {
        val mouse = Konpetto.Point(400.0, 300.0)
        var p = Konpetto.Point(0.0, 0.0)
        repeat(120) { p = Konpetto.followStep(p, mouse) }
        val residual = run {
            val t = Konpetto.targetPoint(mouse)
            kotlin.math.sqrt((p.x - t.x) * (p.x - t.x) + (p.y - t.y) * (p.y - t.y))
        }
        val converged = residual <= Konpetto.SNAP_DIST_PT
        val stillIdle = Konpetto.followStep(p, mouse) == p // 追いついた後は返り値==現在位置
        val edge = Konpetto.clampOrigin(
            Konpetto.Point(9999.0, -9999.0),
            Konpetto.Rect(0.0, 0.0, 800.0, 600.0),
        )
        val clampedOk = edge.x == 800.0 - Konpetto.WINDOW_PT && edge.y == 0.0
        check(
            "konpettoFollow", converged && stillIdle && clampedOk,
            "残=${(residual * 100).toLong() / 100.0} 静止=$stillIdle クランプ=(${edge.x.toInt()},${edge.y.toInt()})",
        )
    }
    // こんぺっと②結線整合: 実表示 == (設定 && 素材)。既定 OFF 環境では「非表示・Timer なし」が正。
    // asset は **短絡せず先に読む**（demo バンドルは Konpetto/ 同梱済みなので true のはず。
    // kexe 直実行のみ false 許容）。false && で後続を踏まない書き方は検査として不十分だった
    run {
        val asset = konpetto.assetAvailable
        val expected = settings.konpettoEnabled && asset
        check(
            "konpettoState", konpetto.isShowing() == expected &&
                (konpetto.isShowing() || konpetto.followTimer == null) &&
                (asset || NSBundle.mainBundle.bundleIdentifier == null),
            "showing=${konpetto.isShowing()} enabled=${settings.konpettoEnabled} ${konpetto.selfTestReport()}",
        )
    }
    // 自動外観（M30）①結線整合（実モジュール・実設定キーを一時的に書き戻しで確認）:
    // `polling == (enabled && sensor)` が不変条件。センサー無し機（Mac Studio）は ON でも
    // polling 不上がり、センサー有り機（MacBook）は ON で polling 上がる — 両機で成り立つ
    // 同一 assertion にしている。契約（両キー保存・両 refresh・復元順）は wiringRoundTrip 側
    // （#1 集約・2027-01-05。片手実装の漂移が実バグになった経緯は plan-selftest-exclusive-restore）
    wiringRoundTrip(
        label = "autoAppearanceWiring",
        settingsNow = { settings.autoAppearanceEnabled to settings.manualBrightnessEnabled },
        writePrimary = { settings.autoAppearanceEnabled = it },
        writeOpposite = { settings.manualBrightnessEnabled = it },
        inputs = { autoAppearance.sensorReady },
        polling = { autoAppearance.isPolling },
        refreshBoth = { autoAppearance.refresh(); manualBrightness.refresh() },
        detail = { "sensor=${autoAppearance.sensorReady} ${autoAppearance.selfTestReport()}" },
        check = ::check,
    )
    // 自動外観②偽センサー/偽 osascript 注入の決定的駆動（センサーの有無と逆に「センサー有・
    // 外観 Dark・明るい lux」の世界を作る）: 連続 3 サンプルで `set dark mode to false` が
    // ちょうど 1 回発火 = 判定→実行の結線が通っていること。実機の外観は触らない
    run {
        val fakeSettings = AppSettings(MemoryKeyValueStore())
        fakeSettings.autoAppearanceEnabled = true
        val calls = mutableListOf<List<String>>()
        val fake = AutoAppearanceModule(
            settings = fakeSettings,
            sensorAvailable = { true },
            readLux = { 500.0 }, // 既定閾値 180/420 に対し Light 候補
            runCmd = fakeSystemEvents(calls),
        )
        fake.refresh() // 種読み（get 1 回）+ Timer 張り
        val seeded = fake.isPolling && calls.size == 1 && calls[0].last().contains("get dark mode")
        repeat(AutoAppearance.REQUIRED_SAMPLES) { fake.tick() }
        val fired = fake.selfTestReport().contains("外観=Light") &&
            calls.count { it.last().contains("set dark mode to false") } == 1
        fake.shutdown()
        val cleanStop = !fake.isPolling
        check("autoAppearanceFake", seeded && fired && cleanStop, "seed=$seeded 切替発火=$fired 停止=$cleanStop calls=${calls.size}")
    }
    // 手動外観（M2）①結線整合（実モジュール・実設定キーを一時的に書き戻しで確認）:
    // `polling == (enabled && reader && tap)` が不変条件。tap 未許可機は ON でも polling 不上がり。
    // ON 実態の inputs/polling をその場で取る等の細部は wiringRoundTrip 側（#1 集約・2027-01-05）
    wiringRoundTrip(
        label = "manualBrightnessWiring",
        settingsNow = { settings.manualBrightnessEnabled to settings.autoAppearanceEnabled },
        writePrimary = { settings.manualBrightnessEnabled = it },
        writeOpposite = { settings.autoAppearanceEnabled = it },
        inputs = { manualBrightness.inputsReady },
        polling = { manualBrightness.isPolling },
        refreshBoth = { autoAppearance.refresh(); manualBrightness.refresh() },
        detail = { "inputsOn=$it ${manualBrightness.selfTestReport()}" },
        check = ::check,
    )
    // 手動外観②偽 tap/偽輝度/偽 osascript/仮想時刻の決定的駆動（M2 状態機械の結線through）:
    // 「最大のまま離す→再長押し 0.4s（仮想）→ set false 1 回」「輝度低下→ set true 1 回」
    run {
        val fakeSettings = AppSettings(MemoryKeyValueStore())
        fakeSettings.manualBrightnessEnabled = true
        val calls = mutableListOf<List<String>>()
        var brightness = 1.0
        var now = 0.0
        var keySink: ((Int, Int) -> Unit)? = null
        val fake = ManualBrightnessModule(
            settings = fakeSettings,
            brightnessAvailable = { true },
            readBrightness = { brightness },
            startTap = { sink -> keySink = sink; true },
            stopTap = { keySink = null },
            runCmd = fakeSystemEvents(calls),
            nowSec = { now },
        )
        fake.refresh() // 種読み（get 1 回）+ 即 poll（輝度 1.0=最大付近・指示なし）+ tap 張り
        val seeded = fake.isPolling && keySink != null && calls.size == 1 && calls[0].last().contains("get dark mode")
        // Light 発火手順（最大のまま離す→arm→再長押し >HOLD_SEC→満了確認・重複調査 #2・2027-01-05
        // 回帰ステップで 2 度必要なためローカル関数化）。t0=仮想開始秒、afterArm=arm 直後の計測口
        fun driveLightHold(t0: Double, afterArm: () -> Unit = {}) {
            keySink?.invoke(2, 0x0B) // 最大のまま離す（up=0x0B）→ arm
            afterArm()
            now = t0
            keySink?.invoke(2, 0x0A) // 再長押し開始（down=0x0A）→ hold
            now = t0 + 0.4 // 仮想 0.4s > HOLD_SEC
            fake.holdTick() // 満了 → Light 指示 → set false
        }
        var armedReport = ""
        driveLightHold(1.0, afterArm = { armedReport = fake.selfTestReport() })
        val armed = armedReport.contains("armed=true")
        val firedLight = calls.count { it.last().contains("set dark mode to false") } == 1 &&
            fake.selfTestReport().contains("holding=false")
        brightness = 0.5
        fake.pollTick() // 最大未満 → Dark 指示 → set true
        val firedDark = calls.count { it.last().contains("set dark mode to true") } == 1
        // 回帰 2027-01-05（plan-manual-dark-keypath-fix・実機バグ）: Light→Dark を
        // **key event 経由**で発火させる — 再読の指示を捨てている旧実装では here で set true が
        // 増えず、状態だけ Dark になって以降ずっと黙る（実機で「Light にはなるが戻らない」の再現）
        brightness = 1.0
        fake.pollTick() // lastBrightness を最大へ更新（appearance=Dark・指示なし）
        driveLightHold(2.0) // 再発火（set false 2 回目・状態は Light に戻る）
        val reFiredLight = calls.count { it.last().contains("set dark mode to false") } == 2
        brightness = 0.25
        keySink?.invoke(3, 0x0A) // 輝度下げキー Down → onKeyEvent 内再読が Dark 指示 → set true 2 回目
        val firedDarkKey = calls.count { it.last().contains("set dark mode to true") } == 2
        fake.shutdown()
        val cleanStop = !fake.isPolling && keySink == null && fake.holdTimer == null
        check(
            "manualBrightnessFake",
            seeded && armed && firedLight && firedDark && reFiredLight && firedDarkKey && cleanStop,
            "seed=$seeded arm=$armed Light発火=$firedLight Dark発火=$firedDark " +
                "Light再発火=$reFiredLight Dark鍵経由=$firedDarkKey 停止=$cleanStop calls=${calls.size}",
        )
    }
    // 輝度キー表の一致ピン（重複調査 #3①）: 値の正は bind（経路別集合）、core の集合は受け入れ側。
    // 片方だけ変わったらここで赤くなる — bind が広げれば D/E 誤発火、core が狭めればイベント握りつぶし
    run {
        val bindUnion = BindBrightnessKeys.NX_BRIGHTNESS_KEY_CODES + BindBrightnessKeys.RAW_BRIGHTNESS_KEY_CODES
        check(
            "brightnessKeyTable", bindUnion == ManualBrightness.BRIGHTNESS_KEY_CODES,
            "bind=${bindUnion.sorted()} core=${ManualBrightness.BRIGHTNESS_KEY_CODES.sorted()}",
        )
    }
    // K23-1 スモーク（D-22 初導入・二段構成）: MainQueueDispatcher 上で delay する
    // coroutine を launch し、**別の** main queue コールバック（400ms 後の dispatch_after）
    // で判定する。
    // 【実測罠 2026-12-27】同期ポンプでは検証不能 — 本 selftest 自身が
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

/// 偽 System Events osascript（重複調査 #5・自動外観/手動外観の偽注入テスト共有）:
/// 全呼び出しを [calls] に記録し、`get dark mode` には「現在 Dark」(true) と答え、
/// set は無言成功。偽の挙動を 1 箇所に保つのが目的（片方だけ直して検査の強さがズレるのを防ぐ）。
private fun fakeSystemEvents(calls: MutableList<List<String>>): PresentationCmdRun = { cmd, _ ->
    calls += cmd
    PresentationCmdResult(
        code = 0,
        out = if (cmd.last().contains("get dark mode")) "true" else "",
    )
}

/**
 * 結線整合ラウンドトリップの共通検査テンプレート（重複調査 #1・2027-01-05）。
 * 自動外観/手動外観の 2 ブロックが同一不変条件 `polling == (enabled && inputs)` の片手実装のまま
 * 漂移して実バグになった（plan-selftest-exclusive-restore）ため、**契約を 1 箇所に**する:
 * - idle → ON → 復元の 3 時点で不変条件を確認（OFF 復元後に Timer が剥がれるところまで見る）
 * - ON 時: core 排他 setter が**実ストアの相手キーを消す**ため、復元は主キー先・相手後
 *   （整合設定で true は高々 1 つ → 後の書き込みが先の true を消えない順序）
 * - 設定変更のたびに**両モジュール refresh**（片方だけ同期すると相手の Timer が実設定と乖離する）
 *
 * @param label 検査ラベル（`check` へそのまま渡す）。
 * @param settingsNow 実ストアの (主, 相) 現在値読み（検査前は両キー保存を兼ねる）。
 * @param writePrimary 主キー書き込み（true=ON 要求。core setter が相手を消す）。
 * @param writeOpposite 相手キー書き込み（復元のみで使う）。
 * @param inputs 両輪述語（自動=センサー可否・手動=reader+tap）。ON 実測はこの値で取る。
 * @param polling 主モジュールの Timer 実在。
 * @param refreshBoth 両モジュール refresh（実結線=窓ラッパと同じ auto→manual 順）。
 * @param detail 詳細文言（`idle/on/restore` の後方。ON 時の inputs 実測値を受ける）。
 * @param check 呼び出し側の検査記録口。
 */
private fun wiringRoundTrip(
    label: String,
    settingsNow: () -> Pair<Boolean, Boolean>,
    writePrimary: (Boolean) -> Unit,
    writeOpposite: (Boolean) -> Unit,
    inputs: () -> Boolean,
    polling: () -> Boolean,
    refreshBoth: () -> Unit,
    detail: (inputsOn: Boolean) -> String,
    check: (String, Boolean, String) -> Unit,
) {
    val (enabledBefore, oppositeBefore) = settingsNow()
    val idleOk = polling() == (enabledBefore && inputs())
    writePrimary(true)
    refreshBoth() // 排他で消された相手側も実結線と同じ順で同期
    val inputsOn = inputs() // ON 実態を**その場で**取る（teardown 後の報告は誤読を招く・kb §5 の罠）
    val onOk = polling() == inputsOn
    writePrimary(enabledBefore)
    writeOpposite(oppositeBefore)
    refreshBoth()
    val (primaryNow, oppositeNow) = settingsNow()
    val restoredOk = polling() == (enabledBefore && inputs()) &&
        primaryNow == enabledBefore && oppositeNow == oppositeBefore
    check(label, idleOk && onOk && restoredOk, "idle=$idleOk on=$onOk restore=$restoredOk ${detail(inputsOn)}")
}
