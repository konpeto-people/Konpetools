// dlopen 最小ラッパ（重複調査 #2・2027-01-04）: DisplayBrightness / AmbientLight /
// BrightnessKeys の 3 ファサードが「開く → シンボル dlsym → 1 つでも無ければ false」の
// ボイラープレートを重複実装していたため集約。落とし穴（絶対パス・RTLD_LAZY・dlclose しない）
// の記録もこの 1 箇所に寄せる。
@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.bind.facade

import kotlinx.cinterop.CFunction
import kotlinx.cinterop.CPointed
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.reinterpret
import platform.posix.RTLD_LAZY
import platform.posix.dlopen
import platform.posix.dlsym

/**
 * dlopen で開いた framework ハンドル。**安全側契約**: 開けなければ [open] は null、シンボル
 * 未解決は null を返す（投げない）— 呼び出し側が「機能 OFF」を判断する。
 * **dlclose は意図的にしない**（常駐プロセスで開きっぱなしが安全・解決失敗後もハンドルは生かす）。
 * 非公開 framework（DisplayServices/BezelServices）や klib の型エクスポートが不安定な API（IOKit.hid）は
 * リンクではなく文字列参照で当たるため、パスは絶対パスで渡すこと。
 */
internal class DlLibrary private constructor(private val handle: CPointer<out CPointed>) {

    /** シンボル名を dlsym で引く。失敗 null（呼び出し側で OFF 判定）。 */
    fun symbol(name: String): CPointer<out CPointed>? = dlsym(handle, name)

    /** [name] を引いて [T]（CFunction 型 alias）へ reinterpret する一行で型解決。失敗 null。 */
    fun <T : CFunction<*>> function(name: String): CPointer<T>? = symbol(name)?.reinterpret<T>()

    internal companion object {
        /** [path] を RTLD_LAZY で開く。開けなければ null（OS バージョン消失等の安全側 OFF 判断材料）。 */
        fun open(path: String): DlLibrary? = dlopen(path, RTLD_LAZY)?.let { DlLibrary(it) }
    }
}

/// facade の一回だけ警告（重複調査 #1・AmbientLight/DisplayBrightness 共有）: 開けない・
/// シンボル解決失敗などの安全側 OFF 案内を**初回のみ**印字する（毎ポーリングのログ氾濫防止）。
/// 印字形式は統合元 `warnOnce` と同じ `println("$prefix $message")`。
internal class OneTimeWarn(private val prefix: String) {
    private var logged = false

    /** 未印字なら印字して 2 度と出さない。 */
    fun once(message: String) {
        if (logged) return
        logged = true
        println("$prefix $message")
    }
}
