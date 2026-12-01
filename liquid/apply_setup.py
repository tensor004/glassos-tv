#!/usr/bin/env python3
"""Setup wizard in the macOS Setup Assistant style (runs after apply_night.py).

Usage: python3 apply_setup.py <glassos source dir>
- black screen, large white titles, white capsule buttons
- steps: name, Hello <name>, profile picture (12 preset pictures), country, weather city, permissions (usage access and
  display over other apps), done
- the Night Scene home is the default and the four drawn wallpapers are gone from the picker
Every edit must match exactly once, so a changed source stops the build instead of being patched half way.
"""
import sys, os

root = sys.argv[1]
D = os.path.join(root, "app/src/main/java/io/github/abhishekkaisar/glassos")


def edit(fname, pairs):
    path = os.path.join(D, fname)
    s = open(path, encoding="utf-8").read()
    for old, new in pairs:
        n = s.count(old)
        if n != 1:
            sys.exit("PATCH FAILED in %s: expected 1 match, found %d:\n%s" % (fname, n, old))
        s = s.replace(old, new)
    open(path, "w", encoding="utf-8").write(s)


# ---------- wallpapers and defaults ----------
edit("WallpaperStore.kt", [(
    '''    val scenes = listOf(
        "scene:desert" to "Night desert",
        "scene:ocean" to "Dusk ocean",
        "scene:aurora" to "Aurora",
        "scene:dark" to "Dark"
    ) + NightPhotos.ALL
''', "    val scenes = NightPhotos.ALL\n")])
edit("Prefs.kt", [('const val DEFAULT_SCENE = "scene:desert"', 'const val DEFAULT_SCENE = "scene:p-night"')])
edit("NightHome.kt", [('fun isOn(ctx: Context): Boolean = sp(ctx).getBoolean("on", false)',
                       'fun isOn(ctx: Context): Boolean = sp(ctx).getBoolean("on", true)')])

# ---------- Setup.kt ----------
S = []
S.append(("enum class Step { WELCOME, NAME, PHOTO,", "enum class Step { WELCOME, NAME, HELLO, CITY, PHOTO,"))
S.append(('''    private val flow = listOfNotNull(Step.WELCOME, Step.NAME, Step.PHOTO, Step.COUNTRY, Step.APPS, Step.PERMISSIONS,
        if (fireTv) null else Step.HOME, Step.DONE)''',
          '''    private val flow = listOf(Step.NAME, Step.HELLO, Step.PHOTO, Step.COUNTRY, Step.CITY, Step.PERMISSIONS, Step.DONE)'''))
S.append(('''    private val scrim = View(context).apply { setBackgroundColor(0x8C000000.toInt()) }
    private val panelW = Backdrop.screenW * 64 / 100
    private val panelH = Backdrop.screenH * 88 / 100
    val panel = GlassBox(context, dp(40f)).apply {
        glass.tint = 0.10f; glass.dark = 0.34f; glass.sheen = 0.08f; shadowAlpha = 0.5f
    }''', '''    private val scrim = View(context).apply { setBackgroundColor(Color.BLACK) }
    private val panelW = Backdrop.screenW
    private val panelH = Backdrop.screenH
    /** No glass here: the wizard is plain black, like the macOS Setup Assistant. */
    val panel: GlassBox = object : GlassBox(context, 0f) { override fun onDraw(c: Canvas) {} }'''))
S.append(("textSize = 30f; typeface = Fonts.medium; setTextColor(Color.WHITE); gravity = Gravity.CENTER",
          "textSize = 36f; typeface = Fonts.medium; setTextColor(Color.WHITE); gravity = Gravity.CENTER"))
