package app.konpeto.konpetools.core

import app.konpeto.konpetools.core.api.AppSettings
import app.konpeto.konpetools.core.api.AutoAppearance.Appearance
import app.konpeto.konpetools.core.api.ManualBrightness
import app.konpeto.konpetools.core.api.ManualBrightness.KeyPhase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * M30-M2 手動外観（輝度＝スイッチ）状態機械 `ManualBrightness` と、設定の排他政策の検証。
 *
 * 仕様は元リポ Manual モード踏襲（plan-manual-brightness-appearance・ユーザー裁定 2027-01-03）:
 * 最大未満で即 Dark / 最大付近で KeyUp→再長押し ≥0.35s で Light。
 * tap の実値（keyCode/subType）に依存する `phaseFor` だけ既定 releaseSubTypes で決定的に叩く
 * （実値確定は demo 実測・shell 結線が注入する）。
 */
class ManualBrightnessTests {

    @Test
    fun testDropBelowMaxEmitsDarkOnce() {
        val s0 = ManualBrightness.State(appearance = Appearance.Light)
        val (s1, cmd1) = ManualBrightness.onBrightness(s0, 0.5)
        assertEquals(Appearance.Dark, cmd1, "最大未満で Light→Dark 指示")
        assertEquals(Appearance.Dark, s1.appearance)
        val (_, cmd2) = ManualBrightness.onBrightness(s1, 0.4)
        assertNull(cmd2, "既に Dark なら再指示なし（連発防止）")
    }

    @Test
    fun testCrossingMaxAloneDoesNotLight() {
        // 0.5 → 1.0 と最大を跨いだけでは Light にならない（arm は KeyUp が作る）
        val s0 = ManualBrightness.State(appearance = Appearance.Dark, lastBrightness = 0.5)
        val (s1, cmd1) = ManualBrightness.onBrightness(s0, 1.0)
        assertNull(cmd1)
        assertFalse(s1.releasedAtMax)
        // 押下中（arm 前の Down）は hold に入らない
        val (s2, _) = ManualBrightness.onKey(s1, KeyPhase.Down, nowSec = 1.0)
        assertFalse(s2.isHolding, "一度も離していない押下は arm しない")
    }

    @Test
    fun testReleaseThenHoldFiresLight() {
        var state = ManualBrightness.State(appearance = Appearance.Dark, lastBrightness = 1.0)
        // 最大付近で一度離す → 再長押し要求アーム
        state = ManualBrightness.onKey(state, KeyPhase.Up, nowSec = 1.0).first
        assertTrue(state.releasedAtMax)
        // 再長押し開始
        state = ManualBrightness.onKey(state, KeyPhase.Down, nowSec = 2.0).first
        assertTrue(state.isHolding)
        // 満了前（0.2s）は出ない
        val (mid, cmdMid) = ManualBrightness.onTick(state, nowSec = 2.2)
        assertNull(cmdMid)
        assertTrue(mid.isHolding)
        // 0.35s 経過後に依然最大付近 → Light
        val (end, cmd) = ManualBrightness.onTick(state, nowSec = 2.4)
        assertEquals(Appearance.Light, cmd)
        assertFalse(end.isHolding)
        assertFalse(end.releasedAtMax, "発火後は arm も解く（連発防止）")
        assertEquals(Appearance.Light, end.appearance)
    }

    @Test
    fun testShortRepressCancelsHoldAndCanRetry() {
        var state = ManualBrightness.State(appearance = Appearance.Dark, lastBrightness = 1.0)
        state = ManualBrightness.onKey(state, KeyPhase.Up, nowSec = 1.0).first
        state = ManualBrightness.onKey(state, KeyPhase.Down, nowSec = 2.0).first
        // 0.1s で離すと満了しない（取消）。arm は残るので再挑戦可
        val (s1, cmd) = ManualBrightness.onKey(state, KeyPhase.Up, nowSec = 2.1)
        assertNull(cmd)
        assertFalse(s1.isHolding)
        assertTrue(s1.releasedAtMax, "短押し解除後も再 arming 可能（元リポの許容側）")
        state = ManualBrightness.onKey(s1, KeyPhase.Down, nowSec = 3.0).first
        val (_, cmd2) = ManualBrightness.onTick(state, nowSec = 3.4)
        assertEquals(Appearance.Light, cmd2, "再挑戦の長押しは発火する")
    }

    @Test
    fun testHoldCancelledByBrightnessDrop() {
        // hold 中に輝度が最大未満へ落ちたら取消（→ 次ポーリングの Dark 規則に委ねる）
        var state = ManualBrightness.State(appearance = Appearance.Dark, lastBrightness = 1.0)
        state = ManualBrightness.onKey(state, KeyPhase.Up, nowSec = 1.0).first
        state = ManualBrightness.onKey(state, KeyPhase.Down, nowSec = 2.0).first
        val (s1, cmd) = ManualBrightness.onBrightness(state, 0.9)
        assertNull(cmd, "Dark 保持中なので Dark 指示は出ない")
        assertFalse(s1.isHolding)
        assertFalse(s1.releasedAtMax)
    }

    @Test
    fun testPhaseForFiltersBrightnessKeys() {
        assertEquals(KeyPhase.Down, ManualBrightness.phaseFor(keyCode = 0xA0, subType = 1))
        assertEquals(KeyPhase.Up, ManualBrightness.phaseFor(keyCode = 0xA1, subType = 2))
        // releaseSubTypes は注入可能（demo 実測で位相エンコードが違っても結線側が寄せる）
        assertEquals(KeyPhase.Up, ManualBrightness.phaseFor(keyCode = 0xA0, subType = 1, releaseSubTypes = setOf(1)))
        assertNull(ManualBrightness.phaseFor(keyCode = 0xB0, subType = 1), "音量キー等は無視")
        // 負値 subType = 標準 keyCode 経路（-13=KeyUp / -10=KeyDown）
        assertEquals(KeyPhase.Up, ManualBrightness.phaseFor(keyCode = 0xA0, subType = -13))
        assertEquals(KeyPhase.Down, ManualBrightness.phaseFor(keyCode = 0xA0, subType = -10))
    }

    @Test
    fun testManualAndAutoAreExclusiveAndPinned() {
        val store = InMemoryKeyValueStore()
        val settings = AppSettings(store)
        assertFalse(settings.manualBrightnessEnabled, "既定 OFF")
        // 外観 ON → 輝度 ON で lux 側が落ちる（排他・D-34）
        settings.autoAppearanceEnabled = true
        assertTrue(settings.autoAppearanceEnabled)
        settings.manualBrightnessEnabled = true
        assertFalse(settings.autoAppearanceEnabled, "輝度 ON で周囲光 OFF に排他")
        // 逆方向も同じ
        settings.autoAppearanceEnabled = true
        assertFalse(settings.manualBrightnessEnabled, "周囲光 ON で輝度 OFF に排他")
        // 再読込でも維持 + 金庫ピン（型付き→生キー一字一致の実書き込み）
        settings.manualBrightnessEnabled = true
        assertTrue(AppSettings(store).manualBrightnessEnabled)
        assertEquals(true, store.boolean(forKey = "manualBrightnessEnabled"))
    }
}
