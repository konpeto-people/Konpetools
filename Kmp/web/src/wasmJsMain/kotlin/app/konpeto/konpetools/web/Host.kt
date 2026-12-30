/**
 * 司会画面（M26・P2-7。React 版 `Host.tsx` 784 行の移植・DOM 契約 §4）。
 *
 * 操作速度が座談会の進行速度 — クリック数と打鍵数は React 版から一歩も落とさない
 * （3 ペイン・`↑↓`+`Enter` で上映・`Esc` で待機・楽観更新なし=サーバの SSE が真実）。
 *
 * hooks⇔対応表は `doc/plan-presentation-wasm-dom.md` P2-7 の節（対応表どおり：
 * useState→クロージャ+render、useEffect→差分副作用/afterMillis ループ/window 結線、
 * usePicker→カーソル 2 個+`<ul>` 保持。張替え禁止の要素は結線済みなので保持する）。
 */
package app.konpeto.konpetools.web

import app.konpeto.konpetools.contract.DisplayState
import app.konpeto.konpetools.contract.Evt
import app.konpeto.konpetools.contract.EMPTY_DISPLAY_STATE
import app.konpeto.konpetools.contract.Item
import app.konpeto.konpetools.contract.Limits
import app.konpeto.konpetools.contract.Share
import app.konpeto.konpetools.contract.ShareStates
import app.konpeto.konpetools.contract.Topic
import app.konpeto.konpetools.contract.applySharedFrame
import app.konpeto.konpetools.contract.onairLabel
import app.konpetolin.async.launch
import app.konpetolin.dom.clearChildren
import app.konpetolin.js.JsStringPushableArray
import app.konpetolin.js.MediaStreamHandle
import app.konpetolin.js.afterMillis
import app.konpetolin.js.cancelAfter
import app.konpetolin.js.getDisplayMedia
import app.konpetolin.js.getUserMedia
import app.konpetolin.js.jsConstruct
import app.konpetolin.js.jsJsonParse
import app.konpetolin.js.newJsArray
import app.konpetolin.js.nowMillis
import app.konpetolin.js.pushJs
import app.konpetolin.js.setContentHint
import app.konpetolin.js.stopStream
import kotlin.js.JsAny
import kotlin.js.JsArray
import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.HTMLElement

/** 1 時間分流しても一覧の DOM がこれを超えない（全件は export にある）。 */
private const val LIST_MAX = 500

/** 新着行が短く光る。CSS animation なのでタイマーは不要（React と同じく render 時の評価）。 */
private const val FRESH_MS = 2500.0

/** http で開いていると API 自体が生えない（ブラウザの secure context）。押させて失敗させるより先に言う。 */
private const val LOCAL_ONLY =
    "このページは localhost で開いていないので共有できません（ブラウザの secure context）。" +
        "この Mac で http://localhost:<ポート>/h/<トークン> を開き直してください（ポートは今の URL と同じ）"

// --- 読み直し宣言（橋に無い分だけその場で言う・kb §16 の plate 作法） ----------------------------

/** 入力の現在値（`value` は external 宣言経由でしか読めない実測制約）。 */
private external interface InputValPlate : JsAny {
    var value: String?
}

/** キーイベント（`key` と `preventDefault` だけ）。 */
private external interface KeyEvPlate : JsAny {
    val key: String?

    fun preventDefault()
}

/** pointer イベント（`pointerId` だけ・`preventDefault` も）。 */
private external interface PointerEvPlate : JsAny {
    val pointerId: Double?

    fun preventDefault()
}

/** `setPointerCapture`（押したまま外へ動かしたときの pointerup 保険）。 */
private external interface CapturePlate : JsAny {
    fun setPointerCapture(pointerId: Double?)
}

/** `scrollIntoView({block:"nearest"})`。 */
private external interface ScrollPlate : JsAny {
    fun scrollIntoView(options: JsAny?)
}

/** `window.Blob` / `window.URL`（export のファイル落し）。 */
private external interface BlobUrlGlobals : JsAny {
    val Blob: JsAny?
    val URL: JsAny?
}

private external interface UrlObjPlate : JsAny {
    fun createObjectURL(blob: JsAny?): String?

    fun revokeObjectURL(url: String?)
}

/** `navigator.mediaDevices.getDisplayMedia` の存在だけ見る（CAN_SHARE）。 */
private external interface MaybeDevicesPlate : JsAny {
    val mediaDevices: JsAny?
}

private external interface DevicesHasGdm : JsAny {
    val getDisplayMedia: JsAny?
}

/** track の `label` と `ended`（共有を止めたら消える灯りの側）。 */
private external interface TrackLabelPlate : JsAny {
    val label: String?

    fun addEventListener(
        type: String,
        listener: (JsAny?) -> Unit,
    )
}

/** `new Date()` の timezone オフセット（`clock()` 用・`toLocaleTimeString` の橋がない実測代用）。 */
private external interface DateTzPlate : JsAny {
    fun getTimezoneOffset(): Int
}

private external interface DateCtorGlobals : JsAny {
    val Date: JsAny?
}

/** 値が変わったときだけ `input.value` を書く（毎回填むとキャレットが飛ぶ実測対策）。 */
private fun syncInput(
    el: HTMLElement,
    v: String,
) {
    val p = el.unsafeCast<InputValPlate>()
    if (p.value != v) p.value = v
}

/** `ja-JP` の `HH:mm`（React の `toLocaleTimeString` と同じ見え方・JST 想定はコメントどおり）。 */
private fun clockOf(
    ms: Double,
    tzOffsetMin: Int,
): String {
    val local = ms - tzOffsetMin * 60000.0
    val h = ((local / 3600000.0).toLong() % 24 + 24) % 24
    val m = ((local / 60000.0).toLong() % 60 + 60) % 60
    return (if (h < 10) "0$h" else "$h") + ":" + (if (m < 10) "0$m" else "$m")
}

