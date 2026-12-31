package app.konpeto.konpetools.core.api

import kotlin.math.sqrt

/**
 * こんぺっと（デスクトップペット）の追従ロジックと既定値（純・OS 非依存・M29）。
 *
 * 窓もタイマーも持たない純関数のまとまり。shell がマウス位置をポーリングして
 * [followStep] を回し、ui が [Point] を窓位置として描く（依存方向 shell → ui → core）。
 * 保存場所・間隔・サイズ等はここへ集める（AGENTS.md・散在リテラル禁止）。
 *
 * 座標は **AppKit のグローバル座標系（左下原点・主画面左下が (0,0)）** をそのまま扱う。
 * core は座標系の意味を再定義せず、与えられた数値の受け渡しだけ行う。
 */
object Konpetto {

    /** 追従 Timer の周期（秒）。1/30 秒: なめらかさと常駐 CPU（idle gate ≤0.2%）の中間（D-32）。 */
    const val TICK_SEC: Double = 1.0 / 30.0

    /** 1 tick あたりの追従ゲイン（0..1）。残距離のこの割合だけ近づく（指数減衰）。 */
    const val FOLLOW_GAIN: Double = 0.16

    /** この距離以内なら追いついたものとして動かさない（静止時の setFrame を零る・CPU 配慮）。 */
    const val SNAP_DIST_PT: Double = 1.2

    /** カーソルからの目標オフセット X（pt・右寄り）。 */
    const val OFFSET_X_PT: Double = 34.0

    /** カーソルからの目標オフセット Y（pt・左下原点で負 = 画面の「下」）。 */
    const val OFFSET_Y_PT: Double = -34.0

    /** オーバーレイ窓の一辺（pt）。素材（Flying こんぺっと）は横長构图のためやや大きめ。
     *  NSImageView が等倍縮小で収めるので、差し替え素材が縦長/角でも窓はそのまま成立する。 */
    const val WINDOW_PT: Double = 96.0

    /** バンドル内リソースの格納ディレクトリ（`Contents/Resources/<dir>/<file>`）。 */
    const val RESOURCE_DIR: String = "Konpetto"

    /** マスコット画像のファイル名（差し替えは同名 PNG と入れ替えるだけ）。 */
    const val RESOURCE_FILE: String = "konpetto.png"

    /** 平面座標（窓原点 = 左下にも使う）。追従状態はこれ 1 本で決まる。 */
    data class Point(val x: Double, val y: Double)

    /** 軸に平行な矩形。画面併合範囲（クランプ領域）として使う。 */
    data class Rect(val x0: Double, val y0: Double, val x1: Double, val y1: Double)

    /** 目標位置: マウス位置 + オフセット（カーソルの右「下」= 左下原点では y 負方向）。 */
    fun targetPoint(mouse: Point): Point = Point(mouse.x + OFFSET_X_PT, mouse.y + OFFSET_Y_PT)

    /** 表示開始位置: 目標位置にそのまま現れる（カーソルの真横から生やして走らせない）。 */
    fun spawnPoint(mouse: Point): Point = targetPoint(mouse)

    /**
     * 1 tick ぶんの追従。目標へ [FOLLOW_GAIN] の割合だけ近づく（残距離が
     * [SNAP_DIST_PT] 以内なら**現在位置をそのまま返す＝動かない**）。
     * 返り値が現在位置と一致したら窓は動かさない（結線側の決まり・静止時ゼロ setFrame）。
     */
    fun followStep(current: Point, mouse: Point): Point {
        val target = targetPoint(mouse)
        val dx = target.x - current.x
        val dy = target.y - current.y
        val dist = sqrt(dx * dx + dy * dy)
        if (dist <= SNAP_DIST_PT) return current
        return Point(current.x + dx * FOLLOW_GAIN, current.y + dy * FOLLOW_GAIN)
    }

    /**
     * 窓原点を矩形（画面併合範囲）へクランプ。窓一辺 [WINDOW_PT] が矩形より広い場合は
     * 左下へ寄せる（負方向へはみ出さない）。画面端でマスコットが画面外へ消えないため。
     */
    fun clampOrigin(origin: Point, bounds: Rect): Point {
        val maxX = bounds.x1 - WINDOW_PT
        val maxY = bounds.y1 - WINDOW_PT
        return Point(
            origin.x.coerceIn(bounds.x0, maxOf(bounds.x0, maxX)),
            origin.y.coerceIn(bounds.y0, maxOf(bounds.y0, maxY)),
        )
    }
}
