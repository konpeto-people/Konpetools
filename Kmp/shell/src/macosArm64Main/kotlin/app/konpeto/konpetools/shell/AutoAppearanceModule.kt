// 自動外観結線（M30・周囲光→Light/Dark 自動切替）。判定は core 純ロジック `AutoAppearance`、
// センサー読みは bind `AmbientLightReader`、外観 read/set は osascript（System Events）を
// core `presentationRun` 経由。KonpettoModule と同じ注入形（センサー/コマンドを偽物に
// 差し替けて gui-selftest で決定的検証できる）。
//
// 注意（実装前の読み合わせで確定した事実・D-33）: 元リポ MacAutoDarkMode の「明るさキー
// 長押し」は模擬実装だったため不採用。Manual 長押しは M2 として本物を別途実装する。
// Automation TCC（System Events 制御）は初回実行時に許可ダイアログが出る（既存の
// アクセシビリティとは別許可・実機確認項目）。
@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.shell

import app.konpeto.konpetools.core.api.AppSettings
import app.konpeto.konpetools.core.api.AutoAppearance
import app.konpeto.konpetools.core.api.AutoAppearance.Appearance
import app.konpeto.konpetools.core.api.PresentationCmdRun
import app.konpeto.konpetools.core.api.presentationRun
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSTimer
import platform.darwin.NSObject
import platform.posix.fflush

