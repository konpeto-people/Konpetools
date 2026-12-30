package app.konpeto.konpetools.core.api

// API ハンドラ本体（PresentationAPI.kt から責務分割）。ルーティング・認可・レート制限は
// `PresentationAPI.kt` の [PresentationApi] が持ち、ここでは「認可を通ったリクエストを
// PresentationState へ反映して応答 JSON を組む」処理だけを [PresentationApi] の拡張として持つ。
// 全ハンドラは依然としてサーバスレッドだけで実行される（状態の単一所有者原則は不変）。

/**
 * 参加者の投稿/質問を受け取る（`/api/p/:token/comments|questions`）。
 * レート制限 → 本文 parse → 検証 → [PresentationState.addItem]。201 で `{ok,id}` を返す。
 */
internal fun PresentationApi.postItem(
    kind: PresentationItemKind,
    req: PresentationHTTPRequest,
): PresentationHTTPReply {
    if (rateLimited(PresentationHTTP.clientIP(req), ratePerMin)) {
        return json("{\"error\":\"少し置いてからどうぞ\"}", status = 429)
    }
    val body = readJSON(req, PresentationHTTP.MAX_BODY) ?: return badJson()
    val textResult = if (kind == PresentationItemKind.COMMENT) {
        PresentationValidate.comment(body["text"])
    } else {
        PresentationValidate.question(body["text"])
    }
    val text = when (textResult) {
        is PresentationValidated.Ok -> textResult.value
        is PresentationValidated.Ng -> return ng(textResult.error)
    }
    // 検証は 1 回だけ呼ぶ（結果を保持して分岐。以前は同じ呼出を 2 回書いていた — Swift レビュー#8）
    val nicknameResult = PresentationValidate.nickname(body["nickname"])
    val nickname = when (nicknameResult) {
        is PresentationValidated.Ok -> nicknameResult.value
        is PresentationValidated.Ng -> return ng(nicknameResult.error)
    }
    val item = state.addItem(kind, text, nickname)
    return json("{\"ok\":true,\"id\":${PresentationJSONEncode.string(item.id)}}", status = 201)
}

/**
 * マイクの字幕を受け取る（マイク POST・P22）。サーバは字幕を**状態として持たない**。
 * relay で上映へ流すだけ（ring/snapshot/export に出ない）。司会が字幕をとめているあいだは
 * 中継せず 200（認識は走り続ける。届かないだけ）。
 */
internal fun PresentationApi.postSubtitle(req: PresentationHTTPRequest): PresentationHTTPReply {
    if (rateLimited(PresentationHTTP.clientIP(req) + ":sub", subtitleRatePerMin)) {
        return json("{\"error\":\"少し置いてからどうぞ\"}", status = 429)
    }
    val body = readJSON(req, PresentationHTTP.MAX_BODY) ?: return badJson()
    val text = when (val r = PresentationValidate.subtitle(body["text"])) {
        is PresentationValidated.Ok -> r.value
        is PresentationValidated.Ng -> return ng(r.error)
    }
    // 司会が字幕をとめているあいだは中継しない。マイクには 200（認識は走り続ける。届かないだけ）
    if (!state.session.control.subtitles) return json("{\"ok\":true,\"relayed\":false}")
    val isFinal = body["final"] == PresentationJSON.Bool(true)
    val payload = PresentationJSON.Obj(
        linkedMapOf(
            "text" to PresentationJSON.Str(text),
            "final" to PresentationJSON.Bool(isFinal),
        ),
    )
    state.relay(PresentationEvent.SUBTITLE, payload)
    return json("{\"ok\":true,\"relayed\":true}")
}

/** 議題を 1 件登録（`POST /api/h/topics`）。201 で登録済み議題 JSON を返す。 */
internal fun PresentationApi.postTopic(req: PresentationHTTPRequest): PresentationHTTPReply {
    val body = readJSON(req, PresentationHTTP.MAX_BODY) ?: return badJson()
    val title = when (val r = PresentationValidate.topicTitle(body["title"])) {
        is PresentationValidated.Ok -> r.value
        is PresentationValidated.Ng -> return ng(r.error)
    }
    // TS の `body.detail ?? ""`: 省略も null も空文字
    val detailSource = body["detail"].let {
        if (it == null || it == PresentationJSON.Null) PresentationJSON.Str("") else it
    }
    val detail = when (val r = PresentationValidate.topicDetail(detailSource)) {
        is PresentationValidated.Ok -> r.value
        is PresentationValidated.Ng -> return ng(r.error)
    }
    return json(PresentationJSONEncode.encode(state.addTopic(title, detail)), status = 201)
}

