package app.konpeto.konpetools.core

import app.konpeto.konpetools.core.api.AppSettings
import app.konpeto.konpetools.core.api.Konpetto
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 2 点間距離（テスト内検証用・本番ロジックには出さない）。 */
private fun dist(a: Konpetto.Point, b: Konpetto.Point): Double {
    val dx = a.x - b.x
    val dy = a.y - b.y
    return sqrt(dx * dx + dy * dy)
}

/**
 * こんぺっと追従ロジック（M29・`Konpetto`）の検査。
 * 偽マウス注入の決定的検証: 収束・スナップ静止・オフセット方向・画面端クランプと、
 * 設定キー `konpettoEnabled` の既定値/往復。
 */
class KonpettoTests {

    @Test
    fun testTargetIsCursorOffsetDownRight() {
        // 左下原点で x 正=右・y 負=下（カーソルの右「下」裁定どおりの方向確認）
        val target = Konpetto.targetPoint(Konpetto.Point(100.0, 100.0))
        assertEquals(100.0 + Konpetto.OFFSET_X_PT, target.x)
        assertEquals(100.0 + Konpetto.OFFSET_Y_PT, target.y)
        assertTrue(Konpetto.OFFSET_Y_PT < 0.0, "オフセット y は負（画面の下）")
    }

    @Test
    fun testFollowConvergesToTarget() {
        val mouse = Konpetto.Point(400.0, 300.0)
        var p = Konpetto.Point(0.0, 0.0) // 遠くから出発
        repeat(120) { p = Konpetto.followStep(p, mouse) }
        assertTrue(
            dist(p, Konpetto.targetPoint(mouse)) <= Konpetto.SNAP_DIST_PT,
            "120 tick で追いつく（残 ${dist(p, Konpetto.targetPoint(mouse))}）",
        )
    }

    @Test
    fun testFollowIdleIsNoMovement() {
        // 追いついた後は返り値==現在位置（結線側はこれで setFrame を跳过 = 静止時ゼロ窓移動）
        val mouse = Konpetto.Point(10.0, 10.0)
        val settled = Konpetto.spawnPoint(mouse)
        assertEquals(settled, Konpetto.followStep(settled, mouse), " spawned 位置は即静止")
        val near = Konpetto.Point(settled.x + 1.0, settled.y) // スナップ距離内
        assertEquals(near, Konpetto.followStep(near, mouse), "スナップ距離内は動かさない")
    }

    @Test
    fun testFollowMovesTowardTargetMonotonically() {
        // ゲイン 0<g<1 なので毎 tick 残距離が strictly 減る（発散・往復がないことの担保）
        val mouse = Konpetto.Point(500.0, 500.0)
        var p = Konpetto.Point(0.0, 0.0)
        var prev = dist(p, Konpetto.targetPoint(mouse))
        repeat(10) {
            p = Konpetto.followStep(p, mouse)
            val d = dist(p, Konpetto.targetPoint(mouse))
            assertTrue(d < prev, "tick ごとに近づく（$prev -> $d）")
            prev = d
        }
    }

    @Test
    fun testClampOriginKeepsWindowInsideBounds() {
        val bounds = Konpetto.Rect(0.0, 0.0, 800.0, 600.0)
        val far = Konpetto.clampOrigin(Konpetto.Point(9999.0, 9999.0), bounds)
        assertEquals(800.0 - Konpetto.WINDOW_PT, far.x)
        assertEquals(600.0 - Konpetto.WINDOW_PT, far.y)
        val neg = Konpetto.clampOrigin(Konpetto.Point(-50.0, -50.0), bounds)
        assertEquals(0.0, neg.x)
        assertEquals(0.0, neg.y)
        // 矩形内は不変（普段の追従がクランプで壊れない）
        val inside = Konpetto.clampOrigin(Konpetto.Point(100.0, 100.0), bounds)
        assertEquals(Konpetto.Point(100.0, 100.0), inside)
    }

    @Test
    fun testKonpettoEnabledSettingRoundTrip() {
        val store = InMemoryKeyValueStore()
        val settings = AppSettings(store)
        assertFalse(settings.konpettoEnabled, "既定 OFF")
        settings.konpettoEnabled = true
        assertTrue(AppSettings(store).konpettoEnabled, "ON が再読込で維持")
        // 金庫ピン（K23-2 の作法）: 型付きプロパティの書き込みが生キーへ一字一致で届く
        assertEquals(true, store.boolean(forKey = "konpettoEnabled"))
        settings.konpettoEnabled = false
        assertFalse(AppSettings(store).konpettoEnabled, "OFF 戻し往復")
    }
}
