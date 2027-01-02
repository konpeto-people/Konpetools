package app.konpeto.konpetools.core

import app.konpeto.konpetools.core.api.AppSettings
import app.konpeto.konpetools.core.api.AutoAppearance
import app.konpeto.konpetools.core.api.AutoAppearance.Appearance
import app.konpeto.konpetools.core.api.AutoAppearance.Config
import app.konpeto.konpetools.core.api.AutoAppearance.State
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 自動外観判定（M30・`AutoAppearance`）の決定的検査。
 * 注入 lux/注入時刻で分岐網羅: 境界値・ヒステリシシ中間帯・連続計数と中断・
 * クールダウン、設定キーの既定値/clamp/往復、プリセット値のピン。
 */
class AutoAppearanceTests {

    private val config = Config(darkLux = 100.0, lightLux = 400.0)

    /** required 回同じ候補を続けて 1 回だけ切替を成立させ、(状態, 切替指示) を返す補助。 */
    private fun switchOnce(start: State, candidateLux: Double, t0: Double): Pair<State, Appearance?> {
        var state = start
        var result: Pair<State, Appearance?>? = null
        repeat(AutoAppearance.REQUIRED_SAMPLES) { i ->
            result = AutoAppearance.step(state, candidateLux, t0 + i, config)
            state = result!!.first
        }
        return result!!
    }

    @Test
    fun testCandidateBoundaries() {
        // 境界値は候補側（<= / >=）、中間帯は null（現在外観保持）
        assertEquals(Appearance.Dark, AutoAppearance.candidateFor(100.0, config), "darkLux ちょうどは Dark")
        assertEquals(Appearance.Light, AutoAppearance.candidateFor(400.0, config), "lightLux ちょうどは Light")
        assertNull(AutoAppearance.candidateFor(250.0, config), "中間帯は候補なし")
    }

    @Test
    fun testSwitchRequiresConsecutiveSamples() {
        var state = State(appearance = Appearance.Light)
        val first = AutoAppearance.step(state, 50.0, 0.0, config)
        assertNull(first.second, "1 回目は切替指示なし")
        state = first.first
        val second = AutoAppearance.step(state, 50.0, 1.0, config)
        state = second.first
        assertNull(second.second, "2 回目は切替指示なし")
        assertEquals(2, state.pendingCount, "2 回計数済み")
        // 3 回目で Dark 切替指示が出る
        val (next, target) = AutoAppearance.step(state, 50.0, 2.0, config)
        assertEquals(Appearance.Dark, target, "連続 3 回で切替")
        assertEquals(Appearance.Dark, next.appearance)
        assertEquals(2.0, next.lastSwitchSec, "切替時刻がクールダウンの起点になる")
    }

    @Test
    fun testMidBandResetsPendingCount() {
        var state = State(appearance = Appearance.Light)
        state = AutoAppearance.step(state, 50.0, 0.0, config).first
        state = AutoAppearance.step(state, 50.0, 1.0, config).first
        // 中間帯が 1 回入ったら計数振り出し（手陰りの誤発火防止）
        state = AutoAppearance.step(state, 250.0, 2.0, config).first
        assertEquals(0, state.pendingCount, "中間帯で計数リセット")
        assertNull(state.pending)
        // 再度 2 回では切らない
        state = AutoAppearance.step(state, 50.0, 3.0, config).first
        state = AutoAppearance.step(state, 50.0, 4.0, config).first
        val (next, target) = AutoAppearance.step(state, 50.0, 5.0, config)
        assertEquals(Appearance.Dark, target, "振り出しから 3 回目で切替")
        assertEquals(Appearance.Dark, next.appearance)
    }

    @Test
    fun testPendingSwitchToOtherCandidateRestartsCount() {
        // Dark 計数中に Light 候補が来たら計数は Light 側で振り出し
        var state = State(appearance = Appearance.Dark)
        state = AutoAppearance.step(state, 500.0, 0.0, config).first
        state = AutoAppearance.step(state, 500.0, 1.0, config).first
        state = AutoAppearance.step(state, 50.0, 2.0, config).first // Dark 候補だが現外観と同値 → 何もしない
        assertEquals(Appearance.Dark, state.appearance)
        state = AutoAppearance.step(state, 500.0, 3.0, config).first // 割り込み → Light 計数 1
        assertEquals(Appearance.Light, state.pending)
        assertEquals(1, state.pendingCount, "候補交代で計数 1 から")
    }

