package com.venusta.app.ui.entry

import org.junit.Assert.assertEquals
import org.junit.Test

class SharedEntryEditorTest {
    @Test fun `a joined member pays by default not the group owner`() {
        assertEquals("Sam", defaultSharedPayer(listOf("Robin", "Sam"), "Sam"))
    }

    @Test fun `the first member pays when the user is not in the group`() {
        assertEquals("Robin", defaultSharedPayer(listOf("Robin", "Sam"), "Alex"))
        assertEquals("Robin", defaultSharedPayer(listOf("Robin", "Sam"), null))
    }
}
