/**
 * 背景の適用（M26・P2-3。React 版 `theme.ts` の移植）。
 *
 * 配色そのものは `styles.css` の `html.light` 1 枚だけなので、**`html` の class を
 * 付け外しするのはここだけ**。真実は画面ごとに 1 本ずつある（`doc/plan-theme.md`）:
 *  - **司会と上映** = サーバの `state.theme`（SSE `theme` イベントと同じフレームで従う）
 *  - **参加者** = その端末の `prefers-color-scheme`（客席のスマホをステージの背景に縛らない）
 *
 * 以前のような `?light` / localStorage / `L` キーは無い。フロント側に記憶も打鍵も作らない。
 */
package app.konpeto.konpetools.web

import app.konpeto.konpetools.contract.Themes
import app.konpetolin.js.onThemeChange
import app.konpetolin.js.prefersLight
import kotlinx.browser.document
import kotlin.js.JsAny

/** `className` を文字列で読む皿（Element 実体の縛り無く効く）。 */
private external interface ClassPlate : JsAny {
    var className: String?
}

/** 入力欄判定の皿（`isContentEditable` は wasm バインディングに無いので JS 実体から引く）。 */
private external interface TypingPlate : JsAny {
    val tagName: String?
    val isContentEditable: Boolean?
}

fun htmlHasLightClass(): Boolean =
    runCatching {
        document.documentElement?.unsafeCast<ClassPlate>()?.className.orEmpty().split(" ").contains("light")
    }.getOrDefault(false)

/** `html` の `light` class を theme に合わせる（付け外しはここだけ・React `paintTheme` と同じ）。
 *  P10-② 配線（2026-12-30）: konpetolin `tokens.css` のダーク 1 枚は `html[data-theme=dark]` で
 *  切り替わるため、class と**同じ真実から** `data-theme` 属性もここでたたく（入口はここ 1 本のまま）。 */
fun paintTheme(theme: String) {
    val html = document.documentElement ?: return
    val cls = runCatching { html.unsafeCast<ClassPlate>() }.getOrNull() ?: return
    val kept = (cls.className ?: "").split(" ").filter { it.isNotEmpty() && it != "light" }
    cls.className = if (theme == Themes.LIGHT) (kept + "light").joinToString(" ") else kept.joinToString(" ")
    runCatching { html.setAttribute("data-theme", if (theme == Themes.LIGHT) "light" else "dark") }
}

/**
 * 参加者画面だけが呼ぶ。この端末のライト／ダークに追随し、会場途中で OS を切り替えても追う
 * （`prefers-light` の計測は wasm-dom `MediaQueryGlue`・切替わりは `onThemeChange`）。
 */
fun watchSystemTheme() {
    paintTheme(if (prefersLight()) Themes.LIGHT else Themes.DARK)
    onThemeChange { paintTheme(if (prefersLight()) Themes.LIGHT else Themes.DARK) }
}

/**
 * 入力中最かどうか。**グローバルに聴いているキー操作（Esc）を入力欄の打鍵と混同しないための
 * 1 判定**。`isContentEditable` を忘れると「入力中に Esc → 上映が止まる」が黙って起きる
 * （React `isTyping` の教訓・`doc/kb-host-screen.md` §10 ④）。
 */
fun isTyping(target: JsAny?): Boolean {
    if (target == null) return false
    val plate = runCatching { target.unsafeCast<TypingPlate>() }.getOrNull() ?: return false
    return plate.tagName == "INPUT" || plate.tagName == "TEXTAREA" || plate.isContentEditable == true
}
