/**
 * 弾幕の**純粋ロジック**（M26・P2-2。React 版 `danmaku.ts` の DOM を見ない部分の 1:1 移植）。
 *
 * 移動は CSS animation だけ。JS/Kotlin の仕事は「どのレーンに流すか」のレーン割り当てだけ。
 * ここは DOM を見ないので `:contract` の commonTest で全挙動を叩ける
 * （`DanmakuTest` は `danmaku.test.ts` 377 行の 1:1 ポート。重ならない/込み合い/拍手の
 * 非機械性はそちらが検査本体）。DOM 側のエンジン（spawn/flush ループ）は `:web` にある。
 */
package app.konpeto.konpetools.contract

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** 弾幕の定数と純関数群。値は React 版 `danmaku.ts` と同一（CSS との共同契約なので片方だけ変えない）。 */
object Danmaku {
    /** 行高（本文 34px + 余白）。 */
    const val LANE_H: Double = 56.0

    /** px/秒。1920px を約 10 秒で横切る。 */
    const val FLIGHT_SPEED: Double = 200.0

    /** 前の弾幕の後にあける水平余白（画面の 1/4 ≈ 14 字ぶん）。 */
    const val LANE_GAP_PX: Double = 480.0

    /** 全レーン埋まっているときの待ち行列上限。超過は捨てる（詰まった画面よりマシ）。 */
    const val QUEUE_MAX: Int = 50

    /** flush 周期（ms・`:web` エンジン側が使う）。 */
    const val FLUSH_MS: Int = 100

    /** 拍手 1 本の「8」の個数。**2〜16（平均 9 ≒ 指定された 888888888）**を毎回抽選する。 */
    const val CLAP_MIN: Int = 2
    const val CLAP_MAX: Int = 16

    /** 1 脈（連打のかたまり）で同時に叩く本数。 */
    const val CLAP_BEATS_MIN: Int = 1
    const val CLAP_BEATS_MAX: Int = 4

    /** 次の脈までの間隔（ms）。`rnd()²` の右下がり分布（等間隔が一番「機械の拍手」に見える）。 */
    const val CLAP_GAP_MIN: Double = 20.0
    const val CLAP_GAP_MAX: Double = 160.0

    /** 拍手の飛行速度（px/秒）の基準。コメントより速くして DOM 数あたり多く流す。 */
    const val CLAP_FLIGHT_SPEED: Double = 400.0

    /** 1 本ごとの速度のばらつき倍率。速い 8 が遅い 8 を抜いて交差して初めて「沢山の拍手」に見える。 */
    const val CLAP_SPEED_MIN: Double = 0.6
    const val CLAP_SPEED_MAX: Double = 1.5

    /** 拍手の縦スロット（px）。文字高さ 34px の半分 → 隣り合うスロットの 8 は必ず縦に重なる。 */
    const val CLAP_ROW_H: Double = 17.0

    /** 拍手の文字の高さ（px）。`styles.css` の `.danmaku-item` と一致している必要がある。 */
    const val CLAP_H: Double = 34.0

    /** レーン数。高さ 0 以下でも 1 は割らない。10 で頭打ち。 */
    fun laneCount(height: Double): Int =
        max(1, min(10, floor(max(0.0, height) / LANE_H).toInt()))

    /** 空きレーンの割り当て台帳（1 レーン = 「次に打てる時刻」）。 */
    class Lanes(count: Int) {
        private val freeAt = DoubleArray(max(1, count))

        /** レーン数（1 未満にならない）。 */
        val count: Int get() = freeAt.size

        /** レーンと、そこに打てる earliest 時刻。 */
        data class LaneAt(val lane: Int, val at: Double)

        /** 最も早く空くレーン。全部埋まっていれば at は未来（呼び出し側が待つ）。 */
        fun next(now: Double): LaneAt {
            var lane = 0
            for (i in 1 until freeAt.size) if (freeAt[i] < freeAt[lane]) lane = i
            return LaneAt(lane, max(now, freeAt[lane]))
        }

        /** `now` の時点で**今すぐ使える**レーン一覧（拍手のランダム選び用。無ければ空）。 */
        fun free(now: Double): List<Int> {
            val out = mutableListOf<Int>()
            for (i in freeAt.indices) if (freeAt[i] <= now) out += i
            return out
        }