S.append(("        col.setPadding(pad, dpi(26f), pad, dpi(22f))", "        col.setPadding(dpi(90f), dpi(44f), dpi(90f), dpi(40f))"))
S.append(("    private var keyText = \"\"\n", "    private var keyText = \"\"\n    private var city = \"\"\n"))
S.append(("        keyText = prefs.tmdbKey\n", "        keyText = prefs.tmdbKey\n        city = NightStyle.city(context)\n"))
S.append(('''    private fun show(s: Step) {
        step = s
''', '''    private fun show(s0: Step) {
        val s = if (s0 == Step.WELCOME && !single) Step.NAME else s0
        step = s
        title.textSize = if (s == Step.HELLO) 60f else 36f
        title.alpha = 1f
'''))
S.append(('''            Step.COUNTRY -> if (country != prefs.country)''',
          '''            Step.CITY -> if (city.trim() != NightStyle.city(context)) { NightStyle.setCity(context, city); home.night.refreshWeather(true) }
            Step.COUNTRY -> if (country != prefs.country)'''))
S.append(('''            Step.NAME -> nameStep()
''', '''            Step.NAME -> nameStep()
            Step.HELLO -> helloStep()
            Step.CITY -> cityStep()
'''))
# buttons
S.append(('''    private fun navButton(label: String, primary: Boolean = false, click: () -> Unit): RowView {
        val b = RowView(context, label).apply {
            id = View.generateViewId()
            titleView.gravity = Gravity.CENTER
            titleView.textSize = 18f
            if (primary) titleView.typeface = Fonts.medium
            onClick = click
        }
        nav.addView(b, LinearLayout.LayoutParams(dpi(164f), dpi(46f)).apply { leftMargin = dpi(8f); rightMargin = dpi(8f) })
        return b
    }''', '''    private fun navButton(label: String, primary: Boolean = false, click: () -> Unit): View {
        val b = MacButton(context, label, primary).apply {
            id = View.generateViewId()
            onClick = click
        }
        nav.addView(b, LinearLayout.LayoutParams(dpi(190f), dpi(50f)).apply { leftMargin = dpi(8f); rightMargin = dpi(8f) })
        return b
    }'''))
# name step wording, then the new steps
S.append(('''        title.text = "What is your name?"
        subtitle.text = "Shown on your profile in Control Center."''',
          '''        title.text = "What is your name?"
        subtitle.text = "GlassOS greets you with it."'''))
S.append(('''    private fun photoStep() {
        title.text = "Profile photo"''', '''    /** "Hello, Name" in large type, like the macOS Setup Assistant. */
    private fun helloStep() {
        val n = name.trim()
        title.text = if (n.isEmpty()) "Hello" else "Hello, $n"
        subtitle.text = "Nice to meet you. A few more things and your TV is ready."
        title.alpha = 0f
        title.animate().alpha(1f).setDuration(900).start()
        subtitle.alpha = 0f
        subtitle.animate().alpha(1f).setStartDelay(500).setDuration(700).start()
        navButton("Back") { back() }
        navButton("Continue", primary = true) { next() }.requestFocus()
    }

    private fun cityStep() {
        title.text = "Where is home?"
        subtitle.text = "Your city, for the weather on the home screen. Leave it empty to skip."
        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; clipChildren = false; clipToPadding = false }
        val field = Field(context, "City name")
        field.value = city
        box.addView(field, LinearLayout.LayoutParams(dpi(420f), dpi(46f)))
        val kb = Keyboard(context, digits = false) { k ->
            city = edit(city, k, 40)
            field.value = city
        }
        box.addView(kb, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dpi(12f) })
        body.addView(box, LayoutParams(-1, -2, Gravity.CENTER))
        if (!single) navButton("Back") { back() }
        val go = navButton(continueLabel(), primary = true) { next() }
        kb.firstKey()?.requestFocus()
        kb.downTo(go)
    }

    /** Twelve preset pictures (assets/night/avatar_1 to 12) in a round row; the choice is saved as the profile photo. */
    private fun photoStep() {
        title.text = "Choose a picture"
        subtitle.text = "Pick one for your profile. You can change it later in Settings."
        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; clipChildren = false; clipToPadding = false }
        val preview = AvatarPreview(context, dpi(120f))
        box.addView(preview, LinearLayout.LayoutParams(dpi(120f), dpi(120f)))
        val grid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; clipChildren = false; clipToPadding = false }
        grid.setPadding(0, dpi(6f), 0, dpi(6f))
        val rows = (0 until 2).map {
            LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; clipChildren = false; clipToPadding = false }
                .also { r -> grid.addView(r, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dpi(6f) }) }
        }
        box.addView(grid, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dpi(24f) })
        body.addView(box, LayoutParams(-1, -2, Gravity.CENTER))
        val size = dpi(66f)
        val choices = ArrayList<AvatarChoice>()
        for (n in 1..12) {
            val bmp = try {
                context.assets.open("night/avatar_$n.png").use { android.graphics.BitmapFactory.decodeStream(it) }
            } catch (e: Throwable) { null } ?: continue
            val a = AvatarChoice(context, size, bmp).apply { id = View.generateViewId() }
            a.onClick = {
                val f = File(context.cacheDir, "avatar_$n.png")
                try { if (!f.exists()) f.outputStream().use { o -> bmp.compress(Bitmap.CompressFormat.PNG, 100, o) } } catch (e: Throwable) { }
                photo = f; photoCleared = false
                choices.forEach { it.chosen = it === a }
                preview.bitmap = bmp
            }
            rows[(n - 1) / 6].addView(a, LinearLayout.LayoutParams(size, size).apply { leftMargin = dpi(7f); rightMargin = dpi(7f) })
            choices.add(a)
        }
        val current = Profile.photoFile(context).takeIf { it.exists() && !photoCleared }
        preview.bitmap = photo?.let { android.graphics.BitmapFactory.decodeFile(it.path) }
            ?: current?.let { android.graphics.BitmapFactory.decodeFile(it.path) }
        if (!single) navButton("Back") { back() }
        navButton(continueLabel(), primary = true) { next() }
        choices.firstOrNull()?.requestFocus()
    }

    private fun photoStepOld() {
        title.text = "Profile photo"'''))
