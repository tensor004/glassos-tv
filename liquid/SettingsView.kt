package io.github.abhishekkaisar.glassos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** The blurred scene of the home, darkened, as the settings background (black when there is none yet). */
private class BackdropFill : android.graphics.drawable.Drawable() {
    private val p = Paint(Paint.FILTER_BITMAP_FLAG)
    override fun draw(c: Canvas) {
        c.drawColor(Color.BLACK)
        val b = Backdrop.a.bmp
        if (b != null) c.drawBitmap(b, Backdrop.a.m, p)
        c.drawColor(0x8C000000.toInt())
    }
    override fun setAlpha(a: Int) {}
    override fun setColorFilter(f: android.graphics.ColorFilter?) {}
    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity() = android.graphics.PixelFormat.OPAQUE
}

/** One line in the settings list. [value] is the text on the right, [check] draws a selection mark instead. */
internal class SItem(
    val title: String,
    val sub: String? = null,
    val value: (() -> String)? = null,
    val check: (() -> Boolean)? = null,
    val thumb: String? = null,
    val action: () -> Unit
)

internal class SSection(val label: String?, val items: List<SItem>, val note: String? = null)

/** Round-cornered picture for a scene row. */
private class RoundThumb(ctx: Context, private val r: Float) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    var bitmap: Bitmap? = null
        set(v) {
            field = v
            paint.shader = v?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
            invalidate()
        }

    override fun onDraw(c: Canvas) {
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        val b = bitmap
        if (b == null) {
            paint.shader = null
            paint.color = 0x22FFFFFF
            c.drawRoundRect(rect, r, r, paint)
            return
        }
        val m = android.graphics.Matrix()
        val s = Math.max(width / b.width.toFloat(), height / b.height.toFloat())
        m.setScale(s, s)
        m.postTranslate((width - b.width * s) / 2f, (height - b.height * s) / 2f)
        paint.shader?.let { (it as BitmapShader).setLocalMatrix(m) }
        c.drawRoundRect(rect, r, r, paint)
    }
}

/** A big picture tile for a scene: vivid photo, name along the bottom, tick when chosen, white ring when focused. */
private class SceneTile(ctx: Context, val item: SItem, private val u: Float) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.medium; color = Color.WHITE; textSize = 26f * u }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.WHITE }
    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val m = android.graphics.Matrix()
    private val tick = Path()
    private var chosen = false
    var bitmap: Bitmap? = null
        set(v) {
            field = v
            paint.shader = v?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
            invalidate()
        }

    init {
        isFocusable = true
        isClickable = true
        // A little more colour and contrast than the stored photo, so small tiles read clearly.
        val cm = android.graphics.ColorMatrix()
        cm.setSaturation(1.3f)
        val k = 1.12f
        val ct = android.graphics.ColorMatrix(floatArrayOf(k, 0f, 0f, 0f, -18f, 0f, k, 0f, 0f, -18f, 0f, 0f, k, 0f, -18f, 0f, 0f, 0f, 1f, 0f))
        cm.postConcat(ct)
        paint.colorFilter = android.graphics.ColorMatrixColorFilter(cm)
        setOnClickListener { item.action() }
        refresh()
    }

    fun refresh() { chosen = item.check?.invoke() == true; invalidate() }

    override fun onFocusChanged(gained: Boolean, direction: Int, previous: Rect?) {
        super.onFocusChanged(gained, direction, previous)
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val r = 22f * u
        val pad = 5f * u
        rect.set(pad, pad, w - pad, h - pad)
        val b = bitmap
        if (b == null) {
            fillP.color = 0x22FFFFFF
            c.drawRoundRect(rect, r, r, fillP)
        } else {
            val s = Math.max(rect.width() / b.width, rect.height() / b.height)
            m.setScale(s, s)
            m.postTranslate(rect.left + (rect.width() - b.width * s) / 2f, rect.top + (rect.height() - b.height * s) / 2f)
            (paint.shader as BitmapShader).setLocalMatrix(m)
            c.drawRoundRect(rect, r, r, paint)
        }
        // Name on a soft shade along the bottom.
        c.save()
        val path = Path().apply { addRoundRect(rect, r, r, Path.Direction.CW) }
        c.clipPath(path)
        shade.shader = android.graphics.LinearGradient(0f, h - 78f * u, 0f, h, 0x00000000, 0xB8000000.toInt(), Shader.TileMode.CLAMP)
        c.drawRect(rect.left, h - 78f * u, rect.right, rect.bottom, shade)
        c.restore()
        c.drawText(item.title, rect.left + 20f * u, rect.bottom - 18f * u, text)
        if (chosen) {
            val d = 38f * u
            val cx = rect.right - 14f * u - d / 2f; val cy = rect.top + 14f * u + d / 2f
            fillP.color = 0xFF30D158.toInt()
            c.drawCircle(cx, cy, d / 2f, fillP)
            ring.strokeWidth = 4.5f * u; ring.strokeCap = Paint.Cap.ROUND; ring.strokeJoin = Paint.Join.ROUND
            tick.reset()
            tick.moveTo(cx - d * 0.24f, cy + d * 0.01f); tick.lineTo(cx - d * 0.05f, cy + d * 0.19f); tick.lineTo(cx + d * 0.26f, cy - d * 0.17f)
            c.drawPath(tick, ring)
        }
        if (isFocused) {
            ring.strokeWidth = 5f * u
            c.drawRoundRect(rect, r, r, ring)
        }
    }
}

