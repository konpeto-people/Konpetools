/**
 * 弾幕 DOM エンジン（M26・P2-6。React 版 `danmaku.ts` の `createDanmaku` の移植）。
 *
 * 純ロジック（レーン割り当て・込み合い・拍手の抽選）は `:contract` の `Danmaku` にある
 * （`DanmakuTest` が 1:1 の検査本体）。ここはその **DOM 側**だけで、移動は CSS animation 任せ。
 * React との違いは reconciler が無いこと — spawn した node は自分で `animationend` と
 * 保険タイマーで消す（放置すると 2 時間で落ちるという教訓は同じ）。
 */
package app.konpeto.konpetools.web

import app.konpeto.konpetools.contract.Danmaku
import app.konpeto.konpetools.contract.Item
import app.konpeto.konpetomoide.webapp.dom.clearChildren
import app.konpeto.konpetomoide.webapp.js.afterMillis
import app.konpeto.konpetomoide.webapp.js.cancelAfter
import app.konpeto.konpetomoide.webapp.js.nowMillis
import kotlinx.browser.document
import org.w3c.dom.HTMLElement
import kotlin.js.JsAny

/** `Math.random()`（抽選は contract 純関数が `rnd` を引数に受ける形・ここでは供給だけ）。 */
private fun mathRandom(): Double = js("Math.random()")

/** 1 本出すときの中身。React の `Bullet` 対応（拍手は `clap`/`speed` を足した 1 形）。 */
private class Bullet(
    val id: String,
    val text: String,
    val nick: String? = null,
    val clap: Boolean = false,
    val speed: Double? = null,
)

/**
 * `root`（`div.danmaku-stage`）に弾幕を流すエンジン。
 *
 * @param root 弾幕親（lanes/rows は**生成時の高さで確定** — 上映中に窓サイズを変えても再計算しない
 *   という React 版同样的 ponytail 判断を維持）
 */
class DanmakuEngine(private val root: HTMLElement) {
    private val lanes = Danmaku.Lanes(Danmaku.laneCount(root.clientHeight.toDouble()))
    private val rows = Danmaku.clapRows(root.clientHeight.toDouble())
    private val queue = ArrayDeque<Item>()
    private var paused = false
    private var clapping = false
    private var clapSeq = 0
    private var clapNextAt = 0.0
    private var alive = true
    private var timer = 0

    /** 1 本出す。縦は px で受け取る（コメント=レーン、拍手=17px 刻みの任意の高さ）。 */
    private fun spawn(
        b: Bullet,
        top: Double,
        at: Double,
        reserveLane: Int? = null,
    ) {
        val node = document.createElement("div").unsafeCast<HTMLElement>()
        node.className = "danmaku-item"
        node.setAttribute("data-id", b.id)
        if (b.clap) node.setAttribute("data-clap", "1") // 配色だけ変える（--accent）。書式はコメントと同じ
        node.style.top = "${top}px"

        b.nick?.let { nick ->
            val n = document.createElement("span").unsafeCast<HTMLElement>()
            n.className = "danmaku-nick"
            n.textContent = nick
            node.appendChild(n)
        }
        val text = document.createElement("span").unsafeCast<HTMLElement>()
        text.textContent = b.text
        node.appendChild(text)

        node.style.visibility = "hidden" // はみ出し判定に幅が要る。画面外（left:100%）なので見えない
        root.appendChild(node)

        val travel = root.clientWidth + node.offsetWidth
        val speed = b.speed ?: Danmaku.FLIGHT_SPEED // 拍手は本ごとに速さが違う（→ 追い越しと重なりが見える）
        val duration = travel / speed
        node.style.setProperty("--travel", "${-travel}px")
        node.style.animationDuration = "${duration}s"
        node.style.visibility = ""

        // **レーンを予約するのはコメントだけ**（コメント同士は絶対に重ねない）。拍手は予約しないので
        // 同じ高さに何本でも重ねられる＝速さ違いで交差して「沢山の拍手」に見える。
        if (reserveLane != null) {
            lanes.occupy(reserveLane, at, (node.offsetWidth + Danmaku.LANE_GAP_PX) / speed)
        }
        node.addEventListener("animationend") { node.remove() } // 放置すると 2 時間で落ちる
        // animationend が来ない場合の保険（削除は冪等）
        afterMillis(((duration + 5.0) * 1000.0).toInt()) { node.remove() }
    }

    private fun flush() {
        if (paused) return // 今流れているものだけ出し切る。止めている間の新着は溜めない
        val now = nowMillis()
        while (queue.isNotEmpty()) {
            val (lane, at) = lanes.next(now)
            if (at > now) break
            val item = queue.removeFirst()
            spawn(
                Bullet(id = item.id, text = item.text, nick = item.nickname.ifEmpty { null }),
                lane * Danmaku.LANE_H,
                at,
                lane, // コメントはレーンを予約する（拍手は渡さない＝重ねてよい）
            )
        }
        // 拍手。**本物コメントが並んでいないあいだだけ**、抽選した「脈」ごとに 1〜4 本を
        // コメントの飛んでいない高さへ（抽選の中身は contract 純関数・rnd 消費順も TS と同一）
        if (Danmaku.clapGap(queue.size, clapping) && now >= clapNextAt) {
            val pulse = Danmaku.clapPulse(::mathRandom)
            clapNextAt = now + pulse.gapMs
            val pool = Danmaku.freeRows(rows, lanes.free(now), lanes.count).toMutableList()
            for (i in 0 until pulse.beats) {
                val row = Danmaku.pickLane(pool, ::mathRandom) ?: break
                // 同じ脈で同じ高さに 2 本重ねても開始位置が同じで無駄なので、脈の中では 1 回だけ
                pool.remove(row)
                spawn(
                    Bullet(
                        id = "clap_${++clapSeq}",
                        text = Danmaku.clapBeat(::mathRandom),
                        clap = true,
                        speed = Danmaku.clapSpeed(::mathRandom),
                    ),
                    row * Danmaku.CLAP_ROW_H,
                    now,
                )
            }
        }
    }

    init {
        // flush 周期（100ms）。React の setInterval 相当を afterMillis の再利用で回す
        fun tick() {
            if (!alive) return
            flush()
            timer = afterMillis(Danmaku.FLUSH_MS) { tick() }
        }
        tick()
    }

    fun push(items: List<Item>) {
        if (paused) return
        // 上限と「溢れたら古い方を捨てる」は contract の 1 本（散在実装を作らない）
        val next = Danmaku.enqueue(queue.toList(), items)
        queue.clear()
        queue.addAll(next)
    }

    fun hide(id: String) {
        // サーバ id は base64url 語彙（セレクタ escape 不要の実測範囲）。壊れても黙って当たらないだけ
        runCatching { root.querySelector("[data-id=\"$id\"]")?.remove() }
    }

    fun clear() {
        root.clearChildren()
        queue.clear()
        lanes.reset()
    }

    fun setPaused(next: Boolean) {
        paused = next
        if (!next) flush()
    }

    fun setClap(on: Boolean) {
        clapping = on
        if (!on) return
        clapNextAt = 0.0 // 押し始めた瞬間に 1 本目が出る（前回の待合を持ち越さない）
        flush() // ⏸ 中なら flush 自身が何もしない
    }

    fun destroy() {
        alive = false
        if (timer != 0) cancelAfter(timer)
        clear() // React の destroy と同じ（全消し + queue 空）。lanes.reset は実害なしの付随
    }
}
