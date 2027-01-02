package app.konpeto.konpetools.shell

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSRunLoop
import platform.Foundation.NSRunLoopCommonModes
import platform.Foundation.NSTimer
import platform.darwin.NSObject
import platform.darwin.sel_registerName

/**
 * `.common` モード明示登録の共有ヘルパ（重複調査 #3・2026-12-27）。
 *
 * 「`NSTimer.timerWithTimeInterval` + `NSRunLoop.currentRunLoop.addTimer(…, NSRunLoopCommonModes)`」
 * の 2 行イディオムが 4 箇所に重複していた（D-1 / F2 / S2 で別々に書いた産物）。
 * **メニューを開いている間・モーダル開期中も発火を止めない**意図はすべて同一で、
 * 正 Swift の `RunLoop.main.add(timer, forMode: .common)` 相当（kb-kotlin-native-appkit.md §6 の
 * main スレッド前提も同じ）。ここを通せば登録漏れ（default mode 化）を防げる。
 *
 * 前提: **main スレッドで呼ぶこと**（現在の RunLoop = main RunLoop に張る）。
 */
@OptIn(ExperimentalForeignApi::class)
internal fun addCommonModeTimer(timer: NSTimer): NSTimer {
    NSRunLoop.currentRunLoop.addTimer(timer, NSRunLoopCommonModes)
    return timer
}

/** selector 名から .common 登録レピーティングタイマーを作る（[addCommonModeTimer] の糖衣）。
 *  `sel_registerName` は intern されるため、同じ名前は installTargetAction の SEL と同一。 */
@OptIn(ExperimentalForeignApi::class)
internal fun scheduleRepeatingCommonTimer(
    intervalSec: Double,
    target: NSObject,
    selectorName: String,
    repeats: Boolean = true,
): NSTimer = addCommonModeTimer(
    NSTimer.timerWithTimeInterval(intervalSec, target, sel_registerName(selectorName), null, repeats),
)

/** block 形レピーティングタイマーを生成して `.common` 登録（[addCommonModeTimer] の糖衣・重複調査 #8）。
 *  モジュールが Timer を自分の field で保持する形（外観 M1/M2 の poll）はこれを使う。 */
internal fun repeatingCommonTimer(intervalSec: Double, block: (NSTimer?) -> Unit): NSTimer =
    addCommonModeTimer(NSTimer.timerWithTimeInterval(intervalSec, repeats = true, block = block))
