package com.kladde.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileIdentityEditorStateTest {
    @Test
    fun openRequiresCurrentRouteAndDoesNotClobberActiveEditor() {
        var current = false
        val state = ProfileIdentityEditorState { current }

        assertFalse(state.open())
        assertNull(state.activeToken)

        current = true
        assertTrue(state.open())
        val firstToken = state.activeToken
        assertNotNull(firstToken)
        assertTrue(state.isCurrent(firstToken!!))

        assertFalse(state.open())
        assertTrue(state.isCurrent(firstToken))
    }

    @Test
    fun staleTokenCannotCloseOrValidateAfterReopen() {
        val state = ProfileIdentityEditorState { true }

        assertTrue(state.open())
        val firstToken = state.activeToken!!

        assertTrue(state.close(firstToken))
        assertNull(state.activeToken)
        assertFalse(state.isCurrent(firstToken))

        assertTrue(state.open())
        val secondToken = state.activeToken!!
        assertNotSame(firstToken, secondToken)

        assertFalse(state.isCurrent(firstToken))
        assertFalse(state.close(firstToken))
        assertTrue(state.isCurrent(secondToken))
        assertTrue(state.close(secondToken))
        assertNull(state.activeToken)
    }

    @Test
    fun staleTokenCannotCloseWhenRouteOrVaultIsNoLongerCurrent() {
        var current = true
        val state = ProfileIdentityEditorState { current }

        assertTrue(state.open())
        val token = state.activeToken!!

        current = false
        assertFalse(state.isCurrent(token))
        assertFalse(state.close(token))
        assertFalse(state.open())
        assertNotNull(state.activeToken)
    }
}
