package com.velora.multiclone.core

import com.velora.multiclone.core.CrashReports.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.2.18 automatic crash reports: pure parts, one table per rule. */
class CrashReportsTest {

    private val XIAOMI_SOE = """
        java.lang.StackOverflowError: stack size 8188KB
        	at top.niunaijun.blackbox.fake.service.IPackageManagerProxy${'$'}ResolveContentProvider.hook(IPackageManagerProxy.java:756)
        	at top.niunaijun.blackbox.fake.hook.ClassInvocationStub.invoke(ClassInvocationStub.java:120)
        	at java.lang.reflect.Proxy.invoke(Proxy.java:1006)
        	at android.content.pm.IPackageManager.resolveContentProvider(Unknown Source)
        	at android.app.ApplicationPackageManager.resolveContentProviderAsUser(ApplicationPackageManager.java:1700)
        	at android.app.ApplicationPackageManager.resolveContentProvider(ApplicationPackageManager.java:1690)
    """.trimIndent()

    private val WRAPPED = """
        java.lang.RuntimeException: Unable to start activity ComponentInfo{com.example/com.example.Main}: java.lang.IllegalStateException: user ali@gmail.com
        	at android.app.ActivityThread.performLaunchActivity(ActivityThread.java:3782)
        	at android.app.ActivityThread.handleLaunchActivity(ActivityThread.java:3922)
        Caused by: java.lang.IllegalStateException: user ali@gmail.com
        	at com.example.Main.onCreate(Main.java:42)
        	at com.example.Main${'$'}${'$'}ExternalSyntheticLambda3.run(D8${'$'}${'$'}SyntheticClass:0)
        	at android.app.Activity.performCreate(Activity.java:8595)
        	... 12 more
    """.trimIndent()

    // ---------------------------------------------------------------- signature

    @Test fun rootCauseTable() {
        data class Row(val name: String, val stack: String, val cls: String, val firstFrame: String?)
        val table = listOf(
            Row("plain", XIAOMI_SOE, "java.lang.StackOverflowError",
                "top.niunaijun.blackbox.fake.service.IPackageManagerProxy\$ResolveContentProvider.hook"),
            Row("caused by wins", WRAPPED, "java.lang.IllegalStateException", "com.example.Main.onCreate"),
            Row("no message", "java.lang.NullPointerException\n\tat a.b.C.d(C.java:1)", "java.lang.NullPointerException", "a.b.C.d"),
            Row("prefixed line", "uncaught: x\njava.lang.Error: boom\n\tat a.B.c(B.java:2)", "java.lang.Error", "a.B.c"),
            Row("frames only", "\tat a.B.c(B.java:2)", "", "a.B.c"),
            Row("empty", "", "", null),
        )
        for (r in table) {
            val (cls, frames) = CrashReports.rootCause(r.stack)
            assertEquals(r.name, r.cls, cls)
            assertEquals(r.name, r.firstFrame, frames.firstOrNull())
        }
    }

    @Test fun normalizeFrameTable() {
        val table = listOf(
            "a.B.c" to "a.B.c",
            "a.B\$\$ExternalSyntheticLambda3.run" to "a.B\$\$ExternalSyntheticLambda.run",
            "a.B\$\$ExternalSyntheticOutline0.m" to "a.B\$\$ExternalSyntheticOutline.m",
            "a.B.lambda\$onCreate\$0" to "a.B.lambda\$onCreate\$0".replace("lambda\$onCreate\$0", "lambda\$onCreate\$0"),
            "a.B\$Lambda\$12.run" to "a.B\$Lambda.run",
        )
        for ((frame, want) in table) assertEquals(frame, want, CrashReports.normalizeFrame(frame))
    }

