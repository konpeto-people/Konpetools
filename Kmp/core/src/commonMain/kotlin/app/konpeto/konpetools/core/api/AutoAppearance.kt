package app.konpeto.konpetools.core.api

import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToLong

/// 自動外観（M30・周囲光→Light/Dark）の純ロジック。
///
/// 判定だけを持つ状態機械で、センサー読み取り（bind `AmbientLightReader`）や
/// 外観切替実行（osascript）には一切触れない — 結線は shell の `AutoAppearanceModule`、
/// 保存は [AppSettings]（D-7/D-11 の境界・Konpetto と同じ分担）。
///
/// 判定仕様（元リポ MacAutoDarkMode の読み合わせで抽出した本物部分。あちらの
/// 「明るさキー長押し」は模擬実装だったため不採用・D-33）:
/// - **ヒステリシシ**: `lux <= darkLux` で Dark 候補、`lux >= lightLux` で Light 候補、
///   中間帯は候補なし（現在の外観を保持）。暗い/明るい閾値の間に帯を作って揺れを防ぐ。
/// - **連続サンプル**: 候補が [REQUIRED_SAMPLES] 回続いて初めて切替（一時的な手陰り無視）。
///   途中で候補が変われば計数は振り出し。
/// - **クールダウン**: 切替後 [COOLDOWN_SEC] 秒は次切替を出さない（System Events 起動頻度抑制）。
object AutoAppearance {

    /** システム外観（[darkMode] は System Events の `dark mode` 値への写像）。 */
    enum class Appearance(val darkMode: Boolean) {
        Dark(true),
        Light(false),
    }

    /** 判定設定。閾値は [AppSettings] 由来、他は core 既定定数（設定化しない・YAGNI）。 */
    data class Config(
        /** Dark 候補になる上限 lux。 */
        val darkLux: Double,
        /** Light 候補になる下限 lux。 */
        val lightLux: Double,
        /** 切替に必要な連続サンプル数。 */
        val requiredConsecutiveSamples: Int = REQUIRED_SAMPLES,
        /** 切替後のクールダウン秒。 */
        val cooldownSeconds: Double = COOLDOWN_SEC,
    )

    /** 判定状態。[appearance]=直近で適用した外観（未確定 null）、[pending]=計数中の候補。 */
    data class State(
        val appearance: Appearance? = null,
        val pending: Appearance? = null,
        val pendingCount: Int = 0,
        val lastSwitchSec: Double? = null,
    )

    /** lux から候補外観を出す（中間帯は null=保持）。境界値は候補側（`<=` / `>=`）。 */
    fun candidateFor(lux: Double, config: Config): Appearance? = when {
        lux <= config.darkLux -> Appearance.Dark
        lux >= config.lightLux -> Appearance.Light
        else -> null
    }

    /**
     * 1 サンプル分の判定。
     *
     * @param state 前回までの状態。
     * @param lux 今回読み取った周囲光（取得失敗は呼ぶ側で step をスキップし、ここには来ない）。
     * @param nowSec 単調増加秒（_nsSystemClock 系・結線側注入。テストは決定的値を渡す）。
     * @param config 判定設定。
     * @return (新状態, 切替指示)。切替指示が null でないときだけ結線側は外観を実適用する。
     */
    fun step(state: State, lux: Double, nowSec: Double, config: Config): Pair<State, Appearance?> {
        val candidate = candidateFor(lux, config)
        if (candidate == null || candidate == state.appearance) {
            // 中間帯 or 現在外観と同一 = 計数だけリセット（既に無ければ状態を作らない）
            val reset = if (state.pending == null && state.pendingCount == 0) {
                state
            } else {
                state.copy(pending = null, pendingCount = 0)
            }
            return reset to null
        }
        val count = if (state.pending == candidate) state.pendingCount + 1 else 1
        val cooldownOk = state.lastSwitchSec == null ||
            nowSec - state.lastSwitchSec >= config.cooldownSeconds
        if (count >= config.requiredConsecutiveSamples && cooldownOk) {
            return State(appearance = candidate, pending = null, pendingCount = 0, lastSwitchSec = nowSec) to candidate
        }
        return state.copy(pending = candidate, pendingCount = count) to null
    }

    /** 切替に必要な連続サンプル数（元リポ既定踏襲。設定化しない）。 */
    const val REQUIRED_SAMPLES: Int = 3

    /** 切替後のクールダウン秒（System Events 連発抑制。設定化しない）。 */
    const val COOLDOWN_SEC: Double = 30.0

    /** ポーリング間隔（秒）。sensor 読みは軽いので 3s（ユーザー実機要望で 5s→3s・2027-01-03。
     *  切替体感=連続 3 サンプルで約 9 秒）。 */
    const val POLL_SEC: Double = 3.0

    /** 外観 read/set の osascript 1 回待ち上限（ms）。System Events 起動込みの実用値。 */
    const val SCRIPT_TIMEOUT_MS: Long = 5_000L

    /**
     * 設定窓スライダー位置 → lux（M30b・対数写像 `10^(pos/250)`）。
     *
     * lux 域 1..20000 を線形スライダーにすると低 lux 側（机上前 44 lux・プリセット域
     * 40..420）が数 px に潰れて較正不能になるため、1 桁（log10）を [LOG_SLIDER_STEP_POS]
     * 位置で刻む。閾値 policy（域・既定値）は [AppSettings]、写像だけここに置く。
     *
     * @param sliderPos スライダー位置 0..[SLIDER_MAX_POS]（負値は 0 扱い）。
     * @return 四捨五入した lux（1 以上・[SLIDER_MAX_POS] で ≈20000）。
     */
    fun sliderToLux(sliderPos: Double): Double =
        10.0.pow(sliderPos.coerceAtLeast(0.0) / LOG_SLIDER_STEP_POS)
            .roundToLong().toDouble()

    /**
     * lux → 設定窓スライダー位置（[sliderToLux] の逆写像・スライダー初期値置き用）。
     *
     * @param lux 保存域の lux（< 1 は位置 0 に寄せる）。
     * @return 四捨五入した整数位置。上端は [SLIDER_MAX_POS] に clamp。
     */
    fun luxToSlider(lux: Double): Double =
        (if (lux < 1.0) 0.0 else log10(lux) * LOG_SLIDER_STEP_POS)
            .roundToLong().toDouble().coerceAtMost(SLIDER_MAX_POS)

    /** 対数スライダーの傾き: lux 1 桁（log10）あたりのスライダー位置数。 */
    const val LOG_SLIDER_STEP_POS: Double = 250.0

    /** スライダー最大位置 = ≈19953 lux（AppSettings clamp 域上限 20000 対応・端数は切捨許容）。 */
    const val SLIDER_MAX_POS: Double = 1075.0
}
