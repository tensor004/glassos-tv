import sys
root = sys.argv[1]
p = root + "/app/src/main/java/io/github/abhishekkaisar/glassos/Setup.kt"
s = open(p).read()
a = "val tw = (panelW - dpi(68f) - dpi(28f) - (cols - 1) * dpi(18f)) / cols"
if s.count(a) != 1:
    print("PATCH FAILED in Setup.kt (grid width)"); sys.exit(1)
# The setup column has 90dp of padding on each side, so the tiles must fit panelW - 180dp (they were cut off at the right).
s = s.replace(a, "val tw = (panelW - dpi(180f) - dpi(28f) - dpi(8f) - (cols - 1) * dpi(18f)) / cols")
open(p, "w").write(s)
print("Setup grid width: applied")

# --- Home: the app lists wait for the opening screen ---
p = root + "/app/src/main/java/io/github/abhishekkaisar/glassos/HomeScreen.kt"
s = open(p).read()
a = "ui { if (token == appsToken) applyApps(list) }"
if s.count(a) != 1:
    print("PATCH FAILED in HomeScreen.kt (applyApps)"); sys.exit(1)
s = s.replace(a, "ui { Splash.whenIdle { if (token == appsToken) applyApps(list) } }")
open(p, "w").write(s)
print("Home: app lists wait for the opening screen")

# --- Two more icons for the settings categories (Apps: grid, About: info) ---
p = root + "/app/src/main/java/io/github/abhishekkaisar/glassos/ControlCenter.kt"
s = open(p).read()
a = "MEMORY, SPARKLE, SUN }"
if s.count(a) != 1:
    print("PATCH FAILED in ControlCenter.kt (Glyph enum)"); sys.exit(1)
s = s.replace(a, "MEMORY, SPARKLE, SUN, GRID, INFO }")
b = "            Glyph.SUN -> {\n"
if s.count(b) != 1:
    print("PATCH FAILED in ControlCenter.kt (Glyph draw)"); sys.exit(1)
s = s.replace(b, """            Glyph.GRID -> {
                for (i in 0..1) for (j in 0..1) {
                    val x = cx + (i - 0.5f) * h * 1.0f
                    val y = cy + (j - 0.5f) * h * 1.0f
                    r.set(x - h * 0.36f, y - h * 0.36f, x + h * 0.36f, y + h * 0.36f)
                    c.drawRoundRect(r, h * 0.14f, h * 0.14f, p)
                }
            }
            Glyph.INFO -> {
                c.drawCircle(cx, cy, h * 0.86f, p)
                c.drawLine(cx, cy - h * 0.06f, cx, cy + h * 0.46f, p)
                p.style = Paint.Style.FILL
                c.drawCircle(cx, cy - h * 0.38f, h * 0.085f, p)
                p.style = Paint.Style.STROKE
            }
""" + b)
open(p, "w").write(s)
print("Glyphs GRID and INFO added")

# --- No blink between the genie card and the app: no system transition, overlay stays until the app has drawn ---
p = root + "/app/src/main/java/io/github/abhishekkaisar/glassos/HomeScreen.kt"
s = open(p).read()
x = "val opts = from?.let { ActivityOptions.makeScaleUpAnimation(it, 0, 0, it.width, it.height).toBundle() }"
if s.count(x) != 1:
    print("PATCH FAILED in HomeScreen.kt (startFrom)"); sys.exit(1)
s = s.replace(x, x + " ?: ActivityOptions.makeCustomAnimation(ctx, 0, 0).toBundle()")
open(p, "w").write(s)
p = root + "/app/src/main/java/io/github/abhishekkaisar/glassos/HomeOverlay.kt"
s = open(p).read()
x = "try { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Throwable) { }"
y = "main.postDelayed(giveUp, APP_DRAW_MS)"
if s.count(x) != 1 or s.count(y) != 1:
    print("PATCH FAILED in HomeOverlay.kt"); sys.exit(1)
s = s.replace(x, "try { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), android.app.ActivityOptions.makeCustomAnimation(c, 0, 0).toBundle()) } catch (e: Throwable) { }")
s = s.replace(y, "main.postDelayed(giveUp, if (Genie.pending != null) 1700L else APP_DRAW_MS)")
open(p, "w").write(s)
print("No-blink launch: applied")

