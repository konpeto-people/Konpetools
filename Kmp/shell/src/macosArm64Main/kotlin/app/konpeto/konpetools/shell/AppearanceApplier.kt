// 外観適用実行者（重複調査 #1/#6 統合・2027-01-04）: M1（AutoAppearanceModule）と
// M2（ManualBrightnessModule）が「osascript set/get」「成功時だけコミット/連続失敗で停止」
// 「単調増加秒」を重複実装していた（M2 が M1 のコピー起点）ためここに集約。
// ログ印字は両実装と 1 文字違わず維持する（gui-selftest の門と、ユーザーのログ読みが対象）。
@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.shell

import app.konpeto.konpetools.core.api.AutoAppearance
import app.konpeto.konpetools.core.api.AutoAppearance.Appearance
import app.konpeto.konpetools.core.api.PresentationCmdRun
import platform.Foundation.NSProcessInfo
import platform.posix.fflush

/// 外観書き込みの連続失敗で停止するまでの回数（権限拒否時の System Events 連発防止。
/// 以前は M1/M2 が同数の 3 をファイルスコープで個別持っていた・実測由来の値は不変）。
internal const val MAX_APPLY_FAILURES = 3

/// `osascript -e` 呼びの引数列を組む（core `presentationRun` / `PresentationCmdRun` の引数形）。
internal fun appearanceOsascript(script: String): List<String> = listOf("/usr/bin/osascript", "-e", script)

/** System Events で外観を書き込む（成功 null / 失敗は説明文）。
 *  @param runCmd コマンド実行口（本番= core `presentationRun`・検証= 偽 osascript 注入）。
 *  @param target 目標外観。 */
internal fun applyAppearance(runCmd: PresentationCmdRun, target: Appearance): String? {
    val r = runCmd(
        appearanceOsascript("tell application \"System Events\" to tell appearance preferences to set dark mode to ${target.darkMode}"),
        AutoAppearance.SCRIPT_TIMEOUT_MS,
    )
    return if (r.code == 0) null else "code=${r.code} ${r.out.take(160)}"
}

/** System Events で現在の実外観を読む（モジュール ON 時の種。失敗は null=未確定のまま安全側）。
 *  @param runCmd コマンド実行口（本番= core `presentationRun`・検証= 偽注入）。 */
internal fun readCurrentAppearance(runCmd: PresentationCmdRun): Appearance? {
    val r = runCmd(
        appearanceOsascript("tell application \"System Events\" to tell appearance preferences to get dark mode"),
        AutoAppearance.SCRIPT_TIMEOUT_MS,
    )
    return when (r.out.trim()) {
        "true" -> Appearance.Dark
        "false" -> Appearance.Light
        else -> null
    }
}

/** 単調増加秒（Timer 間隔・クールダウン・長押し判定の共有時刻源。systemUptime は時計操作で戻らない）。 */
internal fun monotonicSec(): Double = NSProcessInfo.processInfo.systemUptime()

/**
 * 外観適用実行者: osascript 切替実行と「成功時だけコミット / 連続失敗で自己停止」を 1 箇所に
 * 集約したもの（重複調査 #1/#6）。モジュール間差は引数で吸収する — `label`（ログの和名）、
 * `detail`（成功行括弧内・**コミット後**評価）、`onCommit`（モジュール固有の状態コミット）、
 * `onGiveUp`（停止時に Timer も剥がしたい M1 用）。
 *
 * @param runCmd コマンド実行口（両モジュールの注入形そのまま）。
 * @param label ログのモジュール和名（"auto-appearance" / "manual-brightness"）。
 * @param onGiveUp 連続失敗上限到達時、停止印字の**前に**呼ぶ後始末（M1= Timer 剥がし・M2= 無）。
 */
internal class AppearanceApplier(
    private val runCmd: PresentationCmdRun,
    private val label: String,
    private val onGiveUp: () -> Unit = {},
) {
    /** 連続失敗数（成功で 0 リセット）。selfTestReport・ライブ行が読む。 */
    var failures = 0
        private set

    /** 連続失敗上限で自己停止中か（モジュール側の tick ガードはこれを読む）。 */
    var stopped = false
        private set

    /** ON 直し（refresh）時のゼロクリア。 */
    fun reset() {
        failures = 0
        stopped = false
    }

    /** 停止中のライブ行文言（M1/M2 ライブ行共有の単一ソース・重複調査 #2。
     *  呼び出し側は `if (applier.stopped) return statusLineStopped()` の順で使う）。 */
    fun statusLineStopped(): String =
        "停止中: 切替失敗 $failures 連続（System Events 許可を確認して ON/OFF し直し）"

    /**
     * 外観切替を 1 回実行する。成功は `onCommit` → 切替行印字、失敗は FAIL 行印字、
     * [MAX_APPLY_FAILURES] 到達で [stopped] 設定 → `onGiveUp` → 停止行印字（順序は統合元と一致）。
     *
     * @param target 目標外観。
     * @param detail 成功行の括弧内（`onCommit` 後に評価 — M2 はコミット後の輝度を表示するため）。
     * @param onCommit モジュール固有の状態コミット（成功時だけ実行。失敗時は温存して再試行）。
     */
    fun apply(target: Appearance, detail: () -> String, onCommit: () -> Unit) {
        val err = applyAppearance(runCmd, target)
        if (err == null) {
            onCommit()
            failures = 0
            println("$TAG $label: ${target.name} へ切替（${detail()}）")
        } else {
            failures++
            println("$TAG FAIL $label: ${target.name} 切替失敗（$failures 回目）: $err")
            if (failures >= MAX_APPLY_FAILURES) {
                stopped = true
                onGiveUp()
                println("$TAG $label: 切替失敗連続ため停止。System Events 許可を確認して ON/OFF し直してください")
            }
        }
        fflush(null)
    }
}
