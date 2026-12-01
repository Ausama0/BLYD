package com.andrerinas.openheadunit.connection

import org.junit.Assert.*
import org.junit.Test

class P2pSessionOwnershipTest {
    @Test fun `system owner broadcast cannot adopt CarPlay group`() {
        val state = P2pSessionOwnership()
        state.start()
        state.observeCreatedGroup(true, "DIRECT-dp-carplay")
        assertFalse(state.owns(true, "DIRECT-dp-carplay"))
    }

    @Test fun `replacement group cannot be removed by old session`() {
        val state = P2pSessionOwnership()
        state.start()
        state.expect("DIRECT-aa-session")
        assertTrue(state.created(state.generation))
        assertTrue(state.owns(true, "DIRECT-aa-session"))
        assertFalse(state.owns(true, "DIRECT-dp-replacement"))
        assertFalse(state.owns(false, "DIRECT-aa-session"))
    }

    @Test fun `disabled P2P cancels pending retries until reenabled`() {
        val state = P2pSessionOwnership()
        state.start()
        val old = state.generation
        state.setEnabled(false)
        assertFalse(state.current(old))
        assertFalse(state.current(state.generation))
        state.setEnabled(true)
        assertTrue(state.current(state.generation))
        assertFalse(state.created(old))
    }

    @Test fun `exit cannot be undone by late callback or enable broadcast`() {
        val state = P2pSessionOwnership()
        state.start()
        val old = state.generation
        state.stop()
        state.setEnabled(true)
        assertFalse(state.current(old))
        assertFalse(state.current(state.generation))
        state.start()
        assertFalse(state.current(old))
        assertTrue(state.current(state.generation))
    }

    @Test fun `legacy group requires successful current create before adoption`() {
        val state = P2pSessionOwnership()
        state.start()
        state.expectSystemName()
        state.observeCreatedGroup(true, "DIRECT-system")
        assertFalse(state.owns(true, "DIRECT-system"))
        state.created(state.generation)
        state.observeCreatedGroup(true, "DIRECT-system")
        assertTrue(state.owns(true, "DIRECT-system"))
    }

    @Test fun `old group still being removed stays ours after a new name is expected`() {
        // removeGroup returns before the group is gone; a query in that window still sees it.
        val state = P2pSessionOwnership()
        state.start()
        state.expect("DIRECT-a1-old")
        state.created(state.generation)
        state.expect("DIRECT-b2-new")
        assertTrue(state.owns(true, "DIRECT-a1-old"))
        assertFalse(state.isCurrent("DIRECT-a1-old"))
        assertTrue(state.isCurrent("DIRECT-b2-new"))
        assertFalse(state.owns(true, "DIRECT-dp-carplay"))
    }

    @Test fun `group recorded by an earlier run stays ours but is not current`() {
        val state = P2pSessionOwnership("DIRECT-r9-lastrun")
        state.start()
        assertTrue(state.isCurrent("DIRECT-r9-lastrun"))
        state.expect("DIRECT-c3-now")
        assertTrue(state.owns(true, "DIRECT-r9-lastrun"))
        assertFalse(state.isCurrent("DIRECT-r9-lastrun"))
        assertFalse(state.owns(false, "DIRECT-r9-lastrun"))
    }

    @Test fun `adopted legacy name stays ours while a named group replaces it`() {
        val state = P2pSessionOwnership()
        state.start()
        state.expectSystemName()
        state.created(state.generation)
        state.observeCreatedGroup(true, "DIRECT-xy-Android_1234")
        state.expect("DIRECT-k4-BYD")
        assertTrue(state.owns(true, "DIRECT-xy-Android_1234"))
        assertFalse(state.isCurrent("DIRECT-xy-Android_1234"))
    }

    @Test fun `while a legacy create is pending no group is current`() {
        val state = P2pSessionOwnership()
        state.start()
        state.expect("DIRECT-k4-BYD")
        state.expectSystemName()
        assertTrue(state.owns(true, "DIRECT-k4-BYD"))
        assertFalse(state.isCurrent("DIRECT-k4-BYD"))
        assertFalse(state.isCurrent(null))
    }

    @Test fun `the same stable name expected again is one entry and stays current`() {
        val state = P2pSessionOwnership()
        state.start()
        repeat(20) { state.expect("DIRECT-s1-Stable") }
        state.expect("DIRECT-zz-other")
        state.expect("DIRECT-s1-Stable")
        assertTrue(state.isCurrent("DIRECT-s1-Stable"))
        assertTrue(state.owns(true, "DIRECT-zz-other"))
    }

    @Test fun `only the last eight names are remembered, the recorded one always`() {
        val state = P2pSessionOwnership("DIRECT-r0-recorded")
        state.start()
        val names = (1..P2pSessionOwnership.MAX_KNOWN_NAMES + 1).map { "DIRECT-n$it-group" }
        names.forEach { state.expect(it) }
        assertFalse(state.owns(true, names.first()))
        names.drop(1).forEach { assertTrue(it, state.owns(true, it)) }
        assertTrue(state.owns(true, "DIRECT-r0-recorded"))
    }

    @Test fun `stop keeps remembered names so a leftover group is still removable`() {
        val state = P2pSessionOwnership()
        state.start()
        state.expect("DIRECT-a1-old")
        state.stop()
        state.start()
        state.expectSystemName()
        assertTrue(state.owns(true, "DIRECT-a1-old"))
        assertFalse(state.owns(true, ""))
        assertFalse(state.owns(true, null))
    }
}
