package app.konpeto.konpetools.core.api

// HTTP プロトコルの純関数群・SSE フレーミング・配信範囲・IP 判定は `PresentationHTTP.kt` が持つ。
// ここでは路由と API ハンドラ（Swift `Sources/PresentationAPI.swift` の 1:1 ポート・R2 で POST 書き込み系を追加）。
// **不一致はすべて 404 同型**（403/401 は「セッションが存在する」を漏らす — kb-presentation §1）。
// 全ハンドラはサーバのシリアルスレッド（`HttpServerEngine` のサーバスレッド）だけで実行される。
// R2 実装: comments/questions/subtitle POST・topics CRUD・onair・control・theme・idle-note・
// to-topic・export・share/start|signal|stop|report・QR（SVG）。
// 400 行分割（スタイル規則）: ハンドラ本体は `PresentationAPIHandlers.kt`、
// 応答の定型・URL/QR・SSE 応答は `PresentationAPIResponses.kt`（同じ package・拡張として同居）。

/**
 * ページ/静的ファイルの提供者（**shell 側実装** — ファイルシステムを触る層はここに置かない）。
 * Web 資産が無い環境（素の kexe 起動など）は 501 を返す実装を入れる（Swift `missingBuild()` 相当）。
 */
interface PresentationStaticProvider {
    /** `/p/<t>` `/m/<t>` `/d` `/h` などが返す index.html 応答。 */
    fun indexPage(): PresentationHTTPReply

    /** `assets/...` の静的ファイル（[parts] は先頭に "assets" を含むパス分割）。`..` 脱出は実装側で弾く。 */
    fun asset(parts: List<String>): PresentationHTTPReply
}

/**
 * ルータ + 全 API ハンドラ（読み取り・書き込み・SSE・Cookie 昇格・レート制限・404 同型）。
 * [PresentationState] への書き込みはすべてここの経路（= サーバスレッドに直列化される）。
 * [ratePerMin] / [subtitleRatePerMin] は直近 60 秒窓の上限（TS/Swift と同じ env 既定。shell が env から渡す）。
 */