/** The tick circle on the right of a choice row. */
private class Mark(ctx: Context) : View(ctx) {
    var on = false
        set(v) { field = v; invalidate() }
    var dark = false
        set(v) { field = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val cx = w / 2f
        val r = w / 2f - w * 0.08f
        if (on) {
            p.style = Paint.Style.FILL; p.color = 0xFF30D158.toInt()
            c.drawCircle(cx, cx, r, p)
            p.style = Paint.Style.STROKE; p.color = Color.WHITE; p.strokeWidth = w * 0.11f
            p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
            path.reset()
            path.moveTo(w * 0.28f, w * 0.52f); path.lineTo(w * 0.44f, w * 0.68f); path.lineTo(w * 0.74f, w * 0.34f)
            c.drawPath(path, p)
        } else {
            p.style = Paint.Style.STROKE; p.strokeWidth = w * 0.07f
            p.color = if (dark) 0x66000000 else 0x80FFFFFF.toInt()
            c.drawCircle(cx, cx, r, p)
        }
    }
}

/** A card row: dark glass at rest, white with dark text when focused. */
private class SRow(ctx: Context, val item: SItem, private val u: Float, private val onFocus: (SRow) -> Unit) : LinearLayout(ctx) {
    private val titleView = TextView(ctx)
    private val subView = TextView(ctx)
    private val valueView = TextView(ctx)
    private var mark: Mark? = null
    private var thumb: RoundThumb? = null
    private val bg = GradientDrawable().apply { cornerRadius = 26f * u }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isFocusable = true
        isClickable = true
        setPadding((32 * u).toInt(), 0, (32 * u).toInt(), 0)
        if (item.thumb != null) {
            val t = RoundThumb(ctx, 12f * u)
            thumb = t
            addView(t, LayoutParams((150 * u).toInt(), (84 * u).toInt()).apply { rightMargin = (26 * u).toInt() })
        }
        val col = LinearLayout(ctx).apply { orientation = VERTICAL }
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_PX, 30f * u)
        titleView.typeface = Fonts.medium
        titleView.text = item.title
        titleView.maxLines = 1
        titleView.ellipsize = android.text.TextUtils.TruncateAt.END
        col.addView(titleView, LayoutParams(-2, -2))
        if (item.sub != null) {
            subView.setTextSize(TypedValue.COMPLEX_UNIT_PX, 22f * u)
            subView.typeface = Fonts.regular
            subView.text = item.sub
            subView.maxLines = 1
            col.addView(subView, LayoutParams(-2, -2).apply { topMargin = (4 * u).toInt() })
        }
        addView(col, LayoutParams(0, -2, 1f))
        if (item.check != null) {
            val m = Mark(ctx)
            mark = m
            addView(m, LayoutParams((36 * u).toInt(), (36 * u).toInt()))
        } else {
            valueView.setTextSize(TypedValue.COMPLEX_UNIT_PX, 28f * u)
            valueView.typeface = Fonts.regular
            valueView.maxLines = 1
            addView(valueView, LayoutParams(-2, -2).apply { leftMargin = (24 * u).toInt() })
        }
        background = bg
        setOnClickListener { item.action() }
        refresh()
        paint(false)
    }

    fun refresh() {
        item.value?.let { valueView.text = it() }
        mark?.on = item.check?.invoke() == true
    }

    private fun paint(focused: Boolean) {
        if (focused) {
            bg.setColor(0xF5FFFFFF.toInt())
            titleView.setTextColor(0xFF101218.toInt())
            subView.setTextColor(0xFF5A5E68.toInt())
            valueView.setTextColor(0xFF50545E.toInt())
        } else {
            bg.setColor(0x26FFFFFF)
            titleView.setTextColor(0xFFFFFFFF.toInt())
            subView.setTextColor(0xB3FFFFFF.toInt())
            valueView.setTextColor(0xB3FFFFFF.toInt())
        }
        mark?.dark = focused
    }

    override fun onFocusChanged(gained: Boolean, direction: Int, previous: Rect?) {
        super.onFocusChanged(gained, direction, previous)
        paint(gained)
        if (gained) onFocus(this)
    }

    fun setThumb(b: Bitmap?) { thumb?.bitmap = b }
}

