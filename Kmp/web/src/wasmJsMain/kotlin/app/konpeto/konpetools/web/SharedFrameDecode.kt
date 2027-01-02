/**
 * 共有フレームのデコード表（重複調査 #4・2027-01-04）。
 *
 * Display.kt（上映側）と HostSse.kt（司会側）に同一の when 連鎖が重複していた
 * （SSE payload → 契約型フレームへの変換）。新共有フレーム追加時に片側だけ対応漏れすると
 * 「一方の画面だけ無反応」になるため 1 箇所に集約する。
 */
package app.konpeto.konpetools.web

import app.konpeto.konpetools.contract.Evt

/** 共有フレームイベントの payload を契約型フレーム値へ変換する（`applySharedFrame` の value 引数形）。
 *  @param name SSE イベント名（`Evt.isSharedFrame` が true のもの）。
 *  @param raw SSE の生 JSON 文字列。
 *  @return 契約型値（WShare/WControl/WOnair → 契約型、THEME/IDLE_NOTE → String）。未知名・decode 失敗は null。 */
internal fun decodeSharedFrame(name: String, raw: String): Any? =
    when (name) {
        Evt.SHARE -> safeJson(raw)?.unsafeCast<WShare>().toContract()
        Evt.CONTROL -> safeJson(raw)?.unsafeCast<WControl>().toContract()
        Evt.ONAIR -> safeJson(raw)?.unsafeCast<WOnair>().toContract()
        Evt.THEME, Evt.IDLE_NOTE -> jsonStringScalar(raw)
        else -> null
    }
