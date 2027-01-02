@file:OptIn(ExperimentalForeignApi::class)

package app.konpeto.konpetools.bind.facade

import kotlinx.cinterop.CFunction
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointed
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.FloatVar
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.invoke
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.value
import platform.CoreGraphics.CGDisplayIsBuiltin
import platform.CoreGraphics.CGGetActiveDisplayList
import platform.posix.RTLD_LAZY
import platform.posix.dlopen
import platform.posix.dlsym

/// 内蔵ディスプレイの画面輝度 読み取り facade（M2・`DisplayServicesGetBrightness` dlopen）。
///
/// 方式: 非公開 framework **DisplayServices** を dlopen し 1 シンボルだけ解決する
/// （新規 cinterop 不要・`AmbientLight` と同じ安全側契約）。display id は
/// `CGGetActiveDisplayList` から **内蔵ディスプレイ**（`CGDisplayIsBuiltin`）を 1 個選ぶ。
/// 輝度は 0.0..1.0 の正規化値（実測 0.539 等・プレフライト 2027-01-03）。
///
/// **読み取り専用運用**（D-34 約束）: `DisplayServicesSetBrightness` は解決しない・叩かない。
/// 輝度そのものを書き換える機能は対象外。
///
/// 安全側契約: dlopen/シンボル失敗、内蔵ディスプレイ不在（クラムシェル外部のみ等）は
/// null / `isAvailable=false`。落とさない・警告 1 回。
///
/// 判定 policy（NEAR_MAX 等）は core `ManualBrightness`、結線は shell の役目（D-7/D-11 境界）。
class DisplayBrightnessReader {
    private var frameworkHandle: CPointer<out CPointed>? = null
    private var getBrightness: CPointer<GetBrightnessFn>? = null
    private var builtinDisplayId: UInt? = null
    private var builtinResolved = false
    private var warningLogged = false

    /// シンボルロードまで成立したか（demo 検査用・内蔵ディスプレイ実在と切り分けるため internal）。
    internal val symbolsOk: Boolean
        get() = ensureLoaded()

    /// 輝度が読めるか（シンボル + 内蔵ディスプレイ実在）。外部ディスプレイのみの環境は false が正常。
    val isAvailable: Boolean
        get() = ensureLoaded() && builtinId() != null

    /// 現在輝度 0.0..1.0。読取不能は null。
    fun currentBrightness(): Double? {
        if (!ensureLoaded()) return null
        val id = builtinId() ?: return null
        return memScoped {
            val out = alloc<FloatVar>()
            val rc = getBrightness?.invoke(id, out.ptr) ?: return@memScoped null
            if (rc == 0) out.value.toDouble() else null
        }
    }

    /// DisplayServices を遅延ロード（シンボル 1 個だけ・失敗は警告 1 回）。
    private fun ensureLoaded(): Boolean {
        if (getBrightness != null) return true
        if (frameworkHandle == null) {
            frameworkHandle = dlopen(DISPLAY_SERVICES_PATH, RTLD_LAZY)
            if (frameworkHandle == null) {
                warnOnce("DisplayServices を開けない（OS バージョンで消えた?）・輝度機能 OFF")
                return false
            }
        }
        getBrightness = dlsym(frameworkHandle, "DisplayServicesGetBrightness")
            ?.reinterpret<GetBrightnessFn>()
        if (getBrightness == null) {
            warnOnce("DisplayServicesGetBrightness 解決失敗・輝度機能 OFF")
            return false
        }
        return true
    }

    /// 内蔵ディスプレイ id を 1 回だけ解決して cache（不在は null のまま再試行しない=クラムシェル固定運用）。
    private fun builtinId(): UInt? {
        if (!builtinResolved) {
            builtinResolved = true
            memScoped {
                val max = 16u // 実測でも十数個なので 16 で足りる
                val ids = allocArray<UIntVar>(max.toInt())
                val count = alloc<UIntVar>()
                count.value = 0u
                if (CGGetActiveDisplayList(max, ids, count.ptr) == 0) {
                    for (i in 0 until count.value.toInt()) {
                        val id = (ids + i)!!.pointed.value
                        if (CGDisplayIsBuiltin(id) != 0) {
                            builtinDisplayId = id
                            break
                        }
                    }
                }
            }
        }
        return builtinDisplayId
    }

    private fun warnOnce(message: String) {
        if (warningLogged) return
        warningLogged = true
        println("$TAG $message")
    }

    private companion object {
        const val TAG = "brightness"
        const val DISPLAY_SERVICES_PATH = "/System/Library/PrivateFrameworks/DisplayServices.framework/DisplayServices"
    }
}

private typealias GetBrightnessFn = CFunction<(UInt, CPointer<FloatVar>?) -> Int>
