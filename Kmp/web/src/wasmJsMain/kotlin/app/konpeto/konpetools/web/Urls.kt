/**
 * 司会の URL/QR モーダル（M26・P2-4。React 版 `UrlsModal.tsx` の移植）。
 *
 * 当日やるのは **QR を撮らせる / 上映を開く / 誰かにリンクを渡す** の 3 つだけ。トークン 22 文字の
 * 目視コピペは打ち間違いと漏洩の元なので、認可済み応答 `/api/h/urls` から持ってこさせる
 * （バンドル内にトークン 0 件のままは不変）。
 *
 * 閉じ方は 閉じるボタン / backdrop クリック / Esc（`<dialog>` native）の 3 つ。
 * **base ⇄ 127.0.0.1 トグル**: 上映と司会は同じ Mac で開く画面なので `urls.local` 版をその場で
 * 出せるようにする。ポートはサーバしか知らない（`local` が唯一の正確な由来・funnel 経由だと
 * `location.port` は空）。**QR は base 固定**（会場に配るのは QR の方なので触らない）。
 */
package app.konpeto.konpetools.web

import app.konpeto.konpetomoide.webapp.async.launch
import app.konpeto.konpetomoide.webapp.dom.appendButton
import app.konpeto.konpetomoide.webapp.dom.appendDiv
import app.konpeto.konpetomoide.webapp.dom.appendHeader
import app.konpeto.konpetomoide.webapp.dom.appendImg
import app.konpeto.konpetomoide.webapp.dom.appendParagraph
import app.konpeto.konpetomoide.webapp.dom.appendSpan
import app.konpeto.konpetomoide.webapp.dom.appendSubheading
import app.konpeto.konpetomoide.webapp.dom.appendTextArea
import app.konpeto.konpetomoide.webapp.dom.clearChildren
import app.konpeto.konpetomoide.webapp.js.afterMillis
import app.konpeto.konpetomoide.webapp.js.isSecureContext
import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.HTMLElement
import kotlin.js.JsAny

/** `/api/h/urls` の皿。 */
private external interface WUrls : JsAny {
    val base: String?
    val local: String?
    val participant: String?
    val display: String?
    val host: String?
    val mic: String?
}

/**
 * モーダルを開く（`document.body` に `dialog.urls` を足して `showModal()`）。
 *
 * @param token 司会トークン（`null` で cookie 経路）
 * @param onClose close（Esc・ボタン・backdrop 全部ここを通る）— Host は開いているフラグを必ず戻す
 * @return close のハンドル（Host はグローバル Esc からこれを呼んで閉じる）
 */
fun openUrlsModal(
    token: String?,
    onClose: () -> Unit,
): () -> Unit {
    val body = document.body ?: return {}
    val dialog = document.createElement("dialog").unsafeCast<HTMLElement>()
    dialog.className = "urls"
    dialog.setAttribute("aria-label", "URL と QR")
    body.appendChild(dialog)

    var data: WUrls? = null
    var errMsg = ""
    var big = false
    var local = false

    fun head(): HTMLElement {
        val h = dialog.appendHeader("urls-head")
        h.appendSubheading().textContent = "URL / QR"
        h.appendSpan("spacer")
        return h
    }

    /** 表示・コピーする URL（トグルで接頭辞だけ差し替える・パス＝トークンは両方で同じ）。 */
    fun at(url: String): String =
        if (data != null && local) {
            val l = data?.local ?: return url
            l + pathOf(url)
        } else {
            url
        }

    // close 結線の二重走行ガード（実測: **headless では dialog の close イベントが飛ぶ経路と飛ばない
    // 経路がある** — native Esc は cancel だけ出て close が来ない／showModal 直後の close() も飛ばない。
    // real browser では飛ぶ）。なので後始末は「close イベント**か**明示 close のいずれか」から
    // 冪等に走らせる（done ガード 1 個）。
    var done = false
    fun finish() {
        if (done) return
        done = true
        onClose()
        dialog.remove()
    }
    /** 閉じる（ボタン・背景・Host のグローバル Esc ハンドルからの明示経路）。 */
    fun close() {
        runCatching { dialog.closeDialog() }
        finish()
    }

    fun render() {
        dialog.clearChildren()
        val h = head()
        val toggleBtn = h.appendButton(if (local) "base で表示" else "127.0.0.1 で表示", "btn mini")
        toggleBtn.onClick {
            local = !local
            render()
        }
        val closeBtn = h.appendButton("閉じる", "btn")
        closeBtn.innerHTML = "閉じる <kbd>Esc</kbd>"
        closeBtn.onClick { close() }

        if (errMsg.isNotEmpty()) {
            dialog.appendParagraph("urls-err").textContent = errMsg
            return
        }
        if (data == null) {
            dialog.appendParagraph("urls-note").textContent = "読み込み中…"
            return
        }
        val u = data ?: return

        urlRow(dialog, "参加者", "★QR はこれ・会場に渡す", at(u.participant ?: ""), canOpen = true, maskable = false)

        // --- QR（base 固定。トグルで変わらないことを先に書く） -----------------------------------
        val qrBox = dialog.appendDiv("urls-qr")
        val img = qrBox.appendImg()
        img.src = sseUrl("/api/h/qr.svg", token)
        img.alt = "参加者 URL の QR コード"
        setClass(img, "qr-img", true)
        setClass(img, "huge", big)
        val acts = qrBox.appendDiv("urls-qr-acts")
        acts.appendButton(if (big) "QR を戻す" else "QR を拡大", "btn mini").onClick {
            big = !big
            render()
        }
        acts.appendParagraph("urls-note").textContent = "QR は base 固定" + if (local) "（トグルでも変わりません）" else ""
        if (big) {
            acts.appendParagraph("urls-note").textContent = "プロジェクタに映さなくても、この窓ごと後ろに向ければ撮れます"
        }

        urlRow(dialog, "上映", "この Mac で開く（プロジェクタ）", at(u.display ?: ""), canOpen = true, maskable = false)
        urlRow(
            dialog,
            "マイク（字幕）",
            "この Mac か Tailscale https で（マイクは https か localhost のみ）",
            at(u.mic ?: ""),
            canOpen = true,
            maskable = false,
        )

        val shareNote = dialog.appendParagraph("urls-note")
        shareNote.innerHTML = "画面共有を使うなら、上映も司会も <code>${(u.local ?: "").htmlEscape()}</code>/… で開いてください" +
            "（同じ Mac の 2 タブで映像が繋がります。スマホや別マシンへの共有はありません）"

        // 司会 URL は既定マスキング（画面共有・プロジェクタに映るのが最悪の事故）
        urlRow(dialog, "司会（この画面）", "★他人に見せない", at(u.host ?: ""), canOpen = false, maskable = true)

        val baseNote = dialog.appendParagraph("urls-note")
        baseNote.innerHTML = "base: ${(u.base ?: "").htmlEscape()}（QR に載る URL。`.env` の `PUBLIC_BASE_URL` で変えられる）"

        if (!isSecureContext()) {
            val warn = dialog.appendParagraph("urls-warn")
            warn.innerHTML = "この画面は http（localhost 以外）で開いています。ブラウザは https か localhost の画面でしか" +
                "コピーと画面共有を許可しません（ボタンが黙って効かないことがあります）。司会はこの Mac なので " +
                "<code>${(u.local ?: "").htmlEscape()}/h/…</code> を開いてください。"
        }
    }

    dialog.addEventListener("cancel") {
        // native Esc（cancel だけ出て close が飛ぶ経路と飛ばない経路が環境で割れる・上の実測注）の
        // 後始末保険。real browser では close→finish 済みでガードに当たる（無害）
        afterMillis(0) { if (!done) finish() }
    }
    dialog.addEventListener("close") { finish() }
    dialog.addEventListener("click") { ev ->
        // ::backdrop を押したときは target が dialog 自身
        if (ev.target == dialog) close()
    }

    render()
    dialog.showModal()
    launch {
        val res = api("/api/h/urls", token, "GET")
        if (res.ok) {
            data = runCatching { res.data?.unsafeCast<WUrls>() }.getOrNull()
        } else {
            errMsg = if (res.status == 404) "このページはありません。URL を開き直してください" else res.error
        }
        render()
    }
    return { close() }
}

