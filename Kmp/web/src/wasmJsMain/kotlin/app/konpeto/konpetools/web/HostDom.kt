/**
 * 司会画面の DOM 製作と恒久結線（Host.kt から「DOM 構築」の縫い目で分割）。
 *
 * 保持要素はここで **1 回だけ**作り、結線（onClick/addEventListener）も 1 回だけ張る。
 * 以降の張り替えは `HostRender.kt` が中身だけ書く（張替え禁止の要素は結線済みなので保持する）。
 */
package app.konpeto.konpetools.web

import app.konpeto.konpetools.contract.Limits
import app.konpetolin.async.launch
import kotlinx.browser.document
import org.w3c.dom.HTMLElement

/**
 * 司会画面の本体 DOM を [HostMount.root] に組み立てる（header/tools/tabs/panes/form/foot）。
 * 代入先（headerEl 等の保持要素）は [HostMount] のプロパティ — mount() から 1 回だけ呼ばれる。
 */
@Suppress("TOO_LONG_FUNCTION", "LongMethod")
internal fun HostMount.buildUi() {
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
            pickerKey(e, { derived.first.size }, topicsCursor, { topicsCursor = it }, { onair("topic", topics[it].id) })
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
            pickerKey(e, { derived.second.size }, questionsCursor, { questionsCursor = it }, { idx -> onair("question", derived.second[idx].id) })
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
}
