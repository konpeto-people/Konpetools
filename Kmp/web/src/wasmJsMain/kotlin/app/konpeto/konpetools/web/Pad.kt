/**
 * 参加者画面（M26・P2-4。React 版 `Pad.tsx` の移植）。
 *
 * 読み込んで 1 秒で打てることを最優先。閲覧機能は持たせない（上映を後ろから見ている）。
 * onair の情報はフッター 1 行だけ（上部にでかく出すと議題名が画面からの挨拶に読める — 実測指摘）。
 * 参加者は常時接続しない: **2 秒 polling** で「今なにについて書くか」だけ追う（SSE を張らない）。
 *
 * 実装形（React からの写し替え規則・plan P2-5 対応表の先取り）:
 *  - `useState` → クロージャの変数 + `render()` で DOM 同期（部品の構造は 1 回だけ作る）
 *  - `useEffect`(polling) → `launch` ループ + `alive` フラグ。**後始末の口を返す**（wasm-dom B-9）
 *  - controlled input → 直接 DOM（入力中は value を書き換えない。React の検査回避も不要になる）
 */
package app.konpeto.konpetools.web

import app.konpeto.konpetools.contract.Limits
import app.konpeto.konpetools.contract.OnairView
import app.konpeto.konpetools.contract.charLen
import app.konpeto.konpetools.contract.onairLabel
import app.konpetolin.async.launch
import app.konpetolin.dom.appendButton
import app.konpetolin.dom.appendDiv
import app.konpetolin.dom.appendForm
import app.konpetolin.dom.appendLabel
import app.konpetolin.dom.appendMain
import app.konpetolin.dom.appendParagraph
import app.konpetolin.dom.appendSpan
import app.konpetolin.dom.appendTextArea
import app.konpetolin.dom.clearChildren
import app.konpetolin.js.getItem
import app.konpetolin.js.setItem
import app.konpetolin.ui.SegmentedToggle
import kotlinx.browser.document
import org.w3c.dom.HTMLElement
import kotlin.js.JsAny

private const val NICK_KEY = "rt.nickname"

/** `{ onair }` 皿（polling 応答の包み）。 */
private external interface WOnairPoll : JsAny {
    val onair: WOnair?
}

/**
 * 参加者画面を `root` に描画する。返り値は後始末の口（polling を止めて画面を掃く）。
 *
 * @param root `#root`
 * @param token URL パスから取った参加者トークン
 */
