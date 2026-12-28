// K23-4 T2 型確認: test binary で AppKit が link/headless 実行できるかの最小スモーク。
// 通れば ui/demo SelfTest の部品検査移管先をこの sourceSet にする（司会型確認・移管実体は次コミット）。
@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import platform.AppKit.NSButton
import platform.AppKit.NSMenu
import platform.AppKit.NSMenuItem

class ComponentsSmokeTest {
    /** NSApplication 起動なしで NSMenu/NSButton を組めること（= SelfTest 系検査が headless で回る前提）。 */
    @Test
    fun appKitHeadlessConstruction() {
        val menu = NSMenu()
        menu.addItem(NSMenuItem(title = "a", action = null, keyEquivalent = ""))
        assertEquals(1L, menu.numberOfItems)
        assertNotNull(NSButton())
    }
}