    @Test
    fun testCooldownBlocksImmediateReswitch() {
        // Light→Dark 切替直後、クールダウン 30s 内の連続 Light 候補では切替指示を出さない
        val (afterDark, target) = switchOnce(State(appearance = Appearance.Light), candidateLux = 50.0, t0 = 0.0)
        assertEquals(Appearance.Dark, target, "前提: 初回切替成立")
        var state = afterDark
        var last: Appearance? = Appearance.Light // 最後の指示（null が続くことを確認する）
        repeat(AutoAppearance.REQUIRED_SAMPLES + 1) { i ->
            val r = AutoAppearance.step(state, 500.0, 5.0 + i.toDouble(), config)
            state = r.first
            last = r.second
        }
        assertNull(last, "クールダウン中は切替指示を出さない")
        assertEquals(Appearance.Dark, state.appearance, "切替は起きていない")
        // クールダウン経過後の最初のサンプルで切替（計数は積んだままなので即発火）
        val (next, reTarget) = AutoAppearance.step(state, 500.0, 40.0, config)
        assertEquals(Appearance.Light, reTarget, "40s 経過で切替解禁")
        assertEquals(Appearance.Light, next.appearance)
    }

    @Test
    fun testInitialUnknownAppearanceSwitchesLikeNormal() {
        // 外観未確定（null）でも候補計数は同じ。3 回目で切替指示
        val (next, target) = switchOnce(State(), candidateLux = 50.0, t0 = 100.0)
        assertEquals(Appearance.Dark, target)
        assertEquals(Appearance.Dark, next.appearance)
    }

    @Test
    fun testSliderLogMappingRoundTrip() {
        // M30b 対数スライダー: 較正実用域（机上前 ≈44・プリセット域 40..420）で
        // lux→位置→lux の往復が ±1 lux に収まること。境界は clamp 域に寄せる
        assertEquals(1.0, AutoAppearance.sliderToLux(0.0))
        assertEquals(100.0, AutoAppearance.sliderToLux(500.0), "1 桁=250 位置の地基")
        assertEquals(AutoAppearance.SLIDER_MAX_POS, AutoAppearance.luxToSlider(20000.0))
        assertEquals(0.0, AutoAppearance.luxToSlider(0.0), "<1 lux は位置 0")
        for (lux in listOf(1.0, 10.0, 40.0, 44.0, 80.0, 180.0, 260.0, 420.0, 1000.0, 8000.0)) {
            val back = AutoAppearance.sliderToLux(AutoAppearance.luxToSlider(lux))
            // 対数スケールの本質: 1 位置 ≈ lux·ln10/250（0.46%）。丸め誤差は半位置分までなので
            // 門は比例許容（低 lux 側は ±1 lux 下限で実質絶対値）
            assertTrue(
                kotlin.math.abs(back - lux) <= maxOf(1.0, lux * 0.006),
                "$lux の往復が $back（許容 ${maxOf(1.0, lux * 0.006)} 超）",
            )
        }
    }

    @Test
    fun testAutoAppearanceSettingsRoundTrip() {
        val store = InMemoryKeyValueStore()
        val settings = AppSettings(store)
        assertFalse(settings.autoAppearanceEnabled, "既定 OFF")
        assertEquals(180.0, settings.autoAppearanceDarkLux, "既定 dark 180")
        assertEquals(420.0, settings.autoAppearanceLightLux, "既定 light 420")

        settings.autoAppearanceEnabled = true
        settings.autoAppearanceDarkLux = 40.0
        settings.autoAppearanceLightLux = 80.0
        val reloaded = AppSettings(store)
        assertTrue(reloaded.autoAppearanceEnabled, "ON が再読込で維持")
        assertEquals(40.0, reloaded.autoAppearanceDarkLux)
        assertEquals(80.0, reloaded.autoAppearanceLightLux)
        // 金庫ピン（K23-2 の作法）: 型付きプロパティの生キー一字一致
        assertEquals(true, store.boolean(forKey = "autoAppearanceEnabled"))
        assertEquals(40.0, store.double(forKey = "autoAppearanceDarkLux"))
        assertEquals(80.0, store.double(forKey = "autoAppearanceLightLux"))

        // clamp: 域外値は端に寄せて保存（散在リテラルでなく core 域定数）
        settings.autoAppearanceDarkLux = -5.0
        assertEquals(AppSettings.AUTO_APPEARANCE_LUX_RANGE.start, settings.autoAppearanceDarkLux, "下限 clamp")
    }
}