/// 自動外観切替の結線モジュール（メニュー出稿・Timer・外観実行の担当）。
///
/// 稼働条件は `autoAppearanceEnabled`（設定）かつセンサー利用可能。センサー無し機では
/// ON でもポーリングを張らない（安全側・バッテリー無し機のバッテリー行と同じ思想）。
/// 外観の read/set は osascript 1 回ずつの軽量呼び出しで、失敗（権限拒否など）は
/// 警告ログだけ出して常駐は落とさない。連続失敗で停止するまで再試行するが
/// [MAX_APPLY_FAILURES] で打ち切る（権限拒否のたびに System Events を叩かない）。
///
/// @param settings 設定読み取り口（ON/OFF と lux 閾値。tick ごとに読むのでプリセット変更が即効く）
/// @param sensorAvailable センサー利用可否の読み取り口（本番= bind reader・検証= 偽値注入）
/// @param readLux lux 読み取り口（本番= bind reader・検証= 決定的値注入）
/// @param runCmd コマンド実行口（本番= core `presentationRun`・検証= 偽 osascript 注入）
class AutoAppearanceModule(
    private val settings: AppSettings,
    private val sensorAvailable: () -> Boolean,
    private val readLux: () -> Double?,
    private val runCmd: PresentationCmdRun = ::presentationRun,
) : NSObject() {

    /** ポーリング Timer（ON&&センサー有の間だけ .common に張る。selftest から読めるよう internal）。 */
    internal var pollTimer: NSTimer? = null

    private var state = AutoAppearance.State()
    private var applyFailures = 0
    private var stoppedByFailure = false
    private var lastLux: Double? = null

    /** ポーリング中か（Timer 実在）。 */
    val isPolling: Boolean get() = pollTimer != null

    /** センサーが現在使えるか（selftest で「ON でも polling 不上がり」の理由を切り分ける）。 */
    val sensorReady: Boolean get() = sensorAvailable()

    /**
     * 設定とセンサー実態から Timer を同期する（起動時・メニュートグル時）。
     * ON&&センサー有: 外観未確定なら一度だけ実外観を read して種にし、Timer を張る。
     * OFF/センサー無: Timer を剥がす（OFF は即停止。センサー無は ON のまま inactive になる）。
     */
    fun refresh() {
        if (!settings.autoAppearanceEnabled) {
            stopTimer()
            return
        }
        if (!sensorAvailable()) {
            println("$TAG auto-appearance: ON だがセンサー利用不可（本機非搭載/非公開 API 消失?）・polling 不上がり")
            fflush(null)
            stopTimer()
            return
        }
        stoppedByFailure = false
        applyFailures = 0
        if (state.appearance == null) state = state.copy(appearance = readCurrentAppearance())
        println("$TAG auto-appearance: 開始 lux=${settings.autoAppearanceDarkLux}/${settings.autoAppearanceLightLux} 外観=${state.appearance?.name ?: "未確定"} poll=${AutoAppearance.POLL_SEC}s")
        fflush(null)
        startTimer()
    }

    /** 終了片付け（Timer 剥がし）。 */
    fun shutdown() {
        stopTimer()
    }

    /** メニュー項目のトグル（保存 → 即反映。title 再評価はライブ行側）。 */
    fun toggle() {
        val next = !settings.autoAppearanceEnabled
        settings.autoAppearanceEnabled = next
        println("$TAG auto-appearance: メニューから ${if (next) "ON" else "OFF"}")
        refresh()
    }

    /** メニュー項目の表示文言（ON は ✓ をタイトルに焼く — NSMenuItem.state でなく文字侧・ライブ行）。 */
    fun toggleTitle(): String =
        if (settings.autoAppearanceEnabled) "自動切替: ON ✓" else "自動切替: OFF"

    /** ステータスライブ行（OFF は null=行ごと隠し）。lux と外観状態の実値を出す。 */
    fun statusLine(): String? {
        if (!settings.autoAppearanceEnabled) return null
        if (!sensorReady) return "センサー利用不可（この機械は ALS 非搭載?）"
        return "sensor ${lastLux?.toLong()?.toString() ?: "-"} lux・外観 ${state.appearance?.name ?: "未確定"}"
    }

    /** 閾値プリセットの保存（次回 tick から効く。OFF 中は保存だけで次回 ON 時に効く）。 */
    fun setPreset(preset: AutoAppearance.Preset) {
        settings.autoAppearanceDarkLux = preset.darkLux
        settings.autoAppearanceLightLux = preset.lightLux
        println("$TAG auto-appearance: 閾値プリセット「${preset.title}」${preset.darkLux}/${preset.lightLux} lux")
        fflush(null)
    }

    /** 自己検証・診断向けの実値レポート。 */
    fun selfTestReport(): String =
        "enabled=${settings.autoAppearanceEnabled} sensor=$sensorReady polling=$isPolling " +
            "外観=${state.appearance?.name ?: "-"} pending=${state.pendingCount} failures=$applyFailures"

    /** 1 tick: lux 読み → core 判定 → 切替指示が出たときだけ osascript 実行（selftest も直接駆動）。 */
    internal fun tick() {
        if (!settings.autoAppearanceEnabled || stoppedByFailure) return
        val lux = readLux() ?: return // 一時的な読み落としは無言（結線不能は refresh で既に案内済み）
        lastLux = lux
        val config = AutoAppearance.Config(
            darkLux = settings.autoAppearanceDarkLux,
            lightLux = settings.autoAppearanceLightLux,
        )
        val (next, target) = AutoAppearance.step(state, lux, uptimeSec(), config)
        if (target == null) {
            state = next
            return
        }
        val err = applyAppearance(target)
        if (err == null) {
            state = next // 成功時だけ状態をコミット（失敗時はクールダウン/pending を温存して再試行）
            applyFailures = 0
            println("$TAG auto-appearance: ${target.name} へ切替（${lux.toLong()} lux）")
        } else {
            applyFailures++
            println("$TAG FAIL auto-appearance: ${target.name} 切替失敗（$applyFailures 回目）: $err")
            if (applyFailures >= MAX_APPLY_FAILURES) {
                stoppedByFailure = true
                stopTimer()
                println("$TAG auto-appearance: 切替失敗連続ため停止。System Events 許可を確認して ON/OFF し直してください")
            }
        }
        fflush(null)
    }

    /** System Events で外観を書き込む（成功 null / 失敗は説明文）。 */
    private fun applyAppearance(target: Appearance): String? {
        val r = runCmd(
            osascript("tell application \"System Events\" to tell appearance preferences to set dark mode to ${target.darkMode}"),
            AutoAppearance.SCRIPT_TIMEOUT_MS,
        )
        return if (r.code == 0) null else "code=${r.code} ${r.out.take(160)}"
    }

    /** 現在の実外観を読む（起動/ON 時の種。権限無し・失敗は null=未確定のまま安全側）。 */
    private fun readCurrentAppearance(): Appearance? {
        val r = runCmd(
            osascript("tell application \"System Events\" to tell appearance preferences to get dark mode"),
            AutoAppearance.SCRIPT_TIMEOUT_MS,
        )
        return when (r.out.trim()) {
            "true" -> Appearance.Dark
            "false" -> Appearance.Light
            else -> null
        }
    }

    private fun osascript(script: String): List<String> = listOf("/usr/bin/osascript", "-e", script)

    /** 単調増加秒（Timer 間隔・クールダウンの時刻源）。 */
    private fun uptimeSec(): Double = NSProcessInfo.processInfo.systemUptime()

    private fun startTimer() {
        if (pollTimer != null) return
        val t = NSTimer.timerWithTimeInterval(AutoAppearance.POLL_SEC, repeats = true, block = { _ -> tick() })
        addCommonModeTimer(t) // メニュー開閉中も止めない（こんぺっと/ドラッグ復帰と同じ sync 形）
        pollTimer = t
    }

    private fun stopTimer() {
        pollTimer?.invalidate()
        pollTimer = null
    }
}

/** 外観書き込みの連続失敗で停止するまでの回数（権限拒否時の System Events 連発防止。
 *  NSObject 派生クラスの companion はフィールドを持てないためファイルスコープ・実測）。 */
private const val MAX_APPLY_FAILURES = 3
