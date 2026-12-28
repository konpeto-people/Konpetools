package app.konpeto.konpetools.core.api

/**
 * ペーストボード平文 UTI（読み・書き・自己判定の**単一データ源**）。
 * 重複調査 #4（2026-12-27）: 「public.utf8-plain-text」が生リテラル 2 箇所+private const 1 個に
 * 散在していた（AGENTS「散在リテラルは Core の既定値に集める」）。
 */
public const val PASTEBOARD_PLAIN_TEXT_UTI: String = "public.utf8-plain-text"

/**
 * ペーストボードの抽象。**OS 差分の唯一の穴**（D-7。Swift `PasteboardBridge` の契約写し）。
 * 実装はシェル側（macOS では NSPasteboard を包った型）。Core は形だけを定義する。
 */
interface PasteboardBridge {
    /** ペーストボードが変化するごとに増える回数。変化検知の判定に使う（D-5）。 */
    val changeCount: Int

    /** 履歴に残すテキスト。記録すべきでない内容（シークレット等）なら null。 */
    fun stringForRecord(): String?

    /**
     * 履歴からペーストボードへ書き戻す（選んだ項目を貼るための口）。
     * 実装側は「自分の書き込み」であることを示す目印も一緒に載せること —
     * 記録ポーリングが自分の書き込みを履歴に再登録するループを防ぐ。
     */
    fun writeForPaste(text: String)
}
