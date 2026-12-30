package com.retainpdf.android

import com.retainpdf.android.ui.RetainDialogState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RetainDialogStateTest {
    @Test
    fun cancelLeavesDefaultDismissHandlerInCharge() {
        val state = RetainDialogState()
        state.dismiss()
        assertTrue(state.closing)
        state.dismiss { error("A late confirm must not replace cancel") }
        assertNull(state.finish())
        assertFalse(state.closing)
    }

    @Test
    fun confirmSurvivesRepeatedTapsAndDoesNotLeakIntoNextDismiss() {
        val state = RetainDialogState()
        var confirmations = 0
        state.dismiss { confirmations++ }
        state.dismiss()
        assertEquals(0, confirmations)
        state.finish()?.invoke()
        assertEquals(1, confirmations)
        state.dismiss()
        assertNull(state.finish())
    }
}