/** 共有状態 → 画面文言（tag と note は同じ 4 分岐。「このタブが送っているか」が主語・嘘を書かない）。 */
private fun shareCopy(
    s: Share,
    sending: Boolean,
): Pair<String, String> =
    if (s.state != ShareStates.OFF && !sending) {
        "共有 未接続（このタブは落とした）" to
            "サーバは共有中と言っていますが、このタブは送っていません（リロードされたのだと思います）。上の「↻ 共有を続ける」を押してください"
    } else {
        when (s.state) {
            ShareStates.CONNECTING -> "共有 接続中" to "上映と接続中…（許可窓を閉じたあと 1〜2 秒待ちます）"
            ShareStates.ERROR -> "共有 切れた" to "共有が切れました。「画面を共有」をもう一度押すと戻ります"
            else ->
                "共有 上映中" to
                    "共有中: ${s.label.ifEmpty { "画面" }}。自分のタブを映すとこの画面（URL・QR）がそのまま上映に出ます"
        }
    }

/**
 * 司会画面を `root` に描画する。返り値は後始末の口。
 *
 * @param token `/h/<t>` のトークン（cookie 昇格後も同じ口）
 */
@Suppress("TOO_LONG_FUNCTION", "LongMethod")
fun mountHost(
    root: HTMLElement,
    token: String?,
): () -> Unit {
    root.clearChildren()

    // --- 状態（useState/useRef 対応・対応表とおりクロージャで持つ） --------------------------------------
    var state = EMPTY_DISPLAY_STATE
    var topics = emptyList<Topic>()
    var items = emptyList<Item>()
    var up = false
    var error = ""
    var stale = false
    var title = ""
    var detail = ""
    var note = state.idleNote
    var editing: String? = null
    var urlsOpen = false
    var urlsHandle: (() -> Unit)? = null // openUrlsModal の close ハンドル（グローバル Esc から閉じる口）
    var tab = "topics"
    var menu = false
    var starting = false
    var sending = false
    var sender: ShareSession? = null
    var capture: MediaStreamHandle? = null
    var reattach = false
    var holding = false // 拍手の真実は指（サーバ echo を条件にしない・P12-12）
    var topicsCursor = 0
    var questionsCursor = 0
    var lastTopicsSel = -1 // scrollIntoView（React E7・index 変化時のみ画面内へ）
    var lastQuestionsSel = -1
    var alive = true

    val tzOffsetMin = runCatching {
        val g = window.unsafeCast<DateCtorGlobals>().Date
        jsConstruct(g, null)?.unsafeCast<DateTzPlate>()?.getTimezoneOffset() ?: -540
    }.getOrDefault(-540)
    val canShare = runCatching {
        val md = window.navigator.unsafeCast<MaybeDevicesPlate>().mediaDevices
        md != null && md.unsafeCast<DevicesHasGdm>().getDisplayMedia != null
    }.getOrDefault(false)

    // render は後方で定義（局所 fun の前参照不可 → var 経由・Mic と同じ実測対策）
    var renderAll: () -> Unit = {}

    // --- 要素保持（張替え禁止。DOM 製作前に型だけ持つ） ----------------------------------------------------
    var headerEl: HTMLElement? = null
    var onairP: HTMLElement? = null
    var burgerBtn: HTMLElement? = null
    var toolsEl: HTMLElement? = null
    var clapBtn: HTMLElement? = null
    var pauseBtn: HTMLElement? = null
    var subsBtn: HTMLElement? = null
    var themeBtn: HTMLElement? = null
    var dotEl: HTMLElement? = null
    var connEl: HTMLElement? = null
    var tabBtns = mutableListOf<Pair<String, HTMLElement>>() // key → button
    var tabNs = mutableListOf<HTMLElement>() // span.n（3 個）
    var panesEl: HTMLElement? = null
    var topicsN: HTMLElement? = null
    var questionsN: HTMLElement? = null
    var commentsN: HTMLElement? = null
    var tocBtn: HTMLElement? = null
    var noteInput: HTMLElement? = null
    var topicsUl: HTMLElement? = null
    var questionsUl: HTMLElement? = null
    var commentsUl: HTMLElement? = null
    var questionsEmpty: HTMLElement? = null
    var commentsEmpty: HTMLElement? = null
    var formEl: HTMLElement? = null
    var titleInput: HTMLElement? = null
    var detailInput: HTMLElement? = null
    var submitBtn: HTMLElement? = null
    var cancelBtn: HTMLElement? = null
    var footP: HTMLElement? = null
    var shareEls = mutableListOf<HTMLElement>()
    var staleEl: HTMLElement? = null

    // --- 派生表示（React の render 本体の計算部分） --------------------------------------------------------
    fun derived(): Triple<List<Topic>, List<Item>, List<Item>> {
        val questions = items.filter { it.kind == "question" }.takeLast(LIST_MAX).reversed()
        val comments = items.filter { it.kind == "comment" }.takeLast(LIST_MAX).reversed()
        return Triple(topics, questions, comments)
    }

    // --- 操作（useState のセッターではなくサーバへ書く・楽観更新しない） --------------------------------------
    fun setErrorAndRender(msg: String) {
        error = msg
        renderAll()
    }

    fun run(
        path: String,
        body: String?,
        method: String? = null,
    ) {
        launch {
            val res = api(path, token, method ?: "POST", body)
            if (!res.ok) {
                setErrorAndRender(
                    when (res.status) {
                        404 -> "このページはありません。URL を開き直してください"
                        else -> res.error
                    },
                )
            }
        }
    }

    /** 状態をサーバから取り直す。初回と、操作が失敗したとき（409 など）にボタンを正直にする。 */
    fun loadState() {
        launch {
            val res = api("/api/h/state", token)
            if (res.status == 404) {
                stale = true
                renderAll()
                return@launch
            }
            if (res.ok) {
                val snap = res.data?.unsafeCast<WHostState>()
                val base: DisplayState = (snap as JsAny?)?.unsafeCast<WDisplayState>()?.toContract() ?: state
                state = base
                paintTheme(base.theme) // 起動実測バグ修正（P9-a・light 再検証中）: boot 射影は setState を
                // 通らないためサーバが light でも暗いままだった（React の「mount 時 theme 初期値 dark」由来）。
                // 再読込したらサーバのテーマで塗る。dark なら classNames を空に戻すので従来どおり
                topics = snap.topicsContract()
                items = snap.itemsContract()
                if (snap != null && (base.share.state == ShareStates.LIVE || base.share.state == ShareStates.CONNECTING)) {
                    reattach = true // 自分には接続が無いのに共有中 = このタブはリロードされた
                }
                renderAll()
            }
        }
    }

    fun onair(
        kind: String,
        id: String,
    ) {
        run("/api/h/onair", """{"kind":"$kind","id":"${jsonEscape(id)}"}""")
    }

    fun showToc() = run("/api/h/onair", """{"kind":"toc"}""")

    fun stopOnair() = run("/api/h/onair", """{"kind":null}""")

    fun toTopic(id: String) = run("/api/h/questions/$id/to-topic", "{}")

    fun drop(id: String) = run("/api/h/topics/$id", null, "DELETE")

    fun hide(id: String) = run("/api/h/control", """{"hide":"${jsonEscape(id)}"}""")

    fun togglePause() = run("/api/h/control", """{"paused":${!state.control.paused}}""")

    fun toggleSubtitles() = run("/api/h/control", """{"subtitles":${!state.control.subtitles}}""")

    fun toggleTheme() = run("/api/h/theme", """{"theme":"${if (state.theme == "light") "dark" else "light"}"}""")

    fun saveNote() {
        val v = note.trim()
        if (v.isEmpty() || v == state.idleNote) {
            note = state.idleNote // 空・変化なしは送らない（入力をサーバ文面へ戻す）
            renderAll()
            return
        }
        run("/api/h/idle-note", """{"note":"${jsonEscape(v)}"}""")
    }

    fun wipe() {
        // 記録は消えないことを確認に出す（plan-host のリスク欄）
        if (!window.confirm("上映中の弾幕を全部消します。記録（export）は残ります。")) return
        run("/api/h/control", """{"clear":true}""")
    }

    // --- 拍手（送る側の真実は指。離した瞬間に ping が死ぬ） -----------------------------------------------------
    fun stopClap() {
        if (!holding) return // 2 本目の指を離した／もともと押していない
        holding = false
        run("/api/h/control", """{"clap":false}""")
        // 700ms は ping 1 本分行き渡る間隔。先に発射した ping が後着してもう 1 回押し返す
        afterMillis(700) {
            if (!holding && alive) run("/api/h/control", """{"clap":false}""")
        }
        renderAll()
    }

    // --- 画面共有 --------------------------------------------------------------------------------------------
    /** 送っていたものを手放す。サーバには何も言わない（相手が既に止めた / 自分が落ちた）。 */
    fun releaseShare() {
        sender?.close()
        sender = null
        capture?.let { stopStream(it) } // 録画の灯りも消す
        capture = null
        sending = false
    }

    fun stopShare() {
        releaseShare()
        launch {
            val res = post("/api/h/share/stop", "{}", token)
            if (!res.ok) setErrorAndRender("共有を止め切れませんでした（${res.error}）") else renderAll()
        }
    }

    /** 共有を始める。**必ずクリック（ジェスチャ）から** — getDisplayMedia はジェスチャ必須（plan §7）。 */
    suspend fun startShare(
        kind: String,
        resume: Boolean,
    ) {
        if (sender != null) return // 二重開始しない（ボタンはもう「やめる」に変わっている）
        starting = true
        error = ""
        renderAll()
        val stream = if (kind == "camera") {
            getUserMedia("""{"video":{"width":{"ideal":1280},"height":{"ideal":720}},"audio":false}""")
        } else {
            getDisplayMedia(
                """{"video":{"width":{"ideal":1280},"height":{"ideal":720},"frameRate":{"ideal":30}},""" +
                    """"audio":false,"selfBrowserSurface":"include"}""",
            )
        }
        if (stream == null) {
            starting = false
            // NotAllowedError などの中身を出せない（橋は reject を null に倒す・実測）ので正直に
            setErrorAndRender("共有を始められませんでした（不明なエラー。ピッカーで選択しましたか？）")
            return
        }
        setContentHint(stream, "detail") // 資料・文字共有寄り（plan §2.2）
        val track = runCatching { stream.getVideoTracks().let { t -> if (t.length > 0) t[0] else null } }.getOrNull()
        val label = runCatching { track?.unsafeCast<TrackLabelPlate>()?.label }.getOrNull() ?: ""
        val body = """{"kind":"$kind","label":"${jsonEscape(label)}","resume":${resume || reattach}}"""
        reattach = false
        val res = post("/api/h/share/start", body, token)
        if (!res.ok) {
            stopStream(stream) // 許可だけ残さない（録画の灯りが付き続ける）
            starting = false
            loadState() // 409（= すでに共有中）で袋に詰まらない。ボタンを正直にする
            setErrorAndRender(res.error)
            return
        }
        capture = stream
        // ブラウザの「共有を停止」ボタン（plan §7）
        runCatching { track?.unsafeCast<TrackLabelPlate>()?.addEventListener("ended") { stopShare() } }
        val s = ShareSession(
            local = stream,
            onSignal = { type, sdp, candidate ->
                sendShareSignal("/api/h/share/signal", token, SharePeers.DISPLAY, type, sdp, candidate)
            },
            onIce = { ice ->
                // 切れたら offer を投げ直す（自癒）。相手が本当に死んでいれば上映の見張りが error にする
                if (ice == "failed") sender?.renegotiate()
            },
        )
        sender = s
        sending = true // ★このタブが送り主。ここを忘れると「やめる」ボタンが出ない
        starting = false
        s.startOffer() // 橋に onnegotiationneeded が無いので明示（対応表とおり）
        renderAll()
    }

    // --- 議題フォーム -----------------------------------------------------------------------------------------
    fun resetForm() {
        editing = null
        title = ""
        detail = ""
        renderAll()
    }

    fun startEdit(t: Topic) {
        editing = t.id
        title = t.title
        detail = t.detail
        titleInput?.focus()
        renderAll()
    }

    fun saveEdit() {
        val id = editing ?: return
        launch {
            val res = api("/api/h/topics/$id", token, "PATCH", """{"title":"${jsonEscape(title.trim())}","detail":"${jsonEscape(detail.trim())}"}""")
            if (!res.ok) return@launch setErrorAndRender(res.error)
            resetForm()
        }
    }

    fun addTopic() {
        if (editing != null) {
            saveEdit()
            return
        }
        if (title.trim().isEmpty()) return
        launch {
            val res = post("/api/h/topics", """{"title":"${jsonEscape(title.trim())}","detail":"${jsonEscape(detail.trim())}"}""", token)
            if (!res.ok) return@launch setErrorAndRender(res.error)
            resetForm() // 一覧は SSE の `topics` で更新される（楽観更新しない）
        }
    }

    /** export はサーバ本体を落とす。URL にトークンを載せないので画面共有に写らない。 */
    fun download() {
        launch {
            val (status, text) = fetchRawText("/api/h/export", token)
            if (status == 0 || text == null) {
                setErrorAndRender("export を取得できませんでした")
                return@launch
            }
            // Blob → objectURL → a.click（ファイル名は React のフォールバック値。
            // content-disposition は橋でヘッダを読めないのでここでは選べない）
            val g = runCatching { window.unsafeCast<BlobUrlGlobals>() }.getOrNull()
            val parts = newJsArray()
            val url = if (g?.Blob == null || parts == null) {
                null
            } else {
                runCatching { parts.unsafeCast<JsStringPushableArray>().push(text) }
                val args = newJsArray()
                args?.let { a ->
                    a.pushJs(parts)
                    a.pushJs(jsJsonParse("""{"type":"application/json"}"""))
                }
                val blob = jsConstruct(g.Blob, args)
                runCatching { g.URL?.unsafeCast<UrlObjPlate>()?.createObjectURL(blob) }.getOrNull()
            }
            if (url == null) {
                setErrorAndRender("export を保存できませんでした（このブラウザは Blob 非対応）")
                return@launch
            }
            val a = document.createElement("a").unsafeCast<HTMLElement>()
            a.setAttribute("href", url)
            a.setAttribute("download", "lt-system.json")
            a.click()
            runCatching { g?.URL?.unsafeCast<UrlObjPlate>()?.revokeObjectURL(url) }
        }
    }

    // --- 反応（React の useEffect 対応・対応表とおり） ----------------------------------------------------------
    fun setState(next: DisplayState) {
        val prev = state
        state = next
        if (prev.theme != next.theme) paintTheme(next.theme)
        if (prev.idleNote != next.idleNote) note = next.idleNote // 再シード（楽観更新しない）
        if (prev.share.state != ShareStates.OFF && next.share.state == ShareStates.OFF) releaseShare() // 止まったなら許可を返す
        renderAll()
    }

    // --- render（DOM 同期） -------------------------------------------------------------------------------------
    fun el(
        tag: String,
        className: String = "",
    ): HTMLElement = document.createElement(tag).unsafeCast<HTMLElement>().also { if (className.isNotEmpty()) it.className = className }

    fun rebuildOnair() {
        val p = onairP ?: return
        p.clearChildren()
        if (state.onair.kind == null) {
            p.appendChild(
                el("span", "idle-tag").also { it.textContent = "待機中（上映は QR 全画面）" },
            )
            return
        }
        p.appendChild(el("span", "badge small ${state.onair.kind}").also { it.textContent = onairLabel(state.onair.kind!!) })
        p.appendChild(el("strong").also { it.textContent = state.onair.title ?: "" })
        val b = el("button", "button-ghost mini").also { it.textContent = "上映をやめる " }
        b.appendChild(document.createElement("kbd").also { it.textContent = "Esc" })
        b.onClick { stopOnair() }
        p.appendChild(b)
    }

    /** 共有ボタン群（3 分岐）。clap ボタンの前に insertBefore して契約 §4 の順を保つ。 */
    fun rebuildShareButtons() {
        shareEls.forEach { it.remove() }
        shareEls.clear()
        val tools = toolsEl ?: return
        val anchor = clapBtn ?: return
        val tocOn = state.onair.kind == "toc"
        fun add(node: HTMLElement) {
            tools.insertBefore(node, anchor)
            shareEls.add(node)
        }
        if (sending) {
            add(
                el("button", "button-ghost mini warn").also {
                    it.setAttribute("title", "このタブの共有をやめる（上映は議題の表示に戻ります）")
                    it.textContent = "■ 共有をやめる"
                    it.onClick { stopShare() }
                },
            )
        } else if (state.share.state == ShareStates.OFF) {
            val b1 = el("button", "button-ghost mini")
            b1.setAttribute(
                "title",
                when {
                    tocOn -> "目次を上映中は共有の映像を出しません（Esc で目次をやめてから）"
                    canShare -> "タブ／ウィンドウ／カメラを選んで上映に映す。自分のタブを選ぶとこの司会画面が映ります"
                    else -> LOCAL_ONLY
                },
            )
            b1.textContent = "画面を共有"
            if (starting || !canShare || tocOn) b1.setAttribute("disabled", "")
            b1.onClick { launch { startShare("screen", false) } }
            add(b1)
            val b2 = el("button", "button-ghost mini")
            b2.setAttribute("title", if (tocOn) "目次を上映中です（Esc で目次をやめてから）" else "カメラ（あなたの顔）を上映に映す")
            b2.textContent = "カメラ"
            if (starting || !canShare || tocOn) b2.setAttribute("disabled", "")
            b2.onClick { launch { startShare("camera", false) } }
            add(b2)
        } else {
            val b = el("button", "button-primary mini")
            b.setAttribute("title", "このタブから送り直します（ブラウザの許可窓がもう一度開きます）")
            b.textContent = "↻ 共有を続ける"
            if (starting || !canShare) b.setAttribute("disabled", "")
            b.onClick { launch { startShare(state.share.kind ?: "screen", true) } }
            add(b)
        }
        if (state.share.state != ShareStates.OFF) {
            add(el("span", "share-tag").also { it.textContent = shareCopy(state.share, sending).first })
        }
    }

    fun renderFoot() {
        val f = footP ?: return
        f.clearChildren()
        if (error.isNotEmpty()) {
            val b = el("button", "error foot-x").also { it.textContent = "${error}（閉じる）" }
            b.onClick {
                error = ""
                renderAll()
            }
            f.appendChild(b)
            return
        }
        if (state.share.state != ShareStates.OFF) {
            val tocOn = state.onair.kind == "toc"
            val span = el("span", if (state.share.state == ShareStates.ERROR) "share-bad" else "hint")
            span.textContent =
                shareCopy(state.share, sending).second +
                if (tocOn) "／目次を上映中なので映像は映っていません（Esc でやめると戻ります）" else ""
            f.appendChild(span)
            return
        }
        f.appendChild(
            el("span", "hint").also { it.textContent = "↑↓ + Enter で上映／Esc で待機。隠しても export には残ります" },
        )
    }

    /** 行クリック=上映、行内ボタンは click を伝播させない（二重発火防止）。 */
    fun rowEl(
        cls: String,
        onRow: () -> Unit,
    ): HTMLElement {
        val li = el("li", cls)
        li.onClick { onRow() }
        return li
    }

    /** 行内ボタン（stopPropagation 付き click を張る）。 */
    fun miniBtn(
        label: String,
        title: String? = null,
        cls: String = "button-ghost mini",
        act: () -> Unit,
    ): HTMLElement {
        val b = el("button", cls).also { it.textContent = label }
        if (title != null) b.setAttribute("title", title)
        b.addEventListener("click") { e ->
            e.stopPropagation()
            act()
        }
        return b
    }

    fun rowClass(
        kind: String,
        id: String,
        selected: Boolean,
    ): String {
        val onairCls = if (state.onair.kind == kind && state.onair.id == id) "is-onair" else ""
        val sel = if (selected) "sel" else ""
        return "row $onairCls $sel".trim().replace(Regex(" +"), " ")
    }

    fun freshCls(createdAt: Double): String = if (nowMillis() - createdAt < FRESH_MS) "row-text fresh" else "row-text"

    fun rebuildTopicRows() {
        val ul = topicsUl ?: return
        val (ts, _, _) = derived()
        ul.clearChildren()
        val selIndex = minOf(topicsCursor, maxOf(0, ts.size - 1))
        ts.forEachIndexed { i, t ->
            val li = rowEl(rowClass("topic", t.id, i == selIndex)) {
                topicsCursor = i
                onair("topic", t.id)
            }
            if (i == selIndex) {
                li.setAttribute("aria-selected", "true")
                li.setAttribute("data-sel", "true") // React の `data-sel={true}` は "true" に描画される（ベースライン一致）
            } else {
                li.setAttribute("aria-selected", "false")
            }
            li.setAttribute("role", "option")
            li.appendChild(miniBtn("上映", null, "button-primary mini") { onair("topic", t.id) })
            val text = el("span", "row-text").also { it.textContent = t.title }
            if (t.detail.isNotEmpty()) text.appendChild(el("em", "row-sub").also { it.textContent = t.detail })
            li.appendChild(text)
            li.appendChild(miniBtn("✎", "編集（下のフォームが更新モードになる）") { startEdit(t) })
            li.appendChild(miniBtn("×", "削除（記録は消えない）") { drop(t.id) })
            ul.appendChild(li)
        }
    }

    fun rebuildQuestionRows() {
        val ul = questionsUl ?: return
        val (_, qs, _) = derived()
        ul.clearChildren()
        val selIndex = minOf(questionsCursor, maxOf(0, qs.size - 1))
        qs.forEachIndexed { i, q ->
            val li = rowEl(rowClass("question", q.id, i == selIndex)) {
                questionsCursor = i
                onair("question", q.id)
            }
            if (i == selIndex) {
                li.setAttribute("aria-selected", "true")
                li.setAttribute("data-sel", "true")
            } else {
                li.setAttribute("aria-selected", "false")
            }
            li.setAttribute("role", "option")
            li.appendChild(miniBtn("上映", null, "button-primary mini") { onair("question", q.id) })
            val text = el("span", freshCls(q.createdAt)).also { it.textContent = q.text }
            text.appendChild(
                el("em", "row-sub").also {
                    it.textContent = "${clockOf(q.createdAt, tzOffsetMin)} ${q.nickname.ifEmpty { "匿名" }}"
                },
            )
            li.appendChild(text)
            li.appendChild(miniBtn("議題化", "質問を議題として登録して上映") { toTopic(q.id) })
            ul.appendChild(li)
        }
        // 空箱（pane-empty）は ul の sibling。張替えは中身だけなので here だけ見る
        if (qs.isEmpty()) {
            if (questionsEmpty == null) {
                questionsEmpty = el("p", "pane-empty").also { it.textContent = "質問はまだありません" }
                ul.parentElement?.appendChild(questionsEmpty!!)
            }
        } else {
            questionsEmpty?.remove()
            questionsEmpty = null
        }
    }

    fun rebuildCommentRows() {
        val ul = commentsUl ?: return
        val (_, _, cs) = derived()
        ul.clearChildren()
        cs.forEach { c ->
            val li = el("li", "row quiet" + if (c.hidden) " is-hidden" else "")
            val text = el("span", freshCls(c.createdAt)).also { it.textContent = c.text }
            text.appendChild(
                el("em", "row-sub").also {
                    it.textContent =
                        "${clockOf(c.createdAt, tzOffsetMin)} ${c.nickname.ifEmpty { "匿名" }}" +
                        if (c.hidden) "・隠しました" else ""
                },
            )
            li.appendChild(text)
            if (!c.hidden) {
                val b = el("button", "button-ghost mini").also {
                    it.textContent = "隠す"
                    it.setAttribute("title", "上映から消す（記録は残る）")
                }
                b.onClick { hide(c.id) }
                li.appendChild(b)
            }
            ul.appendChild(li)
        }
        if (cs.isEmpty()) {
            if (commentsEmpty == null) {
                commentsEmpty = el("p", "pane-empty").also { it.textContent = "コメントはまだありません" }
                ul.parentElement?.appendChild(commentsEmpty!!)
            }
        } else {
            commentsEmpty?.remove()
            commentsEmpty = null
        }
    }

    fun render() {
        if (stale) {
            if (staleEl == null) {
                root.clearChildren()
                staleEl = el("main", "stale").also {
                    it.appendChild(document.createTextNode("この URL はもう使えません。"))
                    it.appendChild(document.createElement("br"))
                    it.appendChild(document.createTextNode("ターミナルに出ている司会用 URL を開き直してください。"))
                }
                root.appendChild(staleEl!!)
            }
            return
        }
        val h = headerEl ?: return
        // header / tools（保持要素は同期のみ）
        if (menu) h.setAttribute("data-menu", "") else h.run { removeAttribute("data-menu") }
        burgerBtn?.let {
            it.className = "button-ghost mini host-burger" + if (up) "" else " down"
            it.setAttribute("aria-expanded", if (menu) "true" else "false")
            it.setAttribute("title", if (up) "ボタン一覧（URL・共有・拍手・弾幕・export）" else "ボタン一覧（再接続中です）")
            it.textContent = if (up) "☰" else "☰ ⚠"
        }
        rebuildOnair()
        rebuildShareButtons()
        clapBtn?.let {
            // 拍手中は正書の primary（黄緑地茶文字）へ（契約 §4・C-1 で `btn primary` 相当を置き換え）
            it.className = (if (state.control.clap) "button-primary" else "button-ghost") + " mini clap"
            it.setAttribute("aria-pressed", if (state.control.clap) "true" else "false")
            it.textContent = if (state.control.clap) "👏 拍手中…" else "👏 拍手"
        }
        pauseBtn?.let {
            it.className = "button-ghost mini" + if (state.control.paused) " warn" else ""
            it.textContent = if (state.control.paused) "▶ 弾幕を動かす" else "⏸ 弾幕を止める"
        }
        subsBtn?.let {
            it.className = "button-ghost mini" + if (state.control.subtitles) "" else " warn"
            it.setAttribute("aria-pressed", if (state.control.subtitles) "true" else "false")
            it.setAttribute(
                "title",
                if (state.control.subtitles) "上映への字幕表示を止めます（マイク画面の認識は続きますが、上映には届きません）" else "字幕の上映を再開します（マイクが次に発話した文から出ます）",
            )
            it.textContent = if (state.control.subtitles) "字幕をとめる" else "字幕を再開する"
        }
        themeBtn?.let {
            it.textContent = if (state.theme == "light") "🌙 黒背景にする" else "☀ 白背景にする"
        }
        // 目次トグル（P19）: 上映中は primary。「今これが映っている」をサーバの真実から出す
        val tocOn = state.onair.kind == "toc"
        tocBtn?.let {
            it.className = (if (tocOn) "button-primary" else "button-ghost") + " mini"
            it.setAttribute("aria-pressed", if (tocOn) "true" else "false")
        }
        dotEl?.className = if (up) "dot up" else "dot down"
        connEl?.textContent = if (up) "接続中" else "再接続中…"
        // tabs / panes
        val (ts, qs, cs) = derived()
        tabBtns.forEach { (key, b) ->
            b.className = if (tab == key) "on" else ""
            b.setAttribute("aria-pressed", if (tab == key) "true" else "false")
        }
        tabNs.getOrNull(0)?.textContent = ts.size.toString()
        tabNs.getOrNull(1)?.textContent = qs.size.toString()
        tabNs.getOrNull(2)?.textContent = cs.size.toString()
        panesEl?.setAttribute("data-tab", tab)
        topicsN?.textContent = ts.size.toString()
        questionsN?.textContent = qs.size.toString()
        commentsN?.textContent = cs.size.toString()
        rebuildTopicRows()
        rebuildQuestionRows()
        rebuildCommentRows()
        // picker の選択行を画面内へ（index が動いたときだけ・React の useEffect[index] 対応）
        val tSel = minOf(topicsCursor, maxOf(0, ts.size - 1))
        if (tSel != lastTopicsSel) {
            lastTopicsSel = tSel
            scrollSel(topicsUl)
        }
        val qSel = minOf(questionsCursor, maxOf(0, qs.size - 1))
        if (qSel != lastQuestionsSel) {
            lastQuestionsSel = qSel
            scrollSel(questionsUl)
        }
        // フォーム（保持入力は「変わったときだけ」書く）
        noteInput?.let { syncInput(it, note) }
        titleInput?.let { syncInput(it, title) }
        detailInput?.let { syncInput(it, detail) }
        submitBtn?.let {
            it.textContent = if (editing == null) "追加" else "更新"
            if (title.trim().isEmpty()) it.setAttribute("disabled", "") else it.removeAttribute("disabled")
        }
        if (editing != null && cancelBtn == null) {
            cancelBtn = el("button", "button-ghost mini").also {
                it.setAttribute("type", "button")
                it.textContent = "取り消す"
                it.onClick { resetForm() }
            }
            formEl?.appendChild(cancelBtn!!)
        } else if (editing == null && cancelBtn != null) {
            cancelBtn?.remove()
            cancelBtn = null
        }
        renderFoot()
    }
    renderAll = { render() }

    // --- DOM 製作（保持要素 + 恒久結線） --------------------------------------------------------------------------
    val main = el("main", "host")
    root.appendChild(main)
    val header = el("header", "host-top")
    headerEl = header
    main.appendChild(header)
    onairP = el("p", "host-onair").also { header.appendChild(it) }
    val burger = el("button", "button-ghost mini host-burger")
    burger.setAttribute("aria-controls", "host-tools")
    burger.onClick {
        menu = !menu
        renderAll()
    }
    burgerBtn = burger
    header.appendChild(burger)
    header.appendChild(
        el("div", "host-scrim").also {
            it.setAttribute("aria-hidden", "true")
            it.onClick {
                menu = false
                renderAll()
            }
        },
    )
    toolsEl = el("div", "host-tools").also {
        it.setAttribute("id", "host-tools")
        header.appendChild(it)
    }
    // 保持ボタン（結線は 1 回）
    toolsEl?.appendChild(
        el("button", "button-ghost mini").also {
            it.textContent = "URL / QR"
            it.onClick {
                urlsOpen = true
                urlsHandle = openUrlsModal(token) { urlsOpen = false }
            }
        },
    )
    clapBtn = el("button", "button-ghost mini clap").also { b ->
        b.setAttribute(
            "title",
            "押している間、上映に「8」の列（個数も本数も飛ぶ間隔もランダム）の拍手が流れます。離すと止まります（このタブが死んでも 4 秒で自動停止）",
        )
        b.addEventListener("pointerdown") { e ->
            // 押したまま動かしても pointerup を取りこぼさない
            val pid = runCatching { e?.unsafeCast<PointerEvPlate>()?.pointerId }.getOrNull()
            runCatching { b.unsafeCast<CapturePlate>().setPointerCapture(pid) }
            holding = true // ★この瞬間から更新 ping が走る（サーバの echo を待たない）
            run("/api/h/control", """{"clap":true}""")
            renderAll()
        }
        b.addEventListener("pointerup") { stopClap() }
        b.addEventListener("pointercancel") { stopClap() }
        b.addEventListener("lostpointercapture") { stopClap() }
    }
    toolsEl?.appendChild(clapBtn!!)
    pauseBtn = el("button", "button-ghost mini").also {
        it.onClick { togglePause() }
        toolsEl?.appendChild(it)
    }
    subsBtn = el("button", "button-ghost mini").also {
        it.onClick { toggleSubtitles() }
        toolsEl?.appendChild(it)
    }
    themeBtn = el("button", "button-ghost mini").also {
        it.setAttribute("title", "司会と上映の背景を切り替えます（明るい会場・映写機向け）。参加者画面は各自の端末の設定に従うので、ここでは変わりません")
        it.onClick { toggleTheme() }
        toolsEl?.appendChild(it)
    }
    toolsEl?.appendChild(
        el("button", "button-ghost mini").also {
            it.textContent = "全消去"
            it.onClick { wipe() }
        },
    )
    toolsEl?.appendChild(
        el("button", "button-ghost mini").also {
            it.textContent = "export"
            it.onClick { download() }
        },
    )
    dotEl = el("span", "dot down").also {
        it.setAttribute("aria-hidden", "true")
        toolsEl?.appendChild(it)
    }
    connEl = el("span", "host-conn").also {
        it.textContent = "再接続中…"
        toolsEl?.appendChild(it)
    }
    // tabs（トグルボタン形・件数付き）
    val tabs = el("div", "mode host-tabs")
    tabs.setAttribute("role", "group")
    tabs.setAttribute("aria-label", "表示する一覧")
    listOf("topics" to "議題", "questions" to "質問", "comments" to "コメント").forEach { (key, label) ->
        val b = el("button", "")
        b.setAttribute("type", "button")
        b.appendChild(document.createTextNode("$label "))
        val n = b.appendChild(el("span", "n").also { it.textContent = "0" }) as HTMLElement
        tabNs.add(n)
        b.onClick {
            tab = key
            renderAll()
        }
        tabBtns.add(key to b)
        tabs.appendChild(b)
    }
    header.appendChild(tabs)

    panesEl = el("div", "host-panes").also {
        it.setAttribute("data-tab", tab)
        main.appendChild(it)
    }
    // topics pane
    val topicsPane = el("section", "pane").also { p ->
        p.setAttribute("data-pane", "topics")
        p.setAttribute("aria-label", "議題リスト")
        panesEl?.appendChild(p)
    }
    val paneHead = el("div", "pane-head").also { topicsPane.appendChild(it) }
    paneHead.appendChild(
        el("h2").also { h2 ->
            h2.appendChild(document.createTextNode("議題 "))
            topicsN = h2.appendChild(el("span", "n").also { it.textContent = "0" }) as HTMLElement
        },
    )
    tocBtn = el("button", "button-ghost mini").also {
        it.textContent = "目次を上映"
        it.setAttribute("title", "登録済みの議題一覧を配信画面に出す（Esc で待機に戻る）")
        it.onClick { showToc() }
        paneHead.appendChild(it)
    }
    noteInput = el("input", "note-input").also {
        it.setAttribute("maxlength", Limits.IDLE_NOTE.toString())
        it.setAttribute("placeholder", "待機中文面")
        it.setAttribute("aria-label", "待機中文面（上映の待機画面で QR の下に出る）")
        it.setAttribute(
            "title",
            "上映の待機画面で QR の下に出る文面です（司会と上映が同じ文面に従います）。Enter か入力を離れると確定。空にはできません（空だと前の文面に戻ります）",
        )
        it.addEventListener("input") { e ->
            note = runCatching { e?.currentTarget?.unsafeCast<InputValPlate>()?.value }.getOrNull() ?: note
            renderAll()
        }
        it.addEventListener("keydown") { e ->
            val k = runCatching { e?.unsafeCast<KeyEvPlate>()?.key }.getOrNull()
            if (k == "Enter") {
                e?.unsafeCast<KeyEvPlate>()?.preventDefault()
                saveNote()
            }
        }
        it.addEventListener("blur") { saveNote() }
        paneHead.appendChild(it)
    }
    topicsUl = el("ul", "rows").also {
        it.setAttribute("role", "listbox")
        it.setAttribute("tabindex", "0")
        it.addEventListener("keydown") { e ->
            pickerKey(e, { derived().first.size }, topicsCursor, { topicsCursor = it }, { onair("topic", topics[it].id) })
            renderAll() // カーソル移動の `sel` を即反映（React の setSelectedIndex 相当）
        }
        topicsPane.appendChild(it)
    }
    formEl = el("form", "host-add").also { f ->
        f.addEventListener("submit") { e ->
            runCatching { e?.unsafeCast<KeyEvPlate>()?.preventDefault() }
            addTopic()
        }
        topicsPane.appendChild(f)
    }
    titleInput = el("input", "").also {
        it.setAttribute("maxlength", Limits.TOPIC_TITLE.toString())
        it.setAttribute("placeholder", "議題タイトル")
        it.setAttribute("aria-label", "議題タイトル")
        it.addEventListener("input") { e ->
            title = runCatching { e?.currentTarget?.unsafeCast<InputValPlate>()?.value }.getOrNull() ?: title
            renderAll()
        }
        formEl?.appendChild(it)
    }
    detailInput = el("input", "").also {
        it.setAttribute("maxlength", Limits.TOPIC_DETAIL.toString())
        it.setAttribute("placeholder", "補足（任意。上映には 3 行まで）")
        it.setAttribute("aria-label", "議題の補足")
        it.addEventListener("input") { e ->
            detail = runCatching { e?.currentTarget?.unsafeCast<InputValPlate>()?.value }.getOrNull() ?: detail
            renderAll()
        }
        formEl?.appendChild(it)
    }
    submitBtn = el("button", "button-primary mini").also {
        it.setAttribute("type", "submit")
        it.textContent = "追加"
        formEl?.appendChild(it)
    }
    // questions pane
    val questionsPane = el("section", "pane").also { p ->
        p.setAttribute("data-pane", "questions")
        p.setAttribute("aria-label", "質問一覧")
        panesEl?.appendChild(p)
    }
    questionsPane.appendChild(
        el("h2").also { h2 ->
            h2.appendChild(document.createTextNode("質問 "))
            questionsN = h2.appendChild(el("span", "n").also { it.textContent = "0" }) as HTMLElement
        },
    )
    questionsUl = el("ul", "rows").also {
        it.setAttribute("role", "listbox")
        it.setAttribute("tabindex", "0")
        it.addEventListener("keydown") { e ->
            pickerKey(e, { derived().second.size }, questionsCursor, { questionsCursor = it }, { idx -> onair("question", derived().second[idx].id) })
            renderAll()
        }
        questionsPane.appendChild(it)
    }
    // comments pane
    val commentsPane = el("section", "pane").also { p ->
        p.setAttribute("data-pane", "comments")
        p.setAttribute("aria-label", "コメント全件")
        panesEl?.appendChild(p)
    }
    commentsPane.appendChild(
        el("h2").also { h2 ->
            h2.appendChild(document.createTextNode("コメント "))
            commentsN = h2.appendChild(el("span", "n").also { it.textContent = "0" }) as HTMLElement
        },
    )
    commentsUl = el("ul", "rows").also { commentsPane.appendChild(it) }
    footP = el("p", "host-foot").also {
        it.setAttribute("role", "status")
        it.setAttribute("aria-live", "polite")
        main.appendChild(it)
    }

    // --- SSE（React E1 対応） ------------------------------------------------------------------------------------
    val dispose =
        subscribe(
            "/api/h/events",
            token?.let { mapOf("t" to it) } ?: emptyMap(),
            onEvent = { name, raw ->
                if (name == Evt.SNAPSHOT) {
                    val snap = safeJson(raw)?.unsafeCast<WHostState>()
                    val base = (snap as JsAny?)?.unsafeCast<WDisplayState>()?.toContract()
                    if (base != null) {
                        state = base
                        paintTheme(base.theme) // スナップショットも同じ起動バグ修正（boot GET の箇所と同じ理由）
                        topics = snap.topicsContract()
                        items = snap.itemsContract()
                        if (base.share.state == ShareStates.LIVE || base.share.state == ShareStates.CONNECTING) {
                            reattach = true
                        }
                        renderAll()
                    }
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
                } else if (name == Evt.SIGNAL) {
                    val sig = safeJson(raw)?.unsafeCast<WSignal>()
                    val type = sig?.type
                    if (sig != null && type != null && sig.from == SharePeers.DISPLAY) {
                        val s = sender
                        val sdp = sig.sdp
                        val cand = sig.candidate
                        if (s != null) launch { s.handle(type, sdp, cand) }
                    }
                } else if (name == Evt.ITEM) {
                    safeJson(raw)?.unsafeCast<WItem>().toContract()?.let {
                        items = items + it
                        renderAll()
                    }
                } else if (name == Evt.TOPICS) {
                    topics = jsArrayMap(safeJson(raw)?.unsafeCast<JsArray<JsAny?>>()) { it?.unsafeCast<WTopic>().toContract() }
                    renderAll()
                } else if (name == Evt.HIDE) {
                    val id = safeJson(raw)?.unsafeCast<DisplayIdPlate>()?.id
                    if (id != null) {
                        items = items.map { if (it.id == id) it.copy(hidden = true) else it }
                        renderAll()
                    }
                }
            },
            onStatus = { upState ->
                up = upState
                renderAll()
            },
        )

    // --- 拍手 ping・pagehide/blur・Esc（React E4/E5/E6 対応） --------------------------------------------------------
    var pingWatch = 0
    fun pingLoop() {
        if (!alive) return
        if (holding) run("/api/h/control", """{"clap":true}""")
        pingWatch = afterMillis(1000) { pingLoop() }
    }
    pingWatch = afterMillis(1000) { pingLoop() }

    val onHide: (org.w3c.dom.events.Event?) -> Unit = {
        if (holding) {
            stopClap() // 指はもう離れている。ping を殺して clap:false を押し返す
            postKeepalive("/api/h/control", """{"clap":false}""", token) // 閉じ際 keepalive（失敗黙殺）
        }
    }
    window.addEventListener("pagehide", onHide)
    window.addEventListener("blur", onHide)
    // Esc はどのペインからでも（入力中を除く）。モーダルを開いていれば**その打ちでモーダルだけ**閉じる
    // （上映は止めない・React P10 で衝突検証済み）。headless では native Esc で dialog の close
    // イベントが飛ぶとは限らない実測があるので、ハンドル経由でこちらから閉じる（Urls.kt の finish ガードと両立）
    val onKey: (org.w3c.dom.events.Event?) -> Unit = { e ->
        val k = runCatching { e?.unsafeCast<KeyEvPlate>()?.key }.getOrNull()
        if (k == "Escape") {
            if (urlsOpen) {
                urlsHandle?.invoke()
            } else if (!isTyping(e?.target)) {
                if (menu) {
                    menu = false
                    renderAll()
                } else if (state.onair.kind != null) {
                    stopOnair()
                }
            }
        }
    }
    window.addEventListener("keydown", onKey)

    paintTheme(state.theme)
    loadState() // 404 なら「URL を開き直して」（Cookie 昇格が切れたとき）
    render()

    return {
        alive = false
        cancelAfter(pingWatch)
        dispose()
        window.removeEventListener("pagehide", onHide)
        window.removeEventListener("blur", onHide)
        window.removeEventListener("keydown", onKey)
        releaseShare()
        root.clearChildren()
    }
}

