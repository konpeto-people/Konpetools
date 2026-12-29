/**
 * 画面共有のシグナリング（M26・P2-6/P2-7。React 版 `share.ts` の移植・橋 `RtcGlue` の上）。
 * **映像はここを通らない** — WebRTC で司会と上映を直結し、運ぶのは SDP と candidate だけ。
 *
 * plan §2.4 の手順どおり **司会 = offerer / 上映 = recvonly**（sendrecv に寄ると accept で
 * 映像が止まる Safari 事故を踏まないため）。`local` を渡すと司会側（offer 交渉・2.5Mbps cap）、
 * 空なら上映側（answer）になる。
 *
 * 橋の教訓（F-KJS §4-1・Spike の rtc 実測）: **offer 差し替えは PC を捨てて再造作**、
 * remoteDescription 前に届いた candidate は溜めて `drain` で流す（ICE が永遠に張れない）。
 * React の `onnegotiationneeded` は橋に無いので、司会側は **start 直後に明示 `startOffer()`**、
 * `ready`/ICE 死では `renegotiate()`（iceRestart）で投げる。
 */
package app.konpeto.konpetools.web

import app.konpeto.konpetomoide.webapp.async.launch
import app.konpeto.konpetomoide.webapp.js.MediaStreamHandle
import app.konpeto.konpetomoide.webapp.js.RtcHandle
import app.konpeto.konpetomoide.webapp.js.addIceCandidate
import app.konpeto.konpetomoide.webapp.js.addLocalStream
import app.konpeto.konpetomoide.webapp.js.addRecvOnlyVideo
import app.konpeto.konpetomoide.webapp.js.capMaxBitrate
import app.konpeto.konpetomoide.webapp.js.createAnswer
import app.konpeto.konpetomoide.webapp.js.createOffer
import app.konpeto.konpetomoide.webapp.js.createPeer
import app.konpeto.konpetomoide.webapp.js.jsJsonParse
import app.konpeto.konpetomoide.webapp.js.jsJsonStringify
import app.konpeto.konpetomoide.webapp.js.onConnectionStateChange
import app.konpeto.konpetomoide.webapp.js.onIceCandidate
import app.konpeto.konpetomoide.webapp.js.onTrack
import app.konpeto.konpetomoide.webapp.js.setRemote
import kotlin.js.JsAny

/** remoteDescription 前にためる candidate の上限（React `share.ts` と同じ）。 */
private const val SIGNAL_QUEUE_MAX = 50

/** 共有の帯域上限（plan §5）。localhost 相手でもエンコード負荷を下げる（上映は弾幕も描画する）。 */
private const val MAX_BITRATE = 2_500_000.0

/** 共有 handshake の相手種別（wire 値）。 */
object SharePeers {
    const val HOST: String = "host"
    const val DISPLAY: String = "display"
}

/**
 * signal を 1 個投げる。**失敗しても何もしない** — ICE は自分で次の candidate を出すし、
 * 待受け（watchdog）が finally で error にする（React `sendSignal` と同じ潔さ）。
 * body は文字列組み立て（plate 化け回避・kb §16）。`candidate` は JSON 実体そのまま埋める。
 */
fun sendShareSignal(
    path: String,
    token: String?,
    to: String,
    type: String,
    sdp: String? = null,
    candidate: JsAny? = null,
) {
    val head = """{"to":"$to","type":"$type""""
    val body = when {
        sdp != null -> """$head,"sdp":"${jsonEscape(sdp)}"}"""
        candidate != null -> "$head,\"candidate\":${jsJsonStringify(candidate)}" + "}"
        else -> "$head}"
    }
    launch { post(path, body, token) }
}

/**
 * 共有セッション。`local` を渡すと司会（offerer）、空なら上映（recvonly/answer 側）。
 * `handle` に SSE の signal フレームをそのまま流す。
 */
