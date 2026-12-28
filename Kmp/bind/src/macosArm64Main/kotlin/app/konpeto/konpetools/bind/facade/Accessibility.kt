@file:OptIn(ExperimentalForeignApi::class)

package app.konpeto.konpetools.bind.facade

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import platform.AppKit.NSRunningApplication
import platform.AppKit.NSWorkspace
import platform.ApplicationServices.AXIsProcessTrusted
import platform.ApplicationServices.AXIsProcessTrustedWithOptions
import platform.ApplicationServices.AXUIElementCopyAttributeValue
import platform.ApplicationServices.AXUIElementCreateApplication
import platform.ApplicationServices.AXUIElementRef
import platform.ApplicationServices.AXUIElementSetAttributeValue
import platform.ApplicationServices.AXValueCreate
import platform.ApplicationServices.AXValueGetValue
import platform.ApplicationServices.AXValueRef
import platform.ApplicationServices.kAXFocusedAttribute
import platform.ApplicationServices.kAXFocusedWindowAttribute
import platform.ApplicationServices.kAXPositionAttribute
import platform.ApplicationServices.kAXSizeAttribute
import platform.ApplicationServices.kAXTitleAttribute
import platform.ApplicationServices.kAXTrustedCheckOptionPrompt
import platform.ApplicationServices.kAXValueTypeCGPoint
import platform.ApplicationServices.kAXValueTypeCGSize
import platform.ApplicationServices.kAXWindowsAttribute
import platform.CoreFoundation.CFArrayGetCount
import platform.CoreFoundation.CFArrayGetValueAtIndex
import platform.CoreFoundation.CFBooleanGetValue
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFRetain
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFStringGetCStringPtr
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.NSURL
import platform.CoreGraphics.CGPoint
import platform.CoreGraphics.CGSize
// 27.3 新シンボル（自作 appservices.def・extern 宣言 + framework リンク）。
import app.konpeto.konpetools.bind.appservices.kAXTrustedCheckOptionTargetBundleIdentifier
import app.konpeto.konpetools.bind.appservices.kAXTrustedCheckTargetAllApplications

/// 製品化 facade ②（P2-R1）: Accessibility（AXUIElement）読み取り。
///
/// 機能: 信頼判定（グローバル / **27.3 ターゲット単位**）+ frontmost アプリ +
/// focused window の position/size + ウィンドウ列挙（title/focused/rect）。
/// 書き込み（AXUIElementSetAttributeValue）は P2-R2 のタイル実装で足す（R1 は読み取りのみ）。
///
/// **許可モデル（macOS 27.3・ラウンド4で確定）**: 27.3 で AX 許可が分割され、
/// 「アクセシビリティ」ペインは支援技術専用。本 facade のような一般 AX アプリの許可先は
/// **「システムとアプリ保護のオーバーライド」（System & App Protection Override）**。
/// `prompt=true` のダイアログは 27.3 では出ず、要求は Recently Requested に記録されるだけ
/// （= 許可導線はアプリ側が持たないと詰まる。手順は `Kmp/bind/scripts/demo-ax.sh --grant-help`）。
/// 27.3 のオーバーライドは**ターゲット単位 scoped**（Ask First / At Any Time）で、
/// [isTrustedForTargets] がその判定口（新オプション kAXTrustedCheckOptionTargetBundleIdentifier、
/// 同定数 kAXTrustedCheckTargetAllApplications は**自作 .def 経由** — 同梱 klib は旧 SDK 生成で未収録）。
///
/// K/N 罠（実測済み・再現勿れ）: `kAX*Attribute`（CFSTR マクロ）は Kotlin String に畳まれる
/// → `CFStringCreateWithCString` で CFStringRef に変換して渡す。`CFDictionaryRef as? NSDictionary`
/// は不可（常に null）→ 辞書は素の CF API で組む/読む。**Create/Copy ルールの CF 参照は K/N 自動 RC
/// の管理外**（M24-c leaks 実測で従来コメントの誤り確定）→ +1 を 1 個ずつ `CFRelease` で対応解放する。
/// 所有権契約: [copyAttr] 系は返り値 +1 を**呼出元が所有**（値抽出後即解放、またはハンドルへ移譲し
/// `dispose()` で解放）。保持ハンドル（`AxWindowHandle`/`AxAppHandle`）は +1 を内部に移譲受け取り、
/// 使い捨てるとき必ず `dispose()`（over-release は即クラッシュ・1 参照 1 解放）。
/// 座標系: **AX の position は左上原点**（kb-window-tiling）。

/// ウィンドウ矩形（AX 左上原点座標系）。
data class AxRect(val x: Double, val y: Double, val width: Double, val height: Double)

/// 対象アプリ（frontmost 選択・bundle id 名指しの結果）。
data class AxTarget(val name: String, val pid: Int, val bundleId: String?)

/// ウィンドウ 1 枚の情報。読み取り失敗要素は rect=null / errorCode に理由を残す。
data class AxWindow(
    val title: String?,
    val focused: Boolean,
    val rect: AxRect?,
    val errorCode: Int? = null,
)

