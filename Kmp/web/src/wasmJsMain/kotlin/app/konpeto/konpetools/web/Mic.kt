/**
 * マイク画面（M26・P2-5。React 版 `Mic.tsx` の移植・`doc/plan-subtitles.md`・DOM 契約 §3）。
 *
 * 認識は Web Speech API（橋 `SpeechGlue`）。Chrome 139+ の on-device 拡張
 * （`available → install → start`・`processLocally`）は橋に無いので **plate 経由のローカル拡張**で
 * 同等を再現（`dialog.showModal` と同じ「既存 unsafeCast 系で足りる」判断・plan P2-4 の見立て）。
 * 対応パックが無い・Safari などではクラウド認識に**明示的に降格**し、画面に 1 行出す（黙って送らない）。
 * サーバは字幕を保存しない — POST → relay → 上映の往復だけ。
 *
 * 認識は必ず**タップ起点**（iOS 要件・Chrome の許可窓）。React の `stoppedRef`/`restartTimer` は
 * `stopped` フラグ + `afterMillis` の id 保持で持つ（教訓 B-10「後始末の口を返す」）。
 */
package app.konpeto.konpetools.web

import app.konpeto.konpetools.contract.Limits
import app.konpetolin.async.launch
import app.konpetolin.dom.appendButton
import app.konpetolin.dom.appendDiv
import app.konpetolin.dom.appendHeading
import app.konpetolin.dom.appendParagraph
import app.konpetolin.dom.clearChildren
import app.konpetolin.js.JsPromise
import app.konpetolin.js.SpeechGlobals
import app.konpetolin.js.SpeechHandle
import app.konpetolin.js.afterMillis
import app.konpetolin.js.awaitOrThrow
import app.konpetolin.js.cancelAfter
import app.konpetolin.js.createSpeech
import app.konpetolin.js.jsJsonParse
import app.konpetolin.js.jsJsonStringify
import app.konpetolin.js.nowMillis
import app.konpetolin.js.onError
import app.konpetolin.js.onEnd
import app.konpetolin.js.onResult
import app.konpetolin.js.speechAvailable
import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event

/** interim（書きかけ）の POST 間隔。これより短い更新は上映が処理しきれない。 */
private const val INTERIM_MIN_MS = 250

// --- on-device 拡張と plate（橋に無い分だけ言い直す・B-6 の JSON.parse 皿） -----------------------

/** 認識機の `processLocally`（Chrome 139+・Safari に無い）。 */
private external interface ProcessLocallyPlate : JsAny {
    var processLocally: Boolean
}

/** 認識機の `maxAlternatives`（橋の SpeechHandle 宣言に無い分）。 */
private external interface MaxAltPlate : JsAny {
    var maxAlternatives: Int
}

/** 静的クラスの on-device 探測口（`available()/install()` は Promise を返す）。 */
private external interface SRStaticPlate : JsAny {
    fun available(options: JsAny?): JsPromise?

    fun install(options: JsAny?): JsPromise?
}

/** `window.SpeechRecognition ?? window.webkitSpeechRecognition`（クラス実体・new は橋がやる）。 */
private fun speechClass(): JsAny? {
    val globals = runCatching { window.unsafeCast<SpeechGlobals>() }.getOrNull() ?: return null
    return runCatching { globals.SpeechRecognition }.getOrNull()
        ?: runCatching { globals.webkitSpeechRecognition }.getOrNull()
}

/** 拡張メソッドの応答を文字列で待つ（JS 文字列は unsafeCast<String> できない実測制約 → stringify 経由）。 */
private suspend fun awaitScalar(promise: JsPromise?): String? {
    if (promise == null) return null
    val v = runCatching { promise.awaitOrThrow() }.getOrNull() ?: return null
    return runCatching { jsJsonStringify(v) }.getOrNull()?.let { jsonStringScalar(it) }
}

