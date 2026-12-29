/**
 * SSE 購読（M26・P2-3。React 版 `sse.ts` の移植・橋 `openEventSource` の上）。
 *
 * React 実装から動かせない 3 契約:
 *  1. **購読イベントは `:contract` の `Evt.ALL_IN_ORDER` から自動で並べる** — 手書き
 *     ホワイトリストにするとサーバが新しく出したイベントが黙って捨てられる
 *     （画面共有が両画面で効かなかった原因。React `sse.ts` のコメントの続き）
 *  2. **死活判定は heartbeat 受信だけ**。`onerror` は「切れても更新されない画面」で発火しない
 *     ことがあるので当てにしない。45 秒受診が途れたら自前 close → open + `since` で
 *     ring buffer の残りを取り戻す（`doc/kb-presentation.md` §2 の教訓）
 *  3. `lastEventId` は**空文字と "0" を区別**して数値 id のときだけ `since` に覚える。
 *     空を 0 で拾うと再接続で ring 全件再生の弾幕嵐になる
 *
 * heartbeat（`Evt.HEARTBEAT`）は死活更新だけで使い、`onEvent` には流さない（React と同じ）。
 */
package app.konpeto.konpetools.web

import app.konpeto.konpetools.contract.Evt
import app.konpeto.konpetomoide.webapp.async.launch
import app.konpeto.konpetomoide.webapp.js.SseHandle
import app.konpeto.konpetomoide.webapp.js.nowMillis
import app.konpeto.konpetomoide.webapp.js.onNamed
import app.konpeto.konpetomoide.webapp.js.onOpen
import app.konpeto.konpetomoide.webapp.js.onError
import app.konpeto.konpetomoide.webapp.js.openEventSource

/** heartbeat 欠測で打ち切る閾値（ms）。サーバの `hb` 周期（20s）の 2 倍強。 */
private const val HEARTBEAT_TIMEOUT_MS = 45_000

/** watchdog の見回り周期（ms）。 */
private const val WATCH_INTERVAL_MS = 5_000

/**
 * 購読を開始し、後始末の口を返す。
 *
 * @param path SSE エンドポイント（`/api/d/events` 等・相対でOK）
 * @param params クエリ引数（`sseUrl` で組み立てたトークン等。値は encode して載せる）
 * @param onEvent `(イベント名, data 生文字列)` — 画面が `safeJson`/皿で読む。
 *   scalar ペイロード（`theme`・`idle_note`）は `jsonStringScalar` で文字列にする
 *   （wasm では JS 文字列を `unsafeCast<String>` できない実測制約のため、生文字列をそのまま渡す）
 * @param onStatus 接続 up/down の合図（表示の「接続中」インジケータ用・任意）
 * @return dispose（呼ぶと閉じて watchdog も止まる）
 */
fun subscribe(
    path: String,
    params: Map<String, String> = emptyMap(),
    onEvent: (name: String, raw: String) -> Unit,
    onStatus: (up: Boolean) -> Unit = {},
): () -> Unit {
    var es: SseHandle? = null
    var lastBeat = nowMillis()
    var since: Long? = null
    var closed = false

    fun buildUrl(replay: Boolean): String {
        val query = params.entries.joinToString("&") { (k, v) -> "${urlEncode(k)}=${urlEncode(v)}" }
        val replayParam = if (replay && since != null) "${if (query.isEmpty()) "" else "&"}since=$since" else ""
        return absUrl(path) + (if (query.isEmpty() && replayParam.isEmpty()) "" else "?$query$replayParam")
    }

    fun open(replay: Boolean) {
        if (closed) return
        val handle = openEventSource(buildUrl(replay)) ?: return
        es = handle
        handle.onOpen {
            lastBeat = nowMillis()
            onStatus(true)
        }
        // 自動再接続に任せず、死活は heartbeat だけで判断する（error は表示情報としてだけ聞く）
        handle.onError { onStatus(false) }
        for (name in Evt.ALL_IN_ORDER) {
            handle.onNamed(name) { data, lastEventId ->
                lastBeat = nowMillis()
                if (name == Evt.HEARTBEAT) return@onNamed
                lastEventId.toLongOrNull()?.let { since = it }
                onEvent(name, data)
            }
        }
    }

    open(false)
    launch {
        while (!closed) {
            sleep(WATCH_INTERVAL_MS)
            if (closed) break
            if (nowMillis() - lastBeat > HEARTBEAT_TIMEOUT_MS) {
                es?.close()
                onStatus(false)
                open(true)
            }
        }
    }
    return {
        closed = true
        es?.close()
    }
}
