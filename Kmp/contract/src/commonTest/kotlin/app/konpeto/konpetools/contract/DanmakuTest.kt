/**
 * `Danmaku` 純ロジックの検査（React 版 `danmaku.test.ts` 377 行の 1:1 ポート・M26 P2-2）。
 *
 * 「重ならない」「込み合いで落とす」「拍手は機械的でなく密」は**画面の品質契約**。
 * 仮想時刻で回すので DOM 不要（元テストと同じ設計）。元テストの★印は据え置く。
 */
package app.konpeto.konpetools.contract

import kotlin.math.abs
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import app.konpeto.konpetools.contract.Danmaku as D

private fun item(n: Int): Item =
    Item(id = "c_$n", seq = n, kind = ItemKinds.COMMENT, text = "コメント $n", nickname = "", createdAt = n.toDouble())

class LaneCountTest {
    @Test
    fun 高さ56pxで1枚_0以下でも1は割らない_10で頭打ち() {
        assertEquals(1, D.laneCount(0.0))
        assertEquals(1, D.laneCount(-100.0))
        assertEquals(1, D.laneCount(55.0))
        assertEquals(2, D.laneCount(112.0))
        assertEquals(10, D.laneCount(648.0)) // 1080 の 60% 領域 → 頭打ち
    }
}

class LanesTest {
    @Test
    fun 空のレーンを優先し_埋まっているレーンは次に空く時刻まで選ばない() {
        val lanes = D.Lanes(2)
        assertEquals(D.Lanes.LaneAt(0, 1000.0), lanes.next(1000.0))
        lanes.occupy(0, 1000.0, 7.5) // → freeAt[0] = 8500
        assertEquals(D.Lanes.LaneAt(1, 1000.0), lanes.next(1000.0)) // 空いている方へ
        lanes.occupy(1, 1000.0, 3.0) // → freeAt[1] = 4000
        assertEquals(D.Lanes.LaneAt(1, 4000.0), lanes.next(1000.0)) // 最早の空きを待つ
        assertEquals(D.Lanes.LaneAt(1, 9000.0), lanes.next(9000.0)) // どちらも空いたので、一番長く空いている方
    }

    @Test
    fun resetですぐ打てる状態に戻る() {
        val lanes = D.Lanes(2)
        lanes.occupy(0, 0.0, 30.0)
        lanes.occupy(1, 0.0, 30.0)
        lanes.reset()
        assertEquals(D.Lanes.LaneAt(0, 0.0), lanes.next(0.0))
    }

    @Test
    fun countは1未満にならない() {
        assertEquals(1, D.Lanes(0).count)
    }
}

class EnqueueTest {
    @Test
    fun QUEUE_MAXを超えたら古い方を捨てる() {
        val first = (0 until D.QUEUE_MAX).map { item(it) }
        val next = D.enqueue(first, listOf(item(999), item(998)))
        assertEquals(D.QUEUE_MAX, next.size)
        assertEquals("c_998", next.last().id)
        assertEquals("c_2", next[0].id) // 先頭 2 件が落ちた
    }

    @Test
    fun 上限未満ならそのまま積む() {
        assertEquals(2, D.enqueue(listOf(item(0)), listOf(item(1))).size)
    }
}

// --- 弾幕の込み合い（plan-display.md の完了条件を DOM なしの仮想時刻で再現する）---

private const val STAGE_WIDTH = 1920.0
private const val STAGE_HEIGHT = 648.0 // 1080 の 60%
private const val CHAR_PX = 34.0 // styles.css の .danmaku-item と揃える

private fun textWidth(
    chars: Int,
    nickname: Boolean,
) = chars * CHAR_PX + if (nickname) 70.0 else 0.0

private fun holdMs(chars: Int) = ((textWidth(chars, true) + D.LANE_GAP_PX) / D.FLIGHT_SPEED) * 1000.0

private fun flightMs(chars: Int) = ((textWidth(chars, true) + STAGE_WIDTH) / D.FLIGHT_SPEED) * 1000.0

private class Flight(val lane: Int, val start: Double, val end: Double, val hold: Double)