    @Test fun signatureTable() {
        val other = XIAOMI_SOE.replace("756", "770").replace("1006", "1010")
        val msg = WRAPPED.replace("ali@gmail.com", "someone@else.org")
        val lambda = WRAPPED.replace("Lambda3", "Lambda7")
        val differentFrame = WRAPPED.replace("Main.onCreate", "Main.onResume")
        val differentClass = WRAPPED.replace("Caused by: java.lang.IllegalStateException", "Caused by: java.lang.IllegalArgumentException")
        // (a, b, same?)
        val table = listOf(
            Triple(XIAOMI_SOE, other, true),          // line numbers do not count
            Triple(WRAPPED, msg, true),               // messages do not count
            Triple(WRAPPED, lambda, true),            // generated class numbers do not count
            Triple(WRAPPED, differentFrame, false),
            Triple(WRAPPED, differentClass, false),
            Triple(XIAOMI_SOE, WRAPPED, false),
        )
        for ((i, row) in table.withIndex()) {
            val (a, b, same) = row
            val sa = CrashReports.signature(a); val sb = CrashReports.signature(b)
            assertTrue("row $i hex12", Regex("[0-9a-f]{12}").matches(sa))
            if (same) assertEquals("row $i", sa, sb) else assertNotEquals("row $i", sa, sb)
        }
        // the deep frames below SIG_FRAMES do not count
        val deep = XIAOMI_SOE + "\n\tat x.Y.z(Y.java:1)"
        assertEquals(CrashReports.signature(XIAOMI_SOE), CrashReports.signature(deep))
    }

    // ---------------------------------------------------------------- redaction

    @Test fun redactTable() {
        val table = listOf(
            "user ali.reza+1@gmail.com failed" to "user [email] failed",
            "Account {name=ali@x.ir, type=com.google}" to "Account {name=[account], type=com.google}",
            "Account {name=Ali Rezaei, type=com.whatsapp}" to "Account {name=[account], type=com.whatsapp}",
            "GET https://api.example.com/v1/users/123?token=abc failed" to "GET https://api.example.com/[…] failed",
            "content://com.android.contacts/contacts/42 denied" to "content://com.android.contacts/[…] denied",
            "call +989121234567 now" to "call [number] now",
            "imei 358240051111110 x" to "imei [number] x",
            "شماره ۰۹۱۲۱۲۳۴۵۶۷" to "شماره [number]",
            "host 192.168.1.20 down" to "host [ip] down",
            "id 3f9a2c4b5d6e7f80a1b2 end" to "id [hex] end",
            "open /storage/emulated/0/Download/Ali passport.pdf: ENOENT" to "open /storage/emulated/0/[file] passport.pdf: ENOENT",
            "open /sdcard/DCIM/IMG_1.jpg failed" to "open /sdcard/[file] failed",
            "username=ali.r password=hunter2" to "username=[redacted] password=[redacted]",
            // stack frames, line numbers, pids, versions stay
            "\tat a.B.c(B.java:756)" to "\tat a.B.c(B.java:756)",
            "process=com.whatsapp:p3 pid=12345 uid=10234" to "process=com.whatsapp:p3 pid=12345 uid=10234",
            "Hamzad 0.2.18 (21) API 35" to "Hamzad 0.2.18 (21) API 35",
            "/data/user/0/com.velora.multiclone/files/x" to "/data/user/0/com.velora.multiclone/files/x",
        )
        for ((input, want) in table) assertEquals(input, want, CrashReports.redact(input))
    }

    @Test fun clipTable() {
        val long = "a".repeat(100) + "b".repeat(100)
        val table = listOf(
            Triple("short", 10, "short"),
            Triple("exactly10!", 10, "exactly10!"),
        )
        for ((t, max, want) in table) assertEquals(want, CrashReports.clip(t, max))
        val c = CrashReports.clip(long, 60)
        assertEquals(60, c.length)
        assertTrue(c.startsWith("aaa")); assertTrue(c.endsWith("bbb")); assertTrue(c.contains("(cut)"))
    }

    // ---------------------------------------------------------------- OS skin

