/**
 * wire（JSON）⇄ `:contract` 型の架け橋（M26・P2-3）。
 *
 * `:contract` は JSON 依存ゼロの素の data class（境界）。**JSON を割るのは `:web` のみ**で、
 * 皿は JS 実体のまま読む（external interface・wasm-dom の `jsJsonParse` 作法）。ここで
 * contract 型へ写したあとは画面は JS 値を触らない — 弾幕純ロジック等が contract 型で
 * 検査できる状態を保つ。
 *
 * キー・既定値はサーバの `PresentationJSONEncode` と一致（キー順は書き出し側なので読み取りは
 * 順に依存しない。`hidden` は true のときだけキーが出る契約）。
 */
package app.konpeto.konpetools.web

import app.konpeto.konpetools.contract.Control
import app.konpeto.konpetools.contract.DisplayState
import app.konpeto.konpetools.contract.EMPTY_DISPLAY_STATE
import app.konpeto.konpetools.contract.Item
import app.konpeto.konpetools.contract.OnairView
import app.konpeto.konpetools.contract.Share
import app.konpeto.konpetools.contract.Topic
import app.konpeto.konpetools.contract.offShare
import app.konpeto.konpetomoide.webapp.js.jsJsonParse
import app.konpeto.konpetomoide.webapp.js.jsJsonStringify
import kotlin.js.JsAny
import kotlin.js.JsArray
import kotlin.js.JsName

/** JSON 文字列を割る（React `safeJson` と同じ意味。壊れていれば null）。 */
fun safeJson(text: String): JsAny? = jsJsonParse(text)

// --- JS scalar / 文字列配列の読み方（wasm-dom 実測の制約に従う）-------------------------------
//
// wasm では **`String` は `JsAny` のサブタイプではない**（`unsafeCast<String>()` が通らない・
// wasm-dom IdbGlue 冒頭に実測記録）。JS 実体から文字列を読む唯一の通路は
// 「external 宣言の型として `String` と書いたプロパティ経由」か「`JSON.stringify` して
// Kotlin 側で割る」のどちらか。ここは後者の mini パーサ（scalar と文字列配列の 2 形だけ）。

/** JSON 文字列リテラル 1 個を割る（`"light"` → `light`）。scalar でなければ null。 */
fun jsonStringScalar(raw: String): String? {
    val t = raw.trim()
    if (!t.startsWith("\"")) return null
    return parseJsonStringAt(t, 0)?.first
}

/** 文字列だけ入った JSON 配列を割る（`["a","b"]` → listOf("a","b")）。壊れ要素は捨てる。 */
fun jsonStringArrayRaw(raw: String?): List<String> {
    val t = raw?.trim() ?: return emptyList()
    if (!t.startsWith("[")) return emptyList()
    val out = mutableListOf<String>()
    var i = 1
    while (i < t.length) {
        val c = t[i]
        if (c == '"' || c == '\'') {
            parseJsonStringAt(t, i)?.let { (s, next) ->
                out += s
                i = next
            } ?: run { i++ }
        } else {
            if (c == ']') break
            i++
        }
    }
    return out
}

/** `from` から JSON 文字列リテラルを 1 個読む。（本文, 次の位置）。読み違えたら null。 */
private fun parseJsonStringAt(s: String, from: Int): Pair<String, Int>? {
    if (from >= s.length || s[from] != '"') return null
    val out = StringBuilder()
    var i = from + 1
    while (i < s.length) {
        val c = s[i]
        if (c == '"') return out.toString() to (i + 1)
        if (c == '\\') {
            if (i + 1 >= s.length) return null
            when (val e = s[i + 1]) {
                '"' -> out.append('"')
                '\\' -> out.append('\\')
                '/' -> out.append('/')
                'b' -> out.append('\b')
                'f' -> out.append('\u000C')
                'n' -> out.append('\n')
                'r' -> out.append('\r')
                't' -> out.append('\t')
                'u' -> {
                    if (i + 5 >= s.length) return null
                    val cp = s.substring(i + 2, i + 6).toIntOrNull(16) ?: return null
                    out.append(cp.toChar())
                    i += 4
                }
                else -> return null
            }
            i += 2
        } else {
            out.append(c)
            i++
        }
    }
    return null
}

/** JsArray 実体 → JSON 文字列（wasm-dom 実測「一覧は stringify して 1 本の文字列で受ける」）。 */
private fun jsStringify(v: JsAny?): String? = runCatching { jsJsonStringify(v) }.getOrNull()

// --- 皿（wire JSON の言い直し。読み取り専用・足りないキーは null で出る）---------------------

/** 投稿 1 件（`EVT.ITEM` のペイロード・snapshot の `items[]`）。 */
external interface WItem : JsAny {
    val id: String?
    val seq: Double?
    val kind: String?
    val text: String?
    val nickname: String?
    val createdAt: Double?
    val hidden: Boolean?
}

/** 議題 1 件。 */
external interface WTopic : JsAny {
    val id: String?
    val title: String?
    val detail: String?
    val createdAt: Double?
}

/** 上映中の射影。`toc` は配列または不在。 */
external interface WOnair : JsAny {
    val kind: String?
    val id: String?
    val title: String?
    val detail: String?
    val toc: JsArray<JsAny?>?
}