class ShareSession(
    /** 司会だけ渡す（この track を送る）。上映は null */
    private val local: MediaStreamHandle? = null,
    private val onSignal: (type: String, sdp: String?, candidate: JsAny?) -> Unit = { _, _, _ -> },
    /** 上映だけ呼ばれる */
    private val onRemote: (MediaStreamHandle) -> Unit = {},
    private val onIce: (state: String) -> Unit = {},
) {
    private var closed = false
    private var remoteSet = false
    private var capped = false // cap は**繋がってから**掛ける（交渉前の setParameters は encodings が空）
    private val queue = mutableListOf<JsAny>()
    private var pc: RtcHandle? = build()

    private fun build(): RtcHandle? {
        // iceServers なし。**司会と上映は同じ Mac で開く運用**なので host candidate で足りる
        // （spike 実測: LAN IP 越し・ブラウザ違いだと mDNS が解れず ICE が通らなかった）
        val p = createPeer("""{"iceServers":[]}""") ?: return null
        val senderSide = local != null
        if (local != null) {
            p.addLocalStream(local)
        } else {
            p.addRecvOnlyVideo()
            p.onTrack { stream -> onRemote(stream) }
        }
        p.onIceCandidate { json ->
            val cv = jsJsonParse(json) ?: return@onIceCandidate
            onSignal("ice", null, cv)
        }
        p.onConnectionStateChange { state ->
            // 上限は繋がってから。対応していなければ素で流す（失敗黙って無視）
            if (senderSide && !capped && state == "connected") {
                capped = true
                launch { runCatching { capMaxBitrate(p, MAX_BITRATE) } }
            }
            onIce(state)
        }
        return p
    }

    /** remoteDescription 前に溜まった candidate を流す（出さないと ICE が永遠に張れない）。 */
    private suspend fun drain() {
        val handle = pc ?: return
        while (queue.isNotEmpty()) {
            val c = queue.removeAt(0)
            runCatching { addIceCandidate(handle, jsJsonStringify(c) ?: "") }
        }
    }

    /** offer を作って投げる（司会側のみ）。橋に `onnegotiationneeded` が無いので明示で呼ぶ。 */
    private suspend fun negotiate(restart: Boolean) {
        if (closed || local == null) return
        val p = pc ?: return
        val sdp = runCatching { createOffer(p, iceRestart = restart) }.getOrNull()
        if (sdp == null) {
            onIce("negotiate-failed") // React の negotiate 失敗ログ相当（画面には出さない）
            return
        }
        remoteSet = false // 新しい交渉では相手の answer を待ち直す（candidate は queue で待つ）
        queue.clear()
        onSignal("offer", sdp, null)
    }

    /** 共有開始直後の 1 本目（iceRestart なし）。司会の startShare から呼ぶ。 */
    fun startOffer() {
        launch { negotiate(restart = false) }
    }

    /** offer を投げ直す。上映リロード後の `ready`・ICE 死の自癒経路。 */
    fun renegotiate() {
        launch { negotiate(restart = true) }
    }

    /** 相手から届いた signal をさばく（上映=offer/ice、司会=answer/ice/ready）。 */
    suspend fun handle(
        type: String,
        sdp: String?,
        candidate: JsAny?,
    ) {
        if (closed) return
        val r = runCatching {
            when (type) {
                "offer" -> {
                    // 司会がリロードして新しい offer を投げてきた → 古い PC は捨てて受け直す
                    // （映像が復活する唯一の道・P11/P23 自癒経路の橋版）
                    if (remoteSet) {
                        pc?.close()
                        pc = build()
                        remoteSet = false
                        queue.clear()
                    }
                    val p = pc ?: return
                    if (!setRemote(p, "offer", sdp ?: "")) return
                    remoteSet = true
                    drain()
                    val ans = createAnswer(p)
                    if (ans != null) onSignal("answer", ans, null)
                }
                "answer" -> {
                    val p = pc ?: return
                    if (setRemote(p, "answer", sdp ?: "")) {
                        remoteSet = true
                        drain()
                    }
                }
                "ice" -> {
                    if (!remoteSet || candidate == null) {
                        if (candidate != null && queue.size < SIGNAL_QUEUE_MAX) queue.add(candidate)
                        return
                    }
                    val p = pc ?: return
                    runCatching { addIceCandidate(p, jsJsonStringify(candidate) ?: "") }
                }
                // 上映が（再）読み込みされた合図。待っていたのは司会なので offer を投げ直す
                "ready" -> if (local != null) renegotiate()
            }
        }
        // 相手が作っている最中など。ICE は勝手に立て直すのでここは黙る（plan §2.4: 順番崩れ）
        if (r.isFailure) onIce("signal-error")
    }

    fun close() {
        closed = true
        queue.clear()
        pc?.close()
        pc = null
    }
}