/** A category on the left: icon tile and name; white pill while focused. */
private class SCat(ctx: Context, val name: String, private val glyph: Glyph, private val u: Float) : LinearLayout(ctx) {
    private val label = TextView(ctx)
    private val tile = object : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val gp = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()
        override fun onDraw(c: Canvas) {
            r.set(0f, 0f, width.toFloat(), height.toFloat())
            p.color = if (focused) 0xFFEDEDF0.toInt() else 0x22FFFFFF
            c.drawRoundRect(r, 13f * u, 13f * u, p)
            Glyphs.draw(c, glyph, width / 2f, height / 2f, width * 0.46f, if (focused) 0xFF202226.toInt() else 0xCCFFFFFF.toInt(), gp)
        }
    }
    var focused = false
        private set
    var chosen = false
        set(v) { field = v; paint() }
    private val bg = GradientDrawable().apply { cornerRadius = 34f * u }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isFocusable = true
        isClickable = true
        setPadding((21 * u).toInt(), 0, (24 * u).toInt(), 0)
        addView(tile, LayoutParams((54 * u).toInt(), (54 * u).toInt()))
        label.text = name
        label.setTextSize(TypedValue.COMPLEX_UNIT_PX, 30f * u)
        label.typeface = Fonts.medium
        label.maxLines = 1
        addView(label, LayoutParams(0, -2, 1f).apply { leftMargin = (22 * u).toInt() })
        background = bg
        paint()
    }

    private fun paint() {
        bg.setColor(if (focused) 0xFFFFFFFF.toInt() else Color.TRANSPARENT)
        label.setTextColor(when {
            focused -> 0xFF101218.toInt()
            chosen -> 0xFFFFFFFF.toInt()
            else -> 0xA6FFFFFF.toInt()
        })
        tile.invalidate()
    }

    override fun onFocusChanged(gained: Boolean, direction: Int, previous: Rect?) {
        super.onFocusChanged(gained, direction, previous)
        focused = gained
        paint()
    }
}

/**
 * Home settings, laid out like the tvOS-style settings: categories down the left (white pill on the focused one),
 * the options of the chosen category as dark rounded cards on the right. Right moves into the options, Left or Back
 * moves out of them.
 */
class SettingsView(private val act: HomeScreen) : FrameLayout(act.ctx) {
    var isOpen = false
        private set

