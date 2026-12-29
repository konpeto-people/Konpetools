/**
 * **P1 橋実走スパイク**（M26・`doc/plan-presentation-wasm-dom.md` P1 の B1〜B3）。
 *
 * 実 `--lt-serve` を相手に wasm-dom 0.3.0 の橋（fetch / SSE / RTC / Media）が実戦で使えるかを
 * 計測する**使い捨て**コード。本番画面（P2）には一株も移植しない — 移植するのは「判明した形」。
 * 結果は全部 `[spike]` を頭につけた console 行で出す（CDP ドライバ `scripts/lt-check/check-wasm-spike.ts`
 * が console を見て合否を取る。DOM には人間向けの progress だけ書く）。
 *
 * モードはクエリ `?mode=`: `b`=B1+B2（headless 1 窓で自動完走）/ `host`=共有送信側 /
 * `display`=受信側（host/display は 2 プロセス Chrome・plan の「同一 Mac 2 プロセス」）。
 */
package app.konpeto.konpetools.web

import app.konpeto.konpetools.contract.Contract
import app.konpeto.konpetomoide.webapp.async.launch
import app.konpeto.konpetomoide.webapp.js.*
import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.HTMLElement
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.js.JsAny

/** 結果行を console へ（`[spike]` 頭・ドライバの検査対象）+ 人間向けに DOM にも書く。 */
private fun say(tag: String, msg: String) {
    consoleLog("[spike] $tag $msg")
    val root = document.getElementById("root") ?: return
    val line = document.createElement("p").unsafeCast<HTMLElement>()
    line.className = "spike-line"
    line.textContent = "$tag $msg"
    root.appendChild(line)
}

/** 1 回待つ（suspend 版 setTimeout。検査の間隔測定向け）。 */
private suspend fun nap(ms: Int): Unit =
    suspendCoroutine { c ->
        window.setTimeout({ c.resume(Unit); null }, ms)
    }

/**
 * サーバ API を叩く（橋 `fetchRequest` の実走）。`pt` は報告用コメントに使える参加者トークン。
 */
/**
 * クエリ文字列の素朴な解釈（wasm-dom の境界に URLSearchParams は無い・検査専用なので素で割る）。
 *
 * ★実測: `/d/<t>` 類はサーバが **302 で `/d` へ cookie 昇格リダイレクト**し、クエリ文字列は消える
 * （location.search は空になる）。ブラウザはリダイレクトでも **hash（断片）を保つ**ので、
 * スパイクパラメータは `#mode=...&dt=...` の hash 側で受け取る。
 */
private val qp: Map<String, String> = (window.location.hash.removePrefix("#").ifEmpty { window.location.search.removePrefix("?") })
    .split("&")
    .filter { it.contains("=") }
    .associate { it.substringBefore("=") to it.substringAfter("=") }
private val pt: String = qp["pt"] ?: ""
private val tok: String = qp["ht"] ?: qp["dt"] ?: qp["t"] ?: ""

private suspend fun apiPost(
    path: String,
    token: String,
    bodyJson: String?,
    keepalive: Boolean = false,
): Pair<Int?, String?> {
    val headers = if (token.isEmpty()) null else """{"content-type":"application/json","x-rt-token":"$token"}"""
    val r = fetchRequest(window.location.origin + path, "POST", headers, bodyJson, keepalive)
    return r.status to r.text
}

/** `{..}` 皿を代入で作る（B-6・引用符の事故回避）。 */
private external interface Plate : JsAny {
    var text: String?
    var nickname: String?
    var kind: String?
    var label: String?
    var state: String?
    var paused: Boolean?
}

private fun jsonOf(build: Plate.() -> Unit): String? {
    val p = jsJsonParse("{}")?.unsafeCast<Plate>() ?: return null
    p.build()
    return jsJsonStringify(p)
}

private suspend fun sayViaComment(tag: String) {
    if (pt.isEmpty()) return
    apiPost("/api/p/$pt/comments", pt, jsonOf { text = tag; nickname = "wasm" })
}