/** 認識オプションの皿（ja-JP・ローカル処理。`quality` は dictation 寄り設定）。 */
private fun deviceOpts(
    quality: Boolean,
): JsAny? = jsJsonParse(
    if (quality) {
        """{"langs":["ja-JP"],"processLocally":true,"quality":"dictation"}"""
    } else {
        """{"langs":["ja-JP"],"processLocally":true}"""
    },
)

/** 字幕 1 行の切り出し（コードポイント上限・React の `[...s.trim()].slice(0, SUB_MAX)` と同じ）。 */
private fun clipSubtitle(s: String): String {
    val trimmed = s.trim()
    val out = StringBuilder()
    var count = 0
    var i = 0
    while (i < trimmed.length && count < Limits.SUBTITLE) {
        val c = trimmed[i]
        if (c.isHighSurrogate() && i + 1 < trimmed.length && trimmed[i + 1].isLowSurrogate()) {
            out.append(c).append(trimmed[i + 1])
            i += 2
        } else {
            out.append(c)
            i += 1
        }
        count++
    }
    return out.toString()
}

/** 字幕 POST body（文字列組み立て・plate 化け回避の実測方針・kb §16）。 */
private fun subtitleBody(
    text: String,
    final: Boolean,
): String = """{"text":"${jsonEscape(text)}","final":$final}"""

/**
 * マイク画面を `root` に描画する。返り値は後始末の口（認識を abort して結線を外す）。
 *
 * @param root `#root`
 * @param token URL パスから取ったマイクトークン（`/m/<t>`）
 */