    private val u = context.resources.displayMetrics.heightPixels / 1080f
    private fun px(v: Float) = (v * u).toInt()

    val panel = FrameLayout(context)
    private val cats = ArrayList<SCat>()
    private val catBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val header = TextView(context)
    private val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        isSmoothScrollingEnabled = true
        clipToPadding = false
    }
    private val rows = ArrayList<SRow>()
    private var current = -1
    private var resumeCat = -1
    private var resumeKey: String? = null
    private var thumbToken = 0

    private val names = listOf("Appearance and scenes", "Weather and location", "Apps", "People", "Home and system", "Advanced", "About")
    private val glyphs = listOf(Glyph.SPARKLE, Glyph.SUN, Glyph.GRID, Glyph.PEOPLE, Glyph.GEAR, Glyph.TOGGLES, Glyph.INFO)

    init {
        visibility = View.GONE
        setBackgroundColor(0xFF000000.toInt())
        // The blurred scene behind everything, darkened; the options sit on glass above it.
        panel.background = BackdropFill()
        addView(panel, LayoutParams(-1, -1))

        val title = TextView(context).apply {
            text = "Home settings"
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 52f * u)
            typeface = Fonts.medium
            setTextColor(Color.WHITE)
        }
        panel.addView(title, LayoutParams(-2, -2).apply { leftMargin = px(120f); topMargin = px(76f) })

        for ((i, n) in names.withIndex()) {
            val c = SCat(context, n, glyphs[i], u)
            c.id = View.generateViewId()
            c.setOnClickListener { focusRows() }
            c.setOnFocusChangeListener { _, has -> if (has) select(i) }
            cats.add(c)
            catBox.addView(c, LinearLayout.LayoutParams(px(554f), px(68f)).apply { bottomMargin = px(2f) })
        }
        panel.addView(catBox, LayoutParams(px(554f), -2).apply { leftMargin = px(99f); topMargin = px(186f) })

        header.setTextSize(TypedValue.COMPLEX_UNIT_PX, 44f * u)
        header.typeface = Fonts.medium
        header.setTextColor(Color.WHITE)
        panel.addView(header, LayoutParams(-2, -2).apply { leftMargin = px(748f); topMargin = px(84f) })

        list.setPadding(0, 0, 0, px(40f))
        scroll.addView(list, ViewGroup.LayoutParams(-1, -2))
        val glassPanel = GlassBox(context, 40f * u).apply {
            glass.tint = 0.08f
            glass.dark = 0.34f
            glass.sheen = 0.08f
            shadowAlpha = 0.45f
            clipChildren = true
        }
        glassPanel.addView(scroll, LayoutParams(-1, -1).apply { topMargin = px(22f); bottomMargin = px(22f) })
        scroll.setPadding(px(26f), 0, px(26f), 0)
        panel.addView(glassPanel, LayoutParams(px(1130f), -1).apply { leftMargin = px(700f); topMargin = px(168f); bottomMargin = px(112f) })

        val hint = TextView(context).apply {
            text = "Up and down to browse, OK to change, Back to close"
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 24f * u)
            typeface = Fonts.regular
            setTextColor(0xE6FFFFFF.toInt())
            gravity = Gravity.CENTER
            setPadding(px(28f), px(14f), px(28f), px(14f))
            background = GradientDrawable().apply { cornerRadius = 100f * u; setStroke(px(1.5f).coerceAtLeast(1), 0x66FFFFFF); setColor(0x14FFFFFF) }
        }
        panel.addView(hint, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { leftMargin = px(752f); bottomMargin = px(44f) })
    }

    // ---------- Content ----------

    private fun step(key: String, s: SetupView.Step): () -> Unit = { remember(key); act.openSetup(s, single = true) }
    private fun remember(key: String) { resumeCat = current; resumeKey = key }
    private fun onOff(b: Boolean) = if (b) "On" else "Off"

    private fun sections(cat: Int): List<SSection> {
        val plat = Platform.name(context)
        val prefs = act.prefs
        return when (cat) {
            0 -> listOf(
                SSection("LOOK", listOf(
                    SItem("Night scenes", "A big glass clock, scenes taking turns", check = { NightStyle.isOn(context) }) { act.setNightStyle(true); refreshRows() },
                    SItem("Classic", "Top Shelf and a grid of app banners", check = { !NightStyle.isOn(context) }) { act.setNightStyle(false); refreshRows() }
                )),
                SSection("SCENES", WallpaperStore.scenes.map { (id, label) ->
                    SItem(label, check = { prefs.scene == id }, thumb = id) { act.setWallpaper(id); refreshRows() }
                })
            )
            1 -> listOf(
                SSection("WEATHER", listOf(
                    SItem("Weather city", value = { NightStyle.city(context).ifEmpty { "Not set" } }) { remember("Weather city"); close { act.openCityPrompt() } }
                )),
                SSection("LOCATION", listOf(
                    SItem("Country", value = { prefs.country.ifEmpty { "Not set" }.let { c -> if (c.length == 2) java.util.Locale("", c).displayCountry else c } }, action = step("Country", SetupView.Step.COUNTRY))
                ))
            )
            2 -> listOf(
                SSection("DOCK", listOf(
                    SItem("Edit top row", value = { "›" }) { close { act.enterEdit() } },
                    SItem("Top row apps", value = { "›" }, action = step("Top row apps", SetupView.Step.APPS))
                )),
                SSection("LIBRARY", listOf(
                    SItem("Show all apps", value = { "›" }) { close { act.focusAllApps() } },
                    SItem("Hidden apps", value = {
                        val n = prefs.hidden.count { p -> HomeShare.apps?.any { it.pkg == p } ?: true }
                        if (n == 0) "None" else "$n"
                    }, action = step("Hidden apps", SetupView.Step.HIDDEN))
                ))
            )
            3 -> listOf(
                SSection("PROFILE", listOf(
                    SItem("Name", value = { prefs.name.ifEmpty { "Not set" } }, action = step("Name", SetupView.Step.NAME)),
                    SItem("Profile photo", value = { "›" }, action = step("Profile photo", SetupView.Step.PHOTO))
                ))
            )
            4 -> {
                val home = ArrayList<SItem>()
                home.add(SItem("Replace $plat home", value = { onOff(prefs.replaceHome) }) { act.setReplaceHome(!prefs.replaceHome); refreshRows() })
                if (!Platform.isFireTv(context)) home.add(SItem("Home screen", value = { if (Platform.isDefaultHome(context)) "GlassOS" else "Not GlassOS" }, action = step("Home screen", SetupView.Step.HOME)))
                val system = ArrayList<SItem>()
                system.add(SItem("$plat settings", value = { "›" }) { close { act.openFireSettings() } })
                if (Platform.stockHome(context) != null) system.add(SItem("$plat home", value = { "›" }) { close { act.openAmazonHome() } })
                system.add(SItem("TV home apps", sub = Platform.homePackages(context).joinToString(", ").ifEmpty { "None found" }) { })
                system.add(SItem("Permissions", value = { "${Grants.ALL.take(2).count { it.isGranted(context) }} of 2" }, action = step("Permissions", SetupView.Step.PERMISSIONS)))
                system.add(SItem("Focus sounds", value = { onOff(prefs.sound) }) { prefs.sound = !prefs.sound; refreshRows() })
                listOf(SSection("HOME", home), SSection("SYSTEM", system))
            }
            5 -> listOf(
                SSection("SETUP", listOf(
                    SItem("Run setup again", value = { "›" }) { remember("Run setup again"); act.openSetup() }
                )),
                SSection("REMOVE", listOf(
                    SItem("Prepare to uninstall", value = { "›" }) { prepareUninstall() }
                ), note = "Releases GlassOS as a device admin so Android lets you uninstall it, brings back the $plat home and opens the uninstall screen.")
            )
            else -> emptyList()
        }
    }

    private fun prepareUninstall() {
        Power.removeAdmin(context)
        act.setReplaceHome(false)
        refreshRows()
        // Android takes a moment to drop the device admin; then Android's own uninstall screen opens for GlassOS.
        postDelayed({
            if (isOpen) refreshRows()
            if (Power.adminActive(context)) {
                android.widget.Toast.makeText(context, "GlassOS is still a device admin. Press the button once more.", android.widget.Toast.LENGTH_LONG).show()
                Power.removeAdmin(context)
            } else {
                val msg = "Device admin removed. Confirm on the next screen to uninstall GlassOS."
                android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show()
                try {
                    context.startActivity(android.content.Intent(android.content.Intent.ACTION_DELETE, android.net.Uri.parse("package:" + context.packageName))
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (e: Throwable) {
                    try {
                        context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", context.packageName, null))
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (e2: Throwable) {
                        android.widget.Toast.makeText(context, "Open Settings > Apps > glassOS > Uninstall.", android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
        }, 700)
    }

    private val tiles = ArrayList<SceneTile>()
    private fun refreshRows() { rows.forEach { it.refresh() }; tiles.forEach { it.refresh() } }

    /** Shows the options of [i] on the right (keeps focus where it is). */
    private fun select(i: Int) {
        if (i == current) return
        current = i
        for ((k, c) in cats.withIndex()) c.chosen = k == i
        header.text = if (i == names.lastIndex) "About glassOS" else names[i]
        build(i)
    }

    private fun build(i: Int) {
        list.removeAllViews()
        rows.clear()
        thumbToken++
        scroll.scrollTo(0, 0)
        if (i == names.lastIndex) { buildAbout(); return }
        var first = true
        tiles.clear()
        for (s in sections(i)) {
            if (s.label != null) {
                val l = TextView(context).apply {
                    text = s.label
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, 24f * u)
                    typeface = Fonts.medium
                    letterSpacing = 0.06f
                    setTextColor(0x99FFFFFF.toInt())
                    setPadding(px(30f), 0, 0, px(10f))
                }
                list.addView(l, LinearLayout.LayoutParams(-1, -2).apply { topMargin = if (first) 0 else px(34f) })
            }
            first = false
            val pics = ArrayList<SItem>()
            for (it in s.items) {
                if (it.thumb != null) { pics.add(it); continue }
                val r = SRow(context, it, u) { }
                r.id = View.generateViewId()
                val h = if (it.sub != null) px(114f) else px(78f)
                list.addView(r, LinearLayout.LayoutParams(-1, h).apply { bottomMargin = px(10f) })
                rows.add(r)
            }
            // Pictures: big tiles, three across.
            var lineBox: LinearLayout? = null
            for ((k, it) in pics.withIndex()) {
                if (k % 3 == 0) {
                    lineBox = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                    list.addView(lineBox, LinearLayout.LayoutParams(-1, px(196f)).apply { bottomMargin = px(16f) })
                }
                val t = SceneTile(context, it, u)
                t.id = View.generateViewId()
                lineBox!!.addView(t, LinearLayout.LayoutParams(0, -1, 1f).apply { if (k % 3 != 0) leftMargin = px(16f) })
                tiles.add(t)
                if (k % 3 == 0) t.nextFocusLeftId = cats[i].id
            }
            if (s.note != null) {
                val n = TextView(context).apply {
                    text = s.note
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, 24f * u)
                    typeface = Fonts.regular
                    setTextColor(0x99FFFFFF.toInt())
                    setPadding(px(30f), px(8f), px(30f), 0)
                }
                list.addView(n, LinearLayout.LayoutParams(-1, -2))
            }
        }
        // Moving between the two columns: Left from an option goes to this category, Right from a category to the first option.
        val me = cats[i]
        if (me.id == View.NO_ID) me.id = View.generateViewId()
        for (r in rows) r.nextFocusLeftId = me.id
        for (c in cats) c.nextFocusRightId = rows.firstOrNull()?.id ?: View.NO_ID
        loadThumbs(tiles)
    }

    private fun buildAbout() {
        fun body(t: CharSequence) = TextView(context).apply {
            text = t
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 32f * u)
            typeface = Fonts.regular
            setTextColor(0xF2FFFFFF.toInt())
            setLineSpacing(0f, 1.2f)
            setPadding(px(30f), 0, px(30f), 0)
        }
        fun divider() = View(context).apply { setBackgroundColor(0x40FFFFFF) }
        list.addView(body("This UI was born out of a simple idea: to eliminate intrusive ads and replace a sluggish, frustrating experience with something better."),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(16f) })
        list.addView(divider(), LinearLayout.LayoutParams(-1, px(2f).coerceAtLeast(1)).apply { leftMargin = px(30f); rightMargin = px(30f); topMargin = px(34f); bottomMargin = px(34f) })
        list.addView(body("Introducing a refreshed interface featuring an ad-free experience, fluid animations, and a beautifully refined design inspired by the elegance of tvOS and macOS."))
        val lead = "No ads. No unnecessary lag."
        val closing = android.text.SpannableString("$lead Just a smoother, more beautiful experience.")
        closing.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, lead.length, 0)
        closing.setSpan(android.text.style.ForegroundColorSpan(Color.WHITE), 0, lead.length, 0)
        list.addView(body(closing), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(34f) })
        // Signature: a short rule, then "Created by Tensor."
        val sig = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        sig.addView(divider(), LinearLayout.LayoutParams(px(90f), px(2f).coerceAtLeast(1)).apply { rightMargin = px(26f) })
        val by = android.text.SpannableString("Created by Tensor.")
        by.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 11, by.length, 0)
        by.setSpan(android.text.style.ForegroundColorSpan(Color.WHITE), 11, by.length, 0)
        sig.addView(TextView(context).apply {
            text = by
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 32f * u)
            typeface = Fonts.regular
            setTextColor(0xE6FFFFFF.toInt())
        })
        list.addView(sig, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(40f); leftMargin = px(30f) })
        for (c in cats) c.nextFocusRightId = View.NO_ID
    }

    private fun loadThumbs(rs: List<SceneTile>) {
        if (rs.isEmpty()) return
        val token = thumbToken
        val tw = px(520f); val th = px(294f)
        Thread {
            for (r in rs) {
                val b = try { WallpaperStore.thumb(context, r.item.thumb!!, tw, th) } catch (e: Throwable) { null }
                post { if (token == thumbToken) r.bitmap = b }
            }
        }.apply { priority = Thread.MIN_PRIORITY; isDaemon = true }.start()
    }

    private fun focusRows() { rows.firstOrNull()?.requestFocus() }

    /** Kept for the home screen: thumbnails are loaded when a category is built, so nothing to do. */
    fun refreshThumbs() { if (isOpen && current == 0) build(0) }

    // ---------- Open and close ----------

    fun open(instant: Boolean = false) {
        if (isOpen) return
        isOpen = true
        current = -1
        visibility = View.VISIBLE
        val cat = if (resumeCat >= 0) resumeCat else 0
        val key = resumeKey
        resumeCat = -1; resumeKey = null
        select(cat)
        if (key != null) {
            val r = rows.firstOrNull { it.item.title == key }
            if (r != null) r.requestFocus() else cats[cat].requestFocus()
        } else cats[cat].requestFocus()
        if (instant) { alpha = 1f; return }
        alpha = 0f
        animate().alpha(1f).setDuration(220).start()
    }

    fun close(instant: Boolean = false, after: (() -> Unit)? = null) {
        if (!isOpen) return
        isOpen = false
        animate().cancel()
        if (instant) {
            visibility = View.GONE
            act.onSettingsClosed()
            after?.invoke()
            return
        }
        val fold = Genie.settingsFold
        if (after == null && fold != null) {
            visibility = View.GONE
            act.onSettingsClosed()
            fold()
            return
        }
        animate().alpha(0f).setDuration(180).withEndAction {
            visibility = View.GONE
            act.onSettingsClosed()
            after?.invoke()
        }.start()
    }
}