// =============================================================================================
// B1 — fetchRequest（POST・headers・body・keepalive・错误の型）
// =============================================================================================

private suspend fun b1() {
    if (pt.isEmpty()) {
        say("B1-SKIP", "参加者トークン ?pt= が無い")
        return
    }
    val (s1, t1) = apiPost("/api/p/$pt/comments", pt, jsonOf { text = "B1 wasm POST 検査"; nickname = "wasm" })
    say("B1-post-status", "$s1 body=${(t1 ?: "").take(60)}")
    val (s2, _) = apiPost("/api/p/${"x".repeat(22)}/comments", "x".repeat(22), jsonOf { text = "x"; nickname = "w" })
    say("B1-badtoken-status", "$s2")
    val (s3, _) = apiPost("/api/p/$pt/comments", pt, jsonOf { text = ""; nickname = "w" })
    say("B1-empty-status", "$s3")
    val (s4, _) = apiPost("/api/p/$pt/comments", pt, "not json")
    say("B1-badjson-status", "$s4")
    val (s5, _) = apiPost("/api/p/$pt/comments", pt, jsonOf { text = "B1 keepalive 検査"; nickname = "wasm" }, keepalive = true)
    say("B1-keepalive-status", "$s5")
}

// =============================================================================================
// B2 — SSE（名前付き全種・lastEventId の空⇔"0"・since リプレイ・heartbeat）
// =============================================================================================

private external interface ItemPlate : JsAny {
    val text: String?
}

private val EVENT_NAMES = listOf(
    "snapshot", "item", "topics", "onair", "control", "hide", "clear",
    "share", "theme", "idle_note", "share-signal", "subtitle", "hb",
)

/** 受信统计表（イベント名 → [個数, 最終 lastEventId]）。 */
private val seen = HashMap<String, Pair<Int, String>>()

private fun bump(
    name: String,
    id: String,
) {
    seen[name] = ((seen[name]?.first ?: 0) + 1) to id
}

/** 数値 id のとき Long（`lastEventId` の「空と "0" の区別」を文字列のまま判定するため素で読む）。 */
private fun idOrNull(id: String): Long? = id.toLongOrNull()

private fun openDisplaySse(
    dt: String,
    since: Long? = null,
) = openEventSource(window.location.origin + "/api/d/events?t=$dt" + (since?.let { "&since=$it" } ?: ""))

private fun wireSse(es: SseHandle): SseHandle {
    for (name in EVENT_NAMES) {
        es.onNamed(name) { _, id -> bump(name, id) }
    }
    return es
}

private suspend fun waitFor(
    ms: Int,
    pred: () -> Boolean,
): Boolean {
    val t0 = nowMillis()
    while (nowMillis() - t0 < ms) {
        if (pred()) return true
        nap(250)
    }
    return pred()
}