/** URL から path 部分（`/p/<t>`）だけ取出し（`withOrigin` の wasm 版・第 2 引数由来はサーバの local）。 */
private fun pathOf(url: String): String {
    val scheme = url.indexOf("://")
    if (scheme < 0) return url
    val p = url.indexOf('/', scheme + 3)
    return if (p < 0) "/" else url.substring(p)
}

/** トークンの末尾だけ残す。base と `/h/` は public な情報なので出してもいい。 */
private fun mask(url: String): String {
    val cut = url.lastIndexOf("/")
    val token = url.substring(cut + 1)
    return url.substring(0, cut + 1) + "・".repeat(6) + token.takeLast(3)
}

private fun String.htmlEscape(): String =
    replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

/** 1 行 = ラベル + 全文選択できる URL + 操作。URL は折り返して見せる（打ち間違いを防ぐ）。 */
private fun urlRow(
    parent: HTMLElement,
    label: String,
    hint: String?,
    url: String,
    canOpen: Boolean,
    maskable: Boolean,
) {
    var shown = !maskable
    val row = parent.appendDiv("url-row")
    val lab = row.appendParagraph("url-label")
    lab.textContent = label
    if (!hint.isNullOrEmpty()) lab.appendSpan("url-hint").textContent = hint
    val ta = row.appendTextArea("url-text", rows = 2)
    ta.readOnly = true

    fun paintTa() {
        ta.value = if (shown) url else mask(url)
    }
    paintTa()
    // 触った時点で全文選ばれていれば長押しコピーが速い
    ta.addEventListener("focus") { ta.select() }

    val acts = row.appendDiv("url-acts")
    var showBtn: HTMLElement? = null
    if (maskable) {
        showBtn = acts.appendButton("", "btn mini")
        showBtn.textContent = if (shown) "隠す" else "表示"
        showBtn.onClick {
            shown = !shown
            showBtn?.textContent = if (shown) "隠す" else "表示"
            paintTa()
        }
    }
    val copyBtn = acts.appendButton("コピー", "btn")
    copyBtn.onClick {
        launch {
            val ok = copyText(url, ta)
            if (!ok && maskable) {
                shown = true // マスクしたままだと長押しでコピーする実値が残らない
                showBtn?.textContent = "隠す"
                paintTa()
            }
            copyBtn.textContent = if (ok) "コピー ✓" else "長押しでコピー"
            sleep(2000)
            copyBtn.textContent = "コピー"
        }
    }
    if (canOpen) {
        acts.appendButton("開く", "btn").onClick {
            window.open(url, "_blank", "noopener")
        }
    }
}
