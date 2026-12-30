package com.retainpdf.android

import com.retainpdf.android.data.GlossaryEntry
import com.retainpdf.android.data.AddTermResult
import com.retainpdf.android.data.appendGlossaryEntry
import java.sql.DriverManager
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

    @Test fun appendReadsLatestEntriesAndNeverReplacesAnExistingTerm() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val sql = JdbcSql(connection)
            sql.exec("CREATE TABLE glossaries(glossary_id TEXT, entries_json TEXT, updated_at TEXT)")
            val latest = """[{"source":"old","custom":{"pattern":12},"context":"desktop"}]"""
            sql.exec("INSERT INTO glossaries VALUES ('a', ?, 'before'), ('b','[]','before')", listOf(latest))
            val new = GlossaryEntry("test", "释义", "原句")
            assertEquals(AddTermResult.ADDED, sql.appendGlossaryEntry("a", new, "now"))
            val raw = sql.query("SELECT entries_json FROM glossaries WHERE glossary_id = 'a'").rows.single()[0] as String
            assertEquals(JSONArray(latest).getJSONObject(0).keySet(), JSONArray(raw).getJSONObject(0).keySet())
            assertEquals(12, JSONArray(raw).getJSONObject(0).getJSONObject("custom").getInt("pattern"))
            assertEquals("原句", JSONArray(raw).getJSONObject(1).getString("note"))
            assertEquals(AddTermResult.DUPLICATE, sql.appendGlossaryEntry("a", new.copy(source = "old"), "new"))
            assertEquals(listOf(listOf(raw, "now"), listOf("[]", "before")),
                sql.query("SELECT entries_json, updated_at FROM glossaries ORDER BY glossary_id").rows)
        }
    }

    @Test fun deletedAndUnsupportedGlossariesStayUntouched() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val sql = JdbcSql(connection)
            sql.exec("CREATE TABLE glossaries(glossary_id TEXT, entries_json TEXT, updated_at TEXT)")
            sql.exec("INSERT INTO glossaries VALUES ('a', '[42]', 'before')")
            val new = GlossaryEntry("test", "释义", "原句")
            assertEquals(AddTermResult.UNAVAILABLE, sql.appendGlossaryEntry("b", new, "now"))
            assertEquals(AddTermResult.UNAVAILABLE, sql.appendGlossaryEntry("a", new, "now"))
            assertEquals(listOf(listOf("a", "[42]", "before")), sql.query("SELECT * FROM glossaries").rows)
        }
    }
}