/**
 * `createDanmaku` の flush と同じ手順（`lanes.next` → 空きがなければ諦める → `shift` → `occupy`）を
 * 仮想時刻で回す。`simulate`（本物コメント）と `clapRun`（拍手）が**同じ割当順序**を通るように 1 本にしてある
 */
private fun pumpComments(
    lanes: D.Lanes,
    queue: ArrayDeque<Item>,
    now: Double,
    chars: Int,
    sink: (lane: Int, at: Double) -> Unit,
) {
    while (queue.isNotEmpty()) {
        val (lane, at) = lanes.next(now)
        if (at > now) break // 全部埋まっている → 次の tick まで待つ
        queue.removeFirst()
        lanes.occupy(lane, at, holdMs(chars) / 1000.0)
        sink(lane, at)
    }
}

/** createDanmaku の flush と同じ手順を、DOM なしの仮想時刻で回す */
private fun simulate(
    count: Int,
    everyMs: Int,
    chars: Int,
): Triple<List<Flight>, Int, Int> {
    val lanes = D.Lanes(D.laneCount(STAGE_HEIGHT))
    val flights = mutableListOf<Flight>()
    // pumpComments が shift で減らす**同一の器**をまたぐこと（TS の in-place 変異と同じ・
    // 写しを渡すと消費が保存されず同じ弾幕が二重に飛ぶ）
    val queue = ArrayDeque<Item>()
    var dropped = 0
    var arrived = 0

    var now = 0.0
    val until = (count - 1) * everyMs + flightMs(chars) + 1000.0
    while (now <= until) {
        val incoming = mutableListOf<Item>()
        while (arrived < count && arrived * everyMs <= now) incoming += item(arrived++)
        val before = queue.size + incoming.size
        val capped = D.enqueue(queue.toList(), incoming)
        dropped += before - capped.size
        queue.clear()
        queue.addAll(capped)

        pumpComments(lanes, queue, now, chars) { lane, at ->
            flights += Flight(lane, at, at + flightMs(chars), holdMs(chars))
        }
        now += 100.0
    }
    return Triple(flights, dropped, arrived)
}

/** 同じレーンで、前が「画面を出きって + 余白ぶん進む」前に次を出していないか */
private fun collisions(flights: List<Flight>): Int {
    var bad = 0
    val byLane = flights.groupBy { it.lane }
    for (lane in byLane.values) {
        val sorted = lane.sortedBy { it.start }
        for (i in 1 until sorted.size) {
            val prev = sorted[i - 1]
            if (sorted[i].start < prev.start + prev.hold - 1) bad++
        }
    }
    return bad
}

/** 画面上に同時に存在する弾幕ノードのピーク（＝放置すると増える DOM 量の上限） */
private fun peakNodes(flights: List<Flight>): Int {
    val marks = flights.flatMap { listOf(it.start, -it.end) }.sortedBy { abs(it) }
    var live = 0
    var peak = 0
    for (mark in marks) {
        live += if (mark > 0) 1 else -1
        peak = max(peak, live)
    }
    return peak
}

class CongestionTest {
    @Test
    fun 現実的な負荷は落としゼロで流れ_同一レーンで重ならない() {
        val (flights, dropped, arrived) = simulate(60, 1000, 14)
        assertEquals(60, arrived)
        assertEquals(0, dropped)
        assertEquals(60, flights.size)
        assertEquals(0, collisions(flights))
    }

    @Test
    fun burstでも重ならず_同時ノードは2レーン分を超えない() {
        val (flights, dropped, lanes) = simulate(300, 200, 30) // 最長 30 字の最悪ケース
        assertEquals(0, collisions(flights))
        assertTrue(peakNodes(flights) <= lanes * 2)
        // 処理能力を超えた分は古い方から捨てて、画面が詰まるのを防ぐ
        assertTrue(dropped > 0)
    }

    @Test
    fun 処理能力_10レーンで毎秒約1_9件_14字_約1_3件_30字() {
        fun capacity(chars: Int) = (D.laneCount(STAGE_HEIGHT) * 1000.0) / holdMs(chars)

        // TS の toFixed(1) と同じ丸めで比較（1.949→"1.9" / 1.274→"1.3"）
        fun fixed1(x: Double) = (kotlin.math.round(x * 10.0) / 10.0).toString()

        assertEquals("1.9", fixed1(capacity(14)))
        assertEquals("1.3", fixed1(capacity(30)))
    }
}