    @Test fun osSkinTable() {
        data class Row(val name: String, val manufacturer: String, val props: Map<String, String>, val want: String)
        val table = listOf(
            Row("HyperOS 2", "Xiaomi", mapOf("ro.mi.os.version.name" to "OS2.0", "ro.mi.os.version.incremental" to "OS2.0.6.0.VNCMIXM",
                "ro.miui.ui.version.name" to "V816"), "HyperOS OS2.0.6.0.VNCMIXM"),
            Row("HyperOS name only", "Xiaomi", mapOf("ro.mi.os.version.name" to "OS1.0"), "HyperOS OS1.0"),
            Row("MIUI 14", "Xiaomi", mapOf("ro.miui.ui.version.name" to "V14", "ro.build.version.incremental" to "V14.0.6.0.TMOMIXM"), "MIUI V14 (V14.0.6.0.TMOMIXM)"),
            // owner's Redmi Note 8 Pro: MIUI 12.5 on Android 11 (API 30), no HyperOS props
            Row("MIUI 12.5 Redmi Note 8 Pro", "Xiaomi", mapOf("ro.miui.ui.version.name" to "V125", "ro.build.version.incremental" to "V12.5.4.0.RGGMIXM"), "MIUI V125 (V12.5.4.0.RGGMIXM)"),
            Row("MIUI no V incremental", "Xiaomi", mapOf("ro.miui.ui.version.name" to "V125", "ro.build.version.incremental" to "eng.123"), "MIUI V125"),
            Row("One UI 8", "samsung", mapOf("ro.build.version.oneui" to "80000"), "One UI 8.0"),
            Row("One UI 6.1", "samsung", mapOf("ro.build.version.oneui" to "60100"), "One UI 6.1"),
            Row("One UI 5.1.1", "samsung", mapOf("ro.build.version.oneui" to "50101"), "One UI 5.1.1"),
            Row("One UI garbage", "samsung", mapOf("ro.build.version.oneui" to "x"), ""),
            Row("HarmonyOS", "HUAWEI", mapOf("hw_sc.build.platform.version" to "3.0.0", "ro.build.version.emui" to "EmotionUI_12.0.0"), "HarmonyOS 3.0.0"),
            Row("EMUI", "HUAWEI", mapOf("ro.build.version.emui" to "EmotionUI_13.0.0"), "EMUI 13.0.0"),
            Row("Honor MagicOS", "HONOR", mapOf("ro.build.version.magic" to "MagicOS_8.0", "ro.build.version.emui" to "EmotionUI_14.0.0"), "MagicOS 8.0"),
            Row("ColorOS", "OPPO", mapOf("ro.build.version.oplusrom" to "V14.0.0"), "ColorOS 14.0.0"),
            Row("realme UI via oplusrom", "realme", mapOf("ro.build.version.oplusrom" to "V14.0"), "realme UI 14.0"),
            Row("realme UI own prop", "realme", mapOf("ro.build.version.realmeui" to "V5.0"), "realme UI 5.0"),
            Row("OxygenOS", "OnePlus", mapOf("ro.build.version.oplusrom" to "V15.0.0"), "OxygenOS 15.0.0"),
            Row("old opporom", "OPPO", mapOf("ro.build.version.opporom" to "V7.1"), "ColorOS 7.1"),
            Row("Tecno HiOS", "TECNO", mapOf("ro.tranos.type" to "hios", "ro.tranos.version" to "14.0.0"), "HiOS 14.0.0"),
            Row("Infinix XOS", "INFINIX", mapOf("ro.tranos.type" to "xos", "ro.tranos.version" to "13.5.0"), "XOS 13.5.0"),
            Row("Transsion no type", "TECNO", mapOf("ro.tranos.version" to "13.0"), "Transsion OS 13.0"),
            Row("vivo OriginOS", "vivo", mapOf("ro.vivo.os.build.display.id" to "OriginOS_4"), "OriginOS 4"),
            Row("vivo Funtouch", "vivo", mapOf("ro.vivo.os.name" to "Funtouch", "ro.vivo.os.version" to "13.0"), "Funtouch 13.0"),
            Row("stock emulator", "Google", mapOf("ro.build.version.incremental" to "12345"), ""),
            Row("empty values", "Xiaomi", mapOf("ro.mi.os.version.name" to "  ", "ro.miui.ui.version.name" to ""), ""),
            Row("control chars cut", "Xiaomi", mapOf("ro.mi.os.version.name" to "OS2.0\n\u0007"), "HyperOS OS2.0"),
        )
        for (r in table) assertEquals(r.name, r.want, CrashReports.osSkin(r.props, r.manufacturer))
    }

