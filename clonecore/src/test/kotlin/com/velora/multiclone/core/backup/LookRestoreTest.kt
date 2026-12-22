package com.velora.multiclone.core.backup

import org.junit.Assert.assertEquals
import org.junit.Test

class LookRestoreTest {
    private fun t(pkg: String, slot: Int, color: Int? = null, pin: Long? = null) = LookRestore.Target(pkg, slot, color, pin)

    @Test
    fun pinTable() {
        data class Row(val name: String, val current: Map<String, Long>, val targets: List<LookRestore.Target>, val expectedOrder: List<String>)
        val rows = listOf(
            Row("nothing pinned anywhere", emptyMap(), listOf(t("a", 0), t("b", 0)), emptyList()),
            Row("backup pins on an empty phone keep backup order",
                emptyMap(), listOf(t("a", 0, pin = 7), t("b", 0, pin = 3)), listOf("b@0", "a@0")),
            Row("phone pins stay first, restored pins after",
                mapOf("x@0" to 1L, "y@1" to 2L), listOf(t("a", 0, pin = 1)), listOf("x@0", "y@1", "a@0")),
            Row("replace onto a pinned slot: backup says not pinned -> unpinned",
                mapOf("a@0" to 1L, "x@0" to 2L), listOf(t("a", 0, pin = null)), listOf("x@0")),
            Row("replace onto a pinned slot: backup pinned -> moves after the phone's other pins",
                mapOf("a@0" to 1L, "x@0" to 2L), listOf(t("a", 0, pin = 5)), listOf("x@0", "a@0")),
            Row("restored to another slot: slot key used",
                emptyMap(), listOf(t("a", 3, pin = 1)), listOf("a@3")),
            Row("equal backup seqs ordered by key",
                emptyMap(), listOf(t("b", 0, pin = 1), t("a", 0, pin = 1)), listOf("a@0", "b@0")),
        )
        for (r in rows) {
            val res = LookRestore.plan(r.current, r.targets)
            val order = res.pins.entries.sortedBy { it.value }.map { it.key }
            assertEquals(r.name, r.expectedOrder, order)
            assertEquals(r.name + " (unique seqs)", res.pins.size, res.pins.values.toSet().size)
        }
    }

    @Test
    fun colorTable() {
        val gold = 0xFFD4A017.toInt()
        val blue = 0xFF1E88E5.toInt()
        // target, expected stored color (null = cleared)
        val rows = listOf(
            t("a", 0, color = gold) to gold,
            t("b", 1, color = blue) to blue,
            t("c", 0, color = null) to null,
        )
        val res = LookRestore.plan(emptyMap(), rows.map { it.first })
        for ((target, expected) in rows) {
            if (expected == null) {
                assertEquals(target.key, true, target.key in res.clearColor)
                assertEquals(target.key, null, res.colors[target.key])
            } else {
                assertEquals(target.key, expected, res.colors[target.key])
                assertEquals(target.key, false, target.key in res.clearColor)
            }
        }
    }

    @Test
    fun manifestRoundTripTable() {
        val blue = 0xFF1E88E5.toInt() // negative as Int: must survive JSON
        // color, pinSeq
        val rows = listOf<Pair<Int?, Long?>>(null to null, blue to null, null to 4L, blue to 2L, 0x7F000000 to 1L)
        for ((color, pin) in rows) {
            val m = BackupManifest(
                appVersionName = "0.2.11", appVersionCode = 14, createdAt = 1L,
                device = BackupManifest.Device("m", "x", 35, "id"),
                clones = listOf(BackupManifest.Entry("com.example.app", 0, "App", "نام", color = color, pinSeq = pin)),
            )
            val e = BackupManifest.parse(m.toJson()).clones.single()
            assertEquals("color $color", color, e.color)
            assertEquals("pin $pin", pin, e.pinSeq)
            assertEquals("نام", e.customName)
        }
    }
}
