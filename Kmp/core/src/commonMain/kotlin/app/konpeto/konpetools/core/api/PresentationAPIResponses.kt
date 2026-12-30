package app.konpeto.konpetools.core.api

// 応答の定型・URL/QR・SSE 応答生成（PresentationAPI.kt から責務分割）。
// 「ステータスと文言を決める」「URL を組む」「SSE 応答を閉じる」責務は
// ルーティング本体と分けるべきなので、[PresentationApi] の拡張としてここで持つ。
// 同じ文言・同じステータスの重複定義を防ぐのもここ 1 箇所（P11-9 と同じ形の事故防止）。

/**
 * QR に載る base。`--resume` でも「その回の base」が入っている。空のときだけリクエストの origin に落ちる。
 */
internal fun PresentationApi.baseUrlOf(req: PresentationHTTPRequest): String {
    if (state.session.baseUrl.isNotEmpty()) return state.session.baseUrl
    val host = req.header("host")
    if (!host.isNullOrEmpty()) return "http://$host"
    return "http://localhost:$port"
}

/** リクエストから 4 ロール URL 組（base は [baseUrlOf] の解決順）。 */
internal fun PresentationApi.urlsOf(req: PresentationHTTPRequest): PresentationURLs = urlsOfBase(baseUrlOf(req))

/** base 文字列から 4 ロール URL 組（req が無い文脈〔起動 banner〕からも作れる）。 */
internal fun PresentationApi.urlsOfBase(base: String): PresentationURLs {
    val t = state.session.tokens
    return PresentationURLs(
        base = base,
        local = "http://127.0.0.1:$port",
        participant = "$base/p/${t.p}",
        display = "$base/d/${t.d}",
        host = "$base/h/${t.h}",
        mic = "$base/m/${t.m}",
    )
}

/** QR はサーバが SVG で生成する（フロントに QR ライブラリを入れない — band 制限）。 */
internal fun PresentationApi.qrReply(req: PresentationHTTPRequest): PresentationHTTPReply {
    val svg = presentationQRSvg(urlsOf(req).participant)
        ?: return json("{\"error\":\"QR を生成できない\"}", status = 501)
    return PresentationHTTPReply(
        200,
        listOf("content-type" to "image/svg+xml", "cache-control" to "no-store"),
        PresentationReplyBody.Bytes(svg.encodeToByteArray()),
    )
}

/** SSE 応答（圧縮しない・content-length 無し）。初期フレームは since 再生か snapshot。 */
internal fun PresentationApi.sseReply(
    req: PresentationHTTPRequest,
    role: PresentationRole,
): PresentationHTTPReply {
    // `last-event-id` ヘッダ（EventSource 自動）または `?since=`（curl 検査用）。小数/非数は snapshot 行き
    val raw = req.header("last-event-id") ?: req.queryValue("since")
    val since = raw?.toLongOrNull()
    val replay = since?.let { state.framesSince(it) }
    val initial: ByteArray = if (replay != null) {
        var out = ByteArray(0)
        for (frame in replay) {
            if (PresentationHTTP.delivers(role, frame)) out += PresentationHTTP.frameBytes(frame)
        }
        out
    } else {
        // 初フレームは常に snapshot。過去コメントを再流ししない（F5 直後の弾幕嵐を防ぐ）
        val snapshot = PresentationFrame(
            seq = state.session.seq,
            event = PresentationEvent.SNAPSHOT,
            data = if (role == PresentationRole.HOST) {
                PresentationFrameData.HostState(state.hostState())
            } else {
                PresentationFrameData.DisplayState(state.displayState())
            },
        )
        PresentationHTTP.frameBytes(snapshot)
    }
    return PresentationHTTPReply(
        200,
        listOf(
            "content-type" to "text/event-stream; charset=utf-8",
            "cache-control" to "no-cache, no-transform",
            "x-accel-buffering" to "no",
        ),
        PresentationReplyBody.Sse(role, initial),
    )
}

/** `application/json` 完結応答（byte 化してそのまま出す）。 */
internal fun PresentationApi.json(
    body: String,
    status: Int = 200,
) = PresentationHTTPReply(
    status, listOf("content-type" to "application/json"),
    PresentationReplyBody.Bytes(body.encodeToByteArray()),
)

/** `text/plain; charset=UTF-8` の 200 応答。 */
internal fun PresentationApi.text(body: String) = PresentationHTTPReply(
    200, listOf("content-type" to "text/plain; charset=UTF-8"),
    PresentationReplyBody.Bytes(body.encodeToByteArray()),
)