    // ---------------------------------------------------------------- rate limit / decision

    @Test fun mayPostTable() {
        val now = 10 * CrashReports.DAY_MS
        val h = 60 * 60 * 1000L
        data class Row(val name: String, val sent: List<Long>, val want: Boolean)
        val table = listOf(
            // 0.2.20: abuse cap only, 30 new issues a day (default) / 60 comments
            Row("none yet", emptyList(), true),
            Row("29 today", List(29) { now - it * 1000 }, true),
            Row("30 today", List(30) { now - it * 1000 }, false),
            Row("30 but all older than a day", List(30) { now - CrashReports.DAY_MS - it * 1000 }, true),
            Row("30, one just outside the window", List(29) { now - it * 1000 } + (now - CrashReports.DAY_MS), true),
            Row("clock went back: future sends count", List(30) { now + h }, false),
            Row("very old future (>1 day ahead) ignored", List(30) { now + 2 * CrashReports.DAY_MS }, true),
        )
        for (r in table) assertEquals(r.name, r.want, CrashReports.mayPost(r.sent, now))
        assertEquals(30, CrashReports.MAX_NEW_PER_DAY)
        assertTrue(CrashReports.mayPost(List(59) { now - it }, now, CrashReports.MAX_COMMENTS_PER_DAY))
        assertFalse(CrashReports.mayPost(List(60) { now - it }, now, CrashReports.MAX_COMMENTS_PER_DAY))
    }

    @Test fun decideTable() {
        val now = 100 * CrashReports.DAY_MS
        val h = 60 * 60 * 1000L
        data class Row(val name: String, val open: Boolean, val updated: Long?, val mine: Long?, val want: Action)
        val table = listOf(
            Row("no open issue", false, null, null, Action.CREATE),
            Row("no open issue, posted before (closed since)", false, now - h, now - h, Action.CREATE),
            // 0.2.20: at most one comment per signature per hour
            Row("open, never touched", true, null, null, Action.COMMENT),
            Row("open, updated 2 days ago", true, now - 2 * CrashReports.DAY_MS, null, Action.COMMENT),
            Row("open, updated 10 min ago (other phone)", true, now - h / 6, null, Action.SKIP),
            Row("open, this phone posted 59 min ago", true, now - 3 * CrashReports.DAY_MS, now - h + 60_000, Action.SKIP),
            Row("open, exactly an hour", true, now - h, null, Action.COMMENT),
            Row("open, this phone posted 2 h ago", true, now - 3 * h, now - 2 * h, Action.COMMENT),
            Row("open, clock far back", true, now + 3 * CrashReports.DAY_MS, null, Action.COMMENT),
        )
        for (r in table) assertEquals(r.name, r.want, CrashReports.decide(r.open, r.updated, r.mine, now))
    }

    // ---------------------------------------------------------------- texts / pending

    private val device = CrashReports.Device("Xiaomi", "23129RAA4G", "15", 35, "HyperOS OS2.0.6.0")

    @Test fun pendingRedactsAndSigns() {
        val p = CrashReports.pending(WRAPPED, "---- t process=com.velora.multiclone\nmail me at bob@x.com",
            "com.example:p1", "main", "0.2.18", 21, 1234L)
        assertFalse(p.stack.contains("ali@gmail.com"))
        assertFalse(p.log.contains("bob@x.com"))
        assertEquals(CrashReports.signature(p.stack), p.sig)
        assertEquals(CrashReports.signature(WRAPPED), p.sig)
        assertEquals(1, p.count)
        val again = CrashReports.again(p, 2000L)
        assertEquals(2, again.count); assertEquals(2000L, again.time); assertEquals(p.stack, again.stack)
    }