/// focused window 読み取り結果（失敗理由を呼び出し側が判別できる形 — TCC ガイドの
/// 「許可なし=APIDisabled を分岐」要件対応）。
sealed interface AxFocusedWindowResult {
    data class Ok(val window: AxWindow) : AxFocusedWindowResult
    /** アクセシビリティ権限なし（kAXErrorAPIDisabled=-25211 等）。27.3 では Override ペインへ。 */
    data class PermissionDenied(val status: Int) : AxFocusedWindowResult
    /** 権限以外の失敗（対象無応答 / 属性なし 等）。 */
    data class Error(val status: Int, val reason: String) : AxFocusedWindowResult
}

/// AXError の代表値を人間可読に（facade 公開用 — demo 側の実装は demo のまま据え置き）。
fun axErrorReason(code: Int): String = when (code) {
    0 -> "kAXErrorSuccess"
    -25200 -> "kAXErrorFailure"
    -25202 -> "kAXErrorInvalidUIElement"
    -25204 -> "kAXErrorCannotComplete(対象アプリが無応答/タイミング)"
    -25205 -> "kAXErrorAttributeUnsupported"
    -25211 -> "kAXErrorAPIDisabled(アクセシビリティ権限なし — 27.3 では『システムとアプリ保護のオーバーライド』で許可)"
    -25212 -> "kAXErrorNoValue"
    else -> "AXError($code)"
}

/// Accessibility 読み取り facade（プロセス内グローバル・メインスレッド推奨）。
object BindAccessibility {
    /// グローバルな信頼判定（= 許可 ON か）。27.3 のターゲット単位許可は [isTrustedForTargets]。
    fun isTrusted(): Boolean = AXIsProcessTrusted()

    /**
     * 許可を要求する。`prompt=true` でも **macOS 27.3 ではダイアログは出ない**
     * （要求が設定の Recently Requested に記録されるだけ・ラウンド4実測）。
     * 戻り値は「現時点の trusted」で、要求後に変更が即反映される保証はない
     * （反映されたら次の [isTrusted] で true になる）。
     */
    @OptIn(ExperimentalForeignApi::class)
    fun requestAccess(prompt: Boolean = true): Boolean {
        val options = CFDictionaryCreateMutable(
            null, 0L,
            kCFTypeDictionaryKeyCallBacks.ptr,
            kCFTypeDictionaryValueCallBacks.ptr,
        )
        if (prompt) CFDictionaryAddValue(options, kAXTrustedCheckOptionPrompt, kCFBooleanTrue)
        val trusted = AXIsProcessTrustedWithOptions(options)
        CFRelease(options) // Create ルール（M24-c）
        return trusted
    }

    /// 27.3 の**ターゲット単位**信頼: [bundleIds] の全アプリに対して今このプロセスが
    /// アクセス可能か。**新オプション定数が解決できない（27.3 未満 OS）なら null**（判定不能）。
    /// 戻り値は advisory（Apple リファレンス: 結果は参考値。実際の API 呼び出しは対象側で
    /// 再度拒否されうる。キャッシュ禁止 — Access can change at any time）。
    @OptIn(ExperimentalForeignApi::class)
    fun isTrustedForTargets(bundleIds: List<String>): Boolean? {
        if (bundleIds.isEmpty()) return null
        val key = kAXTrustedCheckOptionTargetBundleIdentifier ?: return null // weak import: 27.3 未満は null
        val value: platform.CoreFoundation.CFTypeRef? = memScoped {
            if (bundleIds.size == 1) {
                CFStringCreateWithCString(null, bundleIds.first(), kCFStringEncodingUTF8)
            } else {
                // CFArrayRef 版（複数指定）。kCFTypeArrayCallBacks は .ptr で渡せる（辞書 callbacks と同型）。
                val arr = platform.CoreFoundation.CFArrayCreateMutable(
                    null, 0L,
                    platform.CoreFoundation.kCFTypeArrayCallBacks.ptr,
                ) ?: return null
                for (b in bundleIds) {
                    val s = CFStringCreateWithCString(null, b, kCFStringEncodingUTF8) ?: continue
                    platform.CoreFoundation.CFArrayAppendValue(arr, s)
                    CFRelease(s) // 配列が callbacks で retain 済み。ローカルの +1 は即解放（M24-c）
                }
                arr
            }
        } ?: return null
        val options = CFDictionaryCreateMutable(
            null, 0L,
            kCFTypeDictionaryKeyCallBacks.ptr,
            kCFTypeDictionaryValueCallBacks.ptr,
        )
        CFDictionaryAddValue(options, kAXTrustedCheckOptionPrompt, kCFBooleanTrue)
        CFDictionaryAddValue(options, key, value)
        CFRelease(value) // 辞書が callbacks で retain 済み（M24-c）
        val trusted = AXIsProcessTrustedWithOptions(options)
        CFRelease(options) // Create ルール（M24-c）
        return trusted
    }