/** 議題の部分更新（`PATCH /api/h/topics/:id`）。TS と同じ「キーが存在したら validate」。 */
internal fun PresentationApi.patchTopic(
    req: PresentationHTTPRequest,
    id: String,
): PresentationHTTPReply {
    val body = readJSON(req, PresentationHTTP.MAX_BODY) ?: return badJson()
    val patch = PresentationTopicPatch()
    // TS と同じ「キーが存在したら validate」。null の title は必須項目なので 422 になる
    body["title"]?.let { value ->
        when (val r = PresentationValidate.topicTitle(value)) {
            is PresentationValidated.Ok -> patch.title = r.value
            is PresentationValidated.Ng -> return ng(r.error)
        }
    }
    body["detail"]?.let { value ->
        when (val r = PresentationValidate.topicDetail(value)) {
            is PresentationValidated.Ok -> patch.detail = r.value
            is PresentationValidated.Ng -> return ng(r.error)
        }
    }
    return or404(state.patchTopic(id, patch))
}

/** 上映対象の設定（`POST /api/h/onair`）。`kind:null` で待機、`toc` は id を形だけ置いて射影する。 */
internal fun PresentationApi.postOnair(req: PresentationHTTPRequest): PresentationHTTPReply {
    val body = readJSON(req, PresentationHTTP.MAX_BODY) ?: return badJson()
    if (body["kind"] == PresentationJSON.Null) {
        state.setOnair(null) // 待機に戻す
        return json("{\"ok\":true}")
    }
    val kindStr = (body["kind"] as? PresentationJSON.Str)?.value
    val onairKind = kindStr?.let { PresentationOnairKind.fromRaw(it) }
        ?: return ng("kind は topic / question / toc / null")
    // 目次は 1 件を指さない。`id` は形だけ（onairView が toc 一覧に解決する）
    if (onairKind == PresentationOnairKind.TOC) {
        return or404(state.setOnair(PresentationOnairRef(PresentationOnairKind.TOC, "toc")))
    }
    val id = (body["id"] as? PresentationJSON.Str)?.value ?: return ng("id が要る")
    return or404(state.setOnair(PresentationOnairRef(onairKind, id)))
}

/** 質問を議題へ昇格（`POST /api/h/questions/:id/to-topic`）。失敗は 404 `{error}`。 */
internal fun PresentationApi.questionToTopic(id: String): PresentationHTTPReply =
    when (val r = state.questionToTopic(id)) {
        is PresentationValidated.Ok -> json(PresentationJSONEncode.encode(r.value), status = 201)
        is PresentationValidated.Ng -> json("{\"error\":${PresentationJSONEncode.string(r.error)}}", status = 404)
    }

/** 司会コントロール（`POST /api/h/control`）。paused / subtitles / clap / hide / clear のいずれか 1 つ。 */
internal fun PresentationApi.postControl(req: PresentationHTTPRequest): PresentationHTTPReply {
    val body = readJSON(req, PresentationHTTP.MAX_BODY) ?: return badJson()
    (body["paused"] as? PresentationJSON.Bool)?.let {
        return json(PresentationJSONEncode.encode(state.setPaused(it.value)))
    }
    (body["subtitles"] as? PresentationJSON.Bool)?.let {
        return json(PresentationJSONEncode.encode(state.setSubtitles(it.value)))
    }
    (body["clap"] as? PresentationJSON.Bool)?.let {
        // 押しっぱなしの更新 ping（1 秒ごと）は同じ値で飛んでくる。setClap は変化したときだけ配信
        state.touchClap()
        return json(PresentationJSONEncode.encode(state.setClap(it.value)))
    }
    (body["hide"] as? PresentationJSON.Str)?.let {
        state.hideItem(it.value)
        return json("{\"ok\":true}")
    }
    if (body["clear"] == PresentationJSON.Bool(true)) {
        state.clearScreen()
        return json("{\"ok\":true}")
    }
    return ng("paused / clap / hide / clear のいずれか")
}

/** 背景切り替え（`POST /api/h/theme`）。`{"theme":...}` を返す。 */
internal fun PresentationApi.postTheme(req: PresentationHTTPRequest): PresentationHTTPReply {
    val body = readJSON(req, PresentationHTTP.MAX_BODY) ?: return badJson()
    val theme = body["theme"]?.themeValue ?: return ng("theme は dark / light")
    return json("{\"theme\":${PresentationJSONEncode.encode(state.setTheme(theme))}}")
}

/** 待機中文面の更新（`POST /api/h/idle-note`）。`{"idleNote":...}` を返す。 */
internal fun PresentationApi.postIdleNote(req: PresentationHTTPRequest): PresentationHTTPReply {
    val body = readJSON(req, PresentationHTTP.MAX_BODY) ?: return badJson()
    val note = when (val r = PresentationValidate.idleNote(body["note"])) {
        is PresentationValidated.Ok -> r.value
        is PresentationValidated.Ng -> return ng(r.error)
    }
    return json("{\"idleNote\":${PresentationJSONEncode.string(state.setIdleNote(note))}}")
}