# --- The app never asks for location or media permission ---
base = root + "/app/src/main/java/io/github/abhishekkaisar/glassos/"
def patch(fname, old, new):
    p = base + fname
    s = open(p).read()
    if s.count(old) != 1:
        print("PATCH FAILED in %s: expected 1 match, found %d:\n%s" % (fname, s.count(old), old)); sys.exit(1)
    open(p, "w").write(s.replace(old, new))
patch("ControlCenter.kt", "        a.requestPermissions(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION), 8)\n", "        // (never asked: the Wi-Fi name stays \"Connected\" without the location permission)\n")
patch("ControlCenter.kt", "        NightStyle.setAskedLocation(context)\n", "        if (true) return\n        NightStyle.setAskedLocation(context)\n")
patch("Setup.kt", "        if (Build.VERSION.SDK_INT >= 23) a.requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), 7)\n", "        // (never asked: media access is not needed)\n")
patch("HomeScreen.kt", "            a.requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), 7)\n        }\n        blockHome(true)", "            // (never asked: media access is not needed)\n        }\n        blockHome(true)")
print("No location or media prompts: applied")

# --- The location permission is gone from the manifest (it was only for the Wi-Fi name, which is no longer asked for) ---
p = root + "/app/src/main/AndroidManifest.xml"
lines = open(p).read().split("\n")
keep = [l for l in lines if "ACCESS_FINE_LOCATION" not in l and "android.hardware.location" not in l]
if len(lines) - len(keep) < 1:
    print("PATCH FAILED in AndroidManifest.xml: no location lines found"); sys.exit(1)
open(p, "w").write("\n".join(keep))
print("Location permission removed from the manifest")

# --- Memory pill: press OK to clear apps running in the background ---
patch("ControlCenter.kt", 'val mem = tile(Glyph.MEMORY, "Memory") { memButton?.let { memInfo(it) } }', 'val mem = tile(Glyph.MEMORY, "Memory") { memButton?.let { cleanMemory(it) } }')
patch("ControlCenter.kt", "    private fun btState(): String? = try {", '''    /**
     * Stops the background processes of the apps you installed (not the ones that are on screen or playing, and not the
     * TV's own system apps), then shows how much memory came free.
     */
    private fun cleanMemory(b: CcButton) {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val before = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        b.sub = "Cleaning\\u2026"
        val pm = context.packageManager
        val self = context.packageName
        Thread {
            try {
                for (ai in pm.getInstalledApplications(0)) {
                    if (ai.packageName == self) continue
                    val isSystem = (ai.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0 &&
                        (ai.flags and android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                    if (isSystem) continue
                    try { am.killBackgroundProcesses(ai.packageName) } catch (e: Throwable) { }
                }
                Thread.sleep(900)
            } catch (e: Throwable) { }
            val after = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            val freed = Math.max(0L, (after.availMem - before.availMem) / (1024L * 1024L))
            b.post {
                b.sub = if (freed > 0) "Freed $freed MB" else "Already clean"
                b.progress = 1f - after.availMem / after.totalMem.toFloat()
                b.postDelayed({ memInfo(b) }, 3500)
            }
        }.apply { priority = Thread.MIN_PRIORITY; isDaemon = true }.start()
    }

    private fun btState(): String? = try {''')
p = root + "/app/src/main/AndroidManifest.xml"
s = open(p).read()
a = '    <uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />'
if s.count(a) != 1:
    print("PATCH FAILED in AndroidManifest.xml (boot permission line)"); sys.exit(1)
open(p, "w").write(s.replace(a, a + '\n    <uses-permission android:name="android.permission.KILL_BACKGROUND_PROCESSES" />\n    <uses-permission android:name="android.permission.REQUEST_DELETE_PACKAGES" />'))
print("Memory cleaning: applied")

