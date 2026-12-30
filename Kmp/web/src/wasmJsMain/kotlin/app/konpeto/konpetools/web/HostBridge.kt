/**
 * 司会画面の JS 橋 plate と小道具（Host.kt から「JS 橋」の縫い目で分割）。
 *
 * 読み直し宣言は「橋に無い分だけその場で言う・kb §16 の plate 作法」。
 * `internal` はファイル跨ぎ共有のため（対外 API ではない・同じ package の Host 画面専用）。
 * Blob/objectURL の plate だけは export 専用なので `HostExport.kt` に同居している。
 */
package app.konpeto.konpetools.web

import app.konpetolin.js.jsJsonParse
import org.w3c.dom.HTMLElement
import kotlin.js.JsAny

/** 入力の現在値（`value` は external 宣言経由でしか読めない実測制約）。 */
internal external interface InputValPlate : JsAny {
    var value: String?
}

/** キーイベント（`key` と `preventDefault` だけ）。 */
internal external interface KeyEvPlate : JsAny {
    val key: String?

    fun preventDefault()
}

/** pointer イベント（`pointerId` だけ・`preventDefault` も）。 */
internal external interface PointerEvPlate : JsAny {
    val pointerId: Double?

    fun preventDefault()
}

/** `setPointerCapture`（押したまま外へ動かしたときの pointerup 保険）。 */
internal external interface CapturePlate : JsAny {
    fun setPointerCapture(pointerId: Double?)
}

/** `scrollIntoView({block:"nearest"})`。 */
internal external interface ScrollPlate : JsAny {
    fun scrollIntoView(options: JsAny?)
}

/** `navigator.mediaDevices.getDisplayMedia` の存在だけ見る（CAN_SHARE）。 */
internal external interface MaybeDevicesPlate : JsAny {
    val mediaDevices: JsAny?
}

/** mediaDevices の `getDisplayMedia` の有無だけ見る（CAN_SHARE の 2 段目）。 */
internal external interface DevicesHasGdm : JsAny {
    val getDisplayMedia: JsAny?
}

/** track の `label` と `ended`（共有を止めたら消える灯りの側）。 */
internal external interface TrackLabelPlate : JsAny {
    val label: String?

    fun addEventListener(
        type: String,
        listener: (JsAny?) -> Unit,
    )
}

/** `new Date()` の timezone オフセット（`clock()` 用・`toLocaleTimeString` の橋がない実測代用）。 */
internal external interface DateTzPlate : JsAny {
    fun getTimezoneOffset(): Int
}

/** `window.Date` コンストラクタの実体（tzOffsetMin 用の読み直し皿）。 */
internal external interface DateCtorGlobals : JsAny {
    val Date: JsAny?
}

/** `{ id }` 皿（EVT.HIDE・Host 側では別名 plate）。 */
internal external interface DisplayIdPlate : JsAny {
    val id: String?
}

/** 値が変わったときだけ `input.value` を書く（毎回填むとキャレットが飛ぶ実測対策）。 */
internal fun syncInput(
    el: HTMLElement,
    v: String,
) {
    val p = el.unsafeCast<InputValPlate>()
    if (p.value != v) p.value = v
}

/** `ja-JP` の `HH:mm`（React の `toLocaleTimeString` と同じ見え方・JST 想定はコメントどおり）。 */
internal fun clockOf(
    ms: Double,
    tzOffsetMin: Int,
): String {
    val local = ms - tzOffsetMin * 60000.0
    val h = ((local / 3600000.0).toLong() % 24 + 24) % 24
    val m = ((local / 60000.0).toLong() % 60 + 60) % 60
    return (if (h < 10) "0$h" else "$h") + ":" + (if (m < 10) "0$m" else "$m")
}

/** 一覧の `[data-sel]` を画面内へ（block:"nearest"・React E7 対応）。 */
internal fun scrollSel(
    ul: HTMLElement?,
) {
    val sel = ul?.querySelector("[data-sel]") ?: return
    runCatching { sel.unsafeCast<ScrollPlate>().scrollIntoView(jsJsonParse("""{"block":"nearest"}""")) }
}

/** listbox の `↑↓`+`Enter`（usePicker の onKeyDown 対応・カーソルは呼び出し側の getter/setter）。 */
internal fun pickerKey(
    e: org.w3c.dom.events.Event?,
    count: () -> Int,
    cursor: Int,
    setCursor: (Int) -> Unit,
    pick: (Int) -> Unit,
) {
    val k = runCatching { e?.unsafeCast<KeyEvPlate>()?.key }.getOrNull()
    val n = count()
    val index = minOf(cursor, maxOf(0, n - 1))
    when (k) {
        "ArrowDown" -> {
            runCatching { e?.unsafeCast<KeyEvPlate>()?.preventDefault() }
            setCursor(minOf(n - 1, cursor + 1))
        }
        "ArrowUp" -> {
            runCatching { e?.unsafeCast<KeyEvPlate>()?.preventDefault() }
            setCursor(maxOf(0, cursor - 1))
        }
        "Enter" -> if (n > 0) {
            runCatching { e?.unsafeCast<KeyEvPlate>()?.preventDefault() }
            pick(index)
        }
    }
}