    /// 「全アプリ対象」のターゲット単位信頼（27.3・kAXTrustedCheckTargetAllApplications）。
    /// 定数解決不能（27.3 未満 OS）なら null。
    @OptIn(ExperimentalForeignApi::class)
    fun isTrustedForAllApplications(): Boolean? {
        val key = kAXTrustedCheckOptionTargetBundleIdentifier ?: return null
        val all = kAXTrustedCheckTargetAllApplications ?: return null
        val options = CFDictionaryCreateMutable(
            null, 0L,
            kCFTypeDictionaryKeyCallBacks.ptr,
            kCFTypeDictionaryValueCallBacks.ptr,
        )
        CFDictionaryAddValue(options, kAXTrustedCheckOptionPrompt, kCFBooleanTrue)
        CFDictionaryAddValue(options, key, all)
        val trusted = AXIsProcessTrustedWithOptions(options)
        CFRelease(options) // Create ルール（M24-c）
        return trusted
    }

    /// 最前面アプリ（許可なしでも取れる — NSWorkspace 側）。取れなければ null。
    fun frontmostApplication(): AxTarget? =
        NSWorkspace.sharedWorkspace.frontmostApplication?.toTarget()

    /// bundle id 名指しで起動中アプリを引く（先頭）。
    fun application(bundleId: String): AxTarget? =
        NSRunningApplication.runningApplicationsWithBundleIdentifier(bundleId)
            .filterIsInstance<NSRunningApplication>().firstOrNull()?.toTarget()

    /// focused window を読む。失敗理由（権限なし/属性なし 等）は結果型で返す。
    @OptIn(ExperimentalForeignApi::class)
    fun focusedWindow(pid: Int): AxFocusedWindowResult {
        val app = AXUIElementCreateApplication(pid)
            ?: return AxFocusedWindowResult.Error(Int.MIN_VALUE, "AXUIElementCreateApplication -> null")
        val result = readFocusedWindow(app)
        CFRelease(app) // Create ルール（M24-c）
        return when {
            result.window.rect != null -> AxFocusedWindowResult.Ok(result.window)
            result.status == -25211 || result.status == -25204 && !isTrusted() ->
                AxFocusedWindowResult.PermissionDenied(result.status)
            result.status != null -> AxFocusedWindowResult.Error(result.status, axErrorReason(result.status))
            else -> AxFocusedWindowResult.Error(Int.MIN_VALUE + 1, "focused window の rect が読めない（null 要素）")
        }
    }

    /// アプリのウィンドウ一覧（kAXWindowsAttribute）を列挙する。権限なしなら空 list。
    @OptIn(ExperimentalForeignApi::class)
    fun windows(pid: Int): List<AxWindow> {
        val app = AXUIElementCreateApplication(pid) ?: return emptyList()
        val arrayRef = copyAttributeValue(app, kAXWindowsAttribute)
        CFRelease(app) // Create ルール（M24-c）
        arrayRef ?: return emptyList()
        @Suppress("UNCHECKED_CAST")
        val windowsArray = arrayRef as platform.CoreFoundation.CFArrayRef?
            ?: run { CFRelease(arrayRef); return emptyList() }
        val out = mutableListOf<AxWindow>()
        val count = CFArrayGetCount(windowsArray)
        for (i in 0 until count) {
            val element = CFArrayGetValueAtIndex(windowsArray, i) ?: continue // Get ルール（配列所有を借用読み）
            @Suppress("UNCHECKED_CAST")
            val win = element as AXUIElementRef? ?: continue
            out += readWindow(win)
        }
        CFRelease(windowsArray) // Copy ルール。要素は配列所有分としてまとめて解放（M24-c）
        return out
    }

    /** アプリのウィンドウ要素ハンドル一覧（読み書き可）。権限なしなら空 list。 */
    @OptIn(ExperimentalForeignApi::class)
    fun windowHandles(pid: Int): List<AxWindowHandle> {
        val app = AXUIElementCreateApplication(pid) ?: return emptyList()
        val arrayRef = copyAttributeValue(app, kAXWindowsAttribute)
        CFRelease(app) // Create ルール（M24-c）
        arrayRef ?: return emptyList()
        @Suppress("UNCHECKED_CAST")
        val windowsArray = arrayRef as platform.CoreFoundation.CFArrayRef?
            ?: run { CFRelease(arrayRef); return emptyList() }
        val out = mutableListOf<AxWindowHandle>()
        val count = CFArrayGetCount(windowsArray)
        for (i in 0 until count) {
            val element = CFArrayGetValueAtIndex(windowsArray, i) ?: continue
            @Suppress("UNCHECKED_CAST")
            val win = element as AXUIElementRef? ?: continue
            CFRetain(win) // 要素は配列所有 → ハンドール保持用に自前 +1 を取る（M24-c）
            out += AxWindowHandle(win)
        }
        CFRelease(windowsArray) // Copy ルール（M24-c・retain 済み要素は生き残る）
        return out
    }

