/**
 * P0 足場エントリ（M26・plan P0-4）。画面実装は P2 で `ui/` として生やす。
 *
 * ここでの証明対象は 3 つだけ: ①wasm-dom 0.3.0 が konpetools の Kotlin 2.4.21 で解決・リンクできる
 * ②`--lt-serve` が `.wasm` を正しい Content-Type で配信しブラウザが起動できる
 * ③:contract が wasm 側から読める（契約共有の通路）。画面・API はまだ何もしない。
 */
package app.konpeto.konpetools.web

import app.konpeto.konpetools.contract.Contract
import kotlinx.browser.document
import kotlinx.browser.window

fun main() {
    // P1 スパイク（Spike.kt）は **hash** で mode を受ける（role ルートの 302 昇格で query が消える実測）。
    // 無印（hash も search も無し）は P0 の hello
    if (window.location.hash.contains("mode=") || window.location.search.contains("mode=")) {
        spikeMain()
        return
    }
    val root = document.getElementById("root") ?: return
    root.textContent = "konpe-web wasm: hello（${Contract.MARKER}）"
}
