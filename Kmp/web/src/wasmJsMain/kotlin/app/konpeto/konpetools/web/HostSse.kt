/**
 * 司会画面の配信受け口（Host.kt から「配信（SSE）」の縫い目で分割）。
 *
 * React の useEffect（E1）対応: サーバの SSE が真実で、画面は楽観更新しない。
 * snapshot / 共有フレーム / signal / item / topics / hide を [HostMount] の状態へ反映する。
 */
package app.konpeto.konpetools.web

import app.konpeto.konpetools.contract.Evt
import app.konpeto.konpetools.contract.ShareStates
import app.konpeto.konpetools.contract.applySharedFrame
import app.konpetolin.async.launch
import kotlin.js.JsAny
import kotlin.js.JsArray

/**
 * SSE を購読して状態へ反映する。返り値は [subscribe] の後始末の口（mount の dispose が呼ぶ）。
 *
 * @return dispose（購読と watchdog を閉じる）
 */
internal fun HostMount.startSse(): () -> Unit = subscribe(
    "/api/h/events",
    token?.let { mapOf("t" to it) } ?: emptyMap(),
    onEvent = { name, raw ->
        if (name == Evt.SNAPSHOT) {
            val snap = safeJson(raw)?.unsafeCast<WHostState>()
            val base = (snap as JsAny?)?.unsafeCast<WDisplayState>()?.toContract()
            if (base != null) {
                state = base
                paintTheme(base.theme) // スナップショットも同じ起動バグ修正（boot GET の箇所と同じ理由）
                topics = snap.topicsContract()
                items = snap.itemsContract()
                if (base.share.state == ShareStates.LIVE || base.share.state == ShareStates.CONNECTING) {
                    reattach = true
                }
                renderAll()
            }
        } else if (Evt.isSharedFrame(name)) {
            val frame: Any? =
                when (name) {
                    Evt.SHARE -> safeJson(raw)?.unsafeCast<WShare>().toContract()
                    Evt.CONTROL -> safeJson(raw)?.unsafeCast<WControl>().toContract()
                    Evt.ONAIR -> safeJson(raw)?.unsafeCast<WOnair>().toContract()
                    Evt.THEME, Evt.IDLE_NOTE -> jsonStringScalar(raw)
                    else -> null
                }
            setState(state.applySharedFrame(name, frame))
        } else if (name == Evt.SIGNAL) {
            val sig = safeJson(raw)?.unsafeCast<WSignal>()
            val type = sig?.type
            if (sig != null && type != null && sig.from == SharePeers.DISPLAY) {
                val s = sender
                val sdp = sig.sdp
                val cand = sig.candidate
                if (s != null) launch { s.handle(type, sdp, cand) }
            }
        } else if (name == Evt.ITEM) {
            safeJson(raw)?.unsafeCast<WItem>().toContract()?.let {
                items = items + it
                renderAll()
            }
        } else if (name == Evt.TOPICS) {
            topics = jsArrayMap(safeJson(raw)?.unsafeCast<JsArray<JsAny?>>()) { it?.unsafeCast<WTopic>().toContract() }
            renderAll()
        } else if (name == Evt.HIDE) {
            val id = safeJson(raw)?.unsafeCast<DisplayIdPlate>()?.id
            if (id != null) {
                items = items.map { if (it.id == id) it.copy(hidden = true) else it }
                renderAll()
            }
        }
    },
    onStatus = { upState ->
        up = upState
        renderAll()
    },
)
