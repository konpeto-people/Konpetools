@file:OptIn(ExperimentalForeignApi::class)

package app.konpeto.konpetools.bind.facade

import kotlinx.cinterop.CFunction
import kotlinx.cinterop.CPointed
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.invoke
import kotlinx.cinterop.reinterpret
import platform.CoreFoundation.CFRelease
import platform.IOKit.IOHIDServiceClientRef
import platform.posix.RTLD_LAZY
import platform.posix.dlopen
import platform.posix.dlsym

/// 周囲光センサー（ALS）読み取り facade（M30・`../MacAutoDarkMode` の
/// `NativeAmbientLightReader` 移植・D-33「明るさ取得のみ流用」の当事者）。
///
/// 方式: 非公開 framework **BezelServices** を `dlopen` し、3 シンボルを解決して lux を読む
/// （新規 cinterop 不要 — `platform.IOKit` の `IOHIDServiceClientRef` 型と posix のみ使用。
/// 元リポの `ambientlight.def` は実は未使用の遺物と読み合わせで確認）。
/// - `ALCALSCopyALSServiceClient` → ALS サービスクライアント（+1・生命間保持）
/// - `IOHIDServiceClientCopyEvent` → ambient light event type 12（+1・読むたび解放）
/// - `IOHIDEventGetFloatValue` → field `12 shl 16` の float 値 = lux
///
/// 参照管理（M24-c 契約の続投）: Copy で +1 された event は読みごとに `CFRelease`。
/// クライアント +1 は常駐 lifetime 保持（1 個固定。ponytail: close 口は作らない —
/// プロセス終了で返却され、常駐アプリで解放経路を持たないほうが事故らない）。
///
/// 安全側契約: dlopen / シンボル解決 / クライアント取得のいずれかが失敗しても**落とさない**
/// （OS アップグレードでシンボルが消える余地がある非公開 API）。警告は 1 回だけ出し、
/// 以後は静かに null を返す。センサー非搭載機（デスクトップ等）は `isAvailable=false` が
/// 正常値（バッテリー無しでの電源 facade と同じ「無しも結果」思想）。
///
/// 読み取り間隔・閾値の政策は core `AutoAppearance` / shell 結線の役目（D-7/D-11 境界）。
class AmbientLightReader {
    private var frameworkHandle: CPointer<out CPointed>? = null
    private var copyAlscServiceClient: CPointer<CopyAlscServiceClientFn>? = null
    private var copyEvent: CPointer<CopyEventFn>? = null
    private var getFloatValue: CPointer<GetFloatValueFn>? = null
    private var hidClient: IOHIDServiceClientRef? = null
    private var warningLogged = false

    /// センサーが使えるか（framework ロード + クライアント取得まで成立）。
    /// false は「この機械に ALS が無い / 非公開 API が消えた」— 機能 OFF の判断材料で、エラーではない。
    val isAvailable: Boolean
        get() = ensureLoaded() && ensureClient() != null

    /// シンボルロードまで成立したか（demo 検査用・sensor 実在と切り分けて印字するため internal）。
    internal val symbolsOk: Boolean
        get() = ensureLoaded()

    /// 現在の周囲光を lux で読む。取得不能（センサー無し・イベント取れず・負値）は null。
    /// 取得できたイベント +1 はこの関数内で必ず `CFRelease` する（M24-c・demo のリーク検査が門）。
    fun currentLux(): Double? {
        if (!ensureLoaded()) return null
        val client = ensureClient() ?: return null
        val event = copyEvent?.invoke(client, AMBIENT_LIGHT_EVENT_TYPE.toLong(), 0, 0L) ?: return null
        val lux = getFloatValue?.invoke(event, AMBIENT_LIGHT_EVENT_TYPE shl 16) ?: -1.0
        CFRelease(event) // Copy ルール（M24-c・読みごとの +1 をここで対応解放）
        return if (lux < 0.0) null else lux
    }

    /// BezelServices のシンボルを遅延ロード（1 度揃えば以後は即 true）。失敗は警告 1 回。
    private fun ensureLoaded(): Boolean {
        if (copyAlscServiceClient != null && copyEvent != null && getFloatValue != null) return true
        if (frameworkHandle == null) {
            frameworkHandle = dlopen(BEZEL_SERVICES_PATH, RTLD_LAZY)
            if (frameworkHandle == null) {
                warnOnce("BezelServices を開けない（OS バージョンで消えた?）・周囲光機能 OFF")
                return false
            }
        }
        copyAlscServiceClient = dlsym(frameworkHandle, "ALCALSCopyALSServiceClient")
            ?.reinterpret<CopyAlscServiceClientFn>()
        copyEvent = dlsym(frameworkHandle, "IOHIDServiceClientCopyEvent")
            ?.reinterpret<CopyEventFn>()
        getFloatValue = dlsym(frameworkHandle, "IOHIDEventGetFloatValue")
            ?.reinterpret<GetFloatValueFn>()
        if (copyAlscServiceClient == null || copyEvent == null || getFloatValue == null) {
            warnOnce("BezelServices シンボル解決失敗・周囲光機能 OFF")
            return false
        }
        return true
    }

    /// ALS サービスクライアントの遅延取得（+1 を 1 個だけ生命間保持・ponytail 注はクラスコメント）。
    private fun ensureClient(): IOHIDServiceClientRef? {
        if (hidClient == null) hidClient = copyAlscServiceClient?.invoke()
        return hidClient
    }

    private fun warnOnce(message: String) {
        if (warningLogged) return
        warningLogged = true
        println("$TAG $message")
    }

    private companion object {
        const val TAG = "ambient"
        const val BEZEL_SERVICES_PATH = "/System/Library/PrivateFrameworks/BezelServices.framework/BezelServices"

        /** IOHID ambient light sensor event type（元リポ実測値・field は `type shl 16`）。 */
        const val AMBIENT_LIGHT_EVENT_TYPE = 12
    }
}

private typealias CopyAlscServiceClientFn = CFunction<() -> IOHIDServiceClientRef?>
private typealias CopyEventFn = CFunction<(IOHIDServiceClientRef?, Long, Int, Long) -> CPointer<out CPointed>?>
private typealias GetFloatValueFn = CFunction<(CPointer<out CPointed>?, Int) -> Double>
