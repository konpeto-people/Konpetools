// 手動外観結線（M30-M2・輝度＝スイッチ: 下げれば Dark、最大で離して再長押しで Light）。
// 判定は core 純ロジック `ManualBrightness`、輝度読みは bind `DisplayBrightnessReader`、
// キー監視は bind `BindBrightnessKeys`（listen-only tap）、外観 read/set は osascript
// （AutoAppearanceModule と同じ口）。注入形で gui-selftest の決定的検証を可能にする。
@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.shell

import app.konpeto.konpetools.core.api.AppSettings
import app.konpeto.konpetools.core.api.AutoAppearance
import app.konpeto.konpetools.core.api.AutoAppearance.Appearance
import app.konpeto.konpetools.core.api.ManualBrightness
import app.konpeto.konpetools.core.api.PresentationCmdRun
import app.konpeto.konpetools.core.api.presentationRun
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSTimer
import platform.darwin.NSObject
import platform.posix.fflush

/// 輝度監視・キー tap・外観実行の結線モジュール（出稿は設定窓「外観」タブの radio、
/// メニュー項目は出さない・M30b 不変）。
///
/// 稼働条件は `manualBrightnessEnabled`（設定）かつ **輝度 reader と tap の両輪**が揃うこと。
/// tap が作れない（TCC 拒否）機では片輪稼働（Dark 規則だけ）だと Light に戻せなくなる罠に
/// なるので、**両輪揃わなければ張らない**（安全側・M1 のセンサー無しと同じ思想）。
/// 外観切替の連続失敗は [MAX_APPLY_FAILURES]（M1 と同数）で停止する。
///
/// @param settings 設定読み取り口（ON/OFF。排他は core setter が強制）
/// @param brightnessAvailable 輝度 reader 利用可否（本番= bind・検証= 偽値）
/// @param readBrightness 輝度読み 0..1（本番= bind・検証= 決定的値注入）
/// @param startTap キー tap 張り口。true=成功（本番= bind `BindBrightnessKeys.start`・検証= 偽 tap）
/// @param stopTap キー tap 剥がし口
/// @param runCmd コマンド実行口（本番= core `presentationRun`・検証= 偽 osascript 注入）
/// @param nowSec 単調増加秒の時刻源（本番= systemUptime・検証= 仮想時間を注入して 0.35s を決定的に叩く）
class ManualBrightnessModule(
    private val settings: AppSettings,
    private val brightnessAvailable: () -> Boolean,
    private val readBrightness: () -> Double?,
    private val startTap: ((keyCode: Int, subType: Int) -> Unit) -> Boolean,
    private val stopTap: () -> Unit,
    private val runCmd: PresentationCmdRun = ::presentationRun,
    private val nowSec: () -> Double = { NSProcessInfo.processInfo.systemUptime() },
) : NSObject() {

    /** 輝度ポーリング Timer（稼働中 .common に 1s・selftest から読めるよう internal）。 */
    internal var pollTimer: NSTimer? = null

    /** hold 中の満了確認 Timer（[ManualBrightness.State.isHolding] の間だけ 0.1s）。 */
    internal var holdTimer: NSTimer? = null

    private var state = ManualBrightness.State()
    private var tapOk = false
    private var applyFailures = 0
    private var stoppedByFailure = false

    /** ポーリング中か（Timer 実在）。結線整合の不変条件 `polling == (enabled && inputsReady)` に使う。 */
    val isPolling: Boolean get() = pollTimer != null

    /** 両輪（輝度 reader + tap）が現在揃っているか。tap は貼れた実績で判定する。 */
    val inputsReady: Boolean get() = brightnessAvailable() && tapOk

    /**
     * 設定から稼働を同期する（起動時・radio 切替時）。ON でも両輪揃わなければ張らない。
     * OFF では Timer/tap を全部剥がす（tap は listen-only だが常時張りは余計な許可面）。
     */
    fun refresh() {
        if (!settings.manualBrightnessEnabled) {
            teardown()
            return
        }
        if (!brightnessAvailable()) {
            println("$TAG manual-brightness: ON だが輝度 reader 利用不可（内蔵ディスプレイ無し/非公開 API 消失?）・稼働なし")
            fflush(null)
            teardown()
            return
        }
        if (!tapOk) {
            tapOk = startTap { keyCode, subType -> onKeyEvent(keyCode, subType) }
            if (!tapOk) {
                println("$TAG manual-brightness: ON だがキー tap を作れない（入力監視/アクセシビリティ許可?）・稼働なし")
                fflush(null)
                teardown()
                return
            }
        }
        stoppedByFailure = false
        applyFailures = 0
        if (state.appearance == null) state = state.copy(appearance = readCurrentAppearance())
        println("$TAG manual-brightness: 開始 輝度=${readBrightness()} 外観=${state.appearance?.name ?: "未確定"} poll=${ManualBrightness.POLL_SEC}s hold=${ManualBrightness.HOLD_SEC}s")
        fflush(null)
        startPollTimer()
        pollTick() // 初回は即読んだ輝度で状態機械を動かす（ON 瞬間に Dark 規則を評価）
    }

    /** 終了片付け（Timer/tap 剥がし）。 */
    fun shutdown() {
        teardown()
    }

    /**
     * 設定窓「外観」タブのライブ行（輝度版・M1 の lux 行と同じ「呼ばれたたび直読み」方針。
     * 窓ラッパがモードに応じてこちらか lux 行かを選ぶ）。
     *
     * @return 表示文言。reader 不可・停止中は理由の文言、正常時は `画面輝度 N%・外観 …`。
     */
    fun statusLine(): String {
        if (!brightnessAvailable()) return "輝度 reader 利用不可（内蔵ディスプレイ無し?）"
        if (stoppedByFailure) return "停止中: 切替失敗 $applyFailures 連続（System Events 許可を確認して ON/OFF し直し）"
        if (!tapOk) return "キー tap 未許可（入力監視/アクセシビリティの設定を確認）"
        val b = readBrightness() ?: return "輝度 読み取り中…"
        val hold = if (state.isHolding) "（長押し検知中…）" else ""
        return "画面輝度 ${(b * 100).toLong()}%・外観 ${state.appearance?.name ?: "未確定"}$hold"
    }

    /** 自己検証・診断向けの実値レポート。 */
    fun selfTestReport(): String =
        "enabled=${settings.manualBrightnessEnabled} reader=${brightnessAvailable()} tap=$tapOk " +
            "polling=$isPolling armed=${state.releasedAtMax} holding=${state.isHolding} " +
            "last=${state.lastBrightness} failures=$applyFailures"

    /** 1 poll: 輝度読み → core 判定 → 指示時だけ osascript（selftest も直接駆動）。 */
    internal fun pollTick() {
        if (!settings.manualBrightnessEnabled || stoppedByFailure) return
        val b = readBrightness() ?: return
        applyStep(ManualBrightness.onBrightness(state, b))
    }

    /** tap 通知: まず輝度を再読して状態を刷新（Up 判定の near-max が 1s 古値でズレないため）、
     *  それから位相を状態機械へ。 */
    internal fun onKeyEvent(keyCode: Int, subType: Int) {
        if (!settings.manualBrightnessEnabled || stoppedByFailure) return
        val phase = ManualBrightness.phaseFor(keyCode, subType)
        // 上書きしない最小印字: Up / armed 中の Down / 未知 state のみ（実値確定済み 2027-01-03:
        // keyCode 0x2/0x3・subType 0x0A=down 0x0B=up・kb §5。通常長押しの autorepeat Down は無音）
        if (phase == null || phase == ManualBrightness.KeyPhase.Up || state.releasedAtMax) {
            println("$TAG manual-brightness: key keyCode=0x${keyCode.toString(16)} subType=$subType → ${phase ?: "無視"} 輝度=${state.lastBrightness} arm=${state.releasedAtMax}")
            fflush(null)
        }
        if (phase == null) return
        readBrightness()?.let { b -> state = ManualBrightness.onBrightness(state, b).first }
        applyStep(ManualBrightness.onKey(state, phase, uptimeSec()))
    }

    /** hold 満了確認 tick。 */
    internal fun holdTick() {
        if (!settings.manualBrightnessEnabled || stoppedByFailure) return
        applyStep(ManualBrightness.onTick(state, uptimeSec()))
    }

    /** step 結果のコミット: 指示なしは状態だけ、指示ありは osascript 成功時だけコミット。 */
    private fun applyStep(step: Pair<ManualBrightness.State, Appearance?>) {
        val (next, target) = step
        if (target == null) {
            state = next
            syncHoldTimer()
            return
        }
        val err = applyAppearance(target)
        if (err == null) {
            state = next
            applyFailures = 0
            println("$TAG manual-brightness: ${target.name} へ切替（輝度 ${state.lastBrightness}）")
        } else {
            applyFailures++
            println("$TAG FAIL manual-brightness: ${target.name} 切替失敗（$applyFailures 回目）: $err")
            if (applyFailures >= MAX_APPLY_FAILURES) {
                stoppedByFailure = true
                println("$TAG manual-brightness: 切替失敗連続ため停止。System Events 許可を確認して ON/OFF し直してください")
            }
        }
        fflush(null)
        syncHoldTimer()
    }

    /** hold 実態に応じて満了確認 Timer を張り剥がし（isHolding の間だけ 0.1s）。 */
    private fun syncHoldTimer() {
        if (state.isHolding && holdTimer == null && !stoppedByFailure) {
            val t = NSTimer.timerWithTimeInterval(ManualBrightness.HOLD_TICK_SEC, repeats = true, block = { _ -> holdTick() })
            addCommonModeTimer(t)
            holdTimer = t
        } else if (!state.isHolding && holdTimer != null) {
            holdTimer?.invalidate()
            holdTimer = null
        }
    }

    /** System Events で外観を書き込む（M1 と同一文・成功 null / 失敗は説明文）。 */
    private fun applyAppearance(target: Appearance): String? {
        val r = runCmd(
            listOf("/usr/bin/osascript", "-e", "tell application \"System Events\" to tell appearance preferences to set dark mode to ${target.darkMode}"),
            AutoAppearance.SCRIPT_TIMEOUT_MS,
        )
        return if (r.code == 0) null else "code=${r.code} ${r.out.take(160)}"
    }

    /** 現在の実外観を読む（ON 時の種。失敗は null=未確定のまま安全側）。 */
    private fun readCurrentAppearance(): Appearance? {
        val r = runCmd(
            listOf("/usr/bin/osascript", "-e", "tell application \"System Events\" to tell appearance preferences to get dark mode"),
            AutoAppearance.SCRIPT_TIMEOUT_MS,
        )
        return when (r.out.trim()) {
            "true" -> Appearance.Dark
            "false" -> Appearance.Light
            else -> null
        }
    }

    private fun startPollTimer() {
        if (pollTimer != null) return
        val t = NSTimer.timerWithTimeInterval(ManualBrightness.POLL_SEC, repeats = true, block = { _ -> pollTick() })
        addCommonModeTimer(t)
        pollTimer = t
    }

    /** Timer/tap の全剥がし（OFF・稼働不可の共通後始末）。tapOk 実績もリセット（再 ON で張り直し）。 */
    private fun teardown() {
        pollTimer?.invalidate()
        pollTimer = null
        holdTimer?.invalidate()
        holdTimer = null
        if (tapOk) {
            stopTap()
            tapOk = false
        }
    }

    /** 単調増加秒（注入された時刻源・検証は仮想時間）。 */
    private fun uptimeSec(): Double = nowSec()
}

/** 外観書き込みの連続失敗で停止するまでの回数（M1 `AutoAppearanceModule` と同数・
 *  private はファイルスコープなので同名を本地にも置く）。 */
private const val MAX_APPLY_FAILURES = 3