/** `{ id }` 皿（EVT.HIDE・Host 側では別名 plate）。 */
private external interface DisplayIdPlate : JsAny {
    val id: String?
}

/** 一覧の `[data-sel]` を画面内へ（block:"nearest"・React E7 対応）。 */
private fun scrollSel(
    ul: HTMLElement?,
) {
    val sel = ul?.querySelector("[data-sel]") ?: return
    runCatching { sel.unsafeCast<ScrollPlate>().scrollIntoView(jsJsonParse("""{"block":"nearest"}""")) }
}

/** listbox の `↑↓`+`Enter`（usePicker の onKeyDown 対応・カーソルは呼び出し側の getter/setter）。 */
private fun pickerKey(
    e: org.w3c.dom.events.Event?,
    count: () -> Int,
    cursor: Int,
    setCursor: (Int) -> Unit,
    pick: (Int) -> Unit,
) {
    val k = runCatching { e?.unsafeCast<KeyEvPlate>()?.key }.getOrNull()
    val n = count()
    val index = minOf(cursor, maxOf(0, n - 1))
    when (k) {
        "ArrowDown" -> {
            runCatching { e?.unsafeCast<KeyEvPlate>()?.preventDefault() }
            setCursor(minOf(n - 1, cursor + 1))
        }
        "ArrowUp" -> {
            runCatching { e?.unsafeCast<KeyEvPlate>()?.preventDefault() }
            setCursor(maxOf(0, cursor - 1))
        }
        "Enter" -> if (n > 0) {
            runCatching { e?.unsafeCast<KeyEvPlate>()?.preventDefault() }
            pick(index)
        }
    }
}