// --- 拍手（doc/plan-applause.md §4）--------------------------------------

/** テスト用の決定的な乱数（Lehmer LCG）。同じ並ぶ順が再現できること自体に検査の意味がある */
private fun prng(seed: Int): () -> Double {
    var s = seed.toLong()
    return {
        s = (s * 16807) % 2147483647
        s / 2147483647.0
    }
}

/** 実際の flush（本物 → 拍手の順 / 脈の抽選 / 空き縦スロットからランダム / 速さも抽選）を DOM なしで回す */
private class Bullet0(val at: Double, val chars: Int, val row: Int, val speed: Double)

private class ClapResult(val held: List<Bullet0>, val commentAt: Double, val arrivedAt: Double)

private fun clapRun(
    seconds: Int,
    onComment: ((Double) -> List<Item>)? = null,
): ClapResult {
    val rnd = prng(7)
    val lanes = D.Lanes(D.laneCount(STAGE_HEIGHT))
    val rows = D.clapRows(STAGE_HEIGHT)
    val held = mutableListOf<Bullet0>()
    var queue: ArrayDeque<Item> = ArrayDeque()
    var nextAt = 0.0
    var arrivedAt = -1.0
    var commentAt = -1.0

    var now = 0.0
    while (now <= seconds * 1000.0) {
        val incoming = onComment?.invoke(now) ?: emptyList()
        if (incoming.isNotEmpty() && arrivedAt < 0) {
            arrivedAt = now
            queue = ArrayDeque(D.enqueue(queue.toList(), incoming))
        }
        pumpComments(lanes, queue, now, 14) { _, _ -> commentAt = now }
        if (D.clapGap(queue.size, true) && now >= nextAt) {
            val pulse = D.clapPulse(rnd)
            nextAt = now + pulse.gapMs
            // 実装と同じ: 縦は 17px 刻み。コメントの飛んでいるレーンの高さだけ避ける
            val pool = D.freeRows(rows, lanes.free(now), lanes.count).toMutableList()
            for (i in 0 until pulse.beats) {
                if (pool.isEmpty()) break
                val row = D.pickLane(pool, rnd) ?: break
                pool.removeAt(pool.indexOf(row))
                held += Bullet0(at = now, chars = D.clapBeat(rnd).length, row = row, speed = D.clapSpeed(rnd))
            }
        }
        now += 100.0
    }
    return ClapResult(held, commentAt, arrivedAt)
}

/**
 * 縦（34px）も横（本文の幅）も被っている組の数＝**画面で実際に重なって見える**件数。
 * 縦スロットは 17px 刻みなので、上下 1 スロット違いなら文字は必ず重なる
 */
private fun clapOverlaps(
    held: List<Bullet0>,
    untilMs: Double,
): Int {
    fun pos(h: Bullet0, t: Double) = ((t - h.at) / 1000.0) * h.speed // 右端から進んだ距離
    var hits = 0
    var t = 0.0
    while (t <= untilMs) {
        val alive = held.filter { pos(it, t) >= 0 && pos(it, t) < STAGE_WIDTH }
        for (i in alive.indices) {
            for (j in i + 1 until alive.size) {
                val a = alive[i]
                val b = alive[j]
                if (abs(a.row - b.row) * D.CLAP_ROW_H >= D.CLAP_H) continue // 縦に離れている
                if (abs(pos(a, t) - pos(b, t)) < max(a.chars, b.chars) * CHAR_PX) hits++
            }
        }
        t += 500.0
    }
    return hits
}

/**
 * 同じ高さで**後発が先行を追い越す**組の数。速さが一定なら 0 になる（並んだまま交差しない＝
 * 「等間隔に敷き詰めた帯」）。速さを抽選にするのはこれがあるから
 */