    @Test fun encodeDecodeTable() {
        val base = CrashReports.pending(XIAOMI_SOE, "log", "com.velora.multiclone:p0", "main", "0.2.18", 21, 99L)
        val table = listOf(
            base,
            base.copy(log = ""),
            base.copy(process = "two\nlines", thread = "t\r1"),
            base.copy(stack = "x=y\nsig=zzz\n" + base.stack, count = 7),
            base.copy(kind = "anr", subject = "ANR in engine :black at A.b", pid = 4242),
            base.copy(kind = "nonfatal", subject = "two\nlines"),
        )
        for (p in table) {
            val back = CrashReports.decode(CrashReports.encode(p))
            val want = p.copy(process = p.process.replace('\n', ' '), thread = p.thread.replace('\r', ' '), subject = p.subject.replace('\n', ' '))
            assertEquals(want, back)
        }
        val bad = listOf("", "v=2\nsig=abcdefabcdef\ntime=1", "garbage", CrashReports.encode(base).replace("sig=" + base.sig, "sig=nothex"))
        for (b in bad) assertNull(b, CrashReports.decode(b))
    }

    @Test fun titleAndBodies() {
        val p = CrashReports.pending(XIAOMI_SOE, "", "com.whatsapp:p2", "main", "0.2.18", 21, 1L)
        val t = CrashReports.title(p)
        assertEquals("[crash] StackOverflowError at IPackageManagerProxy\$ResolveContentProvider.hook (sig ${p.sig})", t)
        val long = p.copy(stack = "java.lang.Error\n\tat " + "a".repeat(300) + ".b(X.java:1)")
        assertTrue(CrashReports.title(long).length <= 200)
        assertTrue(CrashReports.title(long).endsWith(CrashReports.titleMark(long.sig)))
        val body = CrashReports.issueBody(device, p, "2026-12-23 15:00:00")
        for (s in listOf("Xiaomi 23129RAA4G", "Android: 15 (API 35)", "HyperOS OS2.0.6.0", "Hamzad: 0.2.18 (21)", "hamzad-crash sig=${p.sig}", "StackOverflowError"))
            assertTrue(s, body.contains(s))
        assertFalse("no empty log section", body.contains("Crash log"))
        val noSkin = CrashReports.issueBody(device.copy(skin = ""), p, "t")
        assertTrue(noSkin.contains("- OS skin: -"))
        val c = CrashReports.commentBody(device, p, "t")
        assertTrue(c.contains(p.sig)); assertTrue(c.lines().size < 50)
        assertTrue(body.length < 65_000)
    }

    @Test fun toDropTable() {
        val now = 100 * CrashReports.DAY_MS
        fun p(sig: String, age: Long) = CrashReports.Pending(sig, now - age, "", "", "", 0, 1, "", "")
        val h = 60 * 60 * 1000L
        data class Row(val name: String, val list: List<CrashReports.Pending>, val drop: Set<String>)
        val many = (0 until 42).map { p("%012x".format(it), it * h) }
        val table = listOf(
            Row("nothing", emptyList(), emptySet()),
            Row("fresh ones kept", listOf(p("a", h), p("b", 2 * h)), emptySet()),
            Row("too old", listOf(p("a", 31 * CrashReports.DAY_MS), p("b", h)), setOf("a")),
            Row("over the cap (40): oldest go", many, setOf("%012x".format(40), "%012x".format(41))),
        )
        for (r in table) assertEquals(r.name, r.drop, CrashReports.toDrop(r.list, now))
    }

    // ---------------------------------------------------------------- 0.2.19

    @Test fun titleMatchesTable() {
        val sig = "0123456789ab"
        data class Row(val name: String, val title: String, val pr: Boolean, val sig: String, val want: Boolean)
        val table = listOf(
            Row("app title", "[crash] StackOverflowError at A.b (sig $sig)", false, sig, true),
            Row("ci self-test title", "[ci-selftest] 0.2.19 abcdef1 (sig $sig)", false, sig, true),
            Row("other signature", "[crash] X (sig 0123456789ac)", false, sig, false),
            Row("signature without the mark", "[crash] X $sig", false, sig, false),
            Row("pull request", "[crash] X (sig $sig)", true, sig, false),
            Row("prefix of a longer sig", "[crash] X (sig ${sig}cd)", false, sig, false),
            Row("bad signature asked", "[crash] X (sig )", false, "", false),
            Row("upper-case signature asked", "[crash] X (sig ABCDEF012345)", false, "ABCDEF012345", false),
        )
        for (r in table) assertEquals(r.name, r.want, CrashReports.titleMatches(r.title, r.pr, r.sig))
    }

