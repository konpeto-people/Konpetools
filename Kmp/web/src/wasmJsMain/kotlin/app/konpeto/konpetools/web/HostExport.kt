/**
 * 司会画面の export（Host.kt から「保存/ファイル落し」の縫い目で分割）。
 *
 * サーバ原文をそのまま Blob にして a.click で落とす（content-disposition は橋で
 * ヘッダを読めないのでファイル名は React のフォールバック値固定）。
 */
package app.konpeto.konpetools.web

import app.konpetolin.async.launch
import app.konpetolin.js.JsStringPushableArray
import app.konpetolin.js.jsConstruct
import app.konpetolin.js.jsJsonParse
import app.konpetolin.js.newJsArray
import app.konpetolin.js.pushJs
import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.HTMLElement
import kotlin.js.JsAny

/** `window.Blob` / `window.URL`（export のファイル落し）。 */
internal external interface BlobUrlGlobals : JsAny {
    val Blob: JsAny?
    val URL: JsAny?
}

/** `URL.createObjectURL` / `revokeObjectURL`（export のファイル落し）。 */
internal external interface UrlObjPlate : JsAny {
    fun createObjectURL(blob: JsAny?): String?

    fun revokeObjectURL(url: String?)
}

/** export はサーバ本体を落とす。URL にトークンを載せないので画面共有に写らない。 */
internal fun HostMount.download() {
    launch {
        val (status, text) = fetchRawText("/api/h/export", token)
        if (status == 0 || text == null) {
            setErrorAndRender("export を取得できませんでした")
            return@launch
        }
        // Blob → objectURL → a.click（ファイル名は React のフォールバック値。
        // content-disposition は橋でヘッダを読めないのでここでは選べない）
        val g = runCatching { window.unsafeCast<BlobUrlGlobals>() }.getOrNull()
        val parts = newJsArray()
        val url = if (g?.Blob == null || parts == null) {
            null
        } else {
            runCatching { parts.unsafeCast<JsStringPushableArray>().push(text) }
            val args = newJsArray()
            args?.let { a ->
                a.pushJs(parts)
                a.pushJs(jsJsonParse("""{"type":"application/json"}"""))
            }
            val blob = jsConstruct(g.Blob, args)
            runCatching { g.URL?.unsafeCast<UrlObjPlate>()?.createObjectURL(blob) }.getOrNull()
        }
        if (url == null) {
            setErrorAndRender("export を保存できませんでした（このブラウザは Blob 非対応）")
            return@launch
        }
        val a = document.createElement("a").unsafeCast<HTMLElement>()
        a.setAttribute("href", url)
        a.setAttribute("download", "lt-system.json")
        a.click()
        runCatching { g?.URL?.unsafeCast<UrlObjPlate>()?.revokeObjectURL(url) }
    }
}