private fun clapOvertakes(held: List<Bullet0>): Int {
    var n = 0
    for (row in held.map { it.row }.toSet()) {
        val bs = held.filter { it.row == row }.sortedBy { it.at }
        for (i in bs.indices) {
            for (j in i + 1 until bs.size) if (bs[j].speed > bs[i].speed) n++
        }
    }
    return n
}

class ClapTest {
    @Test
    fun 抽選_8を2から16個_平均9は指定の888888888から動かさない() {
        assertEquals("8".repeat(D.CLAP_MIN), D.clapBeat { 0.0 })
        assertEquals("8".repeat(D.CLAP_MAX), D.clapBeat { 0.999999 })
        assertEquals(9.0, (D.CLAP_MIN + D.CLAP_MAX) / 2.0, 0.0) // 元の指定長から平均を動かさない
    }

    @Test
    fun 一脈の抽選_同時1から4本_間隔は右下がり() {
        val zero = D.clapPulse { 0.0 }
        assertEquals(D.CLAP_BEATS_MIN, zero.beats)
        assertEquals(D.CLAP_GAP_MIN, zero.gapMs, 0.0)
        assertEquals(D.CLAP_BEATS_MAX, D.clapPulse { 0.999999 }.beats)
        assertTrue(D.clapPulse { 0.999999 }.gapMs > D.CLAP_GAP_MAX - 1)
        // rnd=0.5 で間隔が範囲の半分より手前に来る = 連打はたいてい詰まっていて、たまにひと呼吸あむ。
        // 一様分布ならちょうど半分になり、そこが「等間隔に見える」側
        assertTrue(D.clapPulse { 0.5 }.gapMs < D.CLAP_GAP_MIN + (D.CLAP_GAP_MAX - D.CLAP_GAP_MIN) / 2)
    }

    @Test
    fun 星_速さを本ごとに抽選する() {
        assertEquals(D.CLAP_FLIGHT_SPEED * D.CLAP_SPEED_MIN, D.clapSpeed { 0.0 }, 1e-9)
        assertEquals(D.CLAP_FLIGHT_SPEED * D.CLAP_SPEED_MAX, D.clapSpeed { 0.999999 }, 1e-3)
        assertTrue(D.CLAP_SPEED_MIN < 1)
        assertTrue(D.CLAP_SPEED_MAX > 1)
        // 一番遅い 8 でもコメント（200px/秒）より速い = 拍手が発言の流れに遅れない
        assertTrue(D.CLAP_FLIGHT_SPEED * D.CLAP_SPEED_MIN > D.FLIGHT_SPEED)
    }

    @Test
    fun 星_縦は17px刻み_弾幕領域で37通り() {
        assertEquals(D.CLAP_H / 2, D.CLAP_ROW_H, 0.0) // 隣り合うスロットの 8 は必ず縦に重なる
        assertEquals(37, D.clapRows(STAGE_HEIGHT))
        // ユーザーの指摘「縦の行数が少なくてランダム感がない」の本体。レーン 10 通りの 3 倍以上
        assertTrue(D.clapRows(STAGE_HEIGHT) > D.laneCount(STAGE_HEIGHT) * 3)
        assertEquals(1, D.clapRows(D.CLAP_H)) // 高さが 1 文字ぶんしかなくても 1 段は出る
        assertEquals(1, D.clapRows(0.0)) // 高さが 0 でも割らない・0 にならない（`pickLane` が空にならない）
    }

    @Test
    fun 星_コメントの飛んでいるレーンの高さだけ避ける() {
        val lanes = D.Lanes(D.laneCount(STAGE_HEIGHT))
        val total = D.laneCount(STAGE_HEIGHT)
        assertEquals(D.clapRows(STAGE_HEIGHT), D.freeRows(D.clapRows(STAGE_HEIGHT), lanes.free(0.0), total).size) // 空画面なら全スロット使える
        // レーン 0（0〜56px）に発言が飛んでいる → 文字が掛かる 0〜3 段は使えない。4 段目（68px）から
        lanes.occupy(0, 0.0, 5.0)
        val free = D.freeRows(D.clapRows(STAGE_HEIGHT), lanes.free(0.0), total)
        assertEquals(4, free[0])
        assertFalse(3 in free)
        // 全レーンが埋まっても、レーンの外（弾幕領域の最下部）は常に使える＝拍手が完全に止まらない
        for (lane in 0 until total) lanes.occupy(lane, 0.0, 5.0)
        val bottom = D.freeRows(D.clapRows(STAGE_HEIGHT), lanes.free(0.0), total)
        assertTrue(bottom.isNotEmpty())
        assertTrue(bottom.all { it * D.CLAP_ROW_H >= total * D.LANE_H })
    }