    @Test fun labelsAndSearchTable() {
        val sig = "0123456789ab"
        assertEquals(listOf("crash", "sig-$sig"), CrashReports.labels(sig))
        // 0.2.20 labels by kind
        for (k in listOf("crash", "anr", "native", "killed", "nonfatal")) assertEquals(listOf(k, "sig-$sig"), CrashReports.labels(k, sig))
        assertEquals(listOf("crash", "sig-$sig"), CrashReports.labels("", sig))
        assertEquals("repo:veloratrade/hamzad-reports is:issue is:open in:title \"(sig $sig)\"", CrashReports.searchQuery(sig))
        data class Row(val name: String, val code: Int, val retry: Boolean)
        for (r in listOf(Row("validation (labels)", 422, true), Row("forbidden", 403, false),
            Row("unauthorized", 401, false), Row("not found", 404, false), Row("server", 500, false)))
            assertEquals(r.name, r.retry, CrashReports.retryWithoutLabels(r.code))
        data class L(val name: String, val got: List<String>, val want: Boolean)
        for (r in listOf(L("both", listOf("sig-$sig", "crash"), true), L("dropped", emptyList(), false),
            L("only crash", listOf("crash"), false), L("extra ok", listOf("crash", "sig-$sig", "x"), true)))
            assertEquals(r.name, r.want, CrashReports.labelsApplied(CrashReports.labels(sig), r.got))
    }

    @Test fun fileActionTable() {
        val h = 60 * 60 * 1000L
        data class Row(val name: String, val file: String, val size: Long, val age: Long, val want: CrashReports.FileAction)
        val table = listOf(
            Row("report", "0123456789ab.txt", 2_000, h, CrashReports.FileAction.READ),
            Row("report at the cap", "0123456789ab.txt", CrashReports.MAX_FILE_BYTES, h, CrashReports.FileAction.READ),
            Row("report over the cap", "0123456789ab.txt", CrashReports.MAX_FILE_BYTES + 1, h, CrashReports.FileAction.DELETE),
            Row("empty report", "0123456789ab.txt", 0, h, CrashReports.FileAction.DELETE),
            Row("not a signature", "notes.txt", 10, h, CrashReports.FileAction.DELETE),
            Row("fresh temp (another process writing)", "0123456789ab.4242.tmp", 10, 1_000, CrashReports.FileAction.KEEP),
            Row("stale temp", "0123456789ab.4242.tmp", 10, 2 * h, CrashReports.FileAction.DELETE),
            Row("temp from the future (clock)", "0123456789ab.4242.tmp", 10, -5 * h, CrashReports.FileAction.DELETE),
            Row("state", "sent.json", 100, h, CrashReports.FileAction.KEEP),
        )
        for (r in table) assertEquals(r.name, r.want, CrashReports.fileAction(r.file, r.size, r.age))
    }

    @Test fun logTailTable() {
        data class Row(val name: String, val text: String, val fromStart: Boolean, val max: Int, val want: String)
        val table = listOf(
            Row("whole small file", "a\nb\n", true, 100, "a\nb\n"),
            Row("cut first line dropped", "rtial line\nnext\nlast\n", false, 100, "next\nlast\n"),
            Row("no newline in a cut read", "abcdef", false, 100, ""),
            Row("over max: newest kept", "0123456789", true, 4, "6789"),
            Row("persian", "خط اول\nخط دوم", false, 100, "خط دوم"),
        )
        for (r in table) assertEquals(r.name, r.want, CrashReports.logTail(r.text, r.fromStart, r.max))
        assertTrue(CrashReports.LOG_TAIL_BYTES >= CrashReports.MAX_LOG_CHARS)
    }
}
