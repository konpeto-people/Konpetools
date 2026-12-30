/**
 * SSE 配信イベント名の契約（M26・P2-1）。
 *
 * サーバ（core `PresentationEvent`）と wasm フロント（`:web`）が**同じ文字列**を読むための 1 本。
 * 文字列の実体はこのモジュールに置き、core は**テストで一致を張る**（core 製品コードは侵入しない —
 * `:core` の `ContractGoldenTest` が順序込みで照合し、片方だけ増やすと赤くなる）。
 */
package app.konpeto.konpetools.contract

/** 契約モジュールが生きていることの最小スモーク（P0-4 足場検査用）。 */
object Contract {
    /** 契約の系譜标识。web ⇔ サーバのどちら側からも読める文字列 */
    const val MARKER: String = "konpe-presentation-contract"
}

/** 配信イベント名。値は wire 上（SSE `event:`）の文字列そのもの。変更はサーバと同席で。 */
object Evt {
    /** 再接続時の全量。 */
    const val SNAPSHOT: String = "snapshot"
    const val ITEM: String = "item"
    const val TOPICS: String = "topics"
    const val ONAIR: String = "onair"
    const val CONTROL: String = "control"
    const val HIDE: String = "hide"
    const val CLEAR: String = "clear"

    /** 共有状態の変化。off / connecting / live / error の 4 状態だけ（低頻度）。 */
    const val SHARE: String = "share"

    /** 背景。司会と上映が同じフレームで従う（参加者には流さない）。 */
    const val THEME: String = "theme"

    /** 待機中の注記（P21）。string をそのまま載せる。 */
    const val IDLE_NOTE: String = "idle_note"

    /** WebRTC シグナリング中継。ring buffer を通らない（高頻度・volatile）。 */
    const val SIGNAL: String = "share-signal"

    /** 字幕。ring buffer を通らない（速報）。上映だけに流れる。 */
    const val SUBTITLE: String = "subtitle"

    /** heartbeat。コメント行でなく必ず event として届く（watchdog 誤発火防止の実測済み契約）。 */
    const val HEARTBEAT: String = "hb"

    /** 全イベント（core `PresentationEvent.ALL_IN_ORDER` と同順であることを golden テストが張る）。 */
    val ALL_IN_ORDER: List<String> = listOf(
        SNAPSHOT, ITEM, TOPICS, ONAIR, CONTROL, HIDE, CLEAR, SHARE, THEME, IDLE_NOTE, SIGNAL, SUBTITLE, HEARTBEAT,
    )

    /**
     * 共有フレーム 5 種（share / control / onair / theme / idle_note）かどうか。
     * 司会・上映が同じ 5 分岐だけ共有する（React era `isSharedFrame` の契約写し）。
     */
    fun isSharedFrame(name: String): Boolean =
        name == SHARE || name == CONTROL || name == ONAIR || name == THEME || name == IDLE_NOTE
}