fun mountPad(
    root: HTMLElement,
    token: String,
): () -> Unit {
    root.clearChildren()
    // 参加者のテーマ真実はこの端末の prefers-color-scheme（`doc/plan-theme.md`・客席スマホを
    // ステージの背景に縛らない）。plan-theme に対して配線が欠けていた（SelfTest のみで呼ばれ
    // 参加者画面は常に dark 既定だった）を P10-④ で埋める（2026-12-30）
    watchSystemTheme()
    // --- 状態（React useState 対応） -------------------------------------------------------------
    var text = ""
    var isQuestion = false
    var nickname = getItem(NICK_KEY) ?: ""
    var pending = false
    var error: String? = null
    var sent = 0
    var stale = false
    var onair: OnairView? = null
    var alive = true

    // --- 部品を 1 回だけ作る（構造は不変・render は同期だけ） --------------------------------------
    val main = root.appendMain("pad")

    val staleP = main.appendParagraph("stale")
    staleP.innerHTML = "この URL はもう使えません。<br>スクリーンに出ている QR を読み直してください。"

    val form = main.appendForm("pad-form")
    val srLabel = form.appendLabel("sr-only")
    srLabel.unsafeCast<org.w3c.dom.HTMLLabelElement>().htmlFor = "text"
    val input = form.appendTextArea("pad-input", rows = 2).also {
        it.id = "text"
        it.placeholder = "ひと言、自由に"
        it.maxLength = Limits.COMMENT
        it.setAttribute("autocomplete", "off")
        it.setAttribute("autocorrect", "off")
        it.setAttribute("autocapitalize", "off")
        it.setAttribute("enterkeyhint", "send")
    }
    val row1 = form.appendDivRow()
    val count = row1.appendSpan("count")
    val mode = row1.appendDivRole("mode", "group", "投稿の種類")
    // C-3（契約 §2 改訂 2026-12-30）: konpetolin ui の SegmentedToggle（動くピル・スライド選択）。
    // onIndex が render を呼ぶので**構築は render 宣言の後**（local fun は宣言前参照できない）。
    // ここでは器だけ先に作って DOM 位置を保つ。`type="button"` は部品本体（0.2.5）が付ける —
    // form 内 button は既定 submit で、効かないと種別トグルが発信になる（旧実装で明示していた防災）
    var modeToggle: SegmentedToggle? = null
    val row2 = form.appendDivRow()
    val nickLabel = row2.appendLabel("nick-label")
    nickLabel.textContent = "おなまえ（任意）"
    nickLabel.unsafeCast<org.w3c.dom.HTMLLabelElement>().htmlFor = "nick"
    val nick = row2.appendInputLike("nick", "pad-nick", Limits.NICKNAME, "done")
    nick.value = nickname
    // 大ボタンの正書は konpetolin `button-primary wide`（C-2・契約 §2）。`pad-send` は微調整皿として残す
    val sendBtn = form.appendButton("送る", "button-primary wide pad-send")
    sendBtn.type = "submit"
    val foot = form.appendParagraph("pad-foot")
    foot.setAttribute("role", "status")
    foot.setAttribute("aria-live", "polite")

    // --- 同期（render） ---------------------------------------------------------------------------
    fun onairNote(): String {
        val o = onair ?: return "つながっています…"
        val kind = o.kind ?: return "いま議題は出ていません。自由に書いてください"
        // 目次にはタイトルがない（badge の語を見せる・React の `title ?? ONAIR_LABEL[kind]` と同じ）
        return "上映中: " + (o.title ?: onairLabel(kind))
    }

    fun render() {
        // form の出しかたは `hidden` 属性（インライン `style.display="block"` は
        // スタイルシートより強く、`.pad-form` の flex+gap を永遠に殺していた・2026-12-30 実測:
        // 名前欄と「送る」の間隔 0px。React 移植時からlatent）
        if (stale) {
            setClass(main, "stale-mode", true)
            form.hidden = true
            staleP.style.display = "block"
            return
        }
        form.hidden = false
        staleP.style.display = "none"

        val max = if (isQuestion) Limits.QUESTION else Limits.COMMENT
        val used = charLen(text)
        srLabel.textContent = if (isQuestion) "質問" else "コメント"
        input.placeholder = if (isQuestion) "司会者に読んでほしい質問" else "ひと言、自由に"
        input.maxLength = max
        count.textContent = "$used/$max"
        setClass(count, "full", used >= max)
        // 選択の正書は is-selected + aria-pressed（部品の sync が揃える・契約 §2 C-3）
        modeToggle?.sync(if (isQuestion) 1 else 0)
        sendBtn.disabled = pending || used == 0
        sendBtn.textContent = if (pending) "送信中…" else if (isQuestion) "質問を送る" else "送る"

        foot.clearChildren()
        val e = error
        if (e != null) {
            foot.appendSpan("error").textContent = e
        } else {
            foot.appendSpan("pad-onair").textContent = onairNote()
            if (sent > 0) foot.appendSpan("pad-sent").textContent = "送信済み $sent 件"
        }
    }

    // --- 送信（楽観送信。React の send() と同じ順序） ------------------------------------------------
    suspend fun send() {
        if (pending) return
        val draft = text
        if (charLen(draft.trim()) == 0) return
        pending = true
        error = null
        text = "" // 楽観送信。失敗したら戻す
        input.value = ""
        render()
        setItem(NICK_KEY, nickname)

        val path = "/api/p/$token/" + if (isQuestion) "questions" else "comments"
        // body は文字列組み立て（jsonEscape 済み）。Plate 代入が String 実引数の場面で `{}` に
        // 化ける実測あり（SelfTest の plate は動いていたので場面依存の穴。here は素の 1 本で行く）
        val body = """{"text":"${jsonEscape(draft)}","nickname":"${jsonEscape(nickname)}"}"""
        val res = post(path, body, null)
        pending = false
        if (res.ok) {
            sent += 1
            render()
            input.focus()
            return
        }
        text = draft
        input.value = draft
        when (res.status) {
            404 -> stale = true
            429 -> error = "少し置いてから、もう一度"
            else -> error = res.error
        }
        render()
    }

    // --- トグル構築（render 宣言の後・local fun 参照のため） ------------------------------------------
    modeToggle = SegmentedToggle(mode, listOf("コメント", "質問")) { index ->
        isQuestion = index == 1
        render()
    }

    // --- 結線（React の onChange/onClick/onSubmit 対応） ---------------------------------------------
    input.addEventListener("input") { ev ->
        text = ev.currentValue()
        render()
    }
    nick.addEventListener("input") { ev ->
        nickname = ev.currentValue()
    }
    // トグルの結線は SegmentedToggle の onIndex に入っている（C-3・旧 btnComment/btnQuestion の onClick は消えた）
    form.addEventListener("submit") { ev ->
        ev.preventDefault()
        launch { send() }
    }

    // --- onair polling（2 秒・常時接続しない） --------------------------------------------------------
    launch {
        while (alive) {
            val res = api("/api/p/$token/onair", null, "GET")
            if (!alive) break
            if (res.ok) {
                onair = runCatching { res.data?.unsafeCast<WOnairPoll>()?.onair }.getOrNull().toContract()
            } else if (res.status == 404) {
                stale = true
            }
            render()
            sleep(2000)
        }
    }

    staleP.style.display = "none"
    render()
    return {
        alive = false
        root.clearChildren()
    }
}

// --- 部品製造の mini 補助（Elements.kt に無い形だけ。クラス・属性込みで 1 発で作る） --------------

private fun HTMLElement.appendDivRow(): HTMLElement = appendDiv("pad-row")

private fun HTMLElement.appendDivRole(
    className: String,
    role: String,
    ariaLabel: String,
): HTMLElement {
    val d = appendDiv(className)
    d.setAttribute("role", role)
    d.setAttribute("aria-label", ariaLabel)
    return d
}

private fun HTMLElement.appendInputLike(
    id: String,
    className: String,
    maxLength: Int,
    enterKeyHint: String,
): org.w3c.dom.HTMLInputElement {
    val i = document.createElement("input").unsafeCast<org.w3c.dom.HTMLInputElement>()
    i.id = id
    i.className = className
    i.maxLength = maxLength
    i.setAttribute("autocomplete", "off")
    i.setAttribute("enterkeyhint", enterKeyHint)
    appendChild(i)
    return i
}

// （body JSON は上記の文字列組み立て。plate 版は事故ったため退役）
