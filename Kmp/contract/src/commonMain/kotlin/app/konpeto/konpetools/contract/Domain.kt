/**
 * 状態 DTO と語彙（M26・P2-1）。wire（JSON）上の形をそのまま受ける素の data class。
 *
 * **JSON の解析は `:web` 側**（このモジュールはシリアライズ依存を持たない — 境界は依存ゼロ）。
 * フィールド名・既定値はサーバの応答と一致していること（golden は core 側テスト＋検査台）。
 * 由来: React 版 `shared.ts` の型（コメントの系譜をここへ移した）。
 */
package app.konpeto.konpetools.contract

/** 1 投稿（comment / question）。`hidden` は「上映から消した」記録（記録は消さない）。 */
data class Item(
    val id: String,
    val seq: Int,
    val kind: String,
    val text: String,
    val nickname: String,
    val createdAt: Double,
    val hidden: Boolean = false,
)

/** 議題。 */
data class Topic(
    val id: String,
    val title: String,
    val detail: String,
    val createdAt: Double,
)

/**
 * 上映中の射影。`kind == null` = 待機中（上映は QR 全画面）。
 * `toc` は**目次を上映中だけ**入る登録済み議題タイトル（追加順・detail は載せない）。
 */
data class OnairView(
    val kind: String?,
    val id: String?,
    val title: String?,
    val detail: String?,
    val toc: List<String>? = null,
)

/** 上映コントロール。`clap` は司会が拍手ボタンを押している間だけ true（中身は上映側で合成）。 */
data class Control(
    val paused: Boolean,
    val clap: Boolean,
    val subtitles: Boolean,
)

/** 画面共有の状態（ring buffer に載らない低頻度状態）。 */
data class Share(
    val state: String,
    val kind: String?,
    val label: String,
    val updatedAt: Double,
)

/** 字幕 1 フレーム。`text == ""` は消去指示（ring buffer・export に残さない速報）。 */
data class SubtitleFrame(
    val text: String,
    val final: Boolean,
)

/** 上映向け射影 state（snapshot の形）。Host はこれに topics/items を足して使う。 */
data class DisplayState(
    val seq: Int,
    val onair: OnairView,
    val control: Control,
    val share: Share,
    val theme: String,
    val idleNote: String,
)

/** 共有語彙（wire 値）。 */
object ShareStates {
    const val OFF: String = "off"
    const val CONNECTING: String = "connecting"
    const val LIVE: String = "live"
    const val ERROR: String = "error"

    val ALL: List<String> = listOf(OFF, CONNECTING, LIVE, ERROR)
}

/** 共有の種類（wire 値）。 */
object ShareKinds {
    const val SCREEN: String = "screen"
    const val CAMERA: String = "camera"
}

/** WebRTC シグナリングの型（サーバが通す 4 種だけ）。 */
object ShareSignalTypes {
    const val OFFER: String = "offer"
    const val ANSWER: String = "answer"
    const val ICE: String = "ice"
    const val READY: String = "ready"

    val ALL: Set<String> = setOf(OFFER, ANSWER, ICE, READY)
}

/** 上映中の種類（wire 値）。 */
object OnairKinds {
    const val TOPIC: String = "topic"
    const val QUESTION: String = "question"
    const val TOC: String = "toc"

    val ALL: List<String> = listOf(TOPIC, QUESTION, TOC)
}

/** 投稿の种类（wire 値）。 */
object ItemKinds {
    const val COMMENT: String = "comment"
    const val QUESTION: String = "question"
}

/** 背景（P20）。`html.light` を付けるかどうかの 2 値だけ。 */
object Themes {
    const val DARK: String = "dark"
    const val LIGHT: String = "light"
}

/** 保存・再開後は必ずこれ。嘘の「共有中」を作らない。 */
fun offShare(): Share = Share(ShareStates.OFF, null, "", 0.0)

/** 射影 state の初期値（snapshot 到着前の seed）。画面は「未定」を扱わない。 */
val EMPTY_DISPLAY_STATE: DisplayState = DisplayState(
    seq = 0,
    onair = OnairView(null, null, null, null),
    control = Control(paused = false, clap = false, subtitles = true),
    share = offShare(),
    theme = Themes.DARK,
    idleNote = DEFAULT_IDLE_NOTE,
)

/** 待機中の注記の既定（P21）。 */
const val DEFAULT_IDLE_NOTE: String = "QR を読み込むと書き込めます"

/** 上映中の種類 → 画面に出す語。司会ヘッダ / 上映 badge / 参加者 footer が同じ 1 本を読む。 */
fun onairLabel(kind: String): String = when (kind) {
    OnairKinds.TOPIC -> "議題"
    OnairKinds.QUESTION -> "質問"
    OnairKinds.TOC -> "目次"
    else -> kind
}

/**
 * SSE 共有フレーム → state。司会と上映で**一字一句おんなじ 5 分岐だけ**ここ寄せる
 * （React 版 `shared.ts` `applySharedFrame` の系譜。`snapshot`/`signal` は画面側で副作用が
 * 違うので各自に残す）。このモジュールは JSON を触らないので `frame` は呼び出し側の
 * 解析済み値（`Any?`）。型が合わないと未知フレーム扱いで `prev` をそのまま返す。
 */
fun DisplayState.applySharedFrame(
    name: String,
    frame: Any?,
): DisplayState = when (name) {
    Evt.SHARE -> (frame as? Share)?.let { copy(share = it) } ?: this
    Evt.CONTROL -> (frame as? Control)?.let { copy(control = it) } ?: this
    Evt.ONAIR -> (frame as? OnairView)?.let { copy(onair = it) } ?: this
    Evt.THEME -> (frame as? String)?.let { copy(theme = it) } ?: this
    Evt.IDLE_NOTE -> (frame as? String)?.let { copy(idleNote = it) } ?: this
    else -> this
}