fun mountMic(
    root: HTMLElement,
    token: String,
): () -> Unit {
    root.clearChildren()

    // 参加者（マイク）のテーマも端末追随（Pad と同じ理由・plan-theme・P10-④）
    watchSystemTheme()
    // --- 状態（React useState/useRef 対応） ---------------------------------------------------------
    var running = false
    var engine = "none" // none / local / cloud
    var status = ""
    val lines = mutableListOf<String>()
    var interim = ""
    var rec: SpeechHandle? = null
    var stopped = true // ユーザーが止めたフラグ（onend の自動再起動を止める唯一の鍵）
    var restartTimer = 0 // afterMillis の id（stop / 再開始で取り消す）
    var lastInterimAt = 0.0
    var openBuf = "" // 同一 result イベント内の interim をマージして 1 発にする皿（React の open と同じ意図）
    var openQueued = false
    var alive = true

    // newRec の error 分岐から startMic を呼ぶ（相互再帰は局所 fun では前参照不可 → var 経由）
    var restartMic: suspend (String) -> Unit = {}

    // --- 部品（構造 1 回・render で同期） ------------------------------------------------------------
    val page = root.appendDiv("mic-page")
    page.appendHeading().textContent = "字幕マイク"
    // ★文間は JSX の改行→半角スペース 1 個を再現（React DOM 出力と一字一句合わせる）
    page.appendParagraph("mic-note").textContent =
        "押すと音声認識が始まり、上映画面の下に字幕が出ます。音声の行き先は下の表示どおり。 " +
            "画面オン・このタブ最前面のまま置いてください（閉じると止まります）"
    // 大ボタンの正書は konpetolin `button-primary wide`（C-2・契約 §3）。`mic-toggle`/`.on` は微調整皿として残す
    val toggle = page.appendButton("▶ 字幕をはじめる", "button-primary wide mic-toggle")
    val preview = page.appendDiv("mic-preview")
    preview.setAttribute("aria-live", "polite")
    // engine/status は toggle と preview の**兄弟**として条件付きで出る（契約 §3 の並び）。
    // reconciler が無いので「前回差したもの」を保持し、render ごとに外して差し直す。
    var engineEl: HTMLElement? = null
    var statusEl: HTMLElement? = null

    fun render() {
        setClass(toggle, "on", running)
        toggle.textContent = if (running) "■ 字幕をとめる" else "▶ 字幕をはじめる"

        // engine 表示（local は稼働と無関係に出し続ける・cloud は稼働中だけ）。
        // preview の直前に insertBefore すると toggle → engine → status → preview の順になる。
        engineEl?.let { page.removeChild(it) }
        statusEl?.let { page.removeChild(it) }
        engineEl = null
        statusEl = null
        val eng = when {
            engine == "local" -> "local" to "🔒 オンデバイス認識（音声はこの端末の外へ出ません）"
            engine == "cloud" && running -> "cloud" to "☁ クラウド認識（音声はベンダーのサービスで認識されます）"
            else -> null
        }
        eng?.let { (cls, text) ->
            val p = document.createElement("p").unsafeCast<HTMLElement>()
            p.className = "mic-engine $cls"
            p.textContent = text
            page.insertBefore(p, preview)
            engineEl = p
        }
        if (status.isNotEmpty()) {
            val p = document.createElement("p").unsafeCast<HTMLElement>()
            p.className = "mic-status"
            p.textContent = status
            page.insertBefore(p, preview)
            statusEl = p
        }

        preview.clearChildren()
        if (interim.isNotEmpty()) preview.appendParagraph("mic-interim").textContent = interim
        // 直近 1 行が mic-latest、それより前は mic-old（新しい順）
        lines.asReversed().forEachIndexed { i, l ->
            preview.appendParagraph(if (i == 0) "mic-latest" else "mic-old").textContent = l
        }
        if (interim.isEmpty() && lines.isEmpty() && !running) {
            preview.appendParagraph("mic-old").textContent = "まだ何も認識していません"
        }
    }

    // --- 送信（速報。失敗しても字幕は捨てて進む — 次の interim が再送を兼ねる） ------------------------
    fun postSubtitle(
        text: String,
        final: Boolean,
    ) {
        launch { post("/api/m/subtitle", subtitleBody(text, final), token) }
    }

    fun sendFinal(text: String) {
        val t = clipSubtitle(text)
        if (t.isEmpty()) return
        if (lines.size >= 30) lines.removeAt(0) // React の slice(-29)+1 と同じ（直近 30 本）
        lines += t
        interim = ""
        render()
        postSubtitle(t, true)
    }

    fun sendInterim(text: String) {
        val t = clipSubtitle(text)
        interim = t
        val now = nowMillis()
        if (t.isEmpty() || now - lastInterimAt < INTERIM_MIN_MS) {
            render()
            return
        }
        lastInterimAt = now
        render()
        postSubtitle(t, false)
    }

    fun sendClear(keepalive: Boolean) {
        if (keepalive) postKeepalive("/api/m/subtitle", subtitleBody("", true), token) else postSubtitle("", true)
    }

    // 同一 result イベントに interim が複数あっても 1 発にマージして送る（React の open と同じ）。
    // 橋は結果を 1 発ずつ呼ぶので、マクロタスク境界でまとめる。
    fun flushOpen() {
        openQueued = false
        val merged = openBuf
        openBuf = ""
        if (merged.isNotEmpty()) sendInterim(merged)
    }

    // --- 認識機の組み立てと生死 -------------------------------------------------------------------
    fun cancelRestart() {
        if (restartTimer != 0) {
            cancelAfter(restartTimer)
            restartTimer = 0
        }
    }

    fun stop() {
        stopped = true
        cancelRestart()
        val r = rec
        rec = null
        runCatching { r?.stop() } // 既に終わった rec の stop は throw。状態だけ直す
        running = false
        interim = ""
        render()
        sendClear(false)
    }

    fun newRec(local: Boolean): SpeechHandle? {
        val r = createSpeech(lang = "ja-JP", continuous = true, interim = true) ?: return null
        runCatching { r.unsafeCast<MaxAltPlate>().maxAlternatives = 1 }
        if (local) runCatching { r.unsafeCast<ProcessLocallyPlate>().processLocally = true }
        r.onResult { text, isFinal ->
            if (isFinal) sendFinal(text) else {
                openBuf += text
                if (!openQueued) {
                    openQueued = true
                    afterMillis(0) { if (alive) flushOpen() }
                }
            }
        }
        // continuous でも無音・約 1 分周期で勝手に終わる（Chrome/Safari 共通の癖）。
        // ユーザーが止めたときだけ再起動しない（stop の cancelRestart で旧タイマーも消す）
        r.onEnd {
            if (stopped) return@onEnd
            cancelRestart()
            restartTimer = afterMillis(300) {
                restartTimer = 0
                if (stopped || !alive) return@afterMillis
                val ok = runCatching { r.start() }.isSuccess // start 連打は InvalidStateError
                if (!ok) stop() // それでも死んだら潔く止める
            }
        }
        r.onError { code ->
            when (code) {
                "not-allowed", "service-not-allowed" -> {
                    status = "マイクが許可されませんでした（ブラウザの設定で許可して再タップ）"
                    stop()
                }
                "audio-capture" -> {
                    status = "マイクが見つかりません"
                    stop()
                }
                // on-device を要求したがパック無し/降格不可 → クラウドに明示降格して組み直す（1 回だけ）
                "language-not-supported" ->
                    if (runCatching { r.unsafeCast<ProcessLocallyPlate>().processLocally }.getOrDefault(false)) {
                        status = "on-device 認識が使えないのでクラウド認識に降格します（音声はベンダーのサービスへ送信）"
                        render()
                        rec = null
                        launch { restartMic("cloud") }
                    }
                // "no-speech" / network / aborted は一時的。onend 任せ
            }
        }
        return r
    }

    /** 認識を始める（`auto` は on-device 試行→だめならクラウド。モード変更の再開始もここ）。 */
    suspend fun startMic(mode: String) {
        if (!speechAvailable()) {
            engine = "none"
            status = "このブラウザには音声認識がありません（Chrome / Safari で開いてください）"
            render()
            return
        }
        stopped = false
        running = true
        lines.clear()
        interim = ""
        render()

        // on-device 拡張（Chrome 139+）。available → install → start が必須手順（パック未導入で
        // processLocally のまま start すると language-not-supported で落ちる — React 実測）
        var local = false
        if (mode == "auto") {
            val cls = speechClass()?.let { runCatching { it.unsafeCast<SRStaticPlate>() }.getOrNull() }
            if (cls != null) {
                // on-device 拡張の探測一式。例外は従来の catch (Throwable) と同様に拾って
                // local=false（クラウド降格）で続ける — 認識自体は諦めない
                local = runCatching {
                    status = "認識モデルを確認しています…"
                    render()
                    val opts = deviceOpts(quality = true)
                    val avail = awaitScalar(runCatching { cls.available(opts) }.getOrNull())
                    if (avail == "downloadable" || avail == "downloading") {
                        status = "日本語の認識モデルをダウンロードしています（初回のみ・数分かかることがあります）…"
                        render()
                        awaitScalar(runCatching { cls.install(deviceOpts(quality = false)) }.getOrNull())
                    }
                    awaitScalar(runCatching { cls.available(opts) }.getOrNull()) == "available"
                }.getOrDefault(false)
            }
        }
        val r = newRec(local)
        if (r == null) {
            running = false
            stopped = true
            status = "認識を始められませんでした。もう一度タップしてください"
            render()
            return
        }
        rec = r
        engine = if (local) "local" else "cloud"
        status = if (local) "オンデバイス認識（音声はこの端末の外へ出ません）" else "クラウド認識（音声はベンダーのサービスで認識されます）"
        render()
        val ok = runCatching { r.start() }.isSuccess // 二重 start は InvalidStateError。再試行しない
        if (!ok) {
            status = "認識を始められませんでした。もう一度タップしてください"
            stop()
        }
    }
    restartMic = { mode -> startMic(mode) }

    // --- 結線 --------------------------------------------------------------------------------------
    toggle.onClick {
        if (running) stop() else launch { startMic("auto") }
    }
    // ページを閉じる・裏へやると認識は黙って死ぬ。映っている字幕だけは消してから去る
    val onHide: (Event?) -> Unit = { sendClear(true) }
    window.addEventListener("pagehide", onHide)

    render()
    return {
        alive = false
        stopped = true
        cancelRestart()
        runCatching { rec?.abort() }
        window.removeEventListener("pagehide", onHide)
        root.clearChildren()
    }
}
