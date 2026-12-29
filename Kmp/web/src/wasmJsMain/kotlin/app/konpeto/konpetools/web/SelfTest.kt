/**
 * アプリ層自己検査（M26・P2-3 暫定足場。`#mode=core`）。
 *
 * P2 で書き始めた**アプリ層本体**（`Api` / `Sse` / `Theme` / `Wire`）を実 `--lt-serve` に
 * 通して「移植した形どおり」を検証する。P1 の Spike.kt とちがって**本番と同じ 1 本**を叩く —
 * ここが緑なら画面実装（P2-4 以降）は残りを UI の組み立てに集中できる。
 * 結果は `[selftest] <TAG> <msg>` console 行。ドライバは `scripts/lt-check/check-wasm-spike.ts core`。
 * **画面実装が揃ったら退役予定**（check-browser の wasm 版に引き継ぐ）。
 */
package app.konpeto.konpetools.web

import app.konpeto.konpetools.contract.Evt
import app.konpeto.konpetools.contract.Item
import app.konpeto.konpetools.contract.Themes
import app.konpeto.konpetools.contract.Tokens
import app.konpeto.konpetomoide.webapp.async.launch
import app.konpeto.konpetomoide.webapp.js.consoleLog
import app.konpeto.konpetomoide.webapp.js.jsJsonParse
import app.konpeto.konpetomoide.webapp.js.jsJsonStringify
import app.konpeto.konpetomoide.webapp.js.nowMillis
import app.konpeto.konpetomoide.webapp.js.prefersLight
import kotlinx.browser.document
import kotlin.js.JsAny

private fun st(
    tag: String,
    msg: String,
) {
    consoleLog("[selftest] $tag $msg")
}

/** POST body 皿（`jsJsonParse("{}")` に代入して作る・B-6 作法）。 */
private external interface BodyPlate : JsAny {
    var text: String?
    var nickname: String?
    var theme: String?
}

private fun bodyOf(build: BodyPlate.() -> Unit): String? {
    val p = jsJsonParse("{}")?.unsafeCast<BodyPlate>() ?: return null
    p.build()
    return jsJsonStringify(p)
}

/** 最大 ms ms、pred が真になるまで 100ms 刻みで待つ（Promise 合流の簡易版）。 */
private suspend fun awaitUntil(
    ms: Int,
    pred: () -> Boolean,
): Boolean {
    val t0 = nowMillis()
    while (nowMillis() - t0 < ms) {
        if (pred()) return true
        sleep(100)
    }
    return pred()
}