    /**
     * フォーカスウィンドウの**ハンドル**（読み書き可・P2-R2 追加）。
     * Swift TilingCenter.focusedWindow と同じく、取れないとき（シートフォーカス等）は
     * windows 先頭で代用。失敗（権限なし/窓なし）は null（理由を知りたいときは [lastReadStatus]）。
     */
    @OptIn(ExperimentalForeignApi::class)
    fun focusedWindowHandle(pid: Int): AxWindowHandle? {
        val app = AXUIElementCreateApplication(pid) ?: return null
        val winRef = copyAttributeValue(app, kAXFocusedWindowAttribute)
        CFRelease(app) // Create ルール（M24-c）
        @Suppress("UNCHECKED_CAST")
        val win = winRef as AXUIElementRef?
        if (win != null) return AxWindowHandle(win) // +1 の所有はハンドルへ移譲（dispose で解放）
        winRef?.let { CFRelease(it) } // cast 落ち（非 AX 値）はここで消す
        // 代用: windows 先頭（Swift と同じフォールバック）。
        return windowHandles(pid).firstOrNull()
    }

    /**
     * アプリ AX 要素を**保持**するハンドル（P2-R4・ドラッグ監視用）。
     * Swift `TileRecord.appElement` の対応物 — 毎ティック `AXUIElementCreateApplication` し直すと
     * 要素プロキシの同一性（CFEqual）が安定せず追跡窓の照合がこわれる（kb-window-tiling の実測教訓）。
     * 監視中はこのハンドルを持ち回り、[focusedWindowHandle] で焦点窓だけ再取得し続ける。
     * 所有: `AXUIElementCreateApplication` の +1 をハンドルが受け取る（使い捨てたら `dispose()`）。
     */
    fun appHandle(pid: Int): AxAppHandle? =
        AXUIElementCreateApplication(pid)?.let { AxAppHandle(it) }

    /**
     * プロセス生存判定（ドラッグ監視の「アプリ終了 → 監視手放し」・Swift の
     * `NSRunningApplication(processIdentifier:)!.isTerminated` 相当）。
     * 見つからないか終了済みなら false。
     */
    fun isApplicationRunning(pid: Int): Boolean {
        val app = NSRunningApplication.runningApplicationWithProcessIdentifier(pid) ?: return false
        return !app.isTerminated()
    }

    /** 直近の AX 読み取り失敗コード（null=失敗なし）。デモ/自己検証の分岐用（P2-R2）。 */
    fun lastReadStatus(): Int? = lastStatus

    // ---- 貼付権限（アクセシビリティ）状態 + 誘導（P2-V・正 Swift PasteEngine.isTrustedForPaste /
    //      AppDelegate.openPastePermissionSettings の対応口。メニュー行そのものと NSAlert は司会） ----

    /** 誘導先のシステム設定 URL（正 `AppDelegate.openPastePermissionSettings` と**同一文字列**）。 */
    const val PASTE_PERMISSION_SETTINGS_URL: String =
        "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility"

    /** メニュー行タイトル（正 `AppDelegate.pastePermissionTitle` の文案・行の装配は司会）。 */
    fun pastePermissionMenuTitle(): String =
        if (isGrantedForPaste()) "貼付権限: 許可済" else "貼付権限: 未許可（クリックで設定）"

    /**
     * 貼付権限の状態（正 `PasteEngine.isTrustedForPaste` と同一実体 = `AXIsProcessTrusted()`）。
     * メニュー行「貼付権限: 許可済 / 未許可（クリックで設定）」の判定に使う（行の装配は司会）。
     */
    fun isGrantedForPaste(): Boolean = AXIsProcessTrusted()

    /**
     * 貼付権限の誘導口（正 `AppDelegate.openPastePermissionSettings` と同じ一連:
     * 許可済みなら何もしない → ①`AXIsProcessTrustedWithOptions(prompt)` で要求記録
     * （27.3 ではダイアログが出ず Recently Requested に記録されるだけ・R2 実測）→
     * ②システム設定の URL を開く）。返り値=設定窓を開いたか。
     * **27.3 の注意点（正が同じ URL なので踏承）**: この URL の到達ペインは旧「アクセシビリティ」、
     * 27.3 では「システムとアプリ保護」配下に再編（許可の実体はオーバーライド・kb-signing-tcc/R2 実測）。
     */
    fun openPastePermissionSettings(): Boolean {
        if (isGrantedForPaste()) return false // 正の `guard !isTrustedForPaste else return`
        requestAccess(prompt = true)          // 正の showPermissionPrompt() 相当（requestAccess が同形）
        val url = NSURL.URLWithString(PASTE_PERMISSION_SETTINGS_URL) ?: return false
        return NSWorkspace.sharedWorkspace.openURL(url)
    }

    /** 内部用: 読み書きヘルパー（ファイルスコープ関数）から状態を記録する口（P2-R2）。 */
    internal fun markStatus(code: Int) {
        lastStatus = code
    }

    // ---- 内部 ----

    private fun NSRunningApplication.toTarget(): AxTarget =
        AxTarget(localizedName ?: bundleIdentifier ?: "?", processIdentifier, bundleIdentifier)

    private class FocusedRead(val window: AxWindow, val status: Int?)

