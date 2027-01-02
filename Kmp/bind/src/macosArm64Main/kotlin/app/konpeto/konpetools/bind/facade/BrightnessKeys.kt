@file:OptIn(ExperimentalForeignApi::class)

package app.konpeto.konpetools.bind.facade

import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.staticCFunction
import platform.CoreFoundation.CFMachPortCreateRunLoopSource
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFRunLoopAddSource
import platform.CoreFoundation.CFRunLoopGetCurrent
import platform.CoreFoundation.CFRunLoopRemoveSource
import platform.CoreFoundation.kCFRunLoopCommonModes
import platform.CoreGraphics.CGEventGetIntegerValueField
import platform.CoreGraphics.CGEventTapCreate
import platform.CoreGraphics.CGEventTapEnable
import platform.CoreGraphics.CGEventType
import platform.CoreGraphics.kCGEventSourceUserData
import platform.CoreGraphics.kCGEventTapOptionListenOnly
import platform.CoreGraphics.kCGHeadInsertEventTap
import platform.CoreGraphics.kCGSessionEventTap
import kotlinx.cinterop.CFunction
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointed
import kotlinx.cinterop.invoke
import kotlinx.cinterop.reinterpret
import platform.posix.RTLD_LAZY
import platform.posix.dlopen
import platform.posix.dlsym

/// 明るさキー（NX systemDefined）監視 facade（M2・CGEventTap **listen-only**）。
///
/// 方式: session tap を `kCGEventTapOptionListenOnly` で張り、`kCGEventSystemDefined`
/// （type 14・メディア/明るさキー）だけ受け取る。**イベントは必ずそのまま返す**
/// （吞み込み禁止・入力は素通し）。コールバックは張ったスレッド（メイン）の runloop で走る
/// （`HotKeys` と同じ `staticCFunction` トランポリン + トップレベル dispatch の形状）。
///
/// payload: systemDefined イベントの 64bit userData（`kCGEventSourceUserData`）の
/// 上位 32bit が NSEvent の data1相当 = `(keyCode << 16) | (subType << 8) | deviceFlags`
/// （keyType の press/repeat/release 実値は demo で実測確定・M2 plan）。
/// 明るさ UP キーは keyCode 0xA0（NX_KEYTYPE_BRIGHTNESS_UP）。
///
/// 安全側契約: tap 作成失敗（TCC 拒否/制約）は `start` が false を返すだけで落とさない。
/// 許可が取れない機械では機能 OFF（M1 のセンサー無しと同じ思想）。
///
/// 判定 policy（NEAR_MAX/HOLD）は core `ManualBrightness`、結線は shell の役目（D-7 境界）。
object BindBrightnessKeys {
    /** listen-only tap がタイムアウトで無効化されるEventType（実値 -2 の UInt 表現）。再Enable対象。 */
    private const val TAP_DISABLED_BY_TIMEOUT: UInt = 0xFFFFFFFEu

    /** `kCGEventSystemDefined`（CGEventType 列挙は当 klib に定数なし・ヘッダの実値 14）。 */
    internal const val SYSTEM_DEFINED: UInt = 14u

    /** `kCGEventKeyDown`/`kCGEventKeyUp`（同上・10/13）。内蔵キーの輝度キーはここにも出ることがある。 */
    internal const val KEY_DOWN: UInt = 10u
    internal const val KEY_UP: UInt = 13u

    /** `kCGKeyboardEventKeycode` フィールド番号（同上・10）。 */
    private const val KEYCODE_FIELD: UInt = 10u

    private var port: platform.CoreFoundation.CFMachPortRef? = null
    private var source: platform.CoreFoundation.CFRunLoopSourceRef? = null

    /** イベント受取口（メインスレッドから呼ばれる）。start/stop で差し替え・剥がす。 */
    private var sink: ((BrightnessKeyEvent) -> Unit)? = null

    /** メイン runloop に登録済みなら true（selftest 用の状態確認口）。 */
    val isRunning: Boolean
        get() = port != null

