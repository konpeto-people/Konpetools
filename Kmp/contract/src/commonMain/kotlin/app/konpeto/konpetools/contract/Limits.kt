/**
 * 長さ上限・トークン長（M26・P2-1）。散在リテラルにしない（AGENTS.md 集約方針）。
 *
 * 値は core `PresentationValidate.LIMITS` / `PresentationRandom.TOKEN_BYTES` と一致していること
 * （一致は `:core` の `ContractGoldenTest` が張る。ここで変えてもサーバが通さないだけで、
 * 検査が赤くなる）。
 */
package app.konpeto.konpetools.contract

/** 長さ上限（コードポイント数）。 */
object Limits {
    /** 横流れで読める上限。意図的な仕様 */
    const val COMMENT: Int = 30

    /** 弾幕に載らないので長くてよい */
    const val QUESTION: Int = 60
    const val NICKNAME: Int = 12
    const val TOPIC_TITLE: Int = 40
    const val TOPIC_DETAIL: Int = 200
    const val IDLE_NOTE: Int = 60

    /** 字幕 1 行（P22）。超えたらマイク画面が切る */
    const val SUBTITLE: Int = 120
}

/** トークン（URL パス ⇔ `x-rt-token`）。 */
object Tokens {
    /** 128bit。base64url で 22 文字。以上は QR が読みづらくなるだけ */
    const val BYTES: Int = 16
    const val LEN: Int = 22
}

/** 絵文字やサロゲートペアを 1 字として数える（コードポイント数・core `PresentationValidate.charLen` と同じ実装）。 */
fun charLen(s: String): Int {
    var count = 0
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) i += 2 else i += 1
        count++
    }
    return count
}
