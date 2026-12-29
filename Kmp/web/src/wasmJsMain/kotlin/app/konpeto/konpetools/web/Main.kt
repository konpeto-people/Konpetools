/**
 * エントリ（M26・P2-4。React 版 `main.tsx` の対応物）。
 *
 * 4 画面を 1 アプリの 4 ルートにする（`/p`=参加者・`/d`=上映・`/h`=司会・`/m`=マイク。
 * `/d` `/h` はサーバが cookie 昇格してトークン無しで届く）。開発スパイク（`#mode=`）は
 * 画面ルーティングより先に見る（role ルートの 302 昇格で query が消える実測 → hash が安全路）。
 */
package app.konpeto.konpetools.web

import app.konpeto.konpetools.contract.Contract
import app.konpeto.konpetomoide.webapp.dom.elementById
import kotlinx.browser.document
import kotlinx.browser.window

/** 画面実装の移植状況（P2-7 Host で埋まる。webroot 開発中の暫定表示・本番ルートには出ない）。 */
private val pendingScreens = setOf(Screen.HOST)

private external interface BootPlate : kotlin.js.JsAny {
    var __konpeBooted: Boolean?
}

fun main() {
    // index.html の WasmGC ローダが見ている boot フラグ（`fail()` は立っていれば何もしない）
    runCatching { window.unsafeCast<BootPlate>().__konpeBooted = true }

    // スパイク/自己検査（Spike.kt・SelfTest.kt）は mode 優先
    when (locationParams["mode"]) {
        "core" -> {
            appSelfTest()
            return
        }
        // Urls モーダルの単独検査（Host 移植前の足場。P2-5 で Host 結線後に本網へ引き継ぐ）
        "urls" -> {
            openUrlsModal(locationParams["ht"], {})
            return
        }
        "b", "host", "display" -> {
            spikeMain()
            return
        }
    }
    if (window.location.search.contains("mode=")) {
        spikeMain()
        return
    }

    // #root 不在なら何もできない（index.html の構造ミスは elementById 側で音沙汰なく落とさない設計だが、
    // spike 用の別 webroot でも動くようにここでは黙って逃がす）
    val root = runCatching { elementById("root") }.getOrNull() ?: return
    val (screen, token) = routeOf(window.location.pathname)
    when (screen) {
        Screen.PAD -> if (token != null) mountPad(root, token) else noPage(root)
        Screen.MIC -> if (token != null) mountMic(root, token) else noPage(root)
        // /d は cookie 昇格後トークン無しで届く（無くても同じ画面・契約 §1）
        Screen.DISPLAY -> mountDisplay(root, token)
        Screen.HOST -> if (screen in pendingScreens) pending(root, screen) else noPage(root)
        Screen.NONE -> noPage(root)
    }
}

/** 不一致と同じ応答を返す（情報は Nothing・契約 §0 の `p.no-page`）。 */
private fun noPage(root: org.w3c.dom.HTMLElement) {
    val p = document.createElement("p")
    p.className = "no-page"
    p.textContent = "このページはありません"
    root.appendChild(p)
}

/** 移植中画面の暫定表示（P2-6 まで。`.app` 本番ではこのファイル自体が旧 React 成果物に差的に出ない）。 */
private fun pending(
    root: org.w3c.dom.HTMLElement,
    screen: Screen,
) {
    val p = document.createElement("p")
    p.className = "m26-pending"
    p.textContent = "${screen.name} 画面は移植中（M26 P2・${Contract.MARKER}）"
    root.appendChild(p)
}