# --- Remote shortcut buttons (Xiaomi PatchWall): every system home app on the TV is covered, not only Google's ---
patch("Platform.kt", """    fun stockHome(ctx: Context): String? =
        if (isFireTv(ctx)) FIRE_HOME else ANDROID_TV_HOMES.firstOrNull { installed(ctx, it) }""", """    fun stockHome(ctx: Context): String? =
        if (isFireTv(ctx)) FIRE_HOME else homePackages(ctx).firstOrNull()

    /**
     * The TV's own home apps: Google's launchers when installed, then every other system app that offers a Home screen
     * (Xiaomi's PatchWall and the like). Apps the user installed are never in this list.
     */
    fun homePackages(ctx: Context): List<String> {
        val out = ArrayList<String>()
        for (p in ANDROID_TV_HOMES) if (installed(ctx, p)) out.add(p)
        // Xiaomi's PatchWall does not always show up as a Home app, so its known packages are looked for by name.
        for (p in arrayOf("com.mitv.tvhome", "com.mitv.tvhome.atv", "com.mitv.tvhome.mitvplus", "com.xiaomi.mitv.tvhome", "com.xiaomi.mitv.launcher"))
            if (p !in out && installed(ctx, p)) out.add(p)
        try {
            for (ri in ctx.packageManager.queryIntentActivities(homeIntent(), 0)) {
                val ai = ri.activityInfo
                val pkg = ai.packageName
                if (pkg == ctx.packageName || pkg == "android" || pkg in out) continue
                // Settings, factory test and setup screens also declare Home, but they are not home screens: never cover them.
                if (pkg.contains("settings") || pkg.contains("factory") || pkg.contains("setup") || pkg.contains("provision") || pkg.contains("tvsettings")) continue
                if ((ai.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0) continue
                out.add(pkg)
            }
        } catch (e: Throwable) { }
        return out
    }""")
patch("Platform.kt", ".filter { it.packageName != ctx.packageName && it.packageName in ANDROID_TV_HOMES }", ".filter { it.packageName != ctx.packageName && it.packageName in homePackages(ctx) }")
patch("Platform.kt", "pkg != null && (if (isFireTv(ctx)) pkg == FIRE_HOME else pkg in ANDROID_TV_HOMES)", "pkg != null && (if (isFireTv(ctx)) pkg == FIRE_HOME else pkg in homePackages(ctx))")
patch("HomeWatcher.kt", '(pkg in Platform.ANDROID_TV_HOMES && cls.endsWith("MainActivity"))', '(Platform.isStockHomePkg(this, pkg) && Regex("(?i)(main|home|launcher|patchwall)").containsMatchIn(cls))')
p = root + "/app/src/main/AndroidManifest.xml"
s = open(p).read()
a = "    <application"
if s.count(a) != 1:
    print("PATCH FAILED in AndroidManifest.xml (application tag)"); sys.exit(1)
open(p, "w").write(s.replace(a, '''    <queries>
        <intent>
            <action android:name="android.intent.action.MAIN" />
            <category android:name="android.intent.category.HOME" />
        </intent>
        <package android:name="com.mitv.tvhome" />
        <package android:name="com.mitv.tvhome.atv" />
        <package android:name="com.mitv.tvhome.mitvplus" />
        <package android:name="com.xiaomi.mitv.tvhome" />
        <package android:name="com.xiaomi.mitv.launcher" />
    </queries>

''' + a))
print("Home apps of the TV are covered: applied")

# --- Cover the stock/PatchWall home faster: poll for the foreground change every 50 ms instead of 120 ms ---
patch("HomeWatcher.kt", "private const val POLL_MS = 120L", "private const val POLL_MS = 50L")
print("Faster home cover: applied")

# --- Android TV: after a boot, open GlassOS as soon as the system allows, not only when the stock home appears ---
patch("BootReceiver.kt", "if (!watcher && !Platform.isDefaultHome(context) && a != Intent.ACTION_LOCKED_BOOT_COMPLETED && !started && !HomeShare.mainResumed) {",
      "val fire = Platform.isFireTv(context)\n                if ((!watcher || !fire) && !Platform.isDefaultHome(context) && (!fire || a != Intent.ACTION_LOCKED_BOOT_COMPLETED) && (fire || Prefs(context).replaceHome) && !started && !HomeShare.mainResumed) {")
print("Early start after boot (Android TV): applied")

# --- Hide TV system clutter (Xiaomi system apps, updaters, disclaimers, Netflix observer) once; Hidden apps shows them again ---
patch("HomeScreen.kt", """            HomeShare.apps = list
            ui { Splash.whenIdle""", """            HomeShare.apps = list
            hideClutterOnce(list)
            ui { Splash.whenIdle""")
