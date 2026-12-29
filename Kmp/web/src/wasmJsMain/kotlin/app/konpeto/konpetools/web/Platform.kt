/**
 * `:web` 画面共通のmini道具（M26・P2-3）。
 *
 * React 版で各画面が持っていた「URL・待機・JSON 埋め込み」の断りを 1 本に寄せる
 * （AGENTS.md の集約方針）。画面実装（P2-4 以降）はここ経由で OS 穴を触らない。
 */
package app.konpeto.konpetools.web

import kotlinx.browser.window
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/** 同一originの絶対URL（橋 `fetchRequest` / `openEventSource` は絶対URLを待つ）。 */
fun absUrl(path: String): String =
    if (path.startsWith("http://") || path.startsWith("https://")) path else window.location.origin + path

/** suspend 版 setTimeout（watchdog ループ・非同期再試行が sleep 代わりに使う）。 */
suspend fun sleep(ms: Int): Unit =
    suspendCoroutine { c ->
        window.setTimeout({ c.resume(Unit); null }, ms)
    }

/**
 * JSON 文字列リテラル内へ埋め込むためのエスケープ。
 *
 * トークンは URL 由来（信用できない文字列）なので素の連結をしない。壊れた JSON は
 * 橋 `fetchRequest` が `ok=false` で弾くが、ここで常に妥当な JSON を作って原因を絞らせない。
 */
fun jsonEscape(s: String): String =
    buildString(s.length + 2) {
        for (c in s) {
            when {
                c == '"' -> append("\\\"")
                c == '\\' -> append("\\\\")
                c == '\n' -> append("\\n")
                c == '\r' -> append("\\r")
                c == '\t' -> append("\\t")
                c.code < 0x20 -> append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> append(c)
            }
        }
    }

/** URL クエリ値の最小エンコード（トークンは base64url 字母なので通常は素通しで同じ）。 */
fun urlEncode(s: String): String =
    buildString(s.length) {
        for (c in s) {
            if (c.isLetterOrDigit() || c == '-' || c == '_' || c == '.' || c == '~') append(c) else {
                for (b in c.toString().encodeToByteArray()) append("%").append((b.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0'))
            }
        }
    }

/**
 * 画面引数の受け取り口: **hash 優先・query フォールバック**。
 *
 * ★実測（`doc/kb-presentation.md` §15）: role ルート（`/p/<t>` 等）はサーバが 302 で cookie 昇格
 * するため **クエリ文字列は消える**。ブラウザはリダイレクトでも hash を保つので、引数は hash で
 * 渡すのが唯一の安全路（スパイク `?mode=` 実測の続き）。
 */
val locationParams: Map<String, String>
    get() {
        val raw = window.location.hash.removePrefix("#").ifEmpty { window.location.search.removePrefix("?") }
        return raw.split("&")
            .filter { it.contains("=") }
            .associate { it.substringBefore("=") to it.substringAfter("=") }
    }
