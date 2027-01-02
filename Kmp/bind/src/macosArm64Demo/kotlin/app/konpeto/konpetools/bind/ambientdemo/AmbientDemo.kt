package app.konpeto.konpetools.bind.ambientdemo

import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import app.konpeto.konpetools.bind.facade.AmbientLightReader
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import platform.osx.PROC_PIDTASKINFO
import platform.osx.proc_pidinfo
import platform.osx.proc_taskinfo
import platform.posix.fflush

/// M30 検査台: `AmbientLightReader`（BezelServices dlopen）の実機読み + リーク検査。
///
/// 検査項目:
/// 1. シンボルロードが成立するか（`symbols ok=`）。失敗=OS が非公開 API を消した/開けない。
/// 2. センサー実在（`available=`）と実 lux（`lux=`）。**センサー非搭載機は available=false が正常**
///    （バッテリー無し機の demo-ps と同じ「無しも結果」）。M30 プレフライトの判断材料はこの 2 行。
/// 3. イベント +1 の解放漏れ: 同一読みを loops 回して GC 後 resident 増分を測る（M24-c の門・
///    demo-ps の leakcheck と同じ形。解放漏れは 1 回 ~数百 B の積層として見える）。
///
/// 実行: `bash Kmp/bind/scripts/demo-ambientlight.sh`（`bindAmbientDemo` kexe）。
private const val TAG = "bind-ambient-demo"

@OptIn(ExperimentalForeignApi::class, NativeRuntimeApi::class)
fun main(args: Array<String>) {
    val reader = AmbientLightReader()
    val available = reader.isAvailable
    val first = reader.currentLux()
    println("$TAG available=$available lux=${first?.let { fmt1(it) } ?: "null"}")
    // シンボルロードの成否を独立に印字（available=false でも dlopen 成立なら ok=true・script の門）
    println("$TAG symbols ok=${reader.symbolsOk}")

    leakLoop(reader, args.firstOrNull()?.toIntOrNull() ?: 1000)
    fflush(null)
}

/// 同一読みを loops 回くり返し、GC.collect 前後の resident size 増分をログする
/// （demo-ps の leakcheck と同一手順・増分 <4MB で PASS）。
@OptIn(ExperimentalForeignApi::class, NativeRuntimeApi::class)
private fun leakLoop(reader: AmbientLightReader, loops: Int) {
    repeat(50) { reader.currentLux() } // 常駐域への暖機
    GC.collect()
    val before = residentSize()
    repeat(loops) { reader.currentLux() }
    GC.collect()
    val after = residentSize()
    val diffKb = (after - before) / 1024.0
    println("$TAG leakcheck loops=$loops resident ${before}B -> ${after}B diff=${fmt1(diffKb)}KB")
    println("$TAG leakcheck ${if (after - before < 4L * 1024 * 1024) "PASS" else "GROWTH-CHECK-REVIEW"}")
}

/// resident size の実測（byte）。自分のプロセスを proc_pidinfo(PROC_PIDTASKINFO) で見る（demo-ps 続投）。
@OptIn(ExperimentalForeignApi::class)
private fun residentSize(): Long = memScoped {
    val info = alloc<proc_taskinfo>()
    val rc = proc_pidinfo(
        platform.posix.getpid(), PROC_PIDTASKINFO, 0uL,
        info.ptr, sizeOf<proc_taskinfo>().toInt()
    )
    if (rc <= 0) -1L else info.pti_resident_size.toLong()
}

/// Double を小数 1 桁まで自前整形（K/N common に String.format は無い・kb-kotlin-native §3）。
private fun fmt1(v: Double): String {
    val scaled = (v * 10.0).toLong()
    return "${scaled / 10}.${kotlin.math.abs(scaled % 10)}"
}