class PresentationApi(
    val state: PresentationState,
    val port: Int,
    private val statics: PresentationStaticProvider,
    // 拡張ハンドラ（`PresentationAPIHandlers.kt`）からも読むため internal（モジュール内のみ・対外 API は不変）
    internal val ratePerMin: Int = RATE_PER_MIN_DEFAULT,
    internal val subtitleRatePerMin: Int = SUBTITLE_RATE_PER_MIN_DEFAULT,
) {
    companion object {
        /** healthz body。Swift は "ok konpetools (swift)\n" — Kotlin は意図的に (kotlin) にする
         *（check-api の契約は "konpetools" を含むこと。実装の区別が欲しいので正直に書く）。 */
        const val HEALTHZ_BODY: String = "ok konpetools (kotlin)\n"

        /** robots.txt body（Swift byte 一致）。 */
        const val ROBOTS_BODY: String = "User-agent: *\nDisallow: /\n"

        /** 404 同型の**唯一の出所**（文言・ステータスはセッション存在漏洩防御と検査の byte 契約なので増やさない）。 */
        const val NOT_FOUND_BODY: String = "このページはありません\n"

        /** 投稿レート制限の既定（10 件/分・TS/Swift `RATE_LIMIT_PER_MIN` と同じ）。 */
        const val RATE_PER_MIN_DEFAULT: Int = 10

        /** 字幕は 1/4 秒おき。投稿と同じ 10/分では即詰みなので別バケット（キーに ":sub" を付ける）。 */
        const val SUBTITLE_RATE_PER_MIN_DEFAULT: Int = 240

        /** Cookie に昇格するのは display / host のみ。参加者とマイクは URL トークンのまま。 */
        private val COOKIE_NAME: Map<PresentationRole, String> = mapOf(
            PresentationRole.DISPLAY to "rt_d",
            PresentationRole.HOST to "rt_h",
        )
    }

    /** レート制限バケット（キー = クライアント IP（字幕は `+":sub"`）→ 直近 60 秒の受付時刻）。Swift `rateHits` と同じ。 */
    private val rateHits = HashMap<String, MutableList<Long>>()

    /**
     * リクエストをルーティングする（入口）。[PresentationHTTP.responseBytes] / [PresentationHTTP.sseHeadBytes]
     * が応答を byte 列化する。HEAD は「ヘッダだけ」同じルートを打つ（Swift と同じ）。
     *
     * 分岐が正の `switch seg { case [……] where …… }` でなく条件チェーンなのは**言語事実**（D-29）:
     * Kotlin の subject 付き `when(seg)` は完全一致の等値しか書けず、正の配列 pattern
     * （`case ["h","topics",_]` のようなワイルドカード束縛）や branch 毎の method 条件（`where`）を
     * 1 つの subject に載せられない。よって「seg パターン × method」の複合 guard は条件チェーンに
     * なる。subject 無し `when{}` は if-else-if と意味もコンパイルも等値なので、`if`（hostAPI 等）と
     * `when{}`（[pageOrAsset]）の混在は書き方の違いだけで挙動差は無い。なお正自身もこの toolchain
     * （Swift 6.4.4）で配列リテラル pattern の `_` 束縛が構文エラーになり、可変セグメントは
     * 先行 `if` guard で解決している（S/PresentationAPI.swift:115-118・doc/kb-swift64.md）。
     */
    fun route(req: PresentationHTTPRequest): PresentationHTTPReply {
        val method = if (req.method == "HEAD") "GET" else req.method
        val parts = req.path.split("/").filter { it.isNotEmpty() }
        val head = parts.firstOrNull()
        if (head == "healthz" && parts.size == 1 && method == "GET") return text(HEALTHZ_BODY)
        if (head == "robots.txt" && parts.size == 1 && method == "GET") return text(ROBOTS_BODY)
        if (head == "api" && parts.size >= 2) return apiRoute(req, method, parts)
        if (head == "assets" && method == "GET") return statics.asset(parts)
        return pageOrAsset(req, method, parts)
    }

    /** SSE broadcast 用の 1 関門（配信範囲内のときだけフレーム byte を返す・外は null）。 */
    fun broadcastBytesFor(role: PresentationRole, frame: PresentationFrame): ByteArray? =
        if (PresentationHTTP.delivers(role, frame)) PresentationHTTP.frameBytes(frame) else null

    /** 起動 banner / メニュー表示向けの 4 ロール URL（base はセッションの正。req が無い文脈でも作れる）。 */
    fun urlsForServe(): PresentationURLs = urlsOfBase(state.session.baseUrl)

    // MARK: - 3 画面（ページ）

    /** /p/<t> /m/<t> /d/<t> /h/<t> /d /h。それ以外は 404 同型（トップに導線を作らない）。 */
    private fun pageOrAsset(req: PresentationHTTPRequest, method: String, parts: List<String>): PresentationHTTPReply {
        if (method != "GET") return notFound()
        val head = parts.firstOrNull() ?: return notFound()
        return when {
            head == "p" && parts.size == 2 ->
                require(req, listOf(PresentationRole.PARTICIPANT), false, parts[1]) { statics.indexPage() }
            head == "m" && parts.size == 2 ->
                require(req, listOf(PresentationRole.MIC), false, parts[1]) { statics.indexPage() }
            head == "d" && parts.size == 2 ->
                // 開いた瞬間に Cookie へ昇格して URL からトークンを消す（画面共有・スクショ事故防止）
                require(req, listOf(PresentationRole.DISPLAY), false, parts[1]) { promote("rt_d", parts[1], "/d") }
            head == "h" && parts.size == 2 ->
                require(req, listOf(PresentationRole.HOST), false, parts[1]) { promote("rt_h", parts[1], "/h") }
            head == "d" && parts.size == 1 ->
                require(req, listOf(PresentationRole.DISPLAY), false, null) { statics.indexPage() }
            head == "h" && parts.size == 1 ->
                require(req, listOf(PresentationRole.HOST), false, null) { statics.indexPage() }
            else -> notFound()
        }
    }

    // MARK: - API

    private fun apiRoute(req: PresentationHTTPRequest, method: String, parts: List<String>): PresentationHTTPReply {
        val seg = parts.drop(1) // parts[0] == "api"
        return when (seg.firstOrNull()) {
            "p" -> participantAPI(req, method, seg)
            "m" -> micAPI(req, method, seg)
            "d" -> displayAPI(req, method, seg)
            "h" -> hostAPI(req, method, seg)
            else -> notFound()
        }
    }

    /** /api/p/:token/(comments|questions|onair)。 */
    private fun participantAPI(req: PresentationHTTPRequest, method: String, seg: List<String>): PresentationHTTPReply {
        if (seg.size != 3) return notFound()
        val token = seg[1]
        return require(req, listOf(PresentationRole.PARTICIPANT), false, token) {
            when {
                method == "POST" && seg[2] == "comments" -> postItem(PresentationItemKind.COMMENT, req)
                method == "POST" && seg[2] == "questions" -> postItem(PresentationItemKind.QUESTION, req)
                method == "GET" && seg[2] == "onair" -> json(PresentationJSONEncode.encode(state.padState()))
                else -> notFound()
            }
        }
    }

    /**
     * マイク字幕 POST の路由（`/api/m/subtitle`）。他メソッド・他セグメントは 404 同型。
     * 認可はトークン無しのヘッダ/Cookie のみ（URL にマイクトークンを載せない画面もある）。
     */
    private fun micAPI(req: PresentationHTTPRequest, method: String, seg: List<String>): PresentationHTTPReply {
        if (method != "POST" || seg != listOf("m", "subtitle")) return notFound()
        return require(req, listOf(PresentationRole.MIC), false, null) { postSubtitle(req) }
    }

    /** 上映の路由（state・SSE・QR・share signal/report）。`?t=` を認める口は SSE/QR の 2 個だけ。 */
    private fun displayAPI(req: PresentationHTTPRequest, method: String, seg: List<String>): PresentationHTTPReply {
        if (seg == listOf("d", "state") && method == "GET") {
            return require(req, listOf(PresentationRole.DISPLAY), false, null) {
                json(PresentationJSONEncode.encode(state.displayState()))
            }
        }
        if (seg == listOf("d", "events") && method == "GET") {
            // EventSource はヘッダを付けられないので配信エンドポイントだけ `?t=` を認める
            return require(req, listOf(PresentationRole.DISPLAY), true, null) { role -> sseReply(req, role) }
        }
        if (seg == listOf("d", "qr.svg") && method == "GET") {
            // `<img>` はヘッダを付けられないので `?t=` を認める
            return require(req, listOf(PresentationRole.DISPLAY), true, null) { qrReply(req) }
        }
        if (seg == listOf("d", "share", "signal") && method == "POST") {
            return require(req, listOf(PresentationRole.DISPLAY), false, null) { shareSignal(req, PresentationRole.DISPLAY) }
        }
        if (seg == listOf("d", "share", "report") && method == "POST") {
            return require(req, listOf(PresentationRole.DISPLAY), false, null) { shareReport(req) }
        }
        return notFound()
    }

    /** 司会の路由（state・SSE・urls・QR・topics CRUD・onair・control・theme・idle-note・export・share）。 */
    private fun hostAPI(req: PresentationHTTPRequest, method: String, seg: List<String>): PresentationHTTPReply {
        // 可変セグメント（トピック / 質問 ID を含むルート）は先行 guard で解決する（Swift と同じ形）
        if (seg.size == 3 && seg[1] == "topics" && method == "PATCH") {
            return require(req, listOf(PresentationRole.HOST), false, null) { patchTopic(req, seg[2]) }
        }
        if (seg.size == 3 && seg[1] == "topics" && method == "DELETE") {
            return require(req, listOf(PresentationRole.HOST), false, null) { or404(state.deleteTopic(seg[2])) }
        }
        if (seg.size == 4 && seg[1] == "questions" && seg[3] == "to-topic" && method == "POST") {
            return require(req, listOf(PresentationRole.HOST), false, null) { questionToTopic(seg[2]) }
        }
        if (seg == listOf("h", "state") && method == "GET") {
            return require(req, listOf(PresentationRole.HOST), false, null) {
                json(PresentationJSONEncode.encode(state.hostState()))
            }
        }
        if (seg == listOf("h", "events") && method == "GET") {
            return require(req, listOf(PresentationRole.HOST), true, null) { role -> sseReply(req, role) }
        }
        if (seg == listOf("h", "urls") && method == "GET") {
            return require(req, listOf(PresentationRole.HOST), false, null) { json(PresentationJSONEncode.encode(urlsOf(req))) }
        }
        if (seg == listOf("h", "qr.svg") && method == "GET") {
            // 司会用 QR: /api/d/qr.svg を引くと司会が上映トークンを持つことになり認可の分離が崩れる
            return require(req, listOf(PresentationRole.HOST), true, null) { qrReply(req) }
        }
        if (seg == listOf("h", "topics") && method == "POST") {
            return require(req, listOf(PresentationRole.HOST), false, null) { postTopic(req) }
        }
        if (seg == listOf("h", "onair") && method == "POST") {
            return require(req, listOf(PresentationRole.HOST), false, null) { postOnair(req) }
        }
        if (seg == listOf("h", "control") && method == "POST") {
            return require(req, listOf(PresentationRole.HOST), false, null) { postControl(req) }
        }
        if (seg == listOf("h", "theme") && method == "POST") {
            return require(req, listOf(PresentationRole.HOST), false, null) { postTheme(req) }
        }
        if (seg == listOf("h", "idle-note") && method == "POST") {
            return require(req, listOf(PresentationRole.HOST), false, null) { postIdleNote(req) }
        }
        if (seg == listOf("h", "export") && method == "GET") {
            return require(req, listOf(PresentationRole.HOST), false, null) { exportReply() }
        }
        if (seg == listOf("h", "share", "start") && method == "POST") {
            return require(req, listOf(PresentationRole.HOST), false, null) { shareStart(req) }
        }
        if (seg == listOf("h", "share", "signal") && method == "POST") {
            return require(req, listOf(PresentationRole.HOST), false, null) { shareSignal(req, PresentationRole.HOST) }
        }
        if (seg == listOf("h", "share", "stop") && method == "POST") {
            // やめては冪等（司会タブが落ちた後の整理でも 200）。off を止められるのは司会だけ
            return require(req, listOf(PresentationRole.HOST), false, null) {
                json("{\"ok\":true,\"share\":${PresentationJSONEncode.encode(state.stopShare())}}")
            }
        }
        return notFound()
    }

    // MARK: - 認可（不一致は全部 404 同型）

    /** TS `roleFromRequest` の 1:1: Cookie → x-rt-token / (?t=) → path のトークン。 */
    private fun roleFrom(
        req: PresentationHTTPRequest,
        roles: List<PresentationRole>,
        allowQuery: Boolean,
        pathToken: String?,
    ): PresentationRole? {
        for (role in roles) {
            if (role == PresentationRole.PARTICIPANT || role == PresentationRole.MIC) continue
            val name = COOKIE_NAME[role] ?: continue
            val value = PresentationHTTP.cookieValue(req, name) ?: continue
            if (roleOf(value) == role) return role // 昇格済み Cookie を優先
        }
        val direct = req.header("x-rt-token") ?: if (allowQuery) req.queryValue("t") else null
        roleOf(direct)?.let { if (it in roles) return it }
        roleOf(pathToken)?.let { if (it in roles) return it }
        return null
    }

    /** トークン → ロール。4 ロール全部と突き合わせ、形（22 字 base64url）で先に落とす。 */
    private fun roleOf(token: String?): PresentationRole? {
        if (!PresentationRandom.isTokenShape(token) || token == null) return null
        val t = state.session.tokens
        if (PresentationHTTP.constantTimeEquals(token, t.p)) return PresentationRole.PARTICIPANT
        if (PresentationHTTP.constantTimeEquals(token, t.d)) return PresentationRole.DISPLAY
        if (PresentationHTTP.constantTimeEquals(token, t.h)) return PresentationRole.HOST
        if (PresentationHTTP.constantTimeEquals(token, t.m)) return PresentationRole.MIC
        return null
    }

    /** 認可のゲート。[on] は認可済みロールを受けるハンドラ。 */
    private inline fun require(
        req: PresentationHTTPRequest,
        roles: List<PresentationRole>,
        allowQuery: Boolean,
        token: String?,
        on: (PresentationRole) -> PresentationHTTPReply,
    ): PresentationHTTPReply {
        val role = roleFrom(req, roles, allowQuery, token) ?: return notFound()
        return on(role)
    }

    // MARK: - レート制限（投稿・字幕のみ。TS/Swift と同じ「直近 60 秒」）

    /** 戻り true で 429。字幕はキーに `":sub"` を足した別バケット。**サーバスレッド専用**（Swift rateLimited の 1:1）。拡張ハンドラ（`PresentationAPIHandlers.kt`）からも呼ぶため internal。 */
    internal fun rateLimited(ip: String, cap: Int): Boolean {
        val nowMs = state.now()
        val recent = (rateHits[ip] ?: mutableListOf()).filter { nowMs - it < 60_000 }.toMutableList()
        if (recent.size >= cap) {
            rateHits[ip] = recent
            return true
        }
        recent.add(nowMs)
        rateHits[ip] = recent
        if (rateHits.size > 2000) {
            val stale = rateHits.filterValues { times -> times.all { nowMs - it >= 60_000 } }.keys.toList()
            for (key in stale) rateHits.remove(key)
        }
        return false
    }

    // MARK: - ハンドラ（分割済み）

    // 参加者・マイク・司会書き込み・画面共有のハンドラ本体は `PresentationAPIHandlers.kt`、
    // 応答の定型（json/text/notFound/ng/or404/readJSON/promote）と URL・QR・SSE 応答・
    // export スタンプは `PresentationAPIResponses.kt` へ移した（同じ package の拡張なので
    // ここからの呼び出し構文は無変更で読める）。
}

// ハンドラは `PresentationAPIHandlers.kt`・応答の定型/URL/QR/SSE 応答/export スタンプ（exportStamp）は
// `PresentationAPIResponses.kt`（同じ package）。呼び出し構文は分割前で同じ。