patch("HomeScreen.kt", """    private fun applyApps(list: List<AppEntry>) {""", """    /** One time per list of rules: apps nobody opens on purpose are put into Hidden apps. The user can show any of them again. */
    private fun hideClutterOnce(list: List<AppEntry>) {
        try {
            val sp = ctx.getSharedPreferences("glass_auto", Context.MODE_PRIVATE)
            if (sp.getBoolean("clutter1", false)) return
            val dock = prefs.dock?.toSet() ?: emptySet()
            val out = HashSet<String>()
            for (a in list) {
                if (a.pkg in dock) continue
                val l = a.label.lowercase().replace(" ", "")
                val p = a.pkg.lowercase()
                if (p.startsWith("com.xiaomi.") || p.startsWith("com.mitv.") || p.startsWith("com.duokan.") ||
                    l.contains("xiaomi") || l.contains("updater") || l.contains("disclaimer") ||
                    l.contains("netflixobserver") || l.contains("netfixobserver") || p.contains("netflix") && p.contains("observer"))
                    out.add(a.pkg)
            }
            if (out.isNotEmpty()) prefs.hidden = prefs.hidden + out
            sp.edit().putBoolean("clutter1", true).apply()
        } catch (e: Throwable) { }
    }

    private fun applyApps(list: List<AppEntry>) {""")
print("Hide clutter once: applied")


# --- Long-press menu on the Night dock: Back, Menu and keys belong to it while it is up ---
patch("HomeScreen.kt", "    fun onBack() {\n        when {\n", "    fun onBack() {\n        when {\n            night.busy -> night.back()\n")
patch("HomeScreen.kt", "        when {\n            night.prompt.isOpen -> night.prompt.close()\n            cc.isOpen -> cc.close()\n", "        when {\n            night.busy -> night.back()\n            night.prompt.isOpen -> night.prompt.close()\n            cc.isOpen -> cc.close()\n")
patch("HomeScreen.kt", "        val ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER\n        if (ok && eatOkUp) {", "        if (::night.isInitialized && night.active && night.handleKey(e)) return true\n        val ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER\n        if (ok && eatOkUp) {")
print("Dock menu hooks: applied")


# --- Boot: while GlassOS is starting itself after a boot, no cover window is put up in front of it (it took the remote's keys for seconds) ---
patch("HomeScreen.kt", "    @Volatile var mainResumed = false\n", "    @Volatile var mainResumed = false\n    /** When GlassOS started itself after a boot (elapsed realtime), until its home is resumed. */\n    @Volatile var bootStartAt = 0L\n    fun bootStarting() = bootStartAt != 0L && android.os.SystemClock.elapsedRealtime() - bootStartAt < 20000L\n")
patch("BootReceiver.kt", "                    started = true\n", "                    started = true\n                    HomeShare.bootStartAt = SystemClock.elapsedRealtime()\n")
patch("HomeWatcher.kt", "main.post { if (!HomeShare.mainResumed && redirectWanted()) HomeOverlay.show(this) }", "main.post { if (!HomeShare.mainResumed && !HomeShare.bootStarting() && redirectWanted()) HomeOverlay.show(this) }")
patch("MainActivity.kt", "        HomeShare.mainResumed = true\n", "        HomeShare.mainResumed = true\n        HomeShare.bootStartAt = 0L\n")
print("Boot without cover window: applied")

# --- Remote shortcut button pressed again quickly (PatchWall): the second cover is delayed, not dropped ---
patch("HomeWatcher.kt", "    private var lastRedirect = 0L\n", "    private var lastRedirect = 0L\n    private var homeFront = false\n    private var redirectPending = false\n")
patch("HomeWatcher.kt", "        if (t - lastRedirect < DEBOUNCE_MS) return\n        lastRedirect = t\n",
      "        val wait = DEBOUNCE_MS - (t - lastRedirect)\n        if (wait > 0) {\n            // Pressed again at once: cover it as soon as the pause ends, if a home screen is still in front.\n            if (!redirectPending) {\n                redirectPending = true\n                main.postDelayed({ redirectPending = false; if (homeFront) bringBack(why) }, wait + 30)\n            }\n            return\n        }\n        lastRedirect = t\n")
patch("HomeWatcher.kt", "private const val DEBOUNCE_MS = 1500L", "private const val DEBOUNCE_MS = 600L")
patch("HomeWatcher.kt", "        if (amazonHome) {\n            // After a boot Fire OS", "        if (sawEvent) homeFront = amazonHome\n        if (amazonHome) {\n            // After a boot Fire OS")
print("Quick repeat of the PatchWall button: applied")
