// バインド層: スリープ防止アサーション（IOPMAssertion）の facade（K23-4 T4）。
// IOKit は非 UI のシステム呼びなので shell 散在ではなくここに寄せる（AGENTS 設計規則
// 「系呼びの境界」）。保持者はプレゼン runtime（稼働中だけ持つ・D-18 の意味は呼び出し側のまま）。
@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.bind.facade

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.IOKit.IOPMAssertionCreateWithName
import platform.IOKit.IOPMAssertionRelease
import platform.IOKit.kIOPMAssertionTypePreventUserIdleDisplaySleep
import platform.IOKit.kIOPMAssertionTypePreventUserIdleSystemSleep

/** IOPMAssertionLevel on（klib に定数が出ないため ABI 値。Swift の kIOPMAssertionLevelOn=1 と同値）。 */
private const val IOPM_LEVEL_ON: UInt = 1u

/** String から +1 所有の CFString を作る（呼び出し側が CFRelease する Create ルール。
 *  cinterop の char* 引数は String を直接渡せる — bind 既存口 Accessibility/PowerReader と同一作法）。 */
private fun cfString(value: String): CFStringRef? =
    CFStringCreateWithCString(null, value, kCFStringEncodingUTF8)

/**
 * アイドルスリープ/ディスプレイスリープ防止のアサーション対（`caffeinate -s`/`-d` 相当）。
 * [begin] は稼働開始時、[end] は停止時に対応するものだけ解放（二重解放しない・保持は本 object が持つ）。
 */
object BindSleepAssertion {
    private var systemAssertion: UInt = 0u
    private var displayAssertion: UInt = 0u

    /** システム+ディスプレイの 2 種を [reason] 理由で取得（取得失敗種は静かに素通し=ないものとして扱う）。 */
    fun begin(reason: String) {
        memScoped {
            val reasonRef = cfString(reason)
            val typeSys = cfString(kIOPMAssertionTypePreventUserIdleSystemSleep)
            val typeDisp = cfString(kIOPMAssertionTypePreventUserIdleDisplaySleep)
            val sysRef = alloc<UIntVar>()
            val dispRef = alloc<UIntVar>()
            if (IOPMAssertionCreateWithName(typeSys, IOPM_LEVEL_ON, reasonRef, sysRef.ptr) == 0) {
                systemAssertion = sysRef.value
            }
            if (IOPMAssertionCreateWithName(typeDisp, IOPM_LEVEL_ON, reasonRef, dispRef.ptr) == 0) {
                displayAssertion = dispRef.value
            }
            typeSys?.let { CFRelease(it) }
            typeDisp?.let { CFRelease(it) }
            reasonRef?.let { CFRelease(it) }
        }
    }

    /** 保持している分だけ解放（未取得=0 は触らない・end 多重呼び出しは安全側で無音）。 */
    fun end() {
        if (systemAssertion != 0u) {
            IOPMAssertionRelease(systemAssertion)
            systemAssertion = 0u
        }
        if (displayAssertion != 0u) {
            IOPMAssertionRelease(displayAssertion)
            displayAssertion = 0u
        }
    }
}
