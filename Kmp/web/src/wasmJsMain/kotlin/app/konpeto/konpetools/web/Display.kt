/**
 * 上映画面（M26・P2-6。React 版 `Display.tsx` の移植・DOM 契約 §1）。
 *
 * 反応の核に DOM を入れない（wasm-dom 教訓 B-8/B-9）: state は Kotlin の値だけ持っていて、
 * `render()` が DOM へ同期する。reconciler は無いので「保持して同期する要素」と「都度再構築する
 * 要素」を明示で分ける —
 *  - 保持: `.screen` 枠・`.danmaku-stage`（lanes は生成時高さで確定）・QR img 2 枚（差し替え
 *    再読み込みのちらつき防止）・共有レイヤーの `<video>`（再生中につきもの）
 *  - 都度再構築: onair 節の中身・字幕帯・footer（ノード数が小さく、画像/アニメーションを持たない）
 *
 * 見張り 3 本（契約 §1「同等の挙動」）: 映像 stall（2s×3→error 報告）・字幕 60 秒無更新で消去・
 * snapshot 時の `ready` 再要求。
 */
package app.konpeto.konpetools.web

import app.konpeto.konpetools.contract.EMPTY_DISPLAY_STATE
import app.konpeto.konpetools.contract.Evt
import app.konpeto.konpetools.contract.DisplayState
import app.konpeto.konpetools.contract.ShareStates
import app.konpeto.konpetools.contract.applySharedFrame
import app.konpeto.konpetools.contract.onairLabel
import app.konpeto.konpetomoide.webapp.async.launch
import app.konpeto.konpetomoide.webapp.dom.clearChildren
import app.konpeto.konpetomoide.webapp.js.JsPromise
import app.konpeto.konpetomoide.webapp.js.MediaStreamHandle
import app.konpeto.konpetomoide.webapp.js.afterMillis
import app.konpeto.konpetomoide.webapp.js.awaitOrThrow
import app.konpeto.konpetomoide.webapp.js.cancelAfter
import app.konpeto.konpetomoide.webapp.js.nowMillis
import kotlinx.browser.document
import org.w3c.dom.HTMLElement
import kotlin.js.JsAny

/** 映像がこれだけ進まなければ「止まった」と見る（司会タブが落ちたときの見張り）。 */
private const val STALL_CHECK_MS = 2000
private const val STALL_LIMIT = 3

/** 字幕の見張り（マイクタブがクラッシュすると消去指示も飛んでこない・幽霊字幕を残さない）。 */
private const val SUBTITLE_HOLD_MS = 60_000
private const val SUBTITLE_WATCH_MS = 5_000

/** `<video>` の読み直し宣言（kotlinx の MediaProvider 系は wasm で読めない実測・Spike と同じ）。 */
private external interface VideoOpsPlate : JsAny {
    var srcObject: JsAny?

    val videoWidth: Int
    val currentTime: Double

    fun play(): JsPromise?
}

/** `{ id }` 皿（`EVT.HIDE` ペイロード）。 */
private external interface IdPlate : JsAny {
    val id: String?
}

/**
 * 上映画面を `root` に描画する。返り値は後始末の口（SSE/弾幕/共有/見張りを全部止める）。
 *
 * @param root `#root`
 * @param token `/d/<t>` のトークン（cookie 昇格後はなしでも届くが、あっても同じ口）
 */
