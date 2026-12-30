/**
 * `:contract` ⇔ core のgolden一致（M26 P2-1・plan-presentation-wasm-dom §P2-1）。
 *
 * wasm フロント（`:web`）が読む EVT・語彙・上限は `:contract` の 1 本。サーバ実体は core 側
 * （`PresentationEvent` 等）。**片方だけ変えたらここで赤くなる**（core 製品コードは侵入しない —
 * test 専用依存で付き合わせている）。React 版 `shared.ts` ⇔ サーバの一致を人間＋検査台で守って
 * きた経緯の、機械版。
 */
package app.konpeto.konpetools.core

import app.konpeto.konpetools.contract.Evt
import app.konpeto.konpetools.contract.Limits
import app.konpeto.konpetools.contract.OnairKinds
import app.konpeto.konpetools.contract.ShareSignalTypes
import app.konpeto.konpetools.contract.ShareStates
import app.konpeto.konpetools.contract.Tokens
import app.konpeto.konpetools.contract.Themes
import app.konpeto.konpetools.contract.onairLabel
import app.konpeto.konpetools.core.api.PresentationEvent
import app.konpeto.konpetools.core.api.PresentationLimits
import app.konpeto.konpetools.core.api.PresentationOnairKind
import app.konpeto.konpetools.core.api.PresentationRandom
import app.konpeto.konpetools.core.api.PresentationShare
import app.konpeto.konpetools.core.api.PresentationShareState
import app.konpeto.konpetools.core.api.PresentationTheme
import app.konpeto.konpetools.core.api.presentationOnairLabel
import app.konpeto.konpetools.core.api.presentationShareSignalTypes
import kotlin.test.Test
import kotlin.test.assertEquals

class ContractGoldenTest {
    @Test
    fun EVTは全イベント同順一致() {
        assertEquals(PresentationEvent.ALL_IN_ORDER, Evt.ALL_IN_ORDER)
    }

    @Test
    fun 共有語彙が一致() {
        assertEquals(PresentationShareState.entries.map { it.rawValue }, ShareStates.ALL)
        assertEquals(presentationShareSignalTypes, ShareSignalTypes.ALL)
    }

    @Test
    fun 上映語彙とラベルが一致() {
        assertEquals(PresentationOnairKind.entries.map { it.rawValue }, OnairKinds.ALL)
        for ((kind, label) in presentationOnairLabel) {
            assertEquals(label, onairLabel(kind.rawValue), kind.rawValue)
        }
    }

    @Test
    fun 背景語彙が一致() {
        assertEquals(PresentationTheme.entries.map { it.rawValue }, listOf(Themes.DARK, Themes.LIGHT))
    }

    @Test
    fun 長さ上限が一致() {
        assertEquals(PresentationLimits.COMMENT, Limits.COMMENT)
        assertEquals(PresentationLimits.QUESTION, Limits.QUESTION)
        assertEquals(PresentationLimits.NICKNAME, Limits.NICKNAME)
        assertEquals(PresentationLimits.TOPIC_TITLE, Limits.TOPIC_TITLE)
        assertEquals(PresentationLimits.TOPIC_DETAIL, Limits.TOPIC_DETAIL)
        assertEquals(PresentationLimits.IDLE_NOTE, Limits.IDLE_NOTE)
        assertEquals(PresentationLimits.SUBTITLE, Limits.SUBTITLE)
    }

    @Test
    fun トークン長が一致() {
        assertEquals(PresentationRandom.TOKEN_BYTES, Tokens.BYTES)
    }

    @Test
    fun offShareの初期値が一致() {
        val coreOff = PresentationShare.OFF
        assertEquals(ShareStates.OFF, coreOff.state.rawValue)
        assertEquals(null, coreOff.kind?.rawValue)
        assertEquals("", coreOff.label)
        assertEquals(0L, coreOff.updatedAt)
    }
}
