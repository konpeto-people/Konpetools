@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.shell.system

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.staticCFunction
import platform.darwin.dispatch_async_f
import platform.darwin.dispatch_get_main_queue
import kotlin.coroutines.CoroutineContext

/// **GCD main queue へ橋渡しする coroutine ディスパッチャ（K23-1）**。
///
/// 採用の根拠（2026-12-27 実測・gui-selftest `coroutinesSmoke` 二段構成）: NSApplication 手起動の
/// このアプリでは **GCD main queue を NSApp.run が回す runloop が確実にドレインする**（正 Swift
/// 時代から DispatchQueue.main が効いている事実）。その上に直接橋をかけるので復調保証が最も素直。
/// `Dispatchers.Main`（native 実装）もコンソール probe では手動ポンプで発火を確認したが、
/// NSApp.run 下での保証は main queue ドレインの事実に帰着するため、**実測済みの方を使う**判断。
/// 【実測陷阱】初期の「Main が発火しない」観測は誤診で、真因は **selftest が main queue
/// コールバック内で走っており、そのコールバックが drain を占有して入れ子ポンプが新規 item を
/// 空けない**ことだった（素の dispatch_async_f ですら不発。kb-kotlin-native §12）。
///
/// 注意: `runBlocking` からこのディスパッチャへ `withContext` してはいけない —
/// main スレッドが塞がり main queue がドレインされずデッドロックする（main queue の性質）。
/// launch（non-blocking）専用で使うこと。
object MainQueueDispatcher : CoroutineDispatcher() {
    override fun dispatch(context: CoroutineContext, block: Runnable) {
        // Runnable を StableRef で添付し、staticCFunction トランポリンで本体に戻す。
        val ref = StableRef.create(block).asCPointer()
        dispatch_async_f(
            dispatch_get_main_queue(),
            ref,
            staticCFunction { ptr: COpaquePointer? ->
                val stable = ptr!!.asStableRef<Runnable>()
                stable.get().run()
                stable.dispose() // 1 発限りの継続。実行後に必ず解放（リーク防止）
            },
        )
    }
}
