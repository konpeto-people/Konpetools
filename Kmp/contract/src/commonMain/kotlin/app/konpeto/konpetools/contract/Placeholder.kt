/**
 * EVT・DTO 契約の実体は P2-1 で移す（`shared.ts` の EVT 定数 ⇔ core `PresentationModels` の
 * ゴールデン一致テスト込み）。P0 足場段階では空の契約モジュールとして存在だけを証明する。
 *
 * 配置根拠: doc/plan-presentation-wasm-dom.md §3（core は侵入しない。web 側がこれを引く）
 */
package app.konpeto.konpetools.contract

/** 契約モジュールが生きていることの最小スモーク（P0-4 足場検査用） */
object Contract {
    /** 契約の系譜标识。web ⇔ サーバのどちら側からも読める文字列 */
    const val MARKER: String = "konpe-presentation-contract"
}
