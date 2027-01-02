package app.konpeto.konpetools.bind.brightnessdemo

import app.konpeto.konpetools.bind.facade.BindBrightnessKeys
import app.konpeto.konpetools.bind.facade.DisplayBrightnessReader
import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreFoundation.CFRunLoopGetMain
import platform.CoreFoundation.CFRunLoopRun
import platform.CoreFoundation.CFRunLoopStop
import platform.Foundation.NSTimer
import platform.posix.fflush

/// M2 検査台: 画面輝度 reader + 明るさキー tap（listen-only）の実機実測。
///
/// 検査項目:
/// 1. `DisplayBrightnessReader`: シンボルロード・内蔵ディスプレイ実在・実輝度（`brightness ok=` 行）。
/// 2. `BindBrightnessKeys.start`: tap が作れるか（**TCC 実態の初実測**・`tap ok=` 行）。
///    false でもプロセスは落ちない（安全側）。
/// 3. イベントストリーム: secs 秒あい間 runloop を回すので、その間 **brightness up/down キーを
///    実押し**すると systemDefined の keyCode/subType/deviceFlags/raw が印字される
///    （press/repeat/release の実値確定が main の目的・M2 plan 手順 1）。
///
/// 実行: `bash Kmp/bind/scripts/demo-brightness.sh [secs]`（既定 20 秒）。
/// dev shell の kexe は TCC 帰属が端末側になるので、`tap ok=false` のときは
/// .app 経由（shell 結線）での許可経路を確認すること（kb-signing-tcc の系譜）。
private const val TAG = "bind-brightness-demo"

@OptIn(ExperimentalForeignApi::class)
fun main(args: Array<String>) {
    val secs = args.firstOrNull()?.toIntOrNull() ?: 20
    val reader = DisplayBrightnessReader()
    println("$TAG symbols ok=${reader.symbolsOk} builtin=${reader.isAvailable} brightness=${reader.currentBrightness()}")
    fflush(null)

    var events = 0
    val ok = BindBrightnessKeys.start { e ->
        events++
        println("$TAG event n=$events keyCode=0x${e.keyCode.toString(16)} subType=${e.subType} flags=${e.deviceFlags} raw=0x${e.raw.toULong().toString(16)}")
        fflush(null)
    }
    println("$TAG tap ok=$ok（false=TCC 拒否/環境制約・安全側 OFF。$secs 秒間 key を実押ししてください）")
    fflush(null)
    if (!ok) return

    // secs 秒で runloop を抜ける（tap コールバックはこの runloop 上でメイン実行される）
    NSTimer.scheduledTimerWithTimeInterval(secs.toDouble(), repeats = false, block = { _ ->
        CFRunLoopStop(CFRunLoopGetMain())
    })
    CFRunLoopRun()
    BindBrightnessKeys.stop()
    println("$TAG done events=$events tap stopped=${!BindBrightnessKeys.isRunning}")
    fflush(null)
}
