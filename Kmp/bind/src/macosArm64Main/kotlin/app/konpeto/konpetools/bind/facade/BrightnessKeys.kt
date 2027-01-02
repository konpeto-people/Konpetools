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
import platform.AppKit.NSEvent
import platform.CoreGraphics.kCGEventTapOptionListenOnly
import platform.CoreGraphics.kCGHeadInsertEventTap
import platform.CoreGraphics.kCGSessionEventTap
import kotlinx.cinterop.CFunction
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointed
import kotlinx.cinterop.invoke
import kotlinx.cinterop.reinterpret
import platform.posix.RTLD_LAZY
import platform.posix.fflush
import platform.posix.dlopen
import platform.posix.dlsym

/// 明るさキー（NX systemDefined）監視 facade（M2・CGEventTap **listen-only**）。
///
/// 方式: session tap を `kCGEventTapOptionListenOnly` で張り、`kCGEventSystemDefined`
/// （type 14・メディア/明るさキー）だけ受け取る。**イベントは必ずそのまま返す**
/// （吞み込み禁止・入力は素通し）。コールバックは張ったスレッド（メイン）の runloop で走る
/// （`HotKeys` と同じ `staticCFunction` トランポリン + トップレベル dispatch の形状）。
///
/// payload: **`NSEvent.eventWithCGEvent` で変換してから** subtype==8（AUX_CONTROL_BUTTONS）を
/// 確認し、`data1` から読む（CGEvent のフィールド 66 は実測 0・kb §5。Chromium/VLC 同等手順）。
/// data1 = `(NX_KEYTYPE << 16) | (state << 8) | autorepeat`で、輝度は NX_KEYTYPE **2/3**、
/// state は **0x0A=down / 0x0B=up**（ev_keymap.h・2027-01-03 実機実測で確定）。
/// クラムシェル等で NX が消える環境向けに標準 keyCode 144/145 のフォールバックも受容する
/// （subType に -CGEventType を載せて運ぶ）。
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

    /** `NX_SUBTYPE_AUX_CONTROL_BUTTONS`（NSEvent subtype・メディア/輝度キーの載る束）。 */
    private const val SUBTYPE_AUX_CONTROL_BUTTONS = 8

    /** `NX_KEYTYPE_CONTRAST_UP/DOWN`（ev_keymap.h の輝度キー実値 2/3。0xA0 説は別表で誤り）。 */
    private const val NX_KEY_BRIGHTNESS_UP = 2
    private const val NX_KEY_BRIGHTNESS_DOWN = 3

    /** 輝度キーの標準 keyCode フォールバック（クラムシェル等で NX が消える環境・144/145）。 */
    private const val RAW_KEY_BRIGHTNESS_UP = 144
    private const val RAW_KEY_BRIGHTNESS_DOWN = 145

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
        // **入力監視ゲート（実測 2027-01-03・本機確定）**: 未許可でも tap は作れるがイベントが
        // 無音で 1 本も流れない。`IOHIDRequestAccess` は本機では**ダイアログを出さず即 false**
        // （常駐・単独 kexe とも実測。LSUIElement/ad-hoc 由来の帰属不能が原因と推定）。よって
        // 許可の入れ口は「システム設定 > 入力監視」への手動追加のみ。状態を実値でログに出し、
        // 拒否だけ張らずに OFF（安全側）、未決定は guidance 付きで張る（kb §5）
        val status = inputMonitoringStatus
        if (status != null && status != IO_ACCESS_GRANTED) {
            println("bind-brightness: 入力監視 status=$status（0=許可 1=拒否 2=未決定・許可無ければ無音で key 0 本）")
            if (status == IO_ACCESS_DENIED) {
                fflush(null)
                return false // 明示拒否: 張っても無意味なので機能 OFF
            }
            println("bind-brightness: 未決定→張る。効かなければ「システム設定>プライバシーとセキュリティ>入力監視」に本 app を + して常駐再起動")
            fflush(null)
            requestListenAccess() // ダメ元（本機では無ダイアログ・将来の機では出る可能性）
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
            // 標準 keyCode フォールバック経路（クラムシェル等で NX がSuppress されるときに生える
            // raw keyDown/Up・144/145。Crisp 実測の系譜）。位相は type そのものなので subType に
            // -type を載せて運ぶ（core `phaseFor` が負値として解釈）
            val kc = CGEventGetIntegerValueField(event, KEYCODE_FIELD).toInt()
            if (kc != RAW_KEY_BRIGHTNESS_UP && kc != RAW_KEY_BRIGHTNESS_DOWN) return
            s(BrightnessKeyEvent(keyCode = kc, subType = -type.toInt(), deviceFlags = 0, raw = kc.toLong()))
            return
        }
        if (type != SYSTEM_DEFINED) return
        // **NSEvent 変換してから data1/subtype を読む**（CGEvent フィールド 66 は実測 0・kb §5。
        // Chromium/VLC/OpenDisplay 等も同一手順 `[NSEvent eventWithCGEvent:]`）。type 14 限定なので
        // 変換は安全（通常の key イベントから作ると例外）。subtype 8=NX_SUBTYPE_AUX_CONTROL_BUTTONS
        val ns = NSEvent.eventWithCGEvent(event) ?: return
        if (ns.subtype.toInt() != SUBTYPE_AUX_CONTROL_BUTTONS) return
        val data1 = ns.data1.toLong()
        val keyCode = ((data1 shr 16) and 0xFFFF).toInt() // ev_keymap.h NX_KEYTYPE_*（2=輝度↑ 3=輝度↓）
        if (keyCode != NX_KEY_BRIGHTNESS_UP && keyCode != NX_KEY_BRIGHTNESS_DOWN) return
        val keyState = ((data1 shr 8) and 0xFF).toInt() // 0x0A=down / 0x0B=up
        val isRepeat = (data1 and 0x1).toInt() // bit0=autorepeat
        s(BrightnessKeyEvent(keyCode = keyCode, subType = keyState, deviceFlags = isRepeat, raw = data1))
    }

    /** `kIOHIDRequestTypeListenEvent`（IOKit.hid の列挙実値 1）。 */
    private const val IO_LISTEN_EVENT_REQUEST: UInt = 1u

    /** `kIOHIDAccessTypeGranted`（列挙実値 0・Denied=1 / Unknown=2）。 */
    private const val IO_ACCESS_GRANTED: UInt = 0u

    /** `kIOHIDAccessTypeDenied`（列挙実値 1・明示拒否は張っても無音なので機能 OFF に倒す）。 */
    private const val IO_ACCESS_DENIED: UInt = 1u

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
