// こんぺっと結線（M29・デスクトップペット）。core の純ロジック `Konpetto` に tick を回させ、
// ui の `KonpettoPanel` を動かす。マウス位置は `NSEvent.mouseLocation` のポーリング読み
// （グローバルイベント監視は入力監視の権限議論を呼ぶので不採用・D-32。mouseLocation は
// 権限不要）。追従 Timer は表示中の間だけ .common mode に張る（ドラッグ復帰 Timer と同じ sync 形）。
@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.shell

import app.konpeto.konpetools.core.api.Konpetto
import app.konpeto.konpetools.ui.components.KonpettoPanel
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.AppKit.NSEvent
import platform.AppKit.NSImage
import platform.AppKit.NSScreen
import platform.Foundation.NSBundle
import platform.Foundation.NSTimer
import platform.darwin.NSObject
import platform.posix.fflush

/**
 * こんぺっと（マウス追尾オーバーレイ）の結線モジュール。
 *
 * 稼働条件は `enabled()`（設定）かつ素材画像がロードできること。どちらかが落ちたら
 * 窓を隠して Timer を剥がす（既定 OFF のため通常起動では何も起こらない）。
 * 設定の切替即時反映は [refresh] を叩くこと（ShellApplication の設定窓 target ラッパが担う）。
 *
 * @param enabled 表示可否の読み取り口（本番= `AppSettings.konpettoEnabled`・検証= 偽値注入）
 * @param imageLoader マスコット画像の供給口（既定= バンドル同梱 PNG・検証= 注入差し替え）
 */
class KonpettoModule(
    private val enabled: () -> Boolean,
    private val imageLoader: () -> NSImage? = ::loadKonpettoImage,
) : NSObject() {

    private val panel = KonpettoPanel()
    private var image: NSImage? = null
    private var imageLoadTried = false

    /** 現在の追従位置（窓原点・左下原点グローバル座標）。非表示中は null。 */
    private var pos: Konpetto.Point? = null

    /** 追従 Timer（.common・表示中の間だけ張る）。自己検証から実在を読めるよう internal。 */
    internal var followTimer: NSTimer? = null

    /** 素材が積めるか（初回は遅延ロード・バンドル外実行は false のまま機能 OFF）。 */
    val assetAvailable: Boolean
        get() {
            ensureImageLoaded()
            return image != null
        }

    /** オーバーレイが今表示中か。 */
    fun isShowing(): Boolean = panel.isVisible()

    /**
     * 設定と素材の実態から表示/非表示と Timer を同期する（起動時・設定トグル時）。
     * ON&&素材あり: 初回はマウス+オフセット位置に湧かして表示、既に表示中なら窓は動かさない。
     * OFF/素材欠落: 窓を隠し Timer を剥がし追従位置を捨てる（再表示時に湧き直す）。
     */
    fun refresh() {
        val want = enabled() && assetAvailable
        if (!want) {
            if (followTimer != null || isShowing()) println("$TAG konpetto: 非表示へ（enabled=${enabled()} asset=${image != null}）")
            panel.hide()
            stopTimer()
            pos = null
            return
        }
        val spawn = mouseLocation()?.let { Konpetto.spawnPoint(it) } ?: pos
        if (pos == null) pos = spawn
        val p = pos ?: return // マウス位置が取れない異常時（実測なしの安全側）は表示を見送る
        panel.moveTo(p.x, p.y) // 湧き位置を積んでから前面化（初回 0,0 ちらつき防止）
        panel.show(image!!)
        println("$TAG konpetto: 表示開始 pos=(${p.x.toInt()},${p.y.toInt()}) tick=${Konpetto.TICK_SEC}s")
        fflush(null)
        startTimer()
    }

    /** 終了片付け（Timer 剥がし）。窓はプロセス終了で消える。 */
    fun shutdown() {
        stopTimer()
    }

    /** 1 tick: マウス位置 → core 追従 → 動いたときだけ窓を動かす（静止時ゼロ setFrame）。 */
    private fun tick() {
        val p0 = pos ?: return
        val mouse = mouseLocation() ?: return
        val next = Konpetto.followStep(p0, mouse)
        if (next == p0) return // スナップ距離内 = 据わり（ログも出さない）
        val clamped = screenUnion()?.let { Konpetto.clampOrigin(next, it) } ?: next
        pos = clamped
        panel.moveTo(clamped.x, clamped.y)
    }

    /** 素材ロードの初回遅延実行（失敗も 1 回だけ試して再試行しない=バンドル構成は静的）。 */
    private fun ensureImageLoaded() {
        if (imageLoadTried) return
        imageLoadTried = true
        image = imageLoader()
        if (image == null) {
            println("$TAG konpetto: 素材なし（Contents/Resources/${Konpetto.RESOURCE_DIR}/${Konpetto.RESOURCE_FILE} 未同梱?）・機能 OFF")
            fflush(null)
        }
    }

    private fun startTimer() {
        if (followTimer != null) return
        val t = NSTimer.timerWithTimeInterval(Konpetto.TICK_SEC, repeats = true, block = { _ -> tick() })
        addCommonModeTimer(t) // 履歴窓と同じ .common mode（メニュー開閉中も追尾を止めない）
        followTimer = t
    }

    private fun stopTimer() {
        followTimer?.invalidate()
        followTimer = null
    }

    /** マウス位置（左下原点グローバル座標）。 */
    private fun mouseLocation(): Konpetto.Point? =
        NSEvent.mouseLocation.useContents { Konpetto.Point(x, y) }

    /** 全画面の併合矩形（追従クランプ域）。画面 0 枚は null（クランプなし）。 */
    private fun screenUnion(): Konpetto.Rect? {
        val screens = (NSScreen.screens ?: emptyList<Any>()).filterIsInstance<NSScreen>()
        if (screens.isEmpty()) return null
        var x0 = Double.MAX_VALUE
        var y0 = Double.MAX_VALUE
        var x1 = -Double.MAX_VALUE
        var y1 = -Double.MAX_VALUE
        for (s in screens) {
            s.frame.useContents {
                if (origin.x < x0) x0 = origin.x
                if (origin.y < y0) y0 = origin.y
                if (origin.x + size.width > x1) x1 = origin.x + size.width
                if (origin.y + size.height > y1) y1 = origin.y + size.height
            }
        }
        return Konpetto.Rect(x0, y0, x1, y1)
    }

    /** 自己検証・診断向けの実値レポート（窓仕様 + 結線状態）。 */
    fun selfTestReport(): String =
        "showing=${isShowing()} timer=${followTimer != null} asset=${image != null} " +
            "pos=${pos?.let { "(${it.x.toInt()},${it.y.toInt()})" } ?: "-"} ${panel.selfTestReport()}"
}

/**
 * バンドル同梱のマスコット画像を読む（`Contents/Resources/Konpetto/konpetto.png`）。
 * バンドル外 kexe 実行・素材欠落は null（結線側で機能 OFF の案内になる）。
 */
private fun loadKonpettoImage(): NSImage? {
    val name = Konpetto.RESOURCE_FILE.substringBeforeLast('.')
    val ext = Konpetto.RESOURCE_FILE.substringAfterLast('.')
    val path = NSBundle.mainBundle.pathForResource(
        name = name,
        ofType = ext,
        inDirectory = Konpetto.RESOURCE_DIR,
    ) ?: return null
    return NSImage(contentsOfFile = path)
}