    @OptIn(ExperimentalForeignApi::class)
    private fun readFocusedWindow(app: AXUIElementRef): FocusedRead {
        val ref = copyAttributeValue(app, kAXFocusedWindowAttribute)
            ?: return FocusedRead(AxWindow(null, true, null, lastStatus), lastStatus)
        @Suppress("UNCHECKED_CAST")
        val win = ref as AXUIElementRef?
        val read = win?.let { FocusedRead(readWindow(it, focused = true), null) }
            ?: FocusedRead(AxWindow(null, true, null, null), null)
        CFRelease(ref) // 値を Kotlin へ抽出し終えた +1 を解放（M24-c・保持しない）
        return read
    }

    /// ウィンドウ要素 1 枚から title/focused/position/size を読む。
    /// 各属性の Copy 返り値（+1）は抽出後すぐここで解放する（M24-c・呼出元へ CF を渡さない）。
    @OptIn(ExperimentalForeignApi::class)
    private fun readWindow(win: AXUIElementRef, focused: Boolean? = null): AxWindow {
        val titleRef = copyAttributeValue(win, kAXTitleAttribute)
        val title = titleRef?.let {
            @Suppress("UNCHECKED_CAST")
            cfToKString(it as CFStringRef?)
        }
        titleRef?.let { CFRelease(it) }
        val focusedRef = if (focused != null) null else copyAttributeValue(win, kAXFocusedAttribute)
        val focusedValue = focused ?: focusedRef?.let {
            @Suppress("UNCHECKED_CAST")
            CFBooleanGetValue(it as platform.CoreFoundation.CFBooleanRef?)
        } ?: false
        focusedRef?.let { CFRelease(it) }
        val posRef = copyAttributeValue(win, kAXPositionAttribute)
        val pos = posRef?.let {
            @Suppress("UNCHECKED_CAST")
            val v = it as AXValueRef?
            memScoped {
                val p = alloc<CGPoint>()
                if (v != null && AXValueGetValue(v, kAXValueTypeCGPoint, p.ptr)) p.x to p.y else null
            }
        }
        posRef?.let { CFRelease(it) }
        val sizeRef = copyAttributeValue(win, kAXSizeAttribute)
        val size = sizeRef?.let {
            @Suppress("UNCHECKED_CAST")
            val v = it as AXValueRef?
            memScoped {
                val s = alloc<CGSize>()
                if (v != null && AXValueGetValue(v, kAXValueTypeCGSize, s.ptr)) s.width to s.height else null
            }
        }
        sizeRef?.let { CFRelease(it) }
        val rect = if (pos != null && size != null) AxRect(pos.first, pos.second, size.first, size.second) else null
        return AxWindow(title, focusedValue, rect, if (rect == null) lastStatus else null)
    }

    /** 属性値の読み出し。失敗時 [lastStatus] に AXError を残す（simple but explicit な理由:
     * facade の各戻り値に status を行き渡らせず簡潔に保つため、最後の失敗を参照できる形にする）。
     * 所有権（M24-c）: attr 名 CFString は内部で消費・解放。**返り値は +1 の所有参照なので
     * 呼出元が解放責任を持つ**（値抽出後即解放、または AxWindowHandle/AxAppHandle へ移譲して dispose）。 */
    @OptIn(ExperimentalForeignApi::class)
    private fun copyAttributeValue(element: AXUIElementRef, attrName: String): platform.CoreFoundation.CFTypeRef? {
        return memScoped {
            val attr = CFStringCreateWithCString(null, attrName, kCFStringEncodingUTF8)
                ?: run { lastStatus = Int.MIN_VALUE; return@memScoped null }
            val out = alloc<CFTypeRefVar>()
            val st = AXUIElementCopyAttributeValue(element, attr, out.ptr)
            CFRelease(attr) // attr 名の +1 はここで消費済み（M24-c）
            lastStatus = st
            if (st == 0) out.value else null
        }
    }

    /** 直近の AXUIElementCopyAttributeValue 失敗コード（内部用ミュータブル状態）。 */
    private var lastStatus: Int? = null
}

/** CFStringRef → Kotlin String（速路 CFStringGetCStringPtr。NULL 終端の確保は cinterop 型で可）。 */
@OptIn(ExperimentalForeignApi::class)
internal fun cfToKString(ref: CFStringRef?): String? {
    ref ?: return null
    return CFStringGetCStringPtr(ref, kCFStringEncodingUTF8)?.toKString()
}

// ================================================================================================
// P2-R2 追加: 書き込み口（ウィンドウ整列用・Swift TilingCenter の AX set 部の対応物）
// ================================================================================================

/// AX 属性書き込みの結果。失敗型は読み取り側と同じ思想で分岐可能にする。
sealed interface AxWriteResult {
    /** 成功（status=0）。 */
    data object Ok : AxWriteResult
    /** アクセシビリティ権限なし（-25211）。27.3 では Override ペインで許可すること。 */
    data class PermissionDenied(val status: Int) : AxWriteResult
    /** 権限以外の失敗（kAXErrorAttributeUnsupported / CannotComplete 等）。 */
    data class Error(val status: Int, val reason: String) : AxWriteResult
}

