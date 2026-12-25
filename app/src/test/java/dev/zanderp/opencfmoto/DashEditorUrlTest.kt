package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Test

class DashEditorUrlTest {
    private fun query(pack: String?, resume: Boolean) = DashEditorActivity.pageUrl("es", pack, resume).substringAfter('?')

    @Test fun resumeOnlyWithUnsavedChanges() {
        assertEquals("lang=es", query(null, false))
        assertEquals("lang=es&pack=uno", query("uno", false))
        assertEquals("lang=es&pack=uno&resume=1", query("uno", true))
        assertEquals("lang=es&resume=1", query(null, true))
    }
}
