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
        // systemDefined（NX メディア/輝度キー）+ 標準 keyDown/keyUp の両経路受容（実機で輝度キー
        // 実押しでもイベント未着のため、切り分けを広げる・kb §5）。標準経路は dispatch で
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