    /**
     * systemDefined キーイベントを購読開始。`onKey` はメイン runloop で呼ばれる。
     *
     * @return tap が作れたか。false=TCC 拒否等（呼び出し側は機能 OFF に倒す）。
     */
    fun start(onKey: (BrightnessKeyEvent) -> Unit): Boolean {
        if (port != null) {
            sink = onKey
            return true
        }
        // **入力監視ゲート（実測 2027-01-03・本機）**: 未許可でも tap は作れるがイベントが
        // 無音で 1 本も流れない（demo/常駐・実押し/合成を全交差で確認）。先に IOHIDRequestAccess
        // で明示要求する — 初回はシステムが許可ダイアログを出す（Accessory アプリでも tccd 系 UI
        // なので出る想定）。拒否/未決定のままなら false を返す=呼び出し側は機能 OFF（安全側）。
        // IOKit の関数は klib 型导出が不安定なため dlopen/dlsym で呼ぶ（AmbientLight と同じ手法）
        when (inputMonitoringStatus) {
            IO_ACCESS_GRANTED -> Unit // 許可済み
            null -> Unit // API 解決不能=従来動作（張ってみる・無音なら下の print で切り分け可）
            else -> if (requestListenAccess() != true) return false
        }
        // systemDefined（NX メディア/輝度キー）+ 標準 keyDown/keyUp の両経路受容（実機で輝度キー
        // 実押しでもイベント未着のため切り分けを広げた・kb §5）。標準経路は dispatch で
        // 輝度 keyCode 以外を間引く（全キー押印はプライバシー上しない）
        val mask = (1uL shl SYSTEM_DEFINED.toInt()) or (1uL shl KEY_DOWN.toInt()) or (1uL shl KEY_UP.toInt())
        val p = CGEventTapCreate(
            kCGSessionEventTap,
            kCGHeadInsertEventTap,
            kCGEventTapOptionListenOnly,
            mask,
            brightnessKeyTrampoline,
            null,
        )
        if (p == null) return false // TCC 未許可・環境制約（安全側）
        val src = CFMachPortCreateRunLoopSource(null, p, 0)
        if (src == null) {
            CFRelease(p)
            return false
        }
        sink = onKey
        port = p
        source = src
        CFRunLoopAddSource(CFRunLoopGetCurrent(), src, kCFRunLoopCommonModes)
        CGEventTapEnable(p, true)
        return true
    }

    /** tap を剥がす（runloop source 除去 + enable off + CFRelease・多重 stop で落ちない）。 */
    fun stop() {
        source?.let { s ->
            port?.let { CFRunLoopRemoveSource(CFRunLoopGetCurrent(), s, kCFRunLoopCommonModes) }
            CFRelease(s)
        }
        port?.let {
            CGEventTapEnable(it, false)
            CFRelease(it)
        }
        port = null
        source = null
        sink = null
    }

    /// トランポリンからの dispatch（コールバック thread=メイン runloop で実行される）。
    internal fun dispatch(type: CGEventType, event: platform.CoreGraphics.CGEventRef?) {
        if (type == TAP_DISABLED_BY_TIMEOUT) {
            // listen-only でも稀に無効化される — 張り直し（イベントは無いのでそのまま返す）
            port?.let { CGEventTapEnable(it, true) }
            return
        }
        if (event == null) return
        val s = sink ?: return
        if (type == KEY_DOWN || type == KEY_UP) {
            // 標準 keyCode 経路: 輝度キー（0xA0/0xA1）だけ通す。位相は type そのものなので
            // subType に -type を載せて運ぶ（core `phaseFor` が負値として解釈）
            val kc = CGEventGetIntegerValueField(event, KEYCODE_FIELD)
            if (kc.toInt() != 0xA0 && kc.toInt() != 0xA1) return
            s(BrightnessKeyEvent(keyCode = kc.toInt(), subType = -type.toInt(), deviceFlags = 0, raw = kc))
            return
        }
        if (type != SYSTEM_DEFINED) return
        val raw = CGEventGetIntegerValueField(event, kCGEventSourceUserData)
        val data1 = (raw.toULong() shr 32)
        s(
            BrightnessKeyEvent(
                keyCode = ((data1 shr 16) and 0xFFFFu).toInt(),
                subType = ((data1 shr 8) and 0xFFu).toInt(),
                deviceFlags = (data1 and 0xFFu).toInt(),
                raw = raw,
            ),
        )
    }