/** 上映コントロール。 */
external interface WControl : JsAny {
    val paused: Boolean?
    val clap: Boolean?
    val subtitles: Boolean?
}

/** 共有状態。 */
external interface WShare : JsAny {
    val state: String?
    val kind: String?
    val label: String?
    val updatedAt: Double?
}

/** 字幕 1 フレーム。`final` は Kotlin 予約語なので `@JsName` で wire 名を張る。 */
external interface WSubtitle : JsAny {
    val text: String?

    @JsName("final")
    val isFinal: Boolean?
}

/** シグナリング中継フレーム（`candidate` は JS 実体をそのまま向こうへ返す）。 */
external interface WSignal : JsAny {
    val type: String?
    val from: String?
    val sdp: String?
    val candidate: JsAny?
}

/** `{ error }` 皿（サーバ検証エラーの型）。 */
external interface WErrorBody : JsAny {
    val error: String?
}

/** 上映向け snapshot（表示射影 6 キー）。 */
external interface WDisplayState : JsAny {
    val seq: Double?
    val onair: WOnair?
    val control: WControl?
    val share: WShare?
    val theme: String?
    val idleNote: String?
}

/** 司会向け snapshot（表示射影 + `topics` + `items` — TS の spread 順のキー）。 */
external interface WHostState : JsAny {
    val seq: Double?
    val onair: WOnair?
    val control: WControl?
    val share: WShare?
    val theme: String?
    val idleNote: String?
    val topics: JsArray<JsAny?>?
    val items: JsArray<JsAny?>?
}

// --- contract 型への写し（足りないキーは既定値で「未定を作らない」）----------------------------

/** 投稿へ写す。必須キー（id/kind/text）が揃わなければ null（化け物皿を画面に流さない）。 */
fun WItem?.toContract(): Item? {
    if (this == null) return null
    val id = id ?: return null
    val kind = kind ?: return null
    val text = text ?: return null
    return Item(
        id = id,
        seq = seq?.toInt() ?: 0,
        kind = kind,
        text = text,
        nickname = nickname ?: "",
        createdAt = createdAt ?: 0.0,
        hidden = hidden == true,
    )
}

/** 議題へ写す（title/detail 欠落は空文字で受ける — 画面は「未定」を扱わない）。 */
fun WTopic?.toContract(): Topic? {
    if (this == null) return null
    val id = id ?: return null
    return Topic(id = id, title = title ?: "", detail = detail ?: "", createdAt = createdAt ?: 0.0)
}

/** 文字列配列の実体（`toc` 等）→ Kotlin List（stringify してから mini パーサで割る）。 */
fun jsStringArray(v: JsAny?): List<String> = jsonStringArrayRaw(jsStringify(v))

/** JsArray<皿> → 写し関数で List<T>（化け物要素は飛ばす。添字は `JsAny?` で返る）。 */
fun <T> jsArrayMap(
    v: JsArray<JsAny?>?,
    map: (JsAny?) -> T?,
): List<T> {
    if (v == null) return emptyList()
    val out = ArrayList<T>(v.length)
    for (i in 0 until v.length) map(v[i])?.let { out += it }
    return out
}

/** 上映射影へ写す。 */
fun WOnair?.toContract(): OnairView =
    OnairView(
        kind = this?.kind,
        id = this?.id,
        title = this?.title,
        detail = this?.detail,
        toc = if (this?.toc != null) jsStringArray(toc) else null,
    )

/** 上映コントロールへ写す（欠落は「動いている」側＝React の初期値と同じ）。 */
fun WControl?.toContract(): Control =
    Control(
        paused = this?.paused == true,
        clap = this?.clap == true,
        subtitles = this?.subtitles ?: true,
    )

/** 共有状態へ写す（化け物は off に倒す — 嘘の「共有中」を作らない）。 */
fun WShare?.toContract(): Share {
    val state = this?.state ?: return offShare()
    return Share(
        state = state,
        kind = this.kind,
        label = this.label ?: "",
        updatedAt = this.updatedAt ?: 0.0,
    )
}

/** 字幕 1 フレームへ写す（text 欠落は消去扱い＝空文字・final 既定 false）。 */
fun WSubtitle?.toContract(): Pair<String, Boolean> = (this?.text ?: "") to (this?.isFinal == true)

/** 上映向け snapshot を表示射影へ写す。 */
fun WDisplayState?.toContract(): DisplayState =
    DisplayState(
        seq = this?.seq?.toInt() ?: EMPTY_DISPLAY_STATE.seq,
        onair = this?.onair.toContract(),
        control = this?.control.toContract(),
        share = this?.share.toContract(),
        theme = this?.theme ?: EMPTY_DISPLAY_STATE.theme,
        idleNote = this?.idleNote ?: EMPTY_DISPLAY_STATE.idleNote,
    )

/** 司会向け snapshot の追加 2 キー（topics/items）。表示射影は上位の `WDisplayState?.toContract()` で写す。 */
fun WHostState?.topicsContract(): List<Topic> = jsArrayMap(this?.topics) { it?.unsafeCast<WTopic>().toContract() }

fun WHostState?.itemsContract(): List<Item> = jsArrayMap(this?.items) { it?.unsafeCast<WItem>().toContract() }
