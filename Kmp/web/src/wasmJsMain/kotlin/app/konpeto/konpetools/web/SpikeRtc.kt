/**
 * **P1 橋実走スパイク B3 — WebRTC 編**（Spike.kt から分割・`doc/plan-presentation-wasm-dom.md` P1）。
 *
 * 司会=送り主（getDisplayMedia→offer→connected→cap）と上映=recvonly（ready→offer 受診→
 * answer→track→first frame）の橋実走。F-KJS §4-1 教訓の再発実測: candidate キュー・
 * offer 差し替え再造作・iceRestart・connected 後 capMaxBitrate。
 * 本番画面には一株も移植しない — 移植するのは「判明した形」だけ（Spike.kt と同じ約束）。
 */
package app.konpeto.konpetools.web

import app.konpeto.konpetools.contract.Contract
import app.konpetolin.async.launch
import app.konpetolin.js.*
import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.HTMLElement
import kotlin.js.JsAny

private external interface SignalPlate : JsAny {
    var to: String?
    var type: String?
    var sdp: String?
    var candidate: JsAny?
}

private external interface SignalView : JsAny {
    val type: String?
    val from: String?
    val sdp: String?
    val candidate: JsAny?
}

private external interface StateView : JsAny {
    val state: String?
}

private external interface VideoPlate : JsAny {
    var srcObject: JsAny?
    val videoWidth: Int
}

private fun sendSignal(
    path: String,
    to: String,
    type: String,
    sdp: String? = null,
    candidate: JsAny? = null,
) {
    val body = jsJsonParse("{}")?.unsafeCast<SignalPlate>() ?: return
    body.to = to
    body.type = type
    body.sdp = sdp
    body.candidate = candidate
    val json = jsJsonStringify(body) ?: return
    launch { apiPost(path, tok, json) }
}

/** remoteDescription 前に届いた candidate を溜める皿（Spike 版・drain でまとめて流す）。 */
private class CandQueue {
    private val items = mutableListOf<JsAny?>()

    fun push(c: JsAny?) {
        if (items.size < 50) items += c
    }

    // suspend ラムダを受け取る口は SAM 変換できない（実測）ので、drain 自身を suspend にする
    suspend fun drain(add: suspend (JsAny?) -> Unit) {
        val cur = items.toList()
        items.clear()
        cur.forEach { add(it) }
    }
}

/** 司会（送り主）: getDisplayMedia→start→offer(iceRestart)→answer→connected→cap→再造作ボタン。 */
internal fun hostMode() {
    val root = document.getElementById("root") ?: return
    say("H", "司会スパイク（contract=${Contract.MARKER}）— [共有開始] を押して")
    val btn = document.createElement("button").unsafeCast<HTMLElement>()
    btn.id = "btn-share"
    btn.textContent = "共有開始"
    root.appendChild(btn)
    val btn2 = document.createElement("button").unsafeCast<HTMLElement>()
    btn2.id = "btn-rebuild"
    btn2.textContent = "offer 差し替え再造作"
    root.appendChild(btn2)

    var pc: RtcHandle? = null
    var cand = CandQueue()
    var remoteSet = false
    var offerSent = false
    var capped = false

    btn.onclick = {
        launch {
            // ★headless 実測: `--auto-select-desktop-capture-source` を渡しても getDisplayMedia は
            // **無期限 pending**（headless に取れる display が無い）。橋の RTC 経路そのものは
            // fake device（`?fake=1`・`--use-fake-device-for-media-stream`）で同一通路なので、
            // headless 検査は fake、**実ピッカー（auto-select 含む）は P3 実機 GUI 項目**へ回す。
            val fake = qp["fake"] == "1"
            val stream =
                if (fake) {
                    getUserMedia("""{"video":true,"audio":false}""")
                } else {
                    getDisplayMedia(
                        """{"video":{"width":{"ideal":1280},"height":{"ideal":720},"frameRate":{"ideal":30},"audio":false},"audio":false}""",
                    )
                }
            if (stream == null) {
                say("H-FAIL", if (fake) "getUserMedia(fake) null" else "getDisplayMedia null（許可 or auto-select を確認）")
                return@launch
            }
            setContentHint(stream, "detail")
            val (st, _) = apiPost("/api/h/share/start", tok, jsonOf { kind = "screen"; label = "wasm spike" })
            say("H-start", "POST share/start -> $st")
            if (st != 200) return@launch
            val p = createPeer("""{"iceServers":[]}""")
            if (p == null) {
                say("H-FAIL", "createPeer null")
                return@launch
            }
            pc = p
            p.addLocalStream(stream)
            p.onIceCandidate { json ->
                val cv = jsJsonParse(json)
                if (remoteSet || offerSent) sendSignal("/api/h/share/signal", "display", "ice", candidate = cv)
            }
            p.onConnectionStateChange { state ->
                say("H-conn", state)
                if (state == "connected" && !capped) {
                    capped = true
                    launch {
                        val ok = capMaxBitrate(p, 2_500_000.0)
                        say("H-cap", "capMaxBitrate(2.5M) -> $ok")
                    }
                }
            }
        }
        Unit
    }

    fun renegotiate() {
        val p = pc ?: return
        launch {
            val sdp = createOffer(p, iceRestart = true)
            if (sdp == null) {
                say("H-FAIL", "createOffer null")
                return@launch
            }
            offerSent = true
            sendSignal("/api/h/share/signal", "display", "offer", sdp = sdp)
            say("H-offer", "iceRestart offer 送信 len=${sdp.length}")
        }
    }
    btn2.onclick = {
        renegotiate()
        Unit
    }

    val es = openEventSource(window.location.origin + "/api/h/events?t=$tok")
    if (es == null) {
        say("H-FAIL", "host SSE null")
        return
    }
    es.onNamed("share-signal") { data, _ ->
        val v = jsJsonParse(data)?.unsafeCast<SignalView>() ?: return@onNamed
        if (v.from != "display") return@onNamed
        val p = pc ?: return@onNamed
        when (v.type) {
            "answer" -> launch {
                val ok = setRemote(p, "answer", v.sdp ?: "")
                say("H-answer", "setRemote -> $ok")
                if (ok) {
                    remoteSet = true
                    cand.drain { c -> addIceCandidate(p, jsJsonStringify(c) ?: "") }
                }
            }
            "ice" -> {
                val c = v.candidate ?: return@onNamed
                if (remoteSet) launch { addIceCandidate(p, jsJsonStringify(c) ?: "") } else cand.push(c)
            }
            "ready" -> if (!offerSent) {
                say("H-ready", "上映 ready → offer 投げ直し")
                renegotiate()
            }
        }
    }
    es.onNamed("share") { data, _ ->
        val s = jsJsonParse(data)?.unsafeCast<StateView>()?.state
        if (s == "off") {
            pc?.close()
            pc = null
            remoteSet = false
            offerSent = false
            capped = false
            say("H", "share off → PC close")
        }
    }
    es.onError { say("H-sse", "error") }
}

