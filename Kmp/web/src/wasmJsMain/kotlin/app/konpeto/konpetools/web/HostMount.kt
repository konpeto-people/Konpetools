/**
 * 司会画面の状態と生命線（Host.kt から「司会 UI」の縫い目で分割）。
 *
 * React の useState/useRef に対応する状態はこのインスタンスが持つ（対応表とおり）。
 * 操作はセッターでなくサーバへ書き、楽観更新しない — 画面の真実は SSE が運ぶ。
 * DOM 製作は `HostDom.kt`、render（DOM 同期）は `HostRender.kt`、配信受け口は `HostSse.kt`、
 * 共有送信の生死は `HostShare.kt` が同じレシーバの拡張として持つ（すべて同じ package）。
 */
package app.konpeto.konpetools.web

import app.konpeto.konpetools.contract.DisplayState
import app.konpeto.konpetools.contract.EMPTY_DISPLAY_STATE
import app.konpeto.konpetools.contract.Item
import app.konpeto.konpetools.contract.ShareStates
import app.konpeto.konpetools.contract.Topic
import app.konpetolin.async.launch
import app.konpetolin.dom.clearChildren
import app.konpetolin.js.MediaStreamHandle
import app.konpetolin.js.afterMillis
import app.konpetolin.js.cancelAfter
import app.konpetolin.js.jsConstruct
import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.HTMLElement
import kotlin.js.JsAny

/**
 * 司会画面マウント 1 個分の状態と生命線。[mount] が返す後始末の口を呼ぶまで結線が生きる。
 *
 * @param root 描画先（`#root`。dispose で子供を消す）
 * @param token `/h/<t>` のトークン（cookie 昇格後は null でも同じ口で動く）
 */