private suspend fun runCoreSelfTest(
    pt: String,
    dt: String,
    ht: String,
) {
    // --- Api: POST / 検証 422 / GET / 404 文面契約 ------------------------------------------------
    val uid = nowMillis().toLong()
    val r1 = post("/api/p/$pt/comments", bodyOf { text = "ST 投稿 $uid"; nickname = "自検" }, pt)
    val itemId = runCatching { r1.data?.unsafeCast<WItem>()?.id }.getOrNull()
    st("ST-api-post", "ok=${r1.ok} status=${r1.status} id=${itemId != null}")

    val r2 = post("/api/p/$pt/comments", bodyOf { text = ""; nickname = "自検" }, pt)
    st("ST-api-invalid", "ok=${r2.ok} status=${r2.status} errorNonEmpty=${r2.error.isNotEmpty()}")

    val r3 = api("/api/h/state", ht, "GET")
    val hostSeq = runCatching { r3.data?.unsafeCast<WHostState>()?.seq }.getOrNull()
    st("ST-api-state", "ok=${r3.ok} seqNum=${hostSeq != null} hostStateReadable=${r3.topicsContractOrNull()}")

    val zt = "z".repeat(Tokens.LEN)
    val r4 = post("/api/p/$zt/comments", bodyOf { text = "x" }, zt)
    st("ST-api-404", "status=${r4.status} msgContract=${r4.error == "このページはありません"}")

    // --- Sse: snapshot/item/theme（contract 自動購読・up 合図） -----------------------------------
    var up = false
    var snapSeq: Int? = null
    var snapTheme: String? = null
    var lastItem: Item? = null
    var themeEvent: String? = null
    val dispose = subscribe(
        sseUrl("/api/d/events", dt),
        onEvent = { name, raw ->
            when (name) {
                Evt.SNAPSHOT -> {
                    val s = runCatching { safeJson(raw)?.unsafeCast<WDisplayState>() }.getOrNull().toContract()
                    snapSeq = s.seq
                    snapTheme = s.theme
                }
                Evt.ITEM -> lastItem = runCatching { safeJson(raw)?.unsafeCast<WItem>() }.getOrNull().toContract()
                Evt.THEME -> themeEvent = jsonStringScalar(raw)
            }
        },
        onStatus = { up = it },
    )
    val snapOk = awaitUntil(8000) { snapSeq != null }
    st("ST-sse-snapshot", "up=$up got=$snapOk seq=${snapSeq ?: -1} theme=${snapTheme ?: "?"}")

    post("/api/p/$pt/comments", bodyOf { text = "ST 弾幕 $uid"; nickname = "自検" }, pt)
    val itemOk = awaitUntil(6000) { lastItem?.text?.contains("ST 弾幕 $uid") == true }
    val afterSnap = lastItem?.let { snapSeq != null && it.seq >= snapSeq!! } == true
    st("ST-sse-item", "got=$itemOk afterSnap=$afterSnap")

    // --- Theme: 司会 POST → SSE theme → paintTheme（light 往復・同じフレームで従う契約） ----------
    themeEvent = null
    post("/api/h/theme", bodyOf { theme = Themes.LIGHT }, ht)
    val lightOk = awaitUntil(6000) { themeEvent == Themes.LIGHT }
    if (lightOk) paintTheme(themeEvent!!)
    st("ST-theme-light", "event=$lightOk classLight=${htmlHasLightClass()}")
    themeEvent = null
    post("/api/h/theme", bodyOf { theme = Themes.DARK }, ht)
    val darkOk = awaitUntil(6000) { themeEvent == Themes.DARK }
    if (darkOk) paintTheme(themeEvent!!)
    st("ST-theme-dark", "event=$darkOk classGone=${!htmlHasLightClass()}")

    // --- Theme: 参加者系（watchSystemTheme は OS 追随・class 状態が計測と一致すればよい） ----------
    watchSystemTheme()
    st("ST-watch", "consistent=${htmlHasLightClass() == prefersLight()}")

    // --- isTyping（入力欄判定・Esc ガードの部品） ----------------------------------------------------
    val input = document.createElement("input")
    val typingInput = isTyping(input)
    val typingNull = isTyping(null)
    val typingBody = isTyping(document.body)
    st("ST-typing", "input=$typingInput null=$typingNull body=$typingBody")

    // --- keepalive 配信（postKeepalive → SSE 着弾まで・pagehide 送信の形） --------------------------
    postKeepalive("/api/p/$pt/comments", bodyOf { text = "ST-keepalive $uid"; nickname = "自検" }, pt)
    val kaOk = awaitUntil(6000) { lastItem?.text?.contains("ST-keepalive $uid") == true }
    st("ST-keepalive", "delivered=$kaOk")

    dispose()
    st("ST-DONE", "core 完走")
}

/** GET h/state の topics が配列で読めたか（皿が化けても例外にしない）。 */
private fun ApiResult.topicsContractOrNull(): Boolean = runCatching { data?.unsafeCast<WHostState>() != null }.getOrDefault(false)

/** `#mode=core` エントリ（スパイクと違い本番コードだけを叩く）。 */
fun appSelfTest() {
    val qp = locationParams
    launch { runCoreSelfTest(qp["pt"] ?: "", qp["dt"] ?: "", qp["ht"] ?: "") }
}
