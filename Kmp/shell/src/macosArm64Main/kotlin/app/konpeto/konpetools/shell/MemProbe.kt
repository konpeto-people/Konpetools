// M24 の一時的検査 `--mem-probe`（K23-4 T1 で ShellApplication.kt から移出・検査内容不変）。
// 経路別 footprint 増分の回帰器具（M24-b ゲート Δ≈0 / direct rebuild 対照）。M24 観測終了後
// K23-4 の追記監査で処置決定（当面据置）。自己検証専用コード（本番経路は呼ばない）。
@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.shell

import app.konpeto.konpetools.bind.facade.BindAccessibility
import app.konpeto.konpetools.core.api.HistoryStore
import app.konpeto.konpetools.ui.components.installTargetAction
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.value
import platform.AppKit.NSMenu
import platform.AppKit.NSMenuItem
import platform.posix.fflush

// MARK: - --mem-probe（M24 一時的局所化 probe・実履歴は触らない・終了自動）

/**
 * インタラクション経路をプロセス内で駆動し、経路ごとに **GC.collect 前後**の resident を
 * 取って per-回 増分を印字する（`memprobe <phase>: before→after (Δ/回=KB)`）。
 * GC 後 Δ≈0 → その経路は GC 回収可のごみ（高水位のみ）。GC 後も残る → **retention 源**
 * で確定、当該経路の保持構造（クロージャ/表）を深掘りする。
 * メニュー駆動は本番 menuNeedsUpdate と同一経路（`onMenuNeedsUpdate` フック）、
 * 記録は /tmp/konpe-mem-probe の使い捨て store、battery は読み取りのみ、窓は refresh のみ。
 */