/** [AxWindowHandle.setFrame] の一括適用結果（試行回数と最終読み戻し実枠付き・M18 の読戻しリトライ対応）。 */
data class AxFrameApply(
    val result: AxWriteResult,
    /** 適用試行回数（1 = 一発成功）。 */
    val attempts: Int,
    /** 最終読み戻しで観測した実枠（読めないとき null）。目標と ≤1pt の収束を狙う。 */
    val landed: AxRect?,
)

/**
 * ウィンドウ 1 枚の AX 要素ハンドル（読み書き可・P2-R2）。
 *
 * Swift `TilingCenter` が `AXUIElement` を保持するのと同じ理由: プロキシの同一性（CFEqual）が
 * 要素の作り直しで安定しないため、**読んだときの手応えのある要素を持ち回す**（ドラッグ監視・
 * 読み戻しで必須・kb-window-tiling）。
 *
 * 座標系: frame は **AX グローバル空間（左上原点・y 下向き）**。NSScreen からの受け渡しは
 * 呼び出し側（shell）で `flippedY` 相当の変換後であること（Swift と同じ約束・反転は 1 箇所だけ）。
 *
 * スレッド: メインスレッド推奨（Swift 版と同じ。`setFrame` の読み戻しは同期 usleep 版 —
 * run loop を回す常駐アプリでは非同期連鎖への差し替え余地あり・R3 検討）。
 */
@OptIn(ExperimentalForeignApi::class)
class AxWindowHandle internal constructor(private val element: AXUIElementRef) {

    private var disposed = false // 二重 dispose=over-release 即クラッシュのため idempotent 化（M24-c）

    /**
     * 保持する AX 要素の +1 を解放する（M24-c・所有権契約）。**使い捨てた所有者だけが 1 回**呼ぶ。
     * TilingModule は追跡窓の乗り換え/監視解除の直後、検査ループは読み終わったら呼ぶ。
     * 解放後の frame()/set 系使用は use-after-free になるため禁止（dispose 済みは二度と触らない）。
     */
    fun dispose() {
        if (!disposed) {
            disposed = true
            CFRelease(element)
        }
    }

    /**
     * 同一ウィンドウ要素か（ドラッグ監視の同一性ゲート・P2-R4）。
     * **CFEqual の直輸入は K/N で不可**（`platform.CoreFoundation.CFEqual` が
     * 「deprecated: Unable to import this declaration」で参照できない・2.4.21 実測）。
     * 代わりに**プロキシのポインタ同一**で照合する（保持した app 要素からの属性読みは
     * 通常同一プロキシを返すため同等）。違うと出た窓は本番と同じ「枠連続 ≤4pt で乗り換え」
     * ゲートが拾うので、判定が荒い方向に壊れても復帰は死なない（Swift の
     * identitySkipLogs が想定する不安定性と同じ逃げ道）。
     */
    fun sameWindowAs(other: AxWindowHandle): Boolean = element == other.element

    /** 現在枠（position+size、AX 空間）。どちらか読めなければ null（[BindAccessibility.lastReadStatus] 参照可）。 */
    fun frame(): AxRect? {
        val pos = readAxValuePoint(element, ATTR_POSITION_NAME) ?: return null
        val size = readAxValueSize(element, ATTR_SIZE_NAME) ?: return null
        return AxRect(pos.first, pos.second, size.first, size.second)
    }

    /** ネイティブ・フルスクリーン（別 Space・AX 移動不可）か。読めなければ false（触らずに引く判断に使う）。 */
    fun isFullScreen(): Boolean {
        val v = copyAttr(element, FULLSCREEN_ATTR) ?: return false
        @Suppress("UNCHECKED_CAST")
        val full = CFBooleanGetValue(v as platform.CoreFoundation.CFBooleanRef?)
        CFRelease(v) // Copy ルールの +1 を抽出後解放（M24-c）
        return full
    }

    /** position のみ AX set（ドラッグ中サイズ戻し等、位置だけ触らない場面の逆用あり）。 */
    fun setPosition(x: Double, y: Double): AxWriteResult =
        writeAxValue(element, ATTR_POSITION_NAME, platform.ApplicationServices.kAXValueTypeCGPoint, x, y)

    /** size のみ AX set。 */
    fun setSize(w: Double, h: Double): AxWriteResult =
        writeAxValue(element, ATTR_SIZE_NAME, platform.ApplicationServices.kAXValueTypeCGSize, w, h)

    /**
     * 位置+サイズの一発 set（**読み戻しなし・sleep なし**・F2 遅延対策）。正 `TilingCenter.setFrame` の
     * a0 セット本体と同対応で、メインスレッド同期ハンドラ（Carbon 発火）でも ms レベルで戻る。
     * 検証リトライは呼び出し側（TilingModule）の非同期検証連鎖が gen ゲートで担う —
     * 同期 [setFrame] を発火ハンドラ内で使うと読み戻し sleep がイベント列を詰まらせる（F2 の真因）。
     */
    fun writeFrameOnce(target: AxRect): AxWriteResult {
        val pos = setPosition(target.x, target.y) // 位置→サイズの順（setFrame と同じ教訓・サイズ先は clamp バグ）
        if (pos is AxWriteResult.PermissionDenied) return pos
        val size = setSize(target.width, target.height)
        return if (size != AxWriteResult.Ok) size else pos
    }