/** 上映（recvonly）: connecting→ready→offer 受診→answer→track→<video>→first frame→live。 */
internal fun displayMode() {
    val root = document.getElementById("root") ?: return
    say("D", "上映スパイク（contract=${Contract.MARKER}）")
    val v = document.createElement("video").unsafeCast<HTMLElement>()
    v.id = "remote"
    v.setAttribute("autoplay", "")
    v.setAttribute("muted", "")
    root.appendChild(v)

    var pc: RtcHandle? = null
    var cand = CandQueue()
    var remoteSet = false
    var liveReported = false

    fun buildPeer() {
        val p = createPeer("""{"iceServers":[]}""")
        if (p == null) {
            say("D-FAIL", "createPeer null")
            return
        }
        pc = p
        cand = CandQueue()
        remoteSet = false
        p.addRecvOnlyVideo()
        p.onIceCandidate { json ->
            val cv = jsJsonParse(json) ?: return@onIceCandidate
            if (remoteSet) sendSignal("/api/d/share/signal", "host", "ice", candidate = cv) else cand.push(cv)
        }
        p.onConnectionStateChange { state ->
            say("D-conn", state)
            if (state == "failed") sendSignal("/api/d/share/signal", "host", "ready")
        }
        p.onTrack { stream ->
            say("D-track", "track 着弾")
            val plate = v.unsafeCast<VideoPlate>()
            plate.srcObject = stream
            launch {
                for (i in 0 until 40) {
                    nap(250)
                    if (plate.videoWidth > 0) {
                        if (!liveReported) {
                            liveReported = true
                            launch {
                                apiPost("/api/d/share/report", tok, jsonOf { state = "live" })
                            }
                            say("B3-OK", "first frame videoWidth=${plate.videoWidth}")
                        }
                        break
                    }
                }
            }
        }
    }

    suspend fun drainInto(p: RtcHandle) = cand.drain { c -> addIceCandidate(p, jsJsonStringify(c) ?: "") }

    val es = openEventSource(window.location.origin + "/api/d/events?t=$tok")
    if (es == null) {
        say("D-FAIL", "display SSE null")
        return
    }
    es.onOpen { say("D-sse", "open") }
    es.onNamed("share") { data, _ ->
        val s = jsJsonParse(data)?.unsafeCast<StateView>()?.state
        when (s) {
            "connecting" -> {
                // React の ensurePeer 相当: offer が来る前に口を作っておく（candidate を受け始める）
                if (pc == null) buildPeer()
                sendSignal("/api/d/share/signal", "host", "ready")
            }
            "off" -> {
                pc?.close()
                pc = null
                say("D", "share off → PC close")
            }
        }
    }
    es.onNamed("share-signal") { data, _ ->
        val sig = jsJsonParse(data)?.unsafeCast<SignalView>() ?: return@onNamed
        if (sig.from != "host") return@onNamed
        when (sig.type) {
            "offer" -> launch {
                if (remoteSet && pc != null) {
                    // ★教訓再発実測: offer 差し替え → PC を捨てて再造作（P11/P23 の自癒経路の橋版）
                    pc?.close()
                    liveReported = false
                    buildPeer()
                    say("D-rebuild", "offer 差し替え → PC 再造作")
                }
                if (pc == null) buildPeer() // ensurePeer: 初 offer の前に口が無い
                val p = pc
                if (p == null) {
                    say("D-FAIL", "peer 無し（createPeer 失敗）")
                    return@launch
                }
                val ok = setRemote(p, "offer", sig.sdp ?: "")
                say("D-offer", "setRemote(offer) -> $ok")
                if (ok) {
                    remoteSet = true
                    drainInto(p)
                    val ans = createAnswer(p)
                    if (ans != null) sendSignal("/api/d/share/signal", "host", "answer", sdp = ans)
                }
            }
            "ice" -> {
                val c = sig.candidate ?: return@onNamed
                val p = pc
                if (remoteSet && p != null) launch { addIceCandidate(p, jsJsonStringify(c) ?: "") } else cand.push(c)
            }
        }
    }
    // ページ読み込み時点の共有中に合流できるように ready を先出し（リロード合流の実測）
    sendSignal("/api/d/share/signal", "host", "ready")
}
