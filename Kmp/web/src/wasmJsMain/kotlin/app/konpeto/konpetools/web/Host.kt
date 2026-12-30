/**
 * 司会画面（M26・P2-7。React 版 `Host.tsx` 784 行の移植・DOM 契約 §4）。
 *
 * 操作速度が座談会の進行速度 — クリック数と打鍵数は React 版から一歩も落とさない
 * （3 ペイン・`↑↓`+`Enter` で上映・`Esc` で待機・楽観更新なし=サーバの SSE が真実）。
 *
 * hooks⇔対応表は `doc/plan-presentation-wasm-dom.md` P2-7 の節（対応表どおり：
 * useState→クロージャ+render、useEffect→差分副作用/afterMillis ループ/window 結線、
 * usePicker→カーソル 2 個+`<ul>` 保持。張替え禁止の要素は結線済みなので保持する）。
 *
 * 1245 行 → 400 行分割（スタイル規則 4・責務の縫い目）。同じ package のまま宣言だけ移したので
 * 呼び出し構文と挙動は無変更（React の hooks を写したクロージャは [HostMount] インスタンスが持つ）:
 *  - `Host.kt` … 入口（[mountHost]）
 *  - `HostMount.kt` … 司会 UI の状態と生命線（サーバ操作・mount/dispose）
 *  - `HostDom.kt` … DOM 製作と恒久結線
 *  - `HostRender.kt` … render（DOM 同期）・行の張り替え・画面文言
 *  - `HostShare.kt` … 画面共有（このタブが送り主の生死）
 *  - `HostExport.kt` … export のファイル落し（Blob/objectURL）
 *  - `HostSse.kt` … 配信（SSE）の受け口
 *  - `HostBridge.kt` … JS 橋 plate（読み直し宣言）と小道具
 */
package app.konpeto.konpetools.web

import app.konpetolin.dom.clearChildren
import org.w3c.dom.HTMLElement

/**
 * 司会画面を `root` に描画する。返り値は後始末の口。
 *
 * @param token `/h/<t>` のトークン（cookie 昇格後も同じ口）
 */
fun mountHost(
    root: HTMLElement,
    token: String?,
): () -> Unit {
    root.clearChildren()
    return HostMount(root, token).mount()
}