private suspend fun b2() {
    val dt = qp["dt"] ?: ""
    if (dt.isEmpty()) {
        say("B2-SKIP", "上映トークン ?dt= が無い")
        return
    }
    var es: SseHandle = openDisplaySse(dt) ?: run {
        say("B2-FAIL", "openEventSource が null")
        return
    }
    es.onOpen { say("B2-open", "ok") }
    wireSse(es)
    val snapOk = waitFor(6000) { seen["snapshot"] != null }
    val snapId = seen["snapshot"]?.second ?: ""
    say("B2-snapshot", "got=$snapOk lastEventId='$snapId' 数値=${idOrNull(snapId) != null}")

    if (pt.isNotEmpty()) {
        apiPost("/api/p/$pt/comments", pt, jsonOf { text = "B2 弾幕着弾"; nickname = "wasm" })
        val itemOk = waitFor(6000) { seen["item"] != null }
        val itemId = idOrNull(seen["item"]?.second ?: "")
        val snapNum = idOrNull(snapId)
        say("B2-item", "got=$itemOk id='$itemId' snapshot 以降=${itemId != null && snapNum != null && itemId > snapNum}")
    }

    // --- since リプレイ: 閉じた間に着た 1 件を `since=<直前の id>` で受け直す -------------------
    if (pt.isNotEmpty() && snapId.isNotEmpty()) {
        val firstItemId = idOrNull(seen["item"]?.second ?: "") ?: 0L
        apiPost("/api/p/$pt/comments", pt, jsonOf { text = "B2 リプレイ検査"; nickname = "wasm" })
        nap(600)
        es.close()
        seen.clear()
        es = openDisplaySse(dt, since = firstItemId) ?: run {
            say("B2-FAIL", "reconnect null")
            return
        }
        wireSse(es)
        val replayOk = waitFor(6000) { seen["item"] != null }
        say("B2-replay", "since=$firstItemId item 再着弾=$replayOk 個数=${seen["item"]?.first} snapshot 非載=${seen["snapshot"] == null}")
        es.close()
    }

    // --- React と同じ 45s watchdog の結線実走（hb 欠測→自前 close/open+since） ------------------
    seen.clear()
    var live: SseHandle = openDisplaySse(dt) ?: run {
        say("B2-FAIL", "live null")
        return
    }
    wireSse(live)
    var lastHb = 0.0
    live.onNamed("hb") { _, id ->
        bump("hb", id)
        lastHb = nowMillis()
    }
    var watchdogFired = false
    var reopened = false
    val t0 = nowMillis()
    while (nowMillis() - t0 < 50_000 && !reopened) {
        nap(1000)
        if (lastHb > 0.0 && nowMillis() - lastHb > 45_000) {
            // 欠測 — 結線が死んでいる。React と同じ自前 close/open + since（本路では通常ここを通らない）
            watchdogFired = true
            live.close()
            val cur = seen.values.mapNotNull { idOrNull(it.second) }.maxOrNull()
            live = openDisplaySse(dt, since = cur) ?: break
            wireSse(live)
            reopened = waitFor(6000) { seen["snapshot"] != null || (seen["item"]?.first ?: 0) > 0 }
        }
    }
    val hbCount = seen["hb"]?.first ?: 0
    say("B2-hb", "受診=$hbCount 初回=${if (lastHb == 0.0) "-" else (lastHb - t0).toLong()}ms watchdog発火=$watchdogFired(正常時は不发火) 自前再接続=$reopened")
    live.close()
    say("B2-DONE", "contract=${Contract.MARKER}")
}

// =============================================================================================
// B5 — localStorage / matchMedia / clipboard 能力（Mic/Pad 画面が橋で足りるかの確認）
// =============================================================================================

private fun b5() {
    val key = "rt.spike.nickname"
    setItem(key, "橋")
    val got = getItem(key)
    removeItem(key)
    val back = getItem(key)
    say("B5-localStorage", "往復=${got == "橋"} 削除後=${back == null}")
    say("B5-matchMedia", "prefersLight=${prefersLight()}")
    say("B5-clipboard", "canReadClipboard=${canReadClipboard()}")
}

// =============================================================================================
// B3 — WebRTC（司会=送 / 上映=recvonly）。F-KJS §4-1 教訓の再発実測: candidate キュー・
// offer 差し替え再造作・iceRestart・connected 後 capMaxBitrate
// =============================================================================================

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
private fun hostMode() {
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
private fun displayMode() {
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

/** クエリ `?mode=` でスパイクモードを選ぶ（無印は P0 の hello）。 */
fun spikeMain() {
    val mode = qp["mode"] ?: "b"
    when (mode) {
        "b" -> launch {
            say("B1", "開始")
            b1()
            b5()
            say("B2", "開始")
            b2()
            say("DONE", "spike b 完走")
        }
        "host" -> hostMode()
        "display" -> displayMode()
        else -> say("?", "不明 mode=$mode")
    }
}
