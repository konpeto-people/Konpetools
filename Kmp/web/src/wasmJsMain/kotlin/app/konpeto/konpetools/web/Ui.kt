/**
 * 画面実装共通の mini 道具（M26・P2-4）。
 *
 * wasm-dom の `dom/Elements.kt` が「作る」口なので、这里是「結ぶ・見せる」口だけ集める。
 * クラスの付け外しは className 文字列でやる（wasm の DOM バインディングの穴を踏まない・
 * `Theme.kt` の `ClassPlate` と同じ実測経由）。
 */
package app.konpeto.konpetools.web

import app.konpeto.konpetomoide.webapp.js.JsPromise
import app.konpeto.konpetomoide.webapp.js.awaitOrThrow
import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.events.Event
import org.w3c.dom.events.EventTarget
import kotlin.js.JsAny

/** クラスの付け外し（on で付/外）。 */
fun setClass(
    el: org.w3c.dom.Element,
    name: String,
    on: Boolean,
) {
    val kept = (el.className ?: "").split(" ").filter { it.isNotEmpty() && it != name }
    el.className = if (on) (kept + name).joinToString(" ") else kept.joinToString(" ")
}

/** trusted クリックで発火する口（合成イベントでも発火するが、検査は trusted で打つ）。 */
fun EventTarget.onClick(handler: () -> Unit) {
    addEventListener("click") { handler() }
}

/** `input`/`change` 系の現在値（`currentTarget` から JS 実体経由で読む・wasm バインディング依存を避ける）。 */
private external interface ValuePlate : JsAny {
    var value: String?
}

fun Event.currentValue(): String = runCatching { currentTarget?.unsafeCast<ValuePlate>()?.value }.getOrNull() ?: ""

// --- <dialog>（native モーダル。role=dialog と focus trap を自前で書かない） --------------------

private external interface DialogPlate : JsAny {
    fun showModal()

    fun close()
}

/** `showModal()`（橋不要・DOM メソッドなので plate 経由で足りる・plan P2-4 の見立てどおり）。 */
fun org.w3c.dom.Element.showModal() = runCatching { unsafeCast<DialogPlate>().showModal() }

fun org.w3c.dom.Element.closeDialog() = runCatching { unsafeCast<DialogPlate>().close() }

// --- コピー（3 段構えの橋版・React UrlsModal `copyText` の教訓そのまま） -------------------------
//
// `navigator.clipboard` は secure context にしか存在しない。**`await clipboard?.writeText()` は
// 無いとき成功扱いになる**ので存在をチェックしてから叩く。`execCommand("copy")` は非推奨だが
// http で効く最後の口。

private external interface ClipboardWriter : JsAny {
    fun writeText(text: String): JsPromise?
}

private external interface ClipboardHost : JsAny {
    val clipboard: ClipboardWriter?
}

private external interface ExecCommandHost : JsAny {
    fun execCommand(command: String): Boolean
}

/** テキスト選択の口（textarea.select / focus）。 */
private external interface SelectPlate : JsAny {
    fun select()
}

private external interface FocusPlate : JsAny {
    fun focus()
}

/**
 * コピー試行。`true` で成功。失敗時は呼び出し側が「長押しでコピー」の案内を出す
 * （textarea を渡すと select+execCommand と、長押ししやすい選択状態まで作って落とす）。
 */
suspend fun copyText(
    text: String,
    ta: JsAny?,
): Boolean {
    val clipboard = runCatching { window.unsafeCast<ClipboardHost>().clipboard }.getOrNull()
    if (clipboard != null) {
        val promise = runCatching { clipboard.writeText(text) }.getOrNull()
        if (promise != null) {
            val ok = runCatching { promise.awaitOrThrow(); true }.getOrDefault(false)
            if (ok) return true
            // 失敗（フォーカス要求・権限）は次の経路へ（React と同じ順序）
        }
    }
    if (ta == null) return false
    runCatching { ta.unsafeCast<FocusPlate>().focus() }
    runCatching { ta.unsafeCast<SelectPlate>().select() }
    return runCatching { document.unsafeCast<ExecCommandHost>().execCommand("copy") }.getOrDefault(false)
}

// --- ルート解釈（main.tsx の対応物） -------------------------------------------------------------

/** 画面種別（`/p` 参加者・`/d` 上映・`/h` 司会・`/m` マイク）。 */
enum class Screen {
    PAD,
    DISPLAY,
    HOST,
    MIC,
    NONE,
    ;
}

/**
 * `location.pathname` から画面とトークンを決める。
 *
 * `/p/<t>` と `/m/<t>` はトークンが URL に残る（低権限なので許容）。`/d` `/h` はサーバが
 * cookie 昇格してトークンなしで届く（`Web/presentation/src/main.tsx` の契約写し）。
 */
fun routeOf(pathname: String): Pair<Screen, String?> {
    val seg = pathname.trim('/').split('/')
    return when (seg.firstOrNull()) {
        "p" -> Screen.PAD to seg.getOrNull(1)
        "d" -> Screen.DISPLAY to seg.getOrNull(1)
        "h" -> Screen.HOST to seg.getOrNull(1)
        "m" -> Screen.MIC to seg.getOrNull(1)
        else -> Screen.NONE to null
    }
}
