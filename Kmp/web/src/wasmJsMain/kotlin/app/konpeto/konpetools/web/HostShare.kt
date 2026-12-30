/**
 * 司会画面の画面共有（Host.kt から「配信/共有」の縫い目で分割）。
 *
 * **映像は WebRTC 直結**（`ShareSession`・Share.kt）。ここではブラウザの許可と
 * 「このタブが送り主か」の生死だけを持つ — サーバへの start/stop と signal の受け渡しは
 * API/SSE 側（`HostSse.kt`・Share.kt）が持つ。
 */
package app.konpeto.konpetools.web

import app.konpetolin.async.launch
import app.konpetolin.js.getDisplayMedia
import app.konpetolin.js.getUserMedia
import app.konpetolin.js.setContentHint
import app.konpetolin.js.stopStream

/** 送っていたものを手放す。サーバには何も言わない（相手が既に止めた / 自分が落ちた）。 */
internal fun HostMount.releaseShare() {
    sender?.close()
    sender = null
    capture?.let { stopStream(it) } // 録画の灯りも消す
    capture = null
    sending = false
}

/** 共有をやめる（サーバにも stop を伝える・失敗は error に出す）。 */
internal fun HostMount.stopShare() {
    releaseShare()
    launch {
        val res = post("/api/h/share/stop", "{}", token)
        if (!res.ok) setErrorAndRender("共有を止め切れませんでした（${res.error}）") else renderAll()
    }
}

/** 共有を始める。**必ずクリック（ジェスチャ）から** — getDisplayMedia はジェスチャ必須（plan §7）。 */
internal suspend fun HostMount.startShare(
    kind: String,
    resume: Boolean,
) {
    if (sender != null) return // 二重開始しない（ボタンはもう「やめる」に変わっている）
    starting = true
    error = ""
    renderAll()
    val stream = if (kind == "camera") {
        getUserMedia("""{"video":{"width":{"ideal":1280},"height":{"ideal":720}},"audio":false}""")
    } else {
        getDisplayMedia(
            """{"video":{"width":{"ideal":1280},"height":{"ideal":720},"frameRate":{"ideal":30}},""" +
                """"audio":false,"selfBrowserSurface":"include"}""",
        )
    }
    if (stream == null) {
        starting = false
        // NotAllowedError などの中身を出せない（橋は reject を null に倒す・実測）ので正直に
        setErrorAndRender("共有を始められませんでした（不明なエラー。ピッカーで選択しましたか？）")
        return
    }
    setContentHint(stream, "detail") // 資料・文字共有寄り（plan §2.2）
    val track = runCatching { stream.getVideoTracks().let { t -> if (t.length > 0) t[0] else null } }.getOrNull()
    val label = runCatching { track?.unsafeCast<TrackLabelPlate>()?.label }.getOrNull() ?: ""
    val body = """{"kind":"$kind","label":"${jsonEscape(label)}","resume":${resume || reattach}}"""
    reattach = false
    val res = post("/api/h/share/start", body, token)
    if (!res.ok) {
        stopStream(stream) // 許可だけ残さない（録画の灯りが付き続ける）
        starting = false
        loadState() // 409（= すでに共有中）で袋に詰まらない。ボタンを正直にする
        setErrorAndRender(res.error)
        return
    }
    capture = stream
    // ブラウザの「共有を停止」ボタン（plan §7）
    runCatching { track?.unsafeCast<TrackLabelPlate>()?.addEventListener("ended") { stopShare() } }
    val s = ShareSession(
        local = stream,
        onSignal = { type, sdp, candidate ->
            sendShareSignal("/api/h/share/signal", token, SharePeers.DISPLAY, type, sdp, candidate)
        },
        onIce = { ice ->
            // 切れたら offer を投げ直す（自癒）。相手が本当に死んでいれば上映の見張りが error にする
            if (ice == "failed") sender?.renegotiate()
        },
    )
    sender = s
    sending = true // ★このタブが送り主。ここを忘れると「やめる」ボタンが出ない
    starting = false
    s.startOffer() // 橋に onnegotiationneeded が無いので明示（対応表とおり）
    renderAll()
}