# permissions: the two that matter, each opening Android's own settings screen
S.append(("""        subtitle.text = "GlassOS does not grant permissions by itself. You control each permission in Android settings."
""", """        subtitle.text = "Two permissions bring GlassOS back after the Home button."
"""))
S.append(("""            "Select a permission below and enable it in the TV's settings. You can skip any permission; the related feature will simply be limited.",
""", """            "Choose one, allow GlassOS in the TV's settings, then press Back to return here. You can skip both.",
"""))
S.append(("""        for (g in Grants.ALL) {
            val r = RowView(context, g.title).apply { isFocusable = false; isClickable = false }""",
          """        for (g in Grants.ALL.take(2)) {
            val r = RowView(context, g.title).apply { onClick = { openGrant(g) } }"""))
S.append(("box.addView(r, LinearLayout.LayoutParams(-1, dpi(34f)).apply { bottomMargin = dpi(3f) })",
          "box.addView(r, LinearLayout.LayoutParams(-1, dpi(52f)).apply { bottomMargin = dpi(8f) })"))
S.append(("""        navButton("Refresh status") { refreshGrants(); status.text = "Permission status refreshed." }
        navButton(if (single) "Close" else "Skip") { next() }.requestFocus()
    }
""", """        navButton(if (single) "Close" else "Continue", primary = true) { next() }
        grantRows.firstOrNull()?.second?.requestFocus()
    }

    /** Opens the Android settings screen where this permission is allowed. */
    private fun openGrant(g: Grants.Grant) {
        val i = if (g === Grants.ALL[0]) android.content.Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS)
            else android.content.Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                android.net.Uri.parse("package:" + context.packageName))
        try { context.startActivity(i) } catch (e: Throwable) {
            Toast.makeText(context, "Open Settings > Apps > Special app access and allow GlassOS.", Toast.LENGTH_LONG).show()
        }
    }
"""))
S.append(('r.valueView.text = if (ok) "✓  " + g.why else g.why', 'r.valueView.text = if (ok) "✓  Allowed" else "Allow"'))
S.append(("fun onReturned() { if (isOpen && step == Step.HOME) {", "fun onReturned() { if (isOpen && step == Step.PERMISSIONS) { refreshGrants(); invalidateDeep(panel) }\n        if (isOpen && step == Step.HOME) {"))
S.append(('        title.text = "You are all set"', '        title.text = if (prefs.name.isEmpty()) "You are all set" else "You are all set, ${prefs.name}"'))
# new views
S.append(('''    /** Step dots at the top of the panel. */''', '''    /** A macOS style capsule: white with black text (primary), or a dim capsule with white text that turns white on focus. */
    private class MacButton(ctx: Context, private val label: String, private val primary: Boolean) : View(ctx) {
        var onClick: (() -> Unit)? = null
        private val focus = FocusAnim(this, 1.07f) { invalidate() }
        private val rect = RectF()
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val t = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.medium; textAlign = Paint.Align.CENTER }
        init {
            isFocusable = true
            isClickable = true
            setOnClickListener { onClick?.invoke() }
        }
        override fun onFocusChanged(gained: Boolean, direction: Int, previous: Rect?) {
            super.onFocusChanged(gained, direction, previous)
            focus.set(gained)
        }
        override fun onDraw(c: Canvas) {
            val f = focus.amount
            rect.set(0f, 0f, width.toFloat(), height.toFloat())
            val r = height / 2f
            fill.color = if (primary) lerpColor(0xB3FFFFFF.toInt(), 0xFFFFFFFF.toInt(), f)
                else lerpColor(0x2EFFFFFF, 0xFFFFFFFF.toInt(), f)
            c.drawRoundRect(rect, r, r, fill)
            t.textSize = dp(18f)
            t.color = if (primary) 0xFF000000.toInt() else lerpColor(Color.WHITE, 0xFF000000.toInt(), f)
            c.drawText(label, width / 2f, height / 2f - (t.ascent() + t.descent()) / 2, t)
        }
    }

    /** A round preset picture: a white ring when chosen, and it grows when focused. */
    private class AvatarChoice(ctx: Context, private val size: Int, val bitmap: Bitmap) : View(ctx) {
        var chosen = false
            set(v) { field = v; invalidate() }
        var onClick: (() -> Unit)? = null
        private val focus = FocusAnim(this, 1.14f) { invalidate() }
        private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        init {
            isFocusable = true
            isClickable = true
            setOnClickListener { onClick?.invoke() }
            val sh = android.graphics.BitmapShader(bitmap, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP)
            val m = android.graphics.Matrix()
            m.setScale(size / bitmap.width.toFloat(), size / bitmap.height.toFloat())
            sh.setLocalMatrix(m)
            p.shader = sh
        }
        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(size, size)
        override fun onFocusChanged(gained: Boolean, direction: Int, previous: Rect?) {
            super.onFocusChanged(gained, direction, previous)
            focus.set(gained)
        }
        override fun onDraw(c: Canvas) {
            val r = size / 2f
            val f = focus.amount
            c.drawCircle(r, r, r - dp(5f), p)
            val a = maxOf(f, if (chosen) 1f else 0f)
            if (a > 0.01f) {
                ring.strokeWidth = dp(2.5f)
                ring.color = alphaOf(Color.WHITE, a)
                c.drawCircle(r, r, r - dp(1.5f), ring)
            }
        }
    }

    /** Step dots at the top of the panel. */'''))
edit("Setup.kt", S)
# ---------- opening screen, launcher icon colours ----------
edit("MainActivity.kt", [("        setContentView(home.root)\n", "        setContentView(home.root)\n        Splash.show(this)\n")])
sp = os.path.join(root, "app/src/main/res/values/styles.xml")
x = open(sp, encoding="utf-8").read()
if x.count('<color name="night">#FF05060C</color>') != 1:
    sys.exit("PATCH FAILED in styles.xml: night colour not found exactly once")
open(sp, "w", encoding="utf-8").write(x.replace('<color name="night">#FF05060C</color>', '<color name="night">#FF000000</color>'))
print("Setup wizard: all edits applied")
