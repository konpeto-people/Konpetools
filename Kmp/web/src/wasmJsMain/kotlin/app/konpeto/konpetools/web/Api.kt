/**
 * サーバ API 呼びの口（M26・P2-3。React 版 `api.ts` の移植）。
 *
 * 橋 `fetchRequest`（wasm-dom）の上に React 実装と同じ約束を重ねる:
 *  - `x-rt-token` ヘッダ（開発用受け渡し。**本番は Cookie 昇格で消えるが、昇格後も同じ口で動く**）
 *  - エラー文面の契約（`ネットワークが届かない` / `このページはありません` / `送れなかった` —
 *    客席に出る文面なので React 版と**一致させておく**。サーバ `{error}` があればそれを優先）
 *  - 閉じ際送信 `postKeepalive` は失敗しても黙る（最後の保険はサーバ側 lease/watchdog）
 */
package app.konpeto.konpetools.web

import app.konpeto.konpetomoide.webapp.async.launch
import app.konpeto.konpetomoide.webapp.js.fetchRequest
import kotlin.js.JsAny

/** 開発用（vite 経由で Cookie を通せないとき）のトークン受け渡しヘッダ。 */
const val TOKEN_HEADER: String = "x-rt-token"

/** API 呼び出し結果。`data` は割った JSON 実体（皿へ unsafeCast して読む）。 */
class ApiResult(
    val ok: Boolean,
    /** HTTP ステータス。**fetch 自体が失敗して呼べたか不明なら 0**（React と同じ意味）。 */
    val status: Int,
    val data: JsAny?,
    /** 失敗時の文面（契約語）。成功時は空。 */
    val error: String,
)

/** ヘッダ JSON を作る（`content-type` は body があるときだけ・トークンはエスケープして埋める）。 */
private fun headersJson(
    token: String?,
    hasBody: Boolean,
): String? {
    val parts = mutableListOf<String>()
    if (hasBody) parts += """"content-type":"application/json""""
    if (!token.isNullOrEmpty()) parts += """"$TOKEN_HEADER":"${jsonEscape(token)}""""
    if (parts.isEmpty()) return null
    return "{" + parts.joinToString(",") + "}"
}

/**
 * API を叩く（React `api()` と同じ意味・同じ結果形）。
 *
 * @param path `/api/...`（相対でOK・同一originへ絶対化する）
 * @param token トークン（`null`/空でヘッダなし＝Cookie 昇格経路に任せる）
 * @param method HTTP メソッド
 * @param bodyJson JSON 本文文字列（`null` で本文なし）
 */
suspend fun api(
    path: String,
    token: String? = null,
    method: String = "GET",
    bodyJson: String? = null,
): ApiResult {
    val r = fetchRequest(absUrl(path), method, headersJson(token, bodyJson != null), bodyJson, keepalive = false)
    val status = r.status ?: return ApiResult(ok = false, status = 0, data = null, error = "ネットワークが届かない")
    val text = r.text ?: ""
    val parsed: JsAny? = if (text.isEmpty()) null else safeJson(text)
    val error =
        runCatching { parsed?.unsafeCast<WErrorBody>()?.error }.getOrNull()
            ?: if (status == 404) "このページはありません" else "送れなかった"
    return if (r.ok) {
        ApiResult(ok = true, status = status, data = parsed, error = "")
    } else {
        ApiResult(ok = false, status = status, data = parsed, error = error)
    }
}

/** JSON POST（body は皿から `jsJsonStringify` した文字列を渡す）。 */
suspend fun post(
    path: String,
    bodyJson: String?,
    token: String? = null,
): ApiResult = api(path, token, "POST", bodyJson)

/**
 * 生テキスト取得（export 用）。`api()` は JSON に割って原文の整形順を落としうるため、
 * **サーバ原文そのまま**を保存したい所はここを通す（status 0 は「呼べたか不明」）。
 */
suspend fun fetchRawText(
    path: String,
    token: String? = null,
): Pair<Int, String?> {
    val r = fetchRequest(absUrl(path), "GET", headersJson(token, false), null, keepalive = false)
    return (r.status ?: 0) to r.text
}

/**
 * EventSource はヘッダを付けられないのでクエリでトークンを渡す
 * （サーバは配信エンドポイントだけ認める・React `sseUrl` と同じ形）。
 */
fun sseUrl(
    path: String,
    token: String?,
): String = if (token.isNullOrEmpty()) path else "$path?t=${urlEncode(token)}"

/**
 * 閉じ際送信（pagehide / blur 用）。**失敗しても黙る** — 最後の保険はサーバ側 lease/watchdog で、
 * 閉じる画面を汚さない（React `postKeepalive` と同じ）。
 */
fun postKeepalive(
    path: String,
    bodyJson: String?,
    token: String? = null,
) {
    launch {
        fetchRequest(absUrl(path), "POST", headersJson(token, true), bodyJson, keepalive = true)
    }
}