@OptIn(kotlin.native.runtime.NativeRuntimeApi::class)
internal fun ShellApplication.runMemProbeAndQuit() {
    fun residentMB(): Double = memScoped {
        val info = alloc<platform.osx.proc_taskinfo>()
        val rc = platform.osx.proc_pidinfo(
            platform.posix.getpid(), platform.osx.PROC_PIDTASKINFO, 0uL,
            info.ptr, sizeOf<platform.osx.proc_taskinfo>().toInt(),
        )
        if (rc <= 0) -1.0 else info.pti_resident_size.toDouble() / 1048576.0
    }
    /** phys_footprint（footprint -p と同じ口径。malloc の自由済み未返却ページを除外できる）。
     *  task_vm_info の field 名は klib 実測に従う（無ければ resident のみで判定）。 */
    fun footprintMB(): Double = memScoped {
        val info = alloc<platform.darwin.task_vm_info_data_t>()
        val count = alloc<platform.darwin.mach_msg_type_number_tVar>()
        // TASK_VM_INFO_COUNT マクロは klib に生成されないため natural(4B) 数で等価計算
        count.value = (sizeOf<platform.darwin.task_vm_info_data_t>() / 4).toUInt()
        val kr = platform.darwin.task_info(
            platform.darwin.mach_task_self_, platform.darwin.TASK_VM_INFO.toUInt(),
            info.ptr.reinterpret(), count.ptr,
        )
        if (kr != 0) -1.0 else info.phys_footprint.toDouble() / 1048576.0
    }
    /** Kotlin ヒープ使用量 API は 2.4.21 に不在（実測）。fp/rss 分離で代替判定する。 */
    kotlin.native.runtime.GC.collect()
    var prev = footprintMB()
    fun mark(label: String, times: Int) {
        kotlin.native.runtime.GC.collect()
        val now = footprintMB()
        val kbPer = ((now - prev) * 1024.0 / times).toLong()
        println("$TAG memprobe $label: fp ${prev.toLong()}MB -> ${now.toLong()}MB / rss ${residentMB().toLong()}MB (GC後 Δ/回=${kbPer}KB)")
        prev = now
    }

    // A) メニュー開閉相当: 本番 menuNeedsUpdate と同一の rebuild 経路。
    //    **1 回ごとに Autoreleasepool で囲む**（本番は 1 runloop 反復=1 回でプールが空く。
    //    囲まない probe はプール溜め込みで線形増になる実測アリ=アーティファクト）
    //    3 バッチの Δ が線形 → **retention（無界リーク）**、収束 → ヒープ高水位（ページ返却問題）
    fun rebuildOnce() = kotlinx.cinterop.autoreleasepool { menuController.onMenuNeedsUpdate?.invoke() }
    repeat(5) { rebuildOnce() } // 暖機
    mark("warmup", 1)

    // A0) NSMenuItem 寿命の局所化: action 無し item を作って add→removeAll（AppKit/K-N 間
    //     item の alloc/free が返っているか。これが線形なら rebuild 全経路は読む必要が無い）
    val scratch = NSMenu()
    repeat(300) {
        kotlinx.cinterop.autoreleasepool {
            repeat(14) { i -> scratch.addItem(NSMenuItem(title = "t$i", action = null, keyEquivalent = "")) }
            scratch.removeAllItems()
        }
    }
    mark("nsMenuPlain×300", 300)

    // A1) target-action 機構の局所化: item 無し・installTargetAction の再登録 churn のみ
    //     （handler 表の同一名差し替えと class_addMethod スキップが本当に有界か）
    repeat(300) {
        kotlinx.cinterop.autoreleasepool {
            for (i in 1..14) installTargetAction(this@runMemProbeAndQuit, "konpeProbe$i:") { }
        }
    }
    mark("installAction×300", 300)

    // A0b) representedObject 添付の局所化: Kotlin String を `id` プロパティに強参照で貼る
    //     （K/N の逆ブリッジ被覆が item 解放後も table に残る疑いの確認）
    repeat(300) {
        kotlinx.cinterop.autoreleasepool {
            repeat(14) { i ->
                val mi = NSMenuItem(title = "t$i", action = null, keyEquivalent = "")
                mi.representedObject = "id$i"
                scratch.addItem(mi)
            }
            scratch.removeAllItems()
        }
    }
    mark("representedObject×300", 300)

    // A0c) submenu 付けの局所化: NSMenu(title:) 新造→submenu 添付→removeAll の churn
    //     （本番 rebuild は submenu NSMenu を毎回新造する・MenuKit:234）
    repeat(300) {
        kotlinx.cinterop.autoreleasepool {
            val parentItem = NSMenuItem(title = "s", action = null, keyEquivalent = "")
            val sub = NSMenu(title = "s")
            repeat(8) { j -> sub.addItem(NSMenuItem(title = "q$j", action = null, keyEquivalent = "")) }
            parentItem.submenu = sub
            scratch.addItem(parentItem)
            scratch.removeAllItems()
        }
    }
    mark("submenuChurn×300", 300)

    // A0d) tileIcon churn: 本番 rebuild は 12 個の lazy drawingHandler NSImage を毎回新造する
    //     （TileIcons.tileIcon → +imageWithSize:drawingHandler:。ブロック付き NSImage の
    //     生成→item 添付→removeAll で fp が上がるか＝元凶の本体確認）
    val tileVals = app.konpeto.konpetools.core.api.Tile.entries
    repeat(300) {
        kotlinx.cinterop.autoreleasepool {
            for (t in tileVals) {
                val mi = NSMenuItem(title = "tile", action = null, keyEquivalent = "")
                mi.image = app.konpeto.konpetools.ui.components.TileIcons.tileIcon(t)
                scratch.addItem(mi)
            }
            scratch.removeAllItems()
        }
    }
    mark("tileIconChurn×300", 300)

    // A2) 本番 menuNeedsUpdate と同一の rebuild 経路（A0/A1 が清白なら MenuKit/宣言側の残部件）
    repeat(300) { rebuildOnce() }
    mark("menuHookGated batch1×300（ゲート後 Δ≈0 が目標）", 300)
    repeat(300) { rebuildOnce() }
    mark("menuHookGated batch2×300", 300)
    repeat(300) { rebuildOnce() }
    mark("menuHookGated batch3×300", 300)

    // F) leaks 窓: churn 直後・GC 済みの定常状態で 45s 寝る。この間に司会が
    //    `leaks <pid>` を実行し、retained クラスと本数を直接読む（B/C/D のAttribution
    //    ノイズを跨がず、menuRebuild の保持本体を名指しする決定的一手）
    kotlin.native.runtime.GC.collect()
    println("$TAG memprobe LEAK-WINDOW pid=${platform.posix.getpid()}（25s・CF 修正後の leaks 再検査）")
    fflush(null)
    platform.posix.sleep(25u)
    mark("post-leak-window", 1)

    // A3) 宣言側 vs MenuKit 側の切り分け: menuNodes() を呼ばず、**同一リストを 300 回
    //     rebuild だけ**する。Δ≈0 → menuNodes() 構築（宣言・クロージャ・画像）側が元凶、
    //     Δ≈フルと同量 → MenuKit.rebuild の AppKit 接触面（removeAll/add/trampoline）側。
    val staticNodes = menuNodesSource?.invoke() ?: emptyList()
    repeat(300) { kotlinx.cinterop.autoreleasepool { menuController.rebuild(staticNodes) } }
    mark("rebuildStaticNodes×300", 300)

    // B) コピー記録相当: add ごとに history.json 全再エンコード+保存（正と同動作）
    val probeStore = HistoryStore(directory = "/tmp/konpe-mem-probe")
    probeStore.load()
    val junk = "x".repeat(300)
    repeat(200) { kotlinx.cinterop.autoreleasepool { probeStore.add("$junk-p$it") } }
    mark("record+save×200", 200)

    // C) 履歴窓 refresh（開いていなくても再結線される窓側更新経路）
    repeat(200) { kotlinx.cinterop.autoreleasepool { historyPanel.refresh() } }
    mark("historyRefresh×200", 200)

    // D) battery 表示更新（1s フォールバックと同経路）
    repeat(200) { kotlinx.cinterop.autoreleasepool { refreshBatteryStatus() } }
    mark("batteryRefresh×200", 200)

    // H) AX 経路 churn（タイル/ドラッグの高頻度面）: focusedWindowHandle+frame を自プロセスで
    //    回す。M24-c の明示解放導入後は **Δ/回 ≈0 が期待値**（attr CFString・AXValue・ハンドル
    //    すべて使い切りで解放されるはず）。KB 台残るなら別の CF 参照置き忘れ → leaks クラス
    //    分布で追跡。ハンドルは dispose して測る（していないと所有 +1 が乗って判定が濁る）。
    val ownPid = platform.posix.getpid().toInt()
    // 対象は TextEdit（窓を持つ確定対象・`open -g -e` で用意）→ 無ければ frontmost → 自プロセス。
    // 注意: demo bundle は TCC アクシビリティ未許可のためヒット 0 になりうる（成功 path の
    // 実測は権限を持つ本番 bundle で行う・TCC は bundle ID+署名 紐付）。
    val textEdit = platform.AppKit.NSRunningApplication
        .runningApplicationsWithBundleIdentifier("com.apple.TextEdit")
        .filterIsInstance<platform.AppKit.NSRunningApplication>().firstOrNull()
    val axPid = textEdit?.processIdentifier?.toInt()
        ?: platform.AppKit.NSWorkspace.sharedWorkspace.frontmostApplication?.processIdentifier?.toInt()
        ?: ownPid
    var hits = 0
    repeat(50) {
        val h = BindAccessibility.focusedWindowHandle(axPid)
        h?.frame()?.let { hits++ }
        h?.dispose()
    }
    println("$TAG memprobe axPid=$axPid 窓取得ヒット=$hits/50（0 なら権限/対象エラー・判定不可）")
    mark("axFocused+frame warmup×50", 1)
    repeat(400) {
        kotlinx.cinterop.autoreleasepool {
            val h = BindAccessibility.focusedWindowHandle(axPid)
            h?.frame()
            h?.dispose()
        }
    }
    mark("axFocused+frame×400", 400)

    // E) idle: GC 後に 3s 置いて fp が下がるか（K/N のページ返却の実挙動確認）
    kotlin.native.runtime.GC.collect()
    platform.posix.sleep(3u)
    mark("idle3s(after GC)", 1)

    // G) 段階 idle: GC を 1s ごとに繰り返して fp を毎秒追う。「GC.collect() 直後は高いが
    //     数秒で大幅に下がる」なら **ObjC 解放の遅延実行（cleaner 後追い）**が確定し、
    //     churn 中の mark は全部見かけ上盛れる（= mark 直後測定のアーティファクト）。
    println("$TAG memprobe idle-track start fp=${footprintMB().toLong()}MB")
    repeat(12) { i ->
        kotlinx.cinterop.autoreleasepool { }
        kotlin.native.runtime.GC.collect()
        platform.posix.usleep(1_000_000u)
        println("$TAG memprobe idle-track t+${i + 1}s fp=${footprintMB().toLong()}MB")
    }
    fflush(null)

    fflush(null)
    quit()
}
