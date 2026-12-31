@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.ui.components

import app.konpeto.konpetools.core.api.Konpetto
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AppKit.NSColor
import platform.AppKit.NSImage
import platform.AppKit.NSImageScaleProportionallyUpOrDown
import platform.AppKit.NSImageView
import platform.AppKit.NSBackingStoreBuffered
import platform.AppKit.NSFloatingWindowLevel
import platform.AppKit.NSWindow
import platform.AppKit.NSWindowCollectionBehaviorCanJoinAllSpaces
import platform.AppKit.NSWindowCollectionBehaviorFullScreenAuxiliary
import platform.AppKit.NSWindowStyleMaskBorderless
import platform.AppKit.NSWindowStyleMaskClosable
import platform.AppKit.NSWindowStyleMaskMiniaturizable
import platform.AppKit.NSWindowStyleMaskResizable
import platform.AppKit.NSWindowStyleMaskTitled
import platform.CoreGraphics.CGPointMake
import platform.CoreGraphics.CGRectMake
import platform.darwin.NSObject

/// こんぺっとのオーバーレイ窓部品（M29・デスクトップペット）。
///
/// 履歴窓（[HistoryPanel]）と同じ borderless 系だが、**key を取らない・クリックを素通しする**
/// 点が違う（見て楽しむだけ・操作に一切干渉しない裁定 2026-12-31）:
/// - `borderless` + `ignoresMouseEvents=true` — クリックが裏のアプリへそのまま届く。
///   key を取らないので `canBecomeKey` の runtime 口は不要（HistoryPanel §11 の機構を使わない）
/// - `isOpaque=false` + 背景 clear — 画像の角丸外は完全に透明。影なし（窓矩形の影が出ない）
/// - `NSFloatingWindowLevel` + `CanJoinAllSpaces|FullScreenAuxiliary` — 履歴窓で実証済みの
///   「どの Space にも出る」構成の続投
/// - 初回 [show] まで窓を作らない（nil のあいだ参照しない）
///
/// 位置の受け渡しは左下原点のグローバル座標（[moveTo] = `setFrameOrigin`）。
/// 追従計算は結線側（shell の `KonpettoModule` → core `Konpetto.followStep`）。
class KonpettoPanel : NSObject() {

    private var window: NSWindow? = null
    private var imageLoaded: Boolean = false

    /// マスコット画像を積んで表示する（表示済みのときは画像の再適用だけ・窓はそのまま）。
    fun show(image: NSImage) {
        val w = window ?: build().also { window = it }
        imageView?.image = image
        imageLoaded = true
        if (!w.isVisible()) w.orderFront(null) // orderFront-only（makeKey しない = フォーカスを盗まない）
    }

    /// 隠す（orderOut・窓は保持して次回 show で使い回す）。
    fun hide() {
        window?.orderOut(null)
    }

    /// 窓原点（左下）をグローバル座標へ動かす。未構築は no-op（結線側は [isVisible] で守る）。
    fun moveTo(x: Double, y: Double) {
        window?.setFrameOrigin(CGPointMake(x, y))
    }

    /// 現在表示中か（検証・結線側から）。未構築なら false。
    fun isVisible(): Boolean = window?.isVisible() == true

    /// 検証用（`--gui-selftest`）: 窓の実値（styleMask / 素通し / 不透明度 / level）を出す。
    /// 素通しと key なしはこの窓の存在意義なので、必ず実窓から読み戻す。
    /// **borderless の判定注意**: `NSWindowStyleMaskBorderless == 0` なので AND では決まらない
    /// （`mask and 0 == 0` が常真/常偽の罠・実測 borderless=false 誤報告）。titled 等の
    /// 非ゼロビットが立っていないことで判定する。
    fun selfTestReport(): String {
        val w = window ?: return "konpetto: 窓未構築"
        val mask = w.styleMask
        val borderless = mask and (
            NSWindowStyleMaskTitled.toULong() or NSWindowStyleMaskClosable.toULong() or
                NSWindowStyleMaskResizable.toULong() or NSWindowStyleMaskMiniaturizable.toULong()
            ) == 0uL
        val alpha = w.backgroundColor?.alphaComponent ?: -1.0
        return "borderless=$borderless ignoresMouseEvents=${w.ignoresMouseEvents} " +
            "opaque=${w.isOpaque()} bgAlpha=$alpha hasShadow=${w.hasShadow()} " +
            "level=${w.level}（floating=${NSFloatingWindowLevel} 一致=${w.level == NSFloatingWindowLevel}） " +
            "imageLoaded=$imageLoaded"
    }

    private var imageView: NSImageView? = null

    private fun build(): NSWindow {
        val side = Konpetto.WINDOW_PT
        // 素の NSWindow（borderless）。NSPanel 不要 — key/非活性化的なやり取りが何もない。
        val w = NSWindow(
            contentRect = CGRectMake(0.0, 0.0, side, side),
            styleMask = NSWindowStyleMaskBorderless.toULong(),
            backing = NSBackingStoreBuffered,
            defer = false,
        )
        w.setOpaque(false)
        w.backgroundColor = NSColor.clearColor
        w.hasShadow = false // 透明 PNG の周囲に窓矩形の影を出さない
        w.ignoresMouseEvents = true // 完全クリック素通し（D-32）
        w.level = NSFloatingWindowLevel
        w.collectionBehavior =
            NSWindowCollectionBehaviorCanJoinAllSpaces or NSWindowCollectionBehaviorFullScreenAuxiliary
        w.setReleasedWhenClosed(false)

        val view = NSImageView()
        view.imageScaling = NSImageScaleProportionallyUpOrDown
        view.image = null // show(image) で積む
        w.contentView = view
        imageView = view
        return w
    }
}