    /** `kIOHIDRequestTypeListenEvent`（IOKit.hid の列挙実値 1）。 */
    private const val IO_LISTEN_EVENT_REQUEST: UInt = 1u

    /** `kIOHIDAccessTypeGranted`（列挙実値 0・Denied=1 / Unknown=2）。 */
    private const val IO_ACCESS_GRANTED: UInt = 0u

    /// 入力監視（listen event）許可の状態: 0=許可 / 1=拒否 / 2=未決定 / null=IOKit 解決不能。
    val inputMonitoringStatus: UInt?
        get() {
            if (!ensureIokit()) return null
            return checkAccessFn?.invoke(IO_LISTEN_EVENT_REQUEST)?.toUInt()
        }

    /** 入力監視が許可済みか（`start` は未許可時にシステムダイアログを出す）。 */
    val inputMonitoringGranted: Boolean
        get() = inputMonitoringStatus == IO_ACCESS_GRANTED

    /** システムダイアログで入力監視を要求（ユーザー応答までブロッキング）。null=API 解決不能。 */
    private fun requestListenAccess(): Boolean? {
        if (!ensureIokit()) return null
        return requestAccessFn?.invoke(IO_LISTEN_EVENT_REQUEST)?.let { it.toInt() != 0 }
    }
}

// ---- IOKit 入力監視アクセス（dlopen・klib の型导出不安定を回避する確定経路） ----

private typealias CheckAccessFn = CFunction<(UInt) -> Int>
private typealias RequestAccessFn = CFunction<(UInt) -> UByte>

private var iokitHandle: CPointer<out CPointed>? = null
private var checkAccessFn: CPointer<CheckAccessFn>? = null
private var requestAccessFn: CPointer<RequestAccessFn>? = null

/** IOKit を遅延開いて 2 シンボル解決（C enum は int ABI なので UInt 引数で呼ぶ）。 */
private fun ensureIokit(): Boolean {
    if (checkAccessFn != null && requestAccessFn != null) return true
    if (iokitHandle == null) {
        iokitHandle = dlopen("/System/Library/Frameworks/IOKit.framework/IOKit", RTLD_LAZY) ?: return false
    }
    checkAccessFn = dlsym(iokitHandle, "IOHIDCheckAccess")?.reinterpret<CheckAccessFn>()
    requestAccessFn = dlsym(iokitHandle, "IOHIDRequestAccess")?.reinterpret<RequestAccessFn>()
    return checkAccessFn != null && requestAccessFn != null
}

/// 1 回の systemDefined キーイベントの生実測（subType/deviceFlags の press/repeat/release 値は
/// demo 実測で確定する・M2 plan。raw はデバッグ印字用）。**subType が負値のとき = 標準 keyCode
/// 経路**で、-CGEventType（-10=KeyDown / -13=KeyUp）を載せている（systemDefined の data1 位相と区別）。
data class BrightnessKeyEvent(
    val keyCode: Int,
    val subType: Int,
    val deviceFlags: Int,
    val raw: Long,
)

/// C トランポリン（`staticCFunction` はキャプチャ不可 → トップレベルから object 状態を参照、
/// `HotKeys` と同じ実証済み形状）。listen-only なのでイベントは**常にそのまま返す**。
internal val brightnessKeyTrampoline: platform.CoreGraphics.CGEventTapCallBack? =
    staticCFunction {
        _: platform.CoreGraphics.CGEventTapProxy?, type: CGEventType,
        event: platform.CoreGraphics.CGEventRef?, _: COpaquePointer? ->
        BindBrightnessKeys.dispatch(type, event)
        event
    }