    /**
     * 一括適用: **位置→サイズの順**（Swift setFrame の教訓 — サイズ先だと「今の位置から画面に
     * 収まる」clamp が入り縦が足りない枠で確定する実測バグ）。50ms 読み戻して ≤1pt 収束まで
     * 再適用（既定 3 回まで）。**同期 usleep 版**（R2）— 発火ハンドラ等のメインブロッカーになる
     * 場所では使わず [writeFrameOnce] + モジュール側の非同期検証連鎖を使うこと（F2）。
     * ここは selftest / デモ（bindTilingDemo）/ 診断の確定検証口として残す。
     */
    fun setFrame(target: AxRect, maxAttempts: Int = 3, retryDelayMs: Int = 50): AxFrameApply {
        var attempts = 0
        var last: AxWriteResult = AxWriteResult.Ok
        while (true) {
            attempts += 1
            val posResult = setPosition(target.x, target.y)
            if (posResult is AxWriteResult.PermissionDenied) return AxFrameApply(posResult, attempts, null)
            val sizeResult = setSize(target.width, target.height)
            last = if (sizeResult != AxWriteResult.Ok) sizeResult else posResult
            if (last != AxWriteResult.Ok) return AxFrameApply(last, attempts, frame())
            if (attempts > maxAttempts) break
            val now = frame() ?: break
            val converged = now != null &&
                kotlin.math.abs(now.x - target.x) <= 1 && kotlin.math.abs(now.y - target.y) <= 1 &&
                kotlin.math.abs(now.width - target.width) <= 1 && kotlin.math.abs(now.height - target.height) <= 1
            if (converged) break
            platform.posix.usleep((retryDelayMs * 1000).toUInt())
        }
        val landed = frame()
        val finalOk = landed != null &&
            kotlin.math.abs(landed.x - target.x) <= 1 && kotlin.math.abs(landed.y - target.y) <= 1 &&
            kotlin.math.abs(landed.width - target.width) <= 1 && kotlin.math.abs(landed.height - target.height) <= 1
        return AxFrameApply(
            result = if (finalOk) AxWriteResult.Ok else AxWriteResult.Error(Int.MIN_VALUE, "読み戻し収束らず（サイズ制約窓の clamp は仕様）"),
            attempts = attempts,
            landed = landed,
        )
    }
}

/// アプリ AX 要素の保持ハンドル（P2-R4・[BindAccessibility.appHandle] で作る）。
/// 持ち回りで焦点窓だけ再取得する用途用（同一性安定の意図は [BindAccessibility.appHandle] の説明どおり）。
/// 所有: 生成元 Create ルールの +1 を受け取る。見捨てたら `dispose()`（M24-c）。
class AxAppHandle internal constructor(private val app: AXUIElementRef) {

    private var disposed = false // idempotent（over-release 防止・M24-c）

    /** 保持する +1 を解放する（使い捨てた所有者が 1 回だけ・解放後の再使用禁止・M24-c）。 */
    fun dispose() {
        if (!disposed) {
            disposed = true
            CFRelease(app)
        }
    }

    /** 焦点ウィンドウハンドル（取れなければ windows 先頭代用・Swift focusedWindow(of:) と同形）。 */
    fun focusedWindowHandle(): AxWindowHandle? {
        val focused = copyAttr(app, platform.ApplicationServices.kAXFocusedWindowAttribute)
        if (focused != null) {
            @Suppress("UNCHECKED_CAST")
            val win = focused as AXUIElementRef?
            if (win != null) return AxWindowHandle(win) // +1 の所有はハンドルへ移譲（M24-c）
            CFRelease(focused)
        }
        val arrayRef = copyAttr(app, platform.ApplicationServices.kAXWindowsAttribute) ?: return null
        @Suppress("UNCHECKED_CAST")
        val windowsArray = arrayRef as platform.CoreFoundation.CFArrayRef?
            ?: run { CFRelease(arrayRef); return null }
        var out: AxWindowHandle? = null
        for (i in 0 until CFArrayGetCount(windowsArray)) {
            val element = CFArrayGetValueAtIndex(windowsArray, i) ?: continue
            @Suppress("UNCHECKED_CAST")
            val win = element as AXUIElementRef? ?: continue
            CFRetain(win) // 配列所有の要素 → ハンドル保持用に自前 +1（M24-c）
            out = AxWindowHandle(win)
            break
        }
        CFRelease(arrayRef) // Copy ルール（M24-c・retain 済み要素は生き残る）
        return out
    }
}

// ---- 内部ヘルパー（handle と object 共有・ファイルスコープ） ----