    @Test
    fun 星_空き一覧からは毎回ランダムに1個() {
        val lanes = D.Lanes(10)
        lanes.occupy(0, 0.0, 3.0)
        lanes.occupy(1, 0.0, 3.0)
        val free = lanes.free(0.0)
        assertEquals(listOf(2, 3, 4, 5, 6, 7, 8, 9), free)
        assertEquals(2, D.pickLane(free) { 0.0 })
        assertEquals(6, D.pickLane(free) { 0.5 })
        assertEquals(9, D.pickLane(free) { 0.9999 })
        assertEquals(null, D.pickLane(emptyList()) { 0.0 }) // 満杯なら出さない（次の脈待ち）
    }

    @Test
    fun 星_機械的でない上に密_毎秒12本を下回らず_8は縦にも横にも重なっている() {
        val held = clapRun(60).held
        // 変更前（レーンを予約して 1 本ずつ）は毎秒 2.6 本が天井。予約を外したので脈の速さで決まる
        assertTrue(held.size / 60.0 > 12)
        assertTrue(held.map { it.chars }.toSet().size >= 8) // 8 の個数が 8 種類以上
        assertTrue(held.map { it.row }.toSet().size > 30) // 縦位置も 30 通り以上使っている
        val gaps = held.drop(1).mapIndexed { i, h -> h.at - held[i].at }
        assertTrue(gaps.max()!! - gaps.min()!! >= 200) // 等間隔なら 0
        assertTrue(gaps.toSet().size >= 3) // 飛んでくる間隔が何通りもある
        assertEquals(0.0, gaps.min()!!, 0.0) // 1 脈で複数本が同時に叩かれる
        assertTrue(clapOverlaps(held, 60_000.0) > 100) // 縦にも横にも被りが日常的に起きる
        assertTrue(clapOvertakes(held) > held.size) // 追い越しが日常的に（1 本に 1 回以上）
    }

    @Test
    fun 星_速さが一定だったら交差しない() {
        val fixed = clapRun(60).held.map { Bullet0(it.at, it.chars, it.row, D.CLAP_FLIGHT_SPEED) }
        assertEquals(0, clapOvertakes(fixed)) // 同じ速さだと並んだまま。速さを抽選にして初めて交差する
    }

    @Test
    fun 星_拍手の最中に届いたコメントは次のtickでそのまま出る() {
        // 拍手を queue に積む／レーンを予約する実装だと、コメントは最大 QUEUE_MAX 本ぶん（毎秒 1.9 件で
        // ≈26 分）後ろに並んで「書き込んでも映らない画面」になる。→ どちらも通さない
        val r = clapRun(20) { now -> if (now == 5_000.0) listOf(item(1)) else emptyList() }
        assertTrue(r.held.isNotEmpty()) // 拍手が飛び交っている最中に届いた
        assertEquals(0.0, r.commentAt - r.arrivedAt, 0.0)
        assertFalse(D.clapGap(1, true)) // 並んでいるあいだ拍手は休む
    }

    @Test
    fun 拍手をやめると新規出演が止まる() {
        assertTrue(D.clapGap(0, true))
        assertFalse(D.clapGap(0, false)) // 離した瞬間
        assertFalse(D.clapGap(D.QUEUE_MAX, true))
    }
}

class LabelTest {
    @Test
    fun onairLabelは語彙3種() {
        assertEquals("議題", onairLabel(OnairKinds.TOPIC))
        assertEquals("質問", onairLabel(OnairKinds.QUESTION))
        assertEquals("目次", onairLabel(OnairKinds.TOC))
        assertContains(Evt.ALL_IN_ORDER, Evt.HEARTBEAT)
    }
}