fun mountDisplay(
    root: HTMLElement,
    token: String?,
): () -> Unit {
    root.clearChildren()

    // --- 状態（React useState/useRef 対応） ---------------------------------------------------------
    var state = EMPTY_DISPLAY_STATE
    var up = false
    var stalled = false
    val finals = mutableListOf<String>() // 確定済みの直近 2 行
    var interim = ""
    var subSeen = 0.0
    var stream: MediaStreamHandle? = null
    var peer: ShareSession? = null
    var reported = false // 初フレーム live 報告は 1 回だけ
    var alive = true

    // 局所 fun の前参照は張れない（Kotlin 実測）ので、render をまたぐコールバックは var 経由。
    // （playing リスタ → 停止状態の再描画 の环だけ）
    var rerender: () -> Unit = {}

    // --- 骨格（構造 1 回） ---------------------------------------------------------------------------
    val screen = document.createElement("div").unsafeCast<HTMLElement>()
    screen.className = "screen"
    root.appendChild(screen)
    val onairSection = document.createElement("section").unsafeCast<HTMLElement>()
    onairSection.className = "onair"
    screen.appendChild(onairSection)
    val danmakuArea = document.createElement("section").unsafeCast<HTMLElement>()
    danmakuArea.className = "danmaku-area"
    screen.appendChild(danmakuArea)
    val stage = document.createElement("div").unsafeCast<HTMLElement>() // 弾幕親（保持）
    stage.className = "danmaku-stage"
    // ★stage を danmaku-area に**実接続**しておく（共有レイヤーの insertBefore 基準＆弾幕の着地先。
    // 孤児のままだと insertBefore/removeChild が throw して render 全体が黙って止まった実測）
    danmakuArea.appendChild(stage)
    val footer = document.createElement("footer").unsafeCast<HTMLElement>()
    footer.className = "status"
    footer.setAttribute("aria-live", "polite")
    screen.appendChild(footer)

    // QR 2 枚はインスタンス保持（再構築で src を読み直すとちらつく・既存ノードの差し戻しは軽微）
    val qr = sseUrl("/api/d/qr.svg", token)
    val qrHuge = document.createElement("img").unsafeCast<HTMLElement>()
    qrHuge.className = "qr huge"
    qrHuge.setAttribute("src", qr)
    qrHuge.setAttribute("alt", "参加用 QR コード")
    val qrSmall = document.createElement("img").unsafeCast<HTMLElement>()
    qrSmall.className = "qr"
    qrSmall.setAttribute("src", qr)
    qrSmall.setAttribute("alt", "参加用 QR コード")

    val dm = DanmakuEngine(stage)

    // --- 共有レイヤー（`<video>` は保持してクラス/caption だけ同期） -------------------------------------
    var shareLayer: HTMLElement? = null
    var shareVideo: HTMLElement? = null
    var captionEl: HTMLElement? = null
    var subtitleBand: HTMLElement? = null

    fun reportShare(to: String) {
        launch { post("/api/d/share/report", """{"state":"$to"}""", token) }
    }

    fun attachVideo() {
        val v = shareVideo ?: return
        val s = stream ?: return
        val plate = v.unsafeCast<VideoOpsPlate>()
        if (plate.srcObject != s) plate.srcObject = s
        // autoPlay に任せるが、後から要素ができたときの念押し（黙って止まる・play 拒否は吞む）
        launch { runCatching { plate.play()?.awaitOrThrow() } }
    }

    /** 司会に signal を返す 1 本道（onSignal / ICE 死の再要求 / リロード後の ready で同じ宛先）。 */
    fun tellHost(
        type: String,
        sdp: String? = null,
        candidate: JsAny? = null,
    ) {
        sendShareSignal("/api/d/share/signal", token, SharePeers.HOST, type, sdp, candidate)
    }

    fun dropShare() {
        // 共有を捨てる（司会が選び直したら前の映像は捨てる・plan §2.4 の順番崩れ）。
        // error で閉じないのは、直る場合にそのまま繋がれるため
        peer?.close()
        peer = null
        reported = false
        stalled = false
        stream = null
        shareVideo?.unsafeCast<VideoOpsPlate>()?.srcObject = null
    }

    fun ensureShareLayer() {
        if (shareLayer != null) return
        val layer = document.createElement("div").unsafeCast<HTMLElement>()
        layer.className = "share-layer ${state.share.state}"
        val v = document.createElement("video").unsafeCast<HTMLElement>()
        v.className = "share-video"
        v.setAttribute("autoplay", "")
        v.setAttribute("playsinline", "")
        v.setAttribute("muted", "")
        // ★初フレームが出たときだけ live を報告する（黒枠で嘘を見せない）
        v.addEventListener("playing") {
            val plate = v.unsafeCast<VideoOpsPlate>()
            if (!reported && plate.videoWidth > 0) {
                reported = true
                stalled = false
                reportShare("live")
                rerender()
            }
        }
        layer.appendChild(v)
        shareLayer = layer
        shareVideo = v
        captionEl = null
        // 共有レイヤーは stage の**前**（React の描画順）。字幕帯は後から stage の後ろに足す
        danmakuArea.insertBefore(layer, stage)
        attachVideo()
    }

    fun dropShareLayer() {
        shareLayer?.remove() // remove() は親無しのとき黙る（removeChild の NotFound 避け）
        shareLayer = null
        shareVideo = null
        captionEl = null
    }

    fun ensurePeer(): ShareSession {
        peer?.let { return it }
        val s =
            ShareSession(
                onSignal = { type, sdp, candidate -> tellHost(type, sdp, candidate) },
                onRemote = { st ->
                    // **`ontrack` は `<video>` が描画される前にも来る**（offer が共有 render より先着）。
                    // まずここに置いて要素が現れたら貼り付ける（忘れると「接続成功なのに黒枠」）
                    stream = st
                    attachVideo()
                },
                onIce = { ice ->
                    // ICE が死んだら「offer をくれ」と求める。司会タブが生きていれば映像が戻る
                    if (ice == "failed") tellHost("ready")
                },
            )
        peer = s
        return s
    }

    // --- 再構築部（render が呼ぶ） ---------------------------------------------------------------------
    fun rebuildOnair() {
        val kind = state.onair.kind
        val toc = if (kind == "toc") (state.onair.toc ?: emptyList()) else null
        onairSection.clearChildren()
        if (kind == null) {
            val box = document.createElement("div").unsafeCast<HTMLElement>()
            box.className = "idle"
            box.appendChild(qrHuge) // 保持インスタンスを差し戻す（画像の読み込みは保持される）
            val note = document.createElement("p").unsafeCast<HTMLElement>()
            note.className = "idle-note"
            note.textContent = state.idleNote
            box.appendChild(note)
            onairSection.appendChild(box)
            return
        }
        val badge = document.createElement("p").unsafeCast<HTMLElement>()
        badge.className = "badge $kind"
        badge.textContent = onairLabel(kind)
        onairSection.appendChild(badge)
        if (toc != null) {
            // 目次: 番号は list-style に振らせる（文字列に "1." を焼かない）。行は追加順そのまま
            if (toc.isEmpty()) {
                val detail = document.createElement("p").unsafeCast<HTMLElement>()
                detail.className = "onair-detail"
                detail.textContent = "議題はまだ登録されていません"
                onairSection.appendChild(detail)
            } else {
                val ol = document.createElement("ol").unsafeCast<HTMLElement>()
                ol.className = "onair-toc"
                toc.forEach { title ->
                    val li = document.createElement("li").unsafeCast<HTMLElement>()
                    li.textContent = title
                    ol.appendChild(li)
                }
                onairSection.appendChild(ol)
            }
        } else {
            val h1 = document.createElement("h1").unsafeCast<HTMLElement>()
            h1.className = "onair-title $kind"
            h1.textContent = state.onair.title ?: ""
            onairSection.appendChild(h1)
            state.onair.detail?.takeIf { it.isNotEmpty() }?.let { d ->
                val detail = document.createElement("p").unsafeCast<HTMLElement>()
                detail.className = "onair-detail"
                detail.textContent = d
                onairSection.appendChild(detail)
            }
        }
        onairSection.appendChild(qrSmall)
    }

    fun rebuildSubs() {
        subtitleBand?.remove()
        subtitleBand = null
        if (!state.control.subtitles || (finals.isEmpty() && interim.isEmpty())) return
        val band = document.createElement("div").unsafeCast<HTMLElement>()
        band.className = "subtitle-band"
        band.setAttribute("aria-live", "off") // 下部固定・不透明背景で弾幕を隠す（契約 §1）
        val f = document.createElement("p").unsafeCast<HTMLElement>()
        f.className = "subtitle-final"
        f.textContent = finals.joinToString(" ")
        band.appendChild(f)
        if (interim.isNotEmpty()) {
            val i = document.createElement("p").unsafeCast<HTMLElement>()
            i.className = "subtitle-interim"
            i.textContent = interim
            band.appendChild(i)
        }
        danmakuArea.appendChild(band)
        subtitleBand = band
    }

    fun syncShare() {
        val tocOn = state.onair.kind == "toc"
        val sharing = state.share.state != ShareStates.OFF && !tocOn
        if (!sharing) {
            dropShareLayer()
            return
        }
        ensureShareLayer()
        shareLayer?.className = "share-layer ${state.share.state}"
        // live のあいだ文字を出さない（「共有中: 〇〇」は客席に不要とユーザー判断）。
        // 接続中と止まったときだけ — 黒枠とフリーズの区別は客席にはつかないから
        if (state.share.state == ShareStates.LIVE) {
            captionEl?.remove()
            captionEl = null
        } else {
            if (captionEl == null) {
                val p = document.createElement("p").unsafeCast<HTMLElement>()
                p.className = "share-caption"
                shareLayer?.appendChild(p)
                captionEl = p
            }
            captionEl?.textContent =
                when {
                    state.share.state == ShareStates.CONNECTING -> "接続中…"
                    stalled -> "映像が止まりました（司会タブを確認して）"
                    else -> "共有が切れました（司会タブを確認して）"
                }
        }
    }

    fun rebuildFooter() {
        footer.clearChildren()
        val dot = document.createElement("span").unsafeCast<HTMLElement>()
        dot.className = if (up) "dot up" else "dot down"
        dot.setAttribute("aria-hidden", "true")
        footer.appendChild(dot)
        if (!up) footer.appendChild(document.createTextNode("再接続中…"))
        if (state.control.paused) footer.appendChild(document.createTextNode(" ⏸ 弾幕を止めています"))
    }

    fun render() {
        val tocOn = state.onair.kind == "toc"
        val sharing = state.share.state != ShareStates.OFF && !tocOn
        setClass(screen, "idle-screen", state.onair.kind == null)
        setClass(screen, "sharing", sharing)
        setClass(screen, "toc-screen", tocOn)
        rebuildOnair()
        syncShare()
        rebuildSubs()
        rebuildFooter()
    }
    rerender = { render() }

    /** state をまとめて反映する 1 本道（React の useEffect 群の対応・差分だけ副作用を焚く）。 */
    fun setState(next: DisplayState) {
        val prev = state
        state = next
        if (prev.control.paused != next.control.paused) dm.setPaused(next.control.paused)
        if (prev.control.clap != next.control.clap) dm.setClap(next.control.clap)
        if (!next.control.subtitles && (finals.isNotEmpty() || interim.isNotEmpty())) {
            // 帯を隠すだけでなくローカルの文字も消す（再開時に「とめる前の文」がフラッシュする）
            finals.clear()
            interim = ""
        }
        if (prev.theme != next.theme) paintTheme(next.theme)
        // off になったら受ける準備も捨てる。error で閉じないのは、直る場合にそのまま繋がれるため
        if (prev.share.state != ShareStates.OFF && next.share.state == ShareStates.OFF) dropShare()
        render()
    }

    // --- SSE（contract §1 の分岐・`Evt` 全自動購読） -----------------------------------------------------
    val dispose =
        subscribe(
            "/api/d/events",
            token?.let { mapOf("t" to it) } ?: emptyMap(),
            onEvent = { name, raw ->
                if (name == Evt.ITEM) {
                    safeJson(raw)?.unsafeCast<WItem>().toContract()?.let { dm.push(listOf(it)) }
                } else if (name == Evt.SUBTITLE) {
                    // 速報（relay）。`text == ""` は消去指示。snapshot に載らない = F5 で帯は空になる
                    val (text, isFinal) = safeJson(raw)?.unsafeCast<WSubtitle>().toContract()
                    subSeen = nowMillis()
                    if (text.isEmpty()) {
                        finals.clear()
                        interim = ""
                    } else if (isFinal) {
                        finals.add(text)
                        while (finals.size > 2) finals.removeAt(0)
                        interim = ""
                    } else {
                        interim = text
                    }
                    render()
                } else if (name == Evt.HIDE) {
                    safeJson(raw)?.unsafeCast<IdPlate>()?.id?.let { dm.hide(it) }
                } else if (name == Evt.CLEAR) {
                    dm.clear()
                } else if (Evt.isSharedFrame(name)) {
                    val frame: Any? =
                        when (name) {
                            Evt.SHARE -> safeJson(raw)?.unsafeCast<WShare>().toContract()
                            Evt.CONTROL -> safeJson(raw)?.unsafeCast<WControl>().toContract()
                            Evt.ONAIR -> safeJson(raw)?.unsafeCast<WOnair>().toContract()
                            Evt.THEME, Evt.IDLE_NOTE -> jsonStringScalar(raw)
                            else -> null
                        }
                    setState(state.applySharedFrame(name, frame))
                } else if (name == Evt.SNAPSHOT) {
                    val snap = safeJson(raw)?.unsafeCast<WDisplayState>().toContract()
                    if (snap != null) {
                        // リロード直後のこの画面は PC を持っていない。共有中なら「offer をくれ」
                        // — 司会が生きていれば映像が勝手に戻る（ジェスチャが要らない）
                        if ((snap.share.state == ShareStates.LIVE || snap.share.state == ShareStates.CONNECTING) &&
                            peer == null
                        ) {
                            tellHost("ready")
                        }
                        setState(snap)
                    }
                } else if (name == Evt.SIGNAL) {
                    val sig = safeJson(raw)?.unsafeCast<WSignal>()
                    val type = sig?.type
                    if (sig != null && type != null && sig.from == SharePeers.HOST) {
                        if (type == "offer") reported = false
                        val p = ensurePeer()
                        val sdp = sig.sdp
                        val cand = sig.candidate
                        launch { p.handle(type, sdp, cand) }
                    }
                }
                // Evt.TOPICS は配信されてこない（議題一覧は onair.toc で受け取る・doc/plan-toc.md）
            },
            onStatus = { upState ->
                up = upState
                render()
            },
        )

    // --- 見張り 2 本（afterMillis の再利用ループ・alive で殺す） -----------------------------------------
    var subWatch = 0
    fun subLoop() {
        if (!alive) return
        if (subSeen > 0.0 && nowMillis() - subSeen > SUBTITLE_HOLD_MS) {
            subSeen = 0.0
            finals.clear()
            interim = ""
            render()
        }
        subWatch = afterMillis(SUBTITLE_WATCH_MS) { subLoop() }
    }
    subWatch = afterMillis(SUBTITLE_WATCH_MS) { subLoop() }

    var lastFlow = -1.0
    var stuck = 0
    var stallWatch = 0

    fun stallLoop() {
        if (!alive) return
        stallWatch =
            afterMillis(STALL_CHECK_MS) {
                val tocOn = state.onair.kind == "toc"
                val st = state.share.state
                // 目次中は <video> を描画しないので「映像が進まない」が正しい状態・見張らない。
                // live/error のあいだだけ見張る（司会が生き返って同じ接続が復活したら live に戻す）
                if (!tocOn && (st == ShareStates.LIVE || st == ShareStates.ERROR)) {
                    val v = shareVideo?.unsafeCast<VideoOpsPlate>()
                    val flowing = v != null && v.videoWidth > 0 && v.currentTime != lastFlow
                    if (flowing) {
                        stuck = 0
                        if (stalled) {
                            stalled = false
                            reportShare("live") // 止まったものが動き出した
                            render()
                        }
                    } else if (!stalled && ++stuck >= STALL_LIMIT) {
                        stalled = true
                        reportShare("error")
                        render()
                    }
                    lastFlow = v?.currentTime ?: -1.0
                } else {
                    lastFlow = -1.0 // React の effect 再スタート（deps 変更で last=-1）と同じ
                    stuck = 0
                }
                stallLoop()
            }
    }
    stallLoop()

    paintTheme(state.theme) // React の mount 時 effect（theme 初期値 dark）の対応
    render()

    return {
        alive = false
        cancelAfter(subWatch)
        cancelAfter(stallWatch)
        dispose()
        dm.destroy()
        peer?.close()
        peer = null
        root.clearChildren()
    }
}