// kAX*Attribute は CFSTR マクロで Kotlin String に畳まれている（R1 罠）— const にはできないため val。
private val ATTR_POSITION_NAME = platform.ApplicationServices.kAXPositionAttribute
private val ATTR_SIZE_NAME = platform.ApplicationServices.kAXSizeAttribute

/** Swift が属性名リテラルで読んでいたフルスクリーン属性（kAXFullScreenAttribute は導出されない）。 */
private const val FULLSCREEN_ATTR = "AXFullScreen"

/** [copyAttributeValue] と同じ所有権契約（M24-c）: attr 名は内部解放、返り値 +1 は呼出元が解放責任。 */
@OptIn(ExperimentalForeignApi::class)
private fun copyAttr(element: AXUIElementRef, attrName: String): platform.CoreFoundation.CFTypeRef? {
    return memScoped {
        val attr = CFStringCreateWithCString(null, attrName, kCFStringEncodingUTF8) ?: return@memScoped null
        val out = alloc<CFTypeRefVar>()
        val st = AXUIElementCopyAttributeValue(element, attr, out.ptr)
        CFRelease(attr) // attr 名の +1 はここで消費済み（M24-c）
        BindAccessibility.markStatus(st)
        if (st == 0) out.value else null
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun readAxValuePoint(element: AXUIElementRef, attrName: String): Pair<Double, Double>? {
    val v = copyAttr(element, attrName) ?: return null
    @Suppress("UNCHECKED_CAST")
    val axv = v as AXValueRef?
    val out = if (axv == null) null else memScoped {
        val p = alloc<CGPoint>()
        if (AXValueGetValue(axv, platform.ApplicationServices.kAXValueTypeCGPoint, p.ptr)) p.x to p.y else null
    }
    CFRelease(v) // AXValue の +1 は抽出後解放（M24-c・10Hz ホット経路）
    return out
}

@OptIn(ExperimentalForeignApi::class)
private fun readAxValueSize(element: AXUIElementRef, attrName: String): Pair<Double, Double>? {
    val v = copyAttr(element, attrName) ?: return null
    @Suppress("UNCHECKED_CAST")
    val axv = v as AXValueRef?
    val out = if (axv == null) null else memScoped {
        val s = alloc<CGSize>()
        if (AXValueGetValue(axv, platform.ApplicationServices.kAXValueTypeCGSize, s.ptr)) s.width to s.height else null
    }
    CFRelease(v) // AXValue の +1 は抽出後解放（M24-c・10Hz ホット経路）
    return out
}

/** 一時的書込経路デバッグフラグ（P2-R2 罠調査用・デモが true にして使う。既定 false）。 */
internal var axWriteDebug = false

/**
 * AXValue 作って set（Swift `AXValueCreate(.cgPoint/.cgSize, &v)` の対応物）。
 * 座標/サイズは Double 2 成分共通のシグネチャにまとめた（point/size 両対応）。
 * **M24-c 訂正**: 従来コメント「解放は K/N 自動 RC」は**誤診**（v0.8.0 本番 leaks 実測で
 * AXValue 14K 個の置き忘れが反証。kb-kotlin-native §13 と同じ落とし穴）。AXValueCreate は
 * Create ルールの +1 → set 呼び出し後に attr 名 CFString とともに明示 `CFRelease` する。
 */
@OptIn(ExperimentalForeignApi::class)
private fun writeAxValue(
    element: AXUIElementRef,
    attrName: String,
    axValueType: UInt,
    a: Double,
    b: Double,
): AxWriteResult {
    val isPoint = axValueType == platform.ApplicationServices.kAXValueTypeCGPoint
    val value: platform.ApplicationServices.AXValueRef? = memScoped {
        if (isPoint) {
            val p = alloc<CGPoint>()
            p.x = a; p.y = b
            AXValueCreate(axValueType, p.ptr)
        } else {
            val s = alloc<CGSize>()
            s.width = a; s.height = b
            AXValueCreate(axValueType, s.ptr)
        }
    } ?: return AxWriteResult.Error(Int.MIN_VALUE, "AXValueCreate -> null")
    return memScoped {
        val attr = CFStringCreateWithCString(null, attrName, kCFStringEncodingUTF8)
            ?: run {
                CFRelease(value)
                return@memScoped AxWriteResult.Error(Int.MIN_VALUE, "attr CFString 生成失敗")
            }
        if (axWriteDebug) println("axdbg calling SetAttributeValue")
        @Suppress("UNCHECKED_CAST")
        val st = AXUIElementSetAttributeValue(element, attr, value as platform.CoreFoundation.CFTypeRef)
        CFRelease(attr)
        CFRelease(value) // Create ルールの +1 を set 後解放（M24-c）
        if (axWriteDebug) println("axdbg SetAttributeValue returned st=$st")
        BindAccessibility.markStatus(st)
        when {
            st == 0 -> AxWriteResult.Ok
            st == -25211 -> AxWriteResult.PermissionDenied(st)
            else -> AxWriteResult.Error(st, axErrorReason(st))
        }
    }
}
