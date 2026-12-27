package com.retainpdf.android

import com.retainpdf.android.data.GlossaryEntry
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GlossaryEntryTest {
    @Test fun editingOnlyOneFieldPreservesDesktopRulesEvenAfterReordering() {
        val entries = GlossaryEntry.decode(
            """[
                {"source":"DNA","target":"","note":"保留缩写","level":"preserve","match_mode":"exact","context":""},
                {"source":"band gap","target":"带隙","note":"材料术语","level":"canonical",
                 "match_mode":"case_insensitive","context":"半导体","metadata":{"revision":2}}
            ]""",
        )!!
        val result = JSONArray(GlossaryEntry.encode(listOf(entries[1].copy(target = "禁带宽度"), entries[0])))
        val term = result.getJSONObject(0)
        assertEquals("禁带宽度", term.getString("target"))
        assertEquals("材料术语", term.getString("note"))
        assertEquals("canonical", term.getString("level"))
        assertEquals("case_insensitive", term.getString("match_mode"))
        assertEquals("半导体", term.getString("context"))
        assertEquals(2, term.getJSONObject("metadata").getInt("revision"))
        assertEquals("preserve", result.getJSONObject(1).getString("level"))
    }

    @Test fun malformedRowsDoNotCausePartialWrites() {
        assertNull(GlossaryEntry.decode("""[{"source":"first"},42]"""))
        assertNull(GlossaryEntry.decode("""[{"new_source":"unsupported"}]"""))
        assertNull(GlossaryEntry.decode("broken"))
        assertEquals(emptyList<GlossaryEntry>(), GlossaryEntry.decode("[]"))
    }

    @Test fun newEntryUsesDesktopDefaults() {
        val result = JSONArray(GlossaryEntry.encode(listOf(GlossaryEntry("book", "书", "")))).getJSONObject(0)
        assertEquals("preferred", result.getString("level"))
        assertEquals("exact", result.getString("match_mode"))
    }
}