        /** このレーンを holdSec 秒使う、と予約する。 */
        fun occupy(
            lane: Int,
            at: Double,
            holdSec: Double,
        ) {
            freeAt[lane] = at + holdSec * 1000.0
        }

        /** reset ですぐ打てる状態に戻る（clear 相当）。 */
        fun reset() {
            for (i in freeAt.indices) freeAt[i] = 0.0
        }
    }

    /** 待ち行列。溢れたら古い方を捨てる（後から来た発言を優先したい）。 */
    fun enqueue(
        queue: List<Item>,
        items: List<Item>,
    ): List<Item> {
        val next = queue + items
        return if (next.size > QUEUE_MAX) next.takeLast(QUEUE_MAX) else next
    }

    /** 拍手を置いてよい縦スロットの数（下端ではみ出さないぶん引く。高さが足りなくても 1 段は出る）。 */
    fun clapRows(height: Double): Int =
        max(1, floor((max(0.0, height) - CLAP_H) / CLAP_ROW_H).toInt() + 1)

    /**
     * 今置いてよいスロット。**コメントの飛んでいるレーンの高さは避ける**
     * （8 同士は縦に重なってよいが、発言の上に重ねるのは読みやすさの話なので別）。
     * 弾幕領域の最下部（レーンの外）は常に使ってよい。
     */
    fun freeRows(
        rows: Int,
        freeLanes: List<Int>,
        laneTotal: Int,
    ): List<Int> {
        val free = freeLanes.toSet()
        val out = mutableListOf<Int>()
        for (row in 0 until rows) {
            val top = row * CLAP_ROW_H
            var ok = true
            var lane = floor(top / LANE_H).toInt()
            while (lane < laneTotal && lane * LANE_H < top + CLAP_H) {
                if (lane !in free) {
                    ok = false
                    break
                }
                lane++
            }
            if (ok) out += row
        }
        return out
    }

    /** 拍手を 1 本出してよいか。**待ち行列が空のあいだだけ**（本物コメントを待たせない）。 */
    fun clapGap(
        queueLength: Int,
        clapping: Boolean,
    ): Boolean = clapping && queueLength == 0

    /** 拍手 1 本の中身（「8」を 2〜16 個）。乱数は**引数で受け取る**（決定的テストのため）。 */
    fun clapBeat(rnd: () -> Double): String {
        val n = CLAP_MIN + floor(rnd() * (CLAP_MAX - CLAP_MIN + 1)).toInt()
        return "8".repeat(n)
    }

    /** 1 脈の抽選結果（同時本数と次の脈までの間隔 ms）。 */
    data class Pulse(val beats: Int, val gapMs: Double)

    /** 1 脈の抽選: 本数 1〜4 / 間隔は `rnd()²` で右下がり。**rnd の消費順は beats→gap の順**（TS と同一順・LCG テストで再現性あり）。 */
    fun clapPulse(rnd: () -> Double): Pulse =
        Pulse(
            beats = CLAP_BEATS_MIN + floor(rnd() * (CLAP_BEATS_MAX - CLAP_BEATS_MIN + 1)).toInt(),
            gapMs = CLAP_GAP_MIN + rnd() * rnd() * (CLAP_GAP_MAX - CLAP_GAP_MIN),
        )

    /** 1 本ごとの飛行速度（px/秒）。ばらつきがないと並んだまま交差しない。 */
    fun clapSpeed(rnd: () -> Double): Double =
        CLAP_FLIGHT_SPEED * (CLAP_SPEED_MIN + rnd() * (CLAP_SPEED_MAX - CLAP_SPEED_MIN))

    /**
     * 空き一覧から **1 個をランダムに**選ぶ（最早空きを順に引くと 0→1→2… の階段に見える）。
     * 空なら null（満杯なら出さない＝次の脈待ち）。
     */
    fun pickLane(
        free: List<Int>,
        rnd: () -> Double,
    ): Int? {
        if (free.isEmpty()) return null
        val i = floor(rnd() * free.size).toInt()
        return free[min(i, free.size - 1)]
    }
}
