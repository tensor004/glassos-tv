#!/usr/bin/env python3
"""Second pass over Control Center for the Night Scene style (runs after apply_cc.py).

Usage: python3 apply_cc2.py <glassos source dir>
- the tiles are Liquid Glass (the same glass as the dock) instead of flat dark shapes
- Do Not Disturb, Sleep Timer, Ambient Mode and Power Off are gone; a volume bar and a brightness bar take their place
- the Wi-Fi tile shows the network name (asks for the location permission once, which Android needs for the name)
Every edit must match exactly once, so a changed source stops the build instead of being patched half way.
"""
import sys, os

root = sys.argv[1]
D = os.path.join(root, "app/src/main/java/io/github/abhishekkaisar/glassos")
path = os.path.join(D, "ControlCenter.kt")
s = open(path, encoding="utf-8").read()


def rep(old, new):
    global s
    n = s.count(old)
    if n != 1:
        sys.exit("PATCH FAILED in ControlCenter.kt: expected 1 match, found %d:\n%s" % (n, old))
    s = s.replace(old, new)


rep("import android.view.Gravity\n", "import android.view.Gravity\nimport android.view.KeyEvent\n")

# ---- a sun glyph for the brightness bar ----
rep("OPEN, BLUETOOTH, MEMORY, SPARKLE }", "OPEN, BLUETOOTH, MEMORY, SPARKLE, SUN }")
rep("            Glyph.BLUETOOTH -> {\n", """            Glyph.SUN -> {
                c.drawCircle(cx, cy, h * 0.34f, p)
                for (k in 0 until 8) {
                    val a = Math.toRadians(k * 45.0)
                    val ca = Math.cos(a).toFloat()
                    val sa = Math.sin(a).toFloat()
                    c.drawLine(cx + h * 0.58f * ca, cy + h * 0.58f * sa, cx + h * 0.88f * ca, cy + h * 0.88f * sa, p)
                }
            }
            Glyph.BLUETOOTH -> {
""")

# ---- CcButton: glass, and a slider mode ----
rep("private val pill: Boolean = false, private val dark: Boolean = false) : View(ctx) {",
    "private val pill: Boolean = false, private val dark: Boolean = false,\n               private val slider: Boolean = false) : View(ctx) {")

rep("    var progress = -1f\n        set(v) { if (field != v) { field = v; invalidate() } }\n", """    var progress = -1f
        set(v) { if (field != v) { field = v; invalidate() } }
    /** A slider tile reports its new position (0..1) when Left or Right is pressed on it. */
    var onProgress: ((Float) -> Unit)? = null
    private val glass = GlassPainter().apply {
        this.stroke = ctx.dp(0.9f)
        this.tint = 0.07f
        this.dark = 0.5f
        this.sheen = 0.1f
        this.highlight = 0.75f
        this.border = 0.2f
    }
    private val clipPath = Path()
""")

rep("""        rect.set(0f, 0f, w, h)
        val rad = h / 2f
        val rest = if (on) 0xB0707078.toInt() else if (current) 0xB3303034.toInt() else 0x99121316.toInt()
        fill.color = lerpColor(rest, 0xFAFFFFFF.toInt(), f)
        c.drawRoundRect(rect, rad, rad, fill)
        gl.style = Paint.Style.STROKE
        if (f < 0.99f) {
            gl.strokeWidth = dp(1.3f)
            gl.color = alphaOf(Color.WHITE, 0.30f * (1 - f))
            val hs = gl.strokeWidth / 2
            rect.inset(hs, hs)
            c.drawRoundRect(rect, rad - hs, rad - hs, gl)
        }
        gl.style = Paint.Style.FILL
        val col = lerpColor(Color.WHITE, 0xFF1C1C1E.toInt(), f)
""", """        rect.set(0f, 0f, w, h)
        val rad = h / 2f
        if (slider) { drawSlider(c, f, w, h, rad); return }
        glass.tint = if (on) 0.16f else 0.07f
        glass.draw(c, this, rect, rad)
        if (f > 0.01f) {
            fill.color = alphaOf(Color.WHITE, 0.94f * f)
            c.drawRoundRect(rect, rad, rad, fill)
        }
        val col = lerpColor(Color.WHITE, 0xFF1C1C1E.toInt(), f)
""")

rep("    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(cellW, size + labelH)\n", """    /** A volume or brightness bar in the Night Scene panel: a glass stadium filled with white up to [progress]. */
    private fun drawSlider(c: Canvas, f: Float, w: Float, h: Float, rad: Float) {
        glass.tint = 0.07f
        glass.draw(c, this, rect, rad)
        val p = progress.coerceIn(0f, 1f)
        c.save()
        clipPath.reset()
        clipPath.addRoundRect(rect, rad, rad, Path.Direction.CW)
        c.clipPath(clipPath)
        fill.color = alphaOf(Color.WHITE, 0.62f + 0.34f * f)
        c.drawRect(0f, 0f, w * p, h, fill)
        c.restore()
        if (f > 0.01f) {
            gl.style = Paint.Style.STROKE
            gl.strokeWidth = dp(2f)
            gl.color = alphaOf(Color.WHITE, f)
            val hs = gl.strokeWidth / 2
            rect.set(hs, hs, w - hs, h - hs)
            c.drawRoundRect(rect, rad - hs, rad - hs, gl)
            gl.style = Paint.Style.FILL
        }
        val ink = if (w * p > h * 0.78f) 0xFF1C1C1E.toInt() else Color.WHITE
        Glyphs.draw(c, glyph, h * 0.5f, h / 2f, h * 0.40f, ink, gl)
        gl.style = Paint.Style.FILL
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (slider && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            val d = if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -0.0625f else 0.0625f
            progress = (progress + d).coerceIn(0f, 1f)
            onProgress?.invoke(progress)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(cellW, size + labelH)
""")