/** 404 同型（[PresentationApi.NOT_FOUND_BODY] の唯一の貼り付け所・セッション存在漏洩防御）。 */
internal fun PresentationApi.notFound() = PresentationHTTPReply(
    404, listOf("content-type" to "text/plain; charset=UTF-8"),
    PresentationReplyBody.Bytes(PresentationApi.NOT_FOUND_BODY.encodeToByteArray()),
)

/** 本文が JSON でなかった（parse 前の content-length 超過も含む）の 422。 */
internal fun PresentationApi.badJson() = ng("JSON で送って")

/** 検証失敗の 422（`{"error":...}`）。 */
internal fun PresentationApi.ng(message: String) =
    json("{\"error\":${PresentationJSONEncode.string(message)}}", status = 422)

/** 成功時 `{"ok":true}`、失敗時 404 `{error}`（or404 の then 無し）。 */
internal fun PresentationApi.or404(result: PresentationValidated<Boolean>) = when (result) {
    is PresentationValidated.Ok -> json("{\"ok\":true}")
    is PresentationValidated.Ng -> json("{\"error\":${PresentationJSONEncode.string(result.error)}}", status = 404)
}

/**
 * JSON ボディを読み、object でなければ null（TS readJson）。上限超過も null。
 * クラスの状態を一切読まない純関数なので top-level（スタイル規則: クラスに属さない関数は外へ）。
 */
internal fun readJSON(
    req: PresentationHTTPRequest,
    max: Int,
): Map<String, PresentationJSON>? {
    if ((req.header("content-length")?.toLongOrNull() ?: 0L) > max) return null
    val text = runCatching { req.body.decodeToString(throwOnInvalidSequence = true) }.fold(
        onSuccess = { it },
        // 従来は IllegalArgumentException だけ catch して null（他の例外は再スローで挙動不変）
        onFailure = { e ->
            if (e !is IllegalArgumentException) throw e
            return null
        },
    )
    return (parsePresentationJSON(text) as? PresentationJSON.Obj)?.fields
}

/// `/d/<t>` → Cookie 昇格 + /d へ 302。http で運用するので Secure は付けない（Swift と同じ判断）。
internal fun PresentationApi.promote(
    cookie: String,
    token: String,
    location: String,
) = PresentationHTTPReply(
    302,
    listOf(
        "location" to location,
        "set-cookie" to "$cookie=$token; Path=/; HttpOnly; SameSite=Lax",
    ),
    PresentationReplyBody.Bytes(ByteArray(0)),
)

/**
 * export ファイル名のスタンプ（ISO 日付の `:` を抜きミリ秒を落したもの・UTC。
 * Swift DateFormatter `yyyy-MM-dd'T'HH-mm-ss'Z'` / TS と同じ形）。内部テストから検証する。
 *
 * **自前暦計算は基盤強制**（D-27・kb-kotlin-native §11）: 本ファイル群は commonMain に居て
 * Foundation（DateFormatter/NSTimeZone）は macosArm64 source set 専用、kotlinx-datetime は
 * 外部依存禁止（D-1）で入れない。正が **UTC 形式でスタンプする**おかげでタイムゾーン依存が
 * 消え、pure 整数演算（Hinnant の civil_from_days）で byte 契約が閉じる — commonTest で
 * 決定的に検証できるこの形を据え置く。
 */
internal fun exportStamp(epochMillis: Long): String {
    val secs = floorDiv(epochMillis, 1000L)
    val days = floorDiv(secs, 86_400L)
    val sod = secs - days * 86_400 // 0..86399（days は floor 除算なので非負）
    // Howard Hinnant の civil_from_days（days→y/m/d・UTC）
    val z = days + 719_468
    val era = floorDiv(z, 146_097)
    val doe = z - era * 146_097 // 0..146096
    val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
    val y = yoe + era * 400
    val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
    val mp = (5 * doy + 2) / 153
    val m = if (mp < 10) mp + 3 else mp - 9
    val year = if (m <= 2) y + 1 else y
    val d = doy - (153 * mp + 2) / 5 + 1
    val hh = sod / 3600
    val mm = (sod % 3600) / 60
    fun pad(v: Long, w: Int) = v.toString().padStart(w, '0')
    return "${pad(year, 4)}-${pad(m, 2)}-${pad(d, 2)}T${pad(hh, 2)}-${pad(mm, 2)}-${pad(sod % 60, 2)}Z"
}

/** 非負除算の床除算（common stdlib の Long 版 floorDiv を使わず自前で持つ: 1970 前 epoch でも安全）。 */
private fun floorDiv(
    a: Long,
    b: Long,
): Long {
    var q = a / b
    if ((a % b != 0L) && ((a < 0) != (b < 0))) q -= 1
    return q
}
