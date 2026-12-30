/**
 * 司会画面の render（DOM 同期）と行の張り替え・画面文言（Host.kt から「render」の縫い目で分割）。
 *
 * 保持要素は同期のみ（張替え禁止）。一覧行は中身を毎回張り替える（React の render 対応）。
 * 楽観更新なし — ここが読む状態はすべてサーバ（SSE）が運んだもの。
 */
package app.konpeto.konpetools.web

import app.konpeto.konpetools.contract.Item
import app.konpeto.konpetools.contract.Share
import app.konpeto.konpetools.contract.ShareStates
import app.konpeto.konpetools.contract.Topic
import app.konpeto.konpetools.contract.onairLabel
import app.konpetolin.async.launch
import app.konpetolin.dom.clearChildren
import app.konpetolin.js.nowMillis
import kotlinx.browser.document
import org.w3c.dom.HTMLElement

/** 新着行が短く光る。CSS animation なのでタイマーは不要（React と同じく render 時の評価）。 */
private const val FRESH_MS = 2500.0

/** 1 時間分流しても一覧の DOM がこれを超えない（全件は export にある）。 */
private const val LIST_MAX = 500

/** http で開いていると API 自体が生えない（ブラウザの secure context）。押させて失敗させるより先に言う。 */
private const val LOCAL_ONLY =
    "このページは localhost で開いていないので共有できません（ブラウザの secure context）。" +
        "この Mac で http://localhost:<ポート>/h/<トークン> を開き直してください（ポートは今の URL と同じ）"

/** 共有状態 → 画面文言（tag と note は同じ 4 分岐。「このタブが送っているか」が主語・嘘を書かない）。 */
internal fun shareCopy(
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
 * 派生表示（React の render 本体の計算部分）: 議題全件と、質問/コメントの新しい順
 * （[LIST_MAX] 上限）。読み取りだけなので拡張プロパティ（アクセス時に毎回計算）。
 */
internal val HostMount.derived: Triple<List<Topic>, List<Item>, List<Item>>
    get() {
        val questions = items.filter { it.kind == "question" }.takeLast(LIST_MAX).reversed()
        val comments = items.filter { it.kind == "comment" }.takeLast(LIST_MAX).reversed()
        return Triple(topics, questions, comments)
    }

/** 上映中ヘッダ（badge・タイトル・やめるボタン）。待機中は idle-tag 1 個。 */
internal fun HostMount.rebuildOnair() {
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
internal fun HostMount.rebuildShareButtons() {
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

/** フッター（error → 共有 note → 定番 hint の順・role=status）。 */
internal fun HostMount.renderFoot() {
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
internal fun HostMount.rowEl(
    cls: String,
    onRow: () -> Unit,
): HTMLElement {
    val li = el("li", cls)
    li.onClick { onRow() }
    return li
}

/** 行内ボタン（stopPropagation 付き click を張る）。 */
internal fun HostMount.miniBtn(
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

/** 行の className（上映中・選択中を合成）。 */
internal fun HostMount.rowClass(
    kind: String,
    id: String,
    selected: Boolean,
): String {
    val onairCls = if (state.onair.kind == kind && state.onair.id == id) "is-onair" else ""
    val sel = if (selected) "sel" else ""
    return "row $onairCls $sel".trim().replace(Regex(" +"), " ")
}

/** 新着行の光物（[FRESH_MS] 以内は `fresh`）。 */
internal fun HostMount.freshCls(createdAt: Double): String = if (nowMillis() - createdAt < FRESH_MS) "row-text fresh" else "row-text"

/** 議題一覧の行（カーソル行は aria-selected + data-sel・編集/削除ボタン付き）。 */
internal fun HostMount.rebuildTopicRows() {
    val ul = topicsUl ?: return
    val (ts, _, _) = derived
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

/** 質問一覧の行（新着は光る・議題化ボタン付き）。空なら pane-empty を sibling に置く。 */
internal fun HostMount.rebuildQuestionRows() {
    val ul = questionsUl ?: return
    val (_, qs, _) = derived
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

/** コメント全件の行（隠した行は `is-hidden`・隠すボタンは未隠しのときだけ）。空なら pane-empty を sibling に置く。 */
internal fun HostMount.rebuildCommentRows() {
    val ul = commentsUl ?: return
    val (_, _, cs) = derived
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

/**
 * 司会画面の同期（React の render 対応）。保持要素は値が変わったところだけ書き、
 * 一覧行は毎回張り替える。stale（404）なら画面全体を開き直し案内に差し替えてそれで終わり。
 */
@Suppress("TOO_LONG_FUNCTION", "LongMethod")
internal fun HostMount.render() {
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
    val (ts, qs, cs) = derived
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
