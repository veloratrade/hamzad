package com.velora.multiclone.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CopyProcessesTest {
    private val h = "com.velora.multiclone"

    @Test fun decodeTable() {
        val rows = listOf(
            "123\tp3\t8\tcom.whatsapp\tcom.whatsapp" to CopyProcesses.Entry(123, "p3", 8, "com.whatsapp", "com.whatsapp"),
            "9\tp1\t0\tcom.google.android.gms\tcom.google.android.gms.persistent" to CopyProcesses.Entry(9, "p1", 0, "com.google.android.gms", "com.google.android.gms.persistent"),
            "x\tp1\t0\ta\tb" to null,
            "1\tp1\tz\ta\tb" to null,
            "1\tp1\t0\t\tb" to null,
            "1\tp1\t0\ta" to null,
            "" to null,
        )
        for ((line, want) in rows) assertEquals(line, want, CopyProcesses.decode(line))
        val e = CopyProcesses.Entry(5, "p2", 3, "org.telegram.messenger", "org.telegram.messenger")
        assertEquals(e, CopyProcesses.decode(CopyProcesses.encode(e)))
    }

    @Test fun labels() {
        assertEquals("com.whatsapp@3", CopyProcesses.Entry(1, "p1", 3, "com.whatsapp", "com.whatsapp").label)
        assertEquals("com.whatsapp:push@3", CopyProcesses.Entry(1, "p1", 3, "com.whatsapp", "com.whatsapp:push").label)
        assertEquals("com.a/other.proc@0", CopyProcesses.Entry(1, "p1", 0, "com.a", "other.proc").label)
    }

    @Test fun mergeKeepsOrderDedupesAndCaps() {
        val a = CopyProcesses.Entry(1, "p0", 0, "a", "a")
        val b = CopyProcesses.Entry(2, "p1", 0, "b", "b")
        val m1 = CopyProcesses.merge(emptyList(), listOf(a, b))
        assertEquals(2, m1.size)
        val m2 = CopyProcesses.merge(m1 + "garbage", listOf(b, CopyProcesses.Entry(3, "p2", 1, "c", "c")))
        assertEquals(listOf(1, 2, 3), m2.map { CopyProcesses.decode(it)!!.pid })
        val many = (1..400).map { CopyProcesses.Entry(it, "p$it", 0, "x", "x") }
        val capped = CopyProcesses.merge(emptyList(), many)
        assertEquals(CopyProcesses.MAX_ENTRIES, capped.size)
        assertEquals(400, CopyProcesses.decode(capped.last())!!.pid)
    }

    @Test fun appForNewestWins() {
        val lines = listOf(
            CopyProcesses.encode(CopyProcesses.Entry(7, "p1", 0, "old.app", "old.app")),
            CopyProcesses.encode(CopyProcesses.Entry(8, "p2", 0, "b", "b")),
            CopyProcesses.encode(CopyProcesses.Entry(7, "p4", 2, "new.app", "new.app")),
        )
        assertEquals("new.app", CopyProcesses.appFor(7, lines)!!.packageName)
        assertNull(CopyProcesses.appFor(99, lines))
    }

    @Test fun reportLines() {
        val map = listOf(CopyProcesses.encode(CopyProcesses.Entry(100, "p1", 3, "com.whatsapp", "com.whatsapp")))
        val text = CopyProcesses.reportLines(h, listOf(
            CopyProcesses.Running("$h:p10", 200, 400),
            CopyProcesses.Running("$h:p1", 100, 125),
            CopyProcesses.Running("$h:black", 50, 125),
            CopyProcesses.Running(h, 40, 125),
        ), map)
        val lines = text.lines()
        assertEquals("پردازش نسخه‌ها: ۲، در حالت کش (قابل بستن): ۱", lines[0])
        assertEquals(":p1  pid=100  importance=125  app=com.whatsapp@3", lines[1])
        assertEquals(":p10  pid=200  importance=400", lines[2])
        assertEquals(3, lines.size)
        assertEquals("پردازش نسخه‌ها: ۰، در حالت کش (قابل بستن): ۰", CopyProcesses.reportLines(h, emptyList(), emptyList()))
    }

    @Test fun nativeCrashDigest() {
        // a tombstone-like protobuf: binary framing around the strings that matter
        val parts = listOf(
            "SIGSEGV", "\u0001\u0002", "Cause: null pointer dereference", "\u0000\u0005",
            "/data/app/~~x/com.google.android.webview-1/base.apk!libmonochrome_64.so", "\u0007",
            "Abort message: 'check failed'", "\u0003", "irrelevant text here", "\u0000",
            "/apex/com.android.runtime/lib64/bionic/libc.so", "\u0010",
            "/apex/com.android.runtime/lib64/bionic/libc.so", "\u0000", // duplicate
            "short", "\u0000", "ab.so",
        )
        val bytes = parts.joinToString("").toByteArray(Charsets.ISO_8859_1)
        val d = NativeCrash.digest(bytes)
        assertEquals(listOf(
            "SIGSEGV",
            "Cause: null pointer dereference",
            "/data/app/~~x/com.google.android.webview-1/base.apk!libmonochrome_64.so",
            "Abort message: 'check failed'",
            "/apex/com.android.runtime/lib64/bionic/libc.so",
        ), d)
        assertTrue(NativeCrash.digest(ByteArray(0)).isEmpty())
        assertEquals(5, NativeCrash.digest(ByteArray(100) { 'a'.code.toByte() } + bytes, max = 5).size.coerceAtMost(5))
    }

    @Test fun nativeFilesToDelete() {
        val names = listOf("native-20261223-1.txt", "native-20261223-2.txt", "native-20261223-3.txt", "native-20261223-4.txt", "exits.log")
        assertEquals(listOf("native-20261223-1.txt"), NativeCrash.filesToDelete(names))
    }

    @Test fun readableSummary() {
        assertEquals("com.whatsapp@3", NativeCrash.readableSummary("com.whatsapp@3".toByteArray()))
        assertNull(NativeCrash.readableSummary(null))
        assertNull(NativeCrash.readableSummary(ByteArray(0)))
        // 0.2.15 report: WebView wrote binary there ("159.0.8154.107" + raw bytes)
        val webview = byteArrayOf(0x0a, 0x0e) + "159.0.8154.107".toByteArray() + byteArrayOf(0x12, 0x28, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0b, 0x0c, 0x0e, 0x0f, 0x10)
        val s = NativeCrash.readableSummary(webview)!!
        assertEquals("159.0.8154.107", s)
        assertFalse(s.any { it.isISOControl() })
    }

    @Test fun exitLineWithApp() {
        val l = EngineRecovery.exitLine("t", "com.velora.multiclone:p3", 9, EngineRecovery.REASON_CRASH_NATIVE, 0, "crash", 100, null, "com.whatsapp@3")
        assertTrue(l, l.endsWith("«crash»  app=com.whatsapp@3"))
        val n = EngineRecovery.exitLine("t", "p", 9, EngineRecovery.REASON_LOW_MEMORY, 0, null, 400, null)
        assertFalse(n.contains("app="))
    }

    @Test fun reportSections() {
        val r = ErrorReport.build(emptyMap(), null, null, null, exits = "e", engineDeathLog = "", processes = "پردازش نسخه‌ها: ۱", nativeCrash = "")
        assertTrue(r.contains("== پردازش‌های نسخه‌ها ==\nپردازش نسخه‌ها: ۱"))
        assertTrue(r.contains("== آخرین کرش بومی ==\n(کرش بومی ثبت نشده)"))
        assertTrue(r.indexOf("پردازش‌های نسخه‌ها") < r.indexOf("لاگ لحظه‌ی توقف موتور"))
        assertFalse(ErrorReport.build(emptyMap(), null, null, null, exits = "e").contains("آخرین کرش بومی"))
    }
}