# the square buttons use the glass too
rep("            fill.color = if (dark) lerpColor(0x99121316.toInt(), 0xFAFFFFFF.toInt(), f)\n                else alphaOf(Color.WHITE, rest + (0.97f - rest) * f)\n",
    "            if (dark) glass.draw(c, this, rect, rad)\n"
    "            fill.color = if (dark) alphaOf(Color.WHITE, 0.94f * f)\n                else alphaOf(Color.WHITE, rest + (0.97f - rest) * f)\n")
rep("alphaOf(Color.WHITE, (if (dark) 0.30f else 0.22f) * (1 - f))", "alphaOf(Color.WHITE, (if (dark) 0f else 0.22f) * (1 - f))")

# ---- ControlCenter: grid with bars, helpers, the new tile set ----
rep("    private fun nightGrid(pills: List<CcButton>, smalls: List<CcButton>): LinearLayout {\n",
    "    private fun nightGrid(pills: List<CcButton>, wide: List<CcButton>, smalls: List<CcButton>): LinearLayout {\n")
rep("        val sq = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false }\n",
    "        wide.forEach { b -> col.addView(b, LinearLayout.LayoutParams(-2, -2).apply { topMargin = pillGap }) }\n"
    "        val sq = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false }\n")

rep("    private var memButton: CcButton? = null\n", """    private var volButton: CcButton? = null

    private fun audioMgr() = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager

    private fun volLevel(): Float = try {
        val a = audioMgr()
        a.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) / a.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC).coerceAtLeast(1).toFloat()
    } catch (e: Throwable) { 0f }

    private fun setVolume(p: Float) {
        try {
            val a = audioMgr()
            val max = a.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
            a.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, Math.round(p * max), 0)
        } catch (e: Throwable) { }
    }

    /** Android 8.1 and later give the Wi-Fi name only to apps with the location permission; asked for once. */
    private fun requestWifiName() {
        val a = context as? android.app.Activity ?: return
        if (android.os.Build.VERSION.SDK_INT < 23 || NightStyle.askedLocation(context)) return
        if (a.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED) return
        NightStyle.setAskedLocation(context)
        a.requestPermissions(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION), 8)
    }

    private fun wifiName(): String {
        val n = Net.networkName(context)
        return if (n == "Wi-Fi") "Connected" else n
    }

    private fun slider(g: Glyph): CcButton {
        val b = CcButton(context, pillH, nightW, g, "", labelH = 0, pill = true, slider = true)
        b.id = View.generateViewId()
        return b
    }

    private var memButton: CcButton? = null
""")

rep("            timerButton?.let { b -> b.text = SleepTimer.remaining(context); b.on = b.text != null }\n",
    "            timerButton?.let { b -> b.text = SleepTimer.remaining(context); b.on = b.text != null }\n"
    "            volButton?.let { b -> if (!b.isFocused) b.progress = volLevel() }\n")

rep('            wifi.label = "Wi-Fi"; wifi.sub = Net.networkName(ctx); wifi.tint = blue\n            dnd.sub = "Off"\n            audio.sub = "Sound & output"\n            timer.sub = "Off"\n            power.label = "Power Off"; power.sub = "Screen Off"; power.tint = 0xFFFF453A.toInt()\n',
    '            requestWifiName()\n            wifi.label = "Wi-Fi"; wifi.sub = wifiName(); wifi.tint = blue\n            audio.sub = "Sound & output"\n')

rep("""            val ambient = tile(Glyph.SPARKLE, "Ambient Mode") { openStd(android.provider.Settings.ACTION_DREAM_SETTINGS) }
            ambient.sub = "Screensaver"; ambient.tint = 0xFFFFD60A.toInt()
            addCentered(nightGrid(listOf(wifi, bt, mem, dnd, audio, timer, ambient, power), listOf(fire, pads, gear, acc)))
""", """            val vol = slider(Glyph.SPEAKER)
            volButton = vol
            vol.progress = volLevel()
            vol.onProgress = { p -> setVolume(p) }
            val bright = slider(Glyph.SUN)
            bright.progress = Dimmer.level(ctx)
            bright.onProgress = { p -> Dimmer.set(ctx, p) }
            addCentered(nightGrid(listOf(wifi, bt, mem, audio), listOf(vol, bright), listOf(fire, pads, gear, acc)))
""")

open(path, "w", encoding="utf-8").write(s)

# ---- manifest: the location permission for the Wi-Fi name ----
mp = os.path.join(root, "app/src/main/AndroidManifest.xml")
m = open(mp, encoding="utf-8").read()
a = '    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />\n'
if m.count(a) != 1:
    sys.exit("PATCH FAILED in AndroidManifest.xml: ACCESS_NETWORK_STATE line not found exactly once")
m = m.replace(a, a + '    <uses-permission android:name="android.permission.ACCESS_FINE_LOCATION" />\n'
              '    <uses-feature android:name="android.hardware.location" android:required="false" />\n'
              '    <uses-feature android:name="android.hardware.location.gps" android:required="false" />\n')
open(mp, "w", encoding="utf-8").write(m)

print("Control Center, second pass: all edits applied")