/** 唯一の保存。これで議事録を落とす（`JSON.stringify(…, null, 2)` と同じ 2 空格インデント + 添付ファイル名）。 */
internal fun PresentationApi.exportReply(): PresentationHTTPReply {
    val stamp = exportStamp(state.now())
    val pretty = PresentationJSONEncode.pretty(state.autosaveJSON())
    return PresentationHTTPReply(
        200,
        listOf(
            "content-type" to "application/json; charset=utf-8",
            "content-disposition" to "attachment; filename=\"lt-system-$stamp.json\"",
        ),
        PresentationReplyBody.Bytes(pretty.encodeToByteArray()),
    )
}

/** 相手を叩く経路なので body の `to` は信用しない。司会→上映 / 上映→司会の 2 本に固定。 */
private fun peerOf(role: PresentationRole): String =
    if (role == PresentationRole.HOST) "display" else "host"

/** 共有開始（`POST /api/h/share/start`）。二重押しは 409、リロード後の再接続だけ resume を認める。 */
internal fun PresentationApi.shareStart(req: PresentationHTTPRequest): PresentationHTTPReply {
    val body = readJSON(req, PresentationHTTP.MAX_BODY) ?: return badJson()
    val kindStr = (body["kind"] as? PresentationJSON.Str)?.value
    if (kindStr != "screen" && kindStr != "camera") return ng("kind は screen / camera")
    val current = state.session.share.state
    val busy = current == PresentationShareState.CONNECTING || current == PresentationShareState.LIVE
    // 二重押し（誤タップ）は今の共有を守って断る。司会タブをリロードした後の再接続だけ resume を認める
    if (busy && body["resume"] != PresentationJSON.Bool(true)) {
        return json(
            "{\"error\":\"共有中です。やめてからもう一度\",\"share\":${PresentationJSONEncode.encode(state.session.share)}}",
            status = 409,
        )
    }
    val share = state.setShare(
        PresentationSharePatch(
            state = PresentationShareState.CONNECTING,
            kind = PresentationShareKind.fromRaw(kindStr),
            label = PresentationValidate.label(body["label"]),
        ),
    )
    return json("{\"ok\":true,\"share\":${PresentationJSONEncode.encode(share)}}")
}

/** WebRTC signal の中継（司会⇄上映）。中身は見ず、存在するキーだけ透過する（TS の undefined 相当）。 */
internal fun PresentationApi.shareSignal(
    req: PresentationHTTPRequest,
    from: PresentationRole,
): PresentationHTTPReply {
    val body = readJSON(req, PresentationHTTP.SHARE_MAX_BODY) ?: return ng("signal が不正")
    val type = (body["type"] as? PresentationJSON.Str)?.value ?: ""
    if (type !in presentationShareSignalTypes || body["to"] != PresentationJSON.Str(peerOf(from))) {
        return ng("signal が不正")
    }
    state.touchShare() // 生きていれば証拠になる。状態は変えない（高頻度を ring に載せない）
    // 中身は見ない。sdp/candidate は**存在するキーだけ**透過する（TS の undefined は JSON.stringify で落ちる）
    val payload = LinkedHashMap<String, PresentationJSON>()
    payload["from"] = PresentationJSON.Str(from.rawValue)
    payload["type"] = PresentationJSON.Str(type)
    body["sdp"]?.let { payload["sdp"] = it }
    body["candidate"]?.let { payload["candidate"] = it }
    state.relay(PresentationEvent.SIGNAL, PresentationJSON.Obj(payload))
    return json("{\"ok\":true}")
}

/** 上映からの報告。**初フレームが出たときだけ live**（黒枠で嘘を作らない）。error も上映が出す。 */
internal fun PresentationApi.shareReport(req: PresentationHTTPRequest): PresentationHTTPReply {
    val body = readJSON(req, PresentationHTTP.MAX_BODY) ?: return badJson()
    val raw = (body["state"] as? PresentationJSON.Str)?.value
    if (raw != "live" && raw != "error") return ng("state は live / error")
    // 司会が既にやめた後の報告は捨てる（live 扱いにすると黒枠が残り続ける）
    if (state.session.share.state == PresentationShareState.OFF) {
        return json("{\"error\":\"共有は始まっていない\"}", status = 409)
    }
    val share = state.setShare(PresentationSharePatch(state = PresentationShareState.fromRaw(raw)))
    return json("{\"ok\":true,\"share\":${PresentationJSONEncode.encode(share)}}")
}