internal class HostMount(
    val root: HTMLElement,
    val token: String?,
) {
    // --- 状態（useState/useRef 対応・対応表とおりインスタンスで持つ） --------------------------------------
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

    /** render の間接口（`HostRender.kt` の render・局所 fun の前参照不可 → var 経由はクロージャ時代の実測対策そのまま）。 */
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

    // --- 操作（useState のセッターではなくサーバへ書く・楽観更新しない） --------------------------------------
    /** error を立てて描画し直す（フッターに出る・閉じるボタンで消える）。 */
    fun setErrorAndRender(msg: String) {
        error = msg
        renderAll()
    }

    /** API を 1 発打つ（失敗文面だけ error にする。一覧の更新は SSE が運ぶ）。 */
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

    /** 上映対象をサーバに伝える（楽観更新しない・SSE の `onair` で画面が動く）。 */
    fun onair(
        kind: String,
        id: String,
    ) {
        run("/api/h/onair", """{"kind":"$kind","id":"${jsonEscape(id)}"}""")
    }

    /** 目次を上映する（議題一覧の射影・`kind:"toc"`）。 */
    fun showToc() = run("/api/h/onair", """{"kind":"toc"}""")

    /** 上映をやめて待機に戻す（`kind:null`・Esc でも打たれる）。 */
    fun stopOnair() = run("/api/h/onair", """{"kind":null}""")

    /** 質問を議題へ昇格する。 */
    fun toTopic(id: String) = run("/api/h/questions/$id/to-topic", "{}")

    /** 議題を削る（記録は消えない・export には残る）。 */
    fun drop(id: String) = run("/api/h/topics/$id", null, "DELETE")

    /** 投稿を 1 件隠す（上映から消す・記録は残る）。 */
    fun hide(id: String) = run("/api/h/control", """{"hide":"${jsonEscape(id)}"}""")

    /** 弾幕の停止/再開を切り替える。 */
    fun togglePause() = run("/api/h/control", """{"paused":${!state.control.paused}}""")

    /** 字幕の上映を切り替える（認識自体はマイクで走り続ける）。 */
    fun toggleSubtitles() = run("/api/h/control", """{"subtitles":${!state.control.subtitles}}""")

    /** 司会と上映の背景を切り替える（参加者画面は各自追随でここには従わない）。 */
    fun toggleTheme() = run("/api/h/theme", """{"theme":"${if (state.theme == "light") "dark" else "light"}"}""")

    /** 待機中文面を確定する。空・変化なしは送らない（入力をサーバ文面へ戻す）。 */
    fun saveNote() {
        val v = note.trim()
        if (v.isEmpty() || v == state.idleNote) {
            note = state.idleNote // 空・変化なしは送らない（入力をサーバ文面へ戻す）
            renderAll()
            return
        }
        run("/api/h/idle-note", """{"note":"${jsonEscape(v)}"}""")
    }

    /** 上映中の弾幕を全消去（確認付き）。 */
    fun wipe() {
        // 記録は消えないことを確認に出す（plan-host のリスク欄）
        if (!window.confirm("上映中の弾幕を全部消します。記録（export）は残ります。")) return
        run("/api/h/control", """{"clear":true}""")
    }

    /** 拍手をやめる（離した瞬間に ping が死ぬ・先に発った ping の後着にもう 1 回押し返す）。 */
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

    // --- 議題フォーム -----------------------------------------------------------------------------------------
    /** フォームを新規追加モードへ戻す。 */
    fun resetForm() {
        editing = null
        title = ""
        detail = ""
        renderAll()
    }

    /** 議題の編集モードへ入る（下のフォームが更新モードになる）。 */
    fun startEdit(t: Topic) {
        editing = t.id
        title = t.title
        detail = t.detail
        titleInput?.focus()
        renderAll()
    }

    /** 編集中の議題を更新する。一覧は SSE の `topics` で更新される（楽観更新しない）。 */
    fun saveEdit() {
        val id = editing ?: return
        launch {
            val res = api("/api/h/topics/$id", token, "PATCH", """{"title":"${jsonEscape(title.trim())}","detail":"${jsonEscape(detail.trim())}"}""")
            if (!res.ok) return@launch setErrorAndRender(res.error)
            resetForm()
        }
    }

    /** 議題を追加する（編集中なら更新に回る）。一覧は SSE の `topics` で更新される（楽観更新しない）。 */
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

    // --- 反応（React の useEffect 対応・対応表とおり） ----------------------------------------------------------
    /** SSE が運んできた状態を受け取る。テーマ差は塗り、idleNote は再シード、共有 off は許可を返す。 */
    fun setState(next: DisplayState) {
        val prev = state
        state = next
        if (prev.theme != next.theme) paintTheme(next.theme)
        if (prev.idleNote != next.idleNote) note = next.idleNote // 再シード（楽観更新しない）
        if (prev.share.state != ShareStates.OFF && next.share.state == ShareStates.OFF) releaseShare() // 止まったなら許可を返す
        renderAll()
    }

    /** 要素を作る（DOM 契約 §4 の className 直接書き。張替え禁止の保持要素は buildUi で 1 回だけ作る）。 */
    fun el(
        tag: String,
        className: String = "",
    ): HTMLElement = document.createElement(tag).unsafeCast<HTMLElement>().also { if (className.isNotEmpty()) it.className = className }

    /**
     * 司会画面を組み立てて結線する（mount の入口）。返り値は後始末の口。
     * 実行順は分割前の mountHost と同一: render 結線 → DOM 製作 → SSE → 拍手 ping →
     * window 結線 → 初期 theme 塗布 → 状態取直し → 初回 render。
     */
    @Suppress("TOO_LONG_FUNCTION", "LongMethod")
    fun mount(): () -> Unit {
        // render は後方定義（HostRender.kt・局所 fun の前参照不可 → var 経由はクロージャ時代と同じ実測対策）
        renderAll = { render() }

        // DOM 製作（保持要素 + 恒久結線）
        buildUi()

        // SSE（React E1 対応）
        val dispose = startSse()

        // --- 拍手 ping（React E4 対応） -------------------------------------------------------------------
        var pingWatch = 0
        fun pingLoop() {
            if (!alive) return
            if (holding) run("/api/h/control", """{"clap":true}""")
            pingWatch = afterMillis(1000) { pingLoop() }
        }
        pingWatch = afterMillis(1000) { pingLoop() }

        // pagehide/blur（React E5/E6 対応）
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
}
