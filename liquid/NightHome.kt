package io.github.abhishekkaisar.glassos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextPaint
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The Night Scene home style: a still wallpaper, a greeting with the date and weather, a very large clock and
 * one glass dock with every app at the bottom. It replaces the Top Shelf and the app drawer while it is on
 * (Settings > Home style). Written for GlassOS; the look is inspired by tvOS 26 and by other open-source TV
 * launchers, but no code is copied from them.
 */
object NightStyle {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("glass_night", Context.MODE_PRIVATE)

    fun isOn(ctx: Context): Boolean = sp(ctx).getBoolean("on", false)
    fun setOn(ctx: Context, v: Boolean) { sp(ctx).edit().putBoolean("on", v).apply() }

    /** The city typed for the weather line; empty means no weather and no network request at all. */
    fun city(ctx: Context): String = sp(ctx).getString("city", "") ?: ""
    fun setCity(ctx: Context, v: String) {
        sp(ctx).edit().putString("city", v.trim()).remove("wx").remove("wxAt").apply()
    }

    /** The Wi-Fi name in Control Center needs the location permission; it is asked for once. */
    fun askedLocation(ctx: Context): Boolean = sp(ctx).getBoolean("askedLoc", false)
    fun setAskedLocation(ctx: Context) { sp(ctx).edit().putBoolean("askedLoc", true).apply() }
}

/**
 * The brightness bar in Control Center. A TV's backlight is not reachable from an app, so this dims GlassOS itself:
 * a black veil over its own window, from none (bar full) to 75% (bar empty).
 */
object Dimmer {
    private var veil: View? = null

    /** The bar position, 0 (dimmest) to 1 (full). */
    fun level(ctx: Context): Float = ctx.getSharedPreferences("glass_night", Context.MODE_PRIVATE).getFloat("bright", 1f)

    fun set(ctx: Context, v: Float) {
        ctx.getSharedPreferences("glass_night", Context.MODE_PRIVATE).edit().putFloat("bright", v.coerceIn(0f, 1f)).apply()
        apply(ctx)
    }

    fun apply(ctx: Context) {
        var c: Context? = ctx
        while (c is android.content.ContextWrapper && c !is android.app.Activity) c = c.baseContext
        val a = c as? android.app.Activity ?: return
        if (!a.window.decorView.isAttachedToWindow) return
        var v = veil
        if (v == null || v.context !== a) {
            v = View(a)
            v.isFocusable = false
            v.isClickable = false
            a.addContentView(v, FrameLayout.LayoutParams(-1, -1))
            veil = v
        }
        val on = NightStyle.isOn(ctx)
        val alpha = if (on) ((1f - level(ctx)) * 0.75f * 255).toInt() else 0
        v.setBackgroundColor(Color.argb(alpha, 0, 0, 0))
    }
}

/** Weather for the typed city from wttr.in, kept for 30 minutes. Sends the city name and nothing else. */
object NightWeather {
    private val io = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private const val FRESH_MS = 30 * 60 * 1000L

    /** [done] gets the text ("8° Foggy") or null, on the main thread. A cached value is delivered first. */
    fun refresh(ctx: Context, force: Boolean, done: (String?) -> Unit) {
        val app = ctx.applicationContext
        val city = NightStyle.city(app)
        if (city.isEmpty()) { done(null); return }
        val sp = app.getSharedPreferences("glass_night", Context.MODE_PRIVATE)
        val cached = sp.getString("wx", null)
        val at = sp.getLong("wxAt", 0L)
        val fresh = cached != null && System.currentTimeMillis() - at < FRESH_MS
        if (cached != null) done(cached)
        if (fresh && !force) return
        io.execute {
            val text = try { fetch(city) } catch (e: Throwable) { null }
            if (text != null) sp.edit().putString("wx", text).putLong("wxAt", System.currentTimeMillis()).apply()
            ui.post { if (text != null) done(text) }
        }
    }

    private fun fetch(city: String): String? {
        val q = URLEncoder.encode(city, "UTF-8").replace("+", "%20")
        val c = URL("https://wttr.in/$q?format=j1").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000
            c.readTimeout = 10000
            c.setRequestProperty("User-Agent", "GlassOS")
            if (c.responseCode != 200) return null
            val body = c.inputStream.bufferedReader().use { it.readText() }
            val cur = JSONObject(body).getJSONArray("current_condition").getJSONObject(0)
            val temp = cur.getString("temp_C")
            val desc = cur.getJSONArray("weatherDesc").getJSONObject(0).getString("value").trim()
            return "$temp° $desc"
        } finally {
            c.disconnect()
        }
    }
}

/**
 * The large clock as Liquid Glass digits (tvOS 26): the blurred wallpaper seen through the glyphs, a light wash,
 * a bright rim and a soft shadow under them.
 */
class BigClock(ctx: Context) : View(ctx) {
    var text = ""
        set(v) { if (v != field) { field = v; invalidate() } }
    private val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.medium; textAlign = Paint.Align.CENTER }
    private val rim = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Fonts.medium; textAlign = Paint.Align.CENTER; style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND
    }
    private val m = Matrix()
    private val loc = IntArray(2)
    private var seenBmp: Bitmap? = null
    private var seen: BitmapShader? = null
    private var wash: LinearGradient? = null
    private var edge: LinearGradient? = null
    private val bright = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
        1.4f, 0f, 0f, 0f, 36f,
        0f, 1.4f, 0f, 0f, 36f,
        0f, 0f, 1.4f, 0f, 36f,
        0f, 0f, 0f, 1f, 0f
    )))

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        body.textSize = h * 1.12f
        rim.textSize = h * 1.12f
        rim.strokeWidth = dp(1.6f)
        wash = LinearGradient(0f, 0f, 0f, h.toFloat(), 0x80FFFFFF.toInt(), 0x1FFFFFFF, Shader.TileMode.CLAMP)
        edge = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(),
            intArrayOf(0xF2FFFFFF.toInt(), 0x59FFFFFF, 0xB3FFFFFF.toInt(), 0x40FFFFFF), floatArrayOf(0f, 0.45f, 0.75f, 1f), Shader.TileMode.CLAMP)
    }

    override fun onDraw(c: Canvas) {
        if (text.isEmpty()) return
        val x = width / 2f
        val y = height * 0.86f
        // The shadow under the glass, which also gives the digits their depth against the wallpaper.
        body.shader = null
        body.colorFilter = null
        body.color = 0x2EFFFFFF
        body.setShadowLayer(dp(20f), 0f, dp(8f), 0x80000000.toInt())
        c.drawText(text, x, y, body)
        body.clearShadowLayer()
        // The wallpaper, blurred and a little brighter, seen through the digits.
        val bmp = Backdrop.a.bmp
        if (bmp != null) {
            if (bmp !== seenBmp) { seenBmp = bmp; seen = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
            getLocationInWindow(loc)
            m.set(Backdrop.a.m)
            m.postTranslate(-loc[0].toFloat(), -loc[1].toFloat())
            seen?.setLocalMatrix(m)
            body.shader = seen
            body.colorFilter = bright
            body.alpha = 215
            c.drawText(text, x, y, body)
            body.colorFilter = null
        }
        body.shader = wash
        body.alpha = 255
        c.drawText(text, x, y, body)
        rim.shader = edge
        c.drawText(text, x, y, rim)
    }
}

/** The foreground of the wallpaper (mountain, trees) drawn over the clock, so the digits sit behind it. */
class DepthView(ctx: Context) : View(ctx) {
    var fg: Bitmap? = null
        set(v) { field = v; invalidate() }

    override fun onDraw(c: Canvas) {
        fg?.let { c.drawBitmap(it, 0f, 0f, null) }
    }
}

/** A small weather symbol next to the weather text. */
class WxIcon(ctx: Context, private val px: Int) : View(ctx) {
    /** 0 sun, 1 partly cloudy, 2 cloud, 3 rain, 4 snow, 5 fog or haze, 6 storm, 7 moon */
    var kind = 2
        set(v) { if (v != field) { field = v; invalidate() } }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val path2 = Path()

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(px, px)

    private fun sun(c: Canvas, cx: Float, cy: Float, r: Float) {
        p.style = Paint.Style.FILL
        p.color = 0xFFFFD60A.toInt()
        c.drawCircle(cx, cy, r, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = r * 0.34f
        p.strokeCap = Paint.Cap.ROUND
        for (k in 0 until 8) {
            val a = Math.toRadians(k * 45.0)
            val ca = Math.cos(a).toFloat()
            val sa = Math.sin(a).toFloat()
            c.drawLine(cx + r * 1.5f * ca, cy + r * 1.5f * sa, cx + r * 1.95f * ca, cy + r * 1.95f * sa, p)
        }
    }

    private fun cloud(c: Canvas, cx: Float, cy: Float, s: Float) {
        p.style = Paint.Style.FILL
        p.color = 0xFFF2F2F7.toInt()
        c.drawCircle(cx - s * 0.22f, cy + s * 0.04f, s * 0.2f, p)
        c.drawCircle(cx + s * 0.04f, cy - s * 0.08f, s * 0.27f, p)
        c.drawCircle(cx + s * 0.3f, cy + s * 0.06f, s * 0.18f, p)
        c.drawRoundRect(cx - s * 0.42f, cy + s * 0.05f, cx + s * 0.48f, cy + s * 0.24f, s * 0.1f, s * 0.1f, p)
    }

    override fun onDraw(c: Canvas) {
        val s = px.toFloat()
        val cx = s / 2f
        val cy = s / 2f
        when (kind) {
            0 -> sun(c, cx, cy, s * 0.2f)
            1 -> { sun(c, cx - s * 0.13f, cy - s * 0.13f, s * 0.13f); cloud(c, cx + s * 0.06f, cy + s * 0.1f, s * 0.82f) }
            2 -> cloud(c, cx, cy, s * 0.98f)
            3 -> {
                cloud(c, cx, cy - s * 0.12f, s * 0.9f)
                p.style = Paint.Style.STROKE
                p.strokeWidth = s * 0.07f
                p.strokeCap = Paint.Cap.ROUND
                p.color = 0xFF64D2FF.toInt()
                for (k in -1..1) c.drawLine(cx + k * s * 0.2f + s * 0.04f, cy + s * 0.22f, cx + k * s * 0.2f - s * 0.04f, cy + s * 0.4f, p)
            }
            4 -> {
                cloud(c, cx, cy - s * 0.12f, s * 0.9f)
                p.style = Paint.Style.FILL
                p.color = Color.WHITE
                for (k in -1..1) c.drawCircle(cx + k * s * 0.2f, cy + s * 0.32f, s * 0.05f, p)
            }
            5 -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = s * 0.08f
                p.strokeCap = Paint.Cap.ROUND
                p.color = 0xFFE5E5EA.toInt()
                c.drawLine(cx - s * 0.36f, cy - s * 0.2f, cx + s * 0.36f, cy - s * 0.2f, p)
                c.drawLine(cx - s * 0.28f, cy, cx + s * 0.4f, cy, p)
                c.drawLine(cx - s * 0.36f, cy + s * 0.2f, cx + s * 0.3f, cy + s * 0.2f, p)
            }
            6 -> {
                cloud(c, cx, cy - s * 0.12f, s * 0.9f)
                p.style = Paint.Style.FILL
                p.color = 0xFFFFD60A.toInt()
                path.reset()
                path.moveTo(cx + s * 0.04f, cy + s * 0.1f)
                path.lineTo(cx - s * 0.1f, cy + s * 0.3f)
                path.lineTo(cx, cy + s * 0.3f)
                path.lineTo(cx - s * 0.06f, cy + s * 0.46f)
                path.lineTo(cx + s * 0.12f, cy + s * 0.24f)
                path.lineTo(cx + s * 0.02f, cy + s * 0.24f)
                path.close()
                c.drawPath(path, p)
            }
            else -> {
                p.style = Paint.Style.FILL
                p.color = 0xFFE8E6FF.toInt()
                path.reset(); path2.reset()
                path.addCircle(cx, cy, s * 0.32f, Path.Direction.CW)
                path2.addCircle(cx + s * 0.16f, cy - s * 0.12f, s * 0.28f, Path.Direction.CW)
                path.op(path2, Path.Op.DIFFERENCE)
                c.drawPath(path, p)
            }
        }
    }

    companion object {
        fun kindFor(text: String, hour: Int): Int {
            val t = text.lowercase()
            return when {
                "thunder" in t -> 6
                "snow" in t || "sleet" in t || "blizzard" in t || "ice" in t -> 4
                "rain" in t || "drizzle" in t || "shower" in t -> 3
                "fog" in t || "mist" in t || "haze" in t || "smoke" in t || "dust" in t -> 5
                "partly" in t -> 1
                "cloud" in t || "overcast" in t -> 2
                "sun" in t || "clear" in t -> if (hour in 6..18) 0 else 7
                else -> 2
            }
        }
    }
}

/** A square app icon in the dock: rounded, a white ring and a small spring when focused. */
class DockIcon(ctx: Context, private val size: Int, val label: String, val pkg: String?, private val gear: Boolean = false) : View(ctx) {
    var onClick: (() -> Unit)? = null
    var onFocus: ((Boolean) -> Unit)? = null
    var bitmap: Bitmap? = null
        set(v) {
            field = v
            buildShader()
            invalidate()
        }

    private var ringA = 0f
    private var ringAnim: android.animation.ValueAnimator? = null
    private val rect = RectF()
    private val art = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glyph = Paint(Paint.ANTI_ALIAS_FLAG)
    private val m = Matrix()
    private val shadow = Paint()

    init {
        isFocusable = true
        isClickable = true
        setOnClickListener { onClick?.invoke() }
        if (gear) fill.shader = LinearGradient(0f, 0f, size.toFloat(), size.toFloat(), 0xFF5C5C61.toInt(), 0xFF2E2E31.toInt(), Shader.TileMode.CLAMP)
        else fill.color = 0xFF2B2B30.toInt()
    }

    private fun buildShader() {
        val b = bitmap
        if (b == null) { art.shader = null; return }
        val sh = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val sc = maxOf(size / b.width.toFloat(), size / b.height.toFloat())
        m.setScale(sc, sc)
        m.postTranslate((size - b.width * sc) / 2f, (size - b.height * sc) / 2f)
        sh.setLocalMatrix(m)
        art.shader = sh
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(size, size)

    override fun onFocusChanged(gained: Boolean, direction: Int, previous: Rect?) {
        super.onFocusChanged(gained, direction, previous)
        ringAnim?.cancel()
        ringAnim = android.animation.ValueAnimator.ofFloat(ringA, if (gained) 1f else 0f).apply {
            duration = 220
            addUpdateListener { ringA = it.animatedValue as Float; invalidate() }
            start()
        }
        onFocus?.invoke(gained)
    }

    override fun onDraw(c: Canvas) {
        val r = size * 0.23f
        rect.set(0f, 0f, size.toFloat(), size.toFloat())
        // A soft shadow under a magnified icon, stronger the bigger it is.
        val lift = ((scaleX - 1f) / 0.75f).coerceIn(0f, 1f)
        if (lift > 0.02f) GlowCache.draw(c, rect.width(), rect.height(), r, dp(12f), Color.BLACK, 0.5f * lift, dp(7f), shadow)
        c.drawRoundRect(rect, r, r, fill)
        if (gear) Glyphs.draw(c, Glyph.GEAR, size / 2f, size / 2f, size * 0.46f, Color.WHITE, glyph)
        else if (art.shader != null) c.drawRoundRect(rect, r, r, art)
        val f = ringA
        if (f > 0f) {
            ring.strokeWidth = dp(2f)
            ring.color = alphaOf(Color.WHITE, 0.45f * f)
            val h = ring.strokeWidth / 2f
            rect.set(h, h, size - h, size - h)
            c.drawRoundRect(rect, r - h, r - h, ring)
        }
    }
}

/** The round glass button at the top right (opens Control Center). */
class NightButton(ctx: Context, private val dia: Int, private val glyphType: Glyph) : GlassBox(ctx, dia / 2f) {
    var onClick: (() -> Unit)? = null
    private val focus = FocusAnim(this, 1.12f) { invalidate() }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val gp = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        isFocusable = true
        isClickable = true
        setOnClickListener { onClick?.invoke() }
        glass.tint = 0.06f
        glass.dark = 0.26f
        glass.sheen = 0.08f
        glass.highlight = 0.55f
        glass.border = 0.12f
        shadowAlpha = 0.2f
    }

    override fun onFocusChanged(gained: Boolean, direction: Int, previous: Rect?) {
        super.onFocusChanged(gained, direction, previous)
        focus.set(gained)
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val f = focus.amount
        if (f > 0f) {
            ring.strokeWidth = dp(3f)
            ring.color = alphaOf(Color.WHITE, f)
            c.drawCircle(width / 2f, height / 2f, width / 2f - ring.strokeWidth / 2f, ring)
        }
        Glyphs.draw(c, glyphType, width / 2f, height / 2f, width * 0.40f, Color.WHITE, gp)
    }
}

internal class DockScroll(ctx: Context) : HorizontalScrollView(ctx) {
    var onScrolled: (() -> Unit)? = null

    /** Icons are cut at the left and right edge of the dock but may rise above it when magnified. */
    override fun dispatchDraw(c: Canvas) {
        c.save()
        c.clipRect(scrollX.toFloat(), -height.toFloat(), (scrollX + width).toFloat(), height.toFloat())
        super.dispatchDraw(c)
        c.restore()
    }
    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        onScrolled?.invoke()
    }
}

class NightHome(private val home: HomeScreen) : FrameLayout(home.ctx) {
    val active: Boolean get() = NightStyle.isOn(context)
    val prompt = CityPrompt(home)

    private val sw = Backdrop.screenW
    private val sh = Backdrop.screenH
    private val main = Handler(Looper.getMainLooper())

    private val hello = TextView(context).apply {
        textSize = 15f; typeface = Fonts.medium; setTextColor(0xCCFFFFFF.toInt()); gravity = Gravity.CENTER
        setShadowLayer(dp(8f), 0f, dp(1f), 0x66000000)
    }
    private val dateLine = TextView(context).apply {
        textSize = 17f; typeface = Fonts.medium; setTextColor(0xFFFFFFFF.toInt()); gravity = Gravity.CENTER
        setShadowLayer(dp(8f), 0f, dp(1f), 0x66000000)
    }
    private val clock = BigClock(context)
    private val depth = DepthView(context)
    private val wxSep = TextView(context).apply {
        text = "\u00B7"; textSize = 17f; typeface = Fonts.medium; setTextColor(0xCCFFFFFF.toInt())
        setShadowLayer(dp(8f), 0f, dp(1f), 0x66000000)
    }
    private val wxIcon = WxIcon(context, sh * 24 / 1080)
    private val wxText = TextView(context).apply {
        textSize = 14f; typeface = Fonts.medium; setTextColor(0xE6FFFFFF.toInt())
        setShadowLayer(dp(8f), 0f, dp(1f), 0x66000000)
    }
    private val dateRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val clockW = sw / 2
    private val clockH = sh * 230 / 1080
    private val clockTop = sh * 195 / 1080
    private val clockLeft = (sw - sw / 2) / 2
    private val iconPx = (sh * 108 / 1080)
    private val gapPx = (sh * 20 / 1080)
    private val padH = (sh * 60 / 1080)
    /** Dock magnification as on macOS: the icon under the cursor grows to [magMax] times, its neighbours follow a cosine bell [magReach] icons wide. */
    private val magMax = 1.75f
    private val magReach = 2.6f
    private val headroom = (iconPx * (magMax - 1f)).toInt() + sh * 10 / 1080
    private val barH = (sh * 144 / 1080)
    private val barMaxW = (sw * 75 / 100)

    private val bar = GlassBox(context, sh * 44f / 1080f).apply {
        glass.tint = 0.04f
        glass.dark = 0.30f
        glass.sheen = 0.06f
        glass.highlight = 0.55f
        glass.border = 0.12f
        glass.cacheStatic = true
        shadowAlpha = 0.22f
        clipChildren = false
    }
    private val scroll = DockScroll(context).apply {
        isHorizontalScrollBarEnabled = false
        isHorizontalFadingEdgeEnabled = true
        setFadingEdgeLength(sh * 34 / 1080)
        overScrollMode = View.OVER_SCROLL_NEVER
        isFillViewport = true
        clipChildren = true
        clipToPadding = true
    }
    private val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        clipChildren = false
        clipToPadding = false
    }
    private val tooltip = TextView(context).apply {
        textSize = 15f
        typeface = Fonts.medium
        setTextColor(Color.WHITE)
        setPadding(dpi(16f), dpi(8f), dpi(16f), dpi(9f))
        background = GradientDrawable().apply { setColor(0xF01E1E20.toInt()); cornerRadius = dp(12f) }
        visibility = View.INVISIBLE
        maxLines = 1
    }
    private val button = NightButton(context, sh * 82 / 1080, Glyph.TOGGLES)

    private var shownPkgs: List<String> = emptyList()
    private var shownScene: String? = null
    private var weather: String? = null
    private var lastFocus: DockIcon? = null
    private var focusedIcon: DockIcon? = null
    private var magCursor = 0f
    private var magAmt = 0f
    private var cursorAnim: android.animation.ValueAnimator? = null
    private var amtAnim: android.animation.ValueAnimator? = null

    init {
        clipChildren = false
        clipToPadding = false
        val greeting = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        greeting.addView(hello, LinearLayout.LayoutParams(-2, -2))
        dateRow.addView(dateLine, LinearLayout.LayoutParams(-2, -2))
        dateRow.addView(wxSep, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dpi(8f) })
        dateRow.addView(wxIcon, LinearLayout.LayoutParams(sh * 24 / 1080, sh * 24 / 1080).apply { leftMargin = dpi(8f) })
        dateRow.addView(wxText, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dpi(5f) })
        greeting.addView(dateRow, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dpi(2f) })
        addView(greeting, LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = sh * 50 / 1080 })
        addView(clock, LayoutParams(clockW, clockH, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = clockTop })
        addView(depth, LayoutParams(clockW, clockH, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = clockTop })

        row.setPadding(padH, headroom, padH, 0)
        scroll.addView(row, FrameLayout.LayoutParams(-2, -1))
        scroll.onScrolled = { focusedIcon?.let { placeTooltip(it) } }
        // Taller than the bar: the magnified icons rise above the glass.
        bar.addView(scroll, FrameLayout.LayoutParams(-1, barH + headroom, Gravity.BOTTOM))
        addView(bar, LayoutParams(barMaxW, barH, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = sh * 28 / 1080 })

        button.onClick = { home.openControlCenter() }
        addView(button, LayoutParams(sh * 82 / 1080, sh * 82 / 1080, Gravity.TOP or Gravity.END).apply {
            rightMargin = sw * 58 / 1920; topMargin = sh * 50 / 1080
        })
        addView(tooltip, LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
        updateTime()
    }

    // ---------- Text ----------

    fun updateTime() {
        val now = Date()
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val part = when (hour) {
            in 5..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            in 17..20 -> "Good evening"
            else -> "Good night"
        }
        val name = home.prefs.name.trim()
        hello.text = if (name.isEmpty()) part else "$part, $name"
        val date = SimpleDateFormat("EEEE d MMMM", Locale.getDefault()).format(now)
        val wx = weather
        dateLine.text = date
        val has = !wx.isNullOrEmpty()
        val vis = if (has) View.VISIBLE else View.GONE
        wxSep.visibility = vis; wxIcon.visibility = vis; wxText.visibility = vis
        if (has) { wxText.text = wx; wxIcon.kind = WxIcon.kindFor(wx!!, hour) }
        val fmt = if (android.text.format.DateFormat.is24HourFormat(context)) "H:mm" else "h:mm"
        clock.text = android.text.format.DateFormat.format(fmt, now.time).toString()
        syncScene(home.prefs.scene)
        Dimmer.apply(context)
    }

    /** The depth effect: for the bundled photo wallpapers, the foreground is cut out and drawn over the clock. */
    fun syncScene(scene: String) {
        if (!active || scene == shownScene) return
        shownScene = scene
        val key = if (scene.startsWith("scene:p-")) scene.removePrefix("scene:p-") else null
        if (key == null) { depth.fg = null; return }
        Thread {
            val b = NightPhotos.cutout(context, key, sw, sh, clockLeft, clockTop, clockW, clockH)
            main.post { if (shownScene == scene) depth.fg = b }
        }.apply { priority = Thread.MIN_PRIORITY; isDaemon = true }.start()
    }

    fun refreshWeather(force: Boolean) {
        NightWeather.refresh(context, force) { text ->
            weather = text
            updateTime()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE && active) { updateTime(); refreshWeather(false) }
    }

    // ---------- Dock ----------

    /** Same order as the old home: the top row first, then every other app. Hidden apps stay hidden. */
    fun setApps(list: List<AppEntry>) {
        val prefs = home.prefs
        val hidden = prefs.hidden
        val visible = if (hidden.isEmpty()) list else list.filter { it.pkg !in hidden }
        val shown = visible.map { it.pkg }.toSet()
        val top = (prefs.dock ?: AppRepo.defaultDock(visible)).filter { it in shown }.distinct()
        val rest = AppRepo.arrange(visible.filter { it.pkg !in top }, prefs.order).map { it.pkg }
        val byPkg = visible.associateBy { it.pkg }
        val order = (top + rest).mapNotNull { byPkg[it] }
        val keys = order.map { it.pkg }
        if (keys == shownPkgs && row.childCount > 0) return
        shownPkgs = keys
        val hadFocus = scroll.hasFocus()
        val keep = focusedIcon?.pkg
        row.removeAllViews()
        cursorAnim?.cancel(); amtAnim?.cancel(); magAmt = 0f
        focusedIcon = null
        lastFocus = null
        val missing = ArrayList<Pair<DockIcon, String>>()
        for (e in order) {
            val icon = DockIcon(context, iconPx, e.label, e.pkg)
            missing.add(icon to e.pkg)
            icon.onClick = { home.launch(e.pkg, icon) }
            wire(icon)
            addIcon(icon)
        }
        val gear = DockIcon(context, iconPx, "Settings", null, gear = true)
        gear.onClick = { home.openSettings() }
        wire(gear)
        addIcon(gear)
        val n = order.size + 1
        val content = n * iconPx + (n - 1) * gapPx + 2 * padH
        val lp = bar.layoutParams
        lp.width = minOf(content, barMaxW)
        bar.layoutParams = lp
        if (missing.isNotEmpty()) loadIcons(order, missing)
        if (hadFocus) {
            val again = (0 until row.childCount).map { row.getChildAt(it) as DockIcon }
            (again.firstOrNull { it.pkg != null && it.pkg == keep } ?: again.firstOrNull())?.requestFocus()
        }
        bar.invalidate()
    }

    private fun addIcon(icon: DockIcon) {
        val lp = LinearLayout.LayoutParams(iconPx, iconPx)
        if (row.childCount > 0) lp.leftMargin = gapPx
        row.addView(icon, lp)
    }

    private fun wire(icon: DockIcon) {
        icon.onFocus = { gained ->
            if (gained) {
                focusedIcon = icon
                lastFocus = icon
                showTooltip(icon)
                magnifyTo(row.indexOfChild(icon))
            } else if (focusedIcon === icon) {
                focusedIcon = null
                tooltip.visibility = View.INVISIBLE
                // Focus moving to the next icon arrives in the same moment; only a real loss shrinks the dock.
                main.post { if (focusedIcon == null) animateAmount(0f) }
            }
        }
    }

    private fun magnifyTo(index: Int) {
        if (index < 0) return
        cursorAnim?.cancel()
        if (magAmt < 0.02f) { magCursor = index.toFloat(); animateAmount(1f); applyMag(); return }
        animateAmount(1f)
        cursorAnim = android.animation.ValueAnimator.ofFloat(magCursor, index.toFloat()).apply {
            duration = 300
            interpolator = android.view.animation.OvershootInterpolator(0.8f)
            addUpdateListener { magCursor = it.animatedValue as Float; applyMag() }
            start()
        }
    }

    private fun animateAmount(to: Float) {
        amtAnim?.cancel()
        if (magAmt == to) return
        amtAnim = android.animation.ValueAnimator.ofFloat(magAmt, to).apply {
            duration = 260
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { magAmt = it.animatedValue as Float; applyMag() }
            start()
        }
    }

    /**
     * Scales every icon by its distance from the cursor (a position between icons, so it glides) and slides the
     * icons apart so the bigger ones do not overlap. The icon under the cursor stays where it was.
     */
    private fun applyMag() {
        val n = row.childCount
        if (n == 0) return
        val scale = FloatArray(n)
        for (i in 0 until n) {
            val d = Math.abs(i - magCursor)
            val w = if (d >= magReach) 0f else 0.5f * (1f + Math.cos(Math.PI * d / magReach).toFloat())
            scale[i] = 1f + (magMax - 1f) * w * magAmt
        }
        val first = row.getChildAt(0)
        val origCenter = FloatArray(n) { row.getChildAt(it).left + iconPx / 2f }
        val newCenter = FloatArray(n)
        var x = first.left.toFloat()
        for (i in 0 until n) {
            val wd = iconPx * scale[i]
            newCenter[i] = x + wd / 2f
            x += wd + gapPx
        }
        val c = magCursor.coerceIn(0f, (n - 1).toFloat())
        val lo = c.toInt().coerceAtMost(n - 1)
        val hi = (lo + 1).coerceAtMost(n - 1)
        val t = c - lo
        val shift = (origCenter[lo] + (origCenter[hi] - origCenter[lo]) * t) - (newCenter[lo] + (newCenter[hi] - newCenter[lo]) * t)
        for (i in 0 until n) {
            val v = row.getChildAt(i)
            v.pivotX = v.width / 2f
            v.pivotY = v.height.toFloat()
            v.scaleX = scale[i]
            v.scaleY = scale[i]
            v.translationX = newCenter[i] + shift - origCenter[i]
        }
        // The glass grows upward with the icons, and settles back when the dock loses focus.
        val want = barH + (iconPx * 0.24f * magAmt).toInt()
        val lp = bar.layoutParams
        if (lp.height != want) { lp.height = want; bar.layoutParams = lp }
        focusedIcon?.let { placeTooltip(it) }
    }

    /** Apps whose art is a wide banner get their launcher icon instead, loaded off the main thread. */
    private fun loadIcons(order: List<AppEntry>, missing: List<Pair<DockIcon, String>>) {
        val byPkg = order.associateBy { it.pkg }
        val pm = context.packageManager
        val px = iconPx
        Thread {
            for ((icon, pkg) in missing) {
                val b: Bitmap? = try {
                    val d = pm.getApplicationIcon(pkg)
                    val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
                    d.setBounds(0, 0, px, px)
                    d.draw(Canvas(bmp))
                    bmp
                } catch (e: Throwable) { null }
                main.post { icon.bitmap = b ?: byPkg[pkg]?.art }
            }
        }.apply { priority = Thread.MIN_PRIORITY; isDaemon = true }.start()
    }

    private fun showTooltip(icon: DockIcon) {
        tooltip.text = icon.label
        tooltip.visibility = View.VISIBLE
        placeTooltip(icon)
        main.postDelayed({ if (focusedIcon === icon) placeTooltip(icon) }, 380)
    }

    private fun placeTooltip(icon: DockIcon) {
        tooltip.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val a = IntArray(2)
        val b = IntArray(2)
        icon.getLocationInWindow(a)
        getLocationInWindow(b)
        val cx = a[0] - b[0] + icon.width * icon.scaleX / 2f
        val top = a[1] - b[1]
        val w = tooltip.measuredWidth
        tooltip.translationX = (cx - w / 2f).coerceIn(dp(8f), (width - w - dp(8f)).coerceAtLeast(dp(8f)))
        tooltip.translationY = top - tooltip.measuredHeight - dp(10f)
    }

    fun invalidateGlass() {
        clock.invalidate()
        bar.invalidate()
        button.invalidate()
    }

    /** Focus goes to the icon that had it last, or the first one. */
    fun focusFirst() {
        val target = lastFocus?.takeIf { it.parent != null } ?: (if (row.childCount > 0) row.getChildAt(0) else null)
        (target ?: button).requestFocus()
    }
}

/**
 * Asks for the weather city on the D-pad keyboard (Settings > Weather city). Typing stays on the TV: the city name
 * is only sent to wttr.in when the weather is fetched.
 */
class CityPrompt(private val home: HomeScreen) : FrameLayout(home.ctx) {
    var isOpen = false
        private set
    private var text = ""
    private var onClosed: (() -> Unit)? = null

    private val dim = View(context).apply { setBackgroundColor(0xB3000000.toInt()) }
    private val panel = GlassBox(context, dp(30f)).apply {
        glass.tint = 0.10f
        glass.dark = 0.30f
        glass.sheen = 0.10f
        shadowAlpha = 0.5f
    }
    private var firstKey: () -> View? = { null }
    private val field = TextView(context).apply {
        textSize = 22f
        typeface = Fonts.regular
        setTextColor(Color.WHITE)
        hint = "City name"
        setHintTextColor(0x80FFFFFF.toInt())
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dpi(22f), 0, dpi(22f), 0)
        maxLines = 1
        background = GradientDrawable().apply { setColor(0x26FFFFFF); cornerRadius = dp(23f) }
    }

    init {
        visibility = View.GONE
        clipChildren = false
        addView(dim, LayoutParams(-1, -1))
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
            setPadding(dpi(28f), dpi(24f), dpi(28f), dpi(22f))
        }
        col.addView(TextView(context).apply {
            this.text = "Weather city"
            textSize = 26f; typeface = Fonts.medium; setTextColor(Color.WHITE)
        }, LinearLayout.LayoutParams(-2, -2))
        col.addView(TextView(context).apply {
            this.text = "Shown next to the date on the Night Scene home."
            textSize = 16f; typeface = Fonts.regular; setTextColor(0x99FFFFFF.toInt())
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dpi(4f) })
        col.addView(field, LinearLayout.LayoutParams(dpi(420f), dpi(46f)).apply { topMargin = dpi(14f) })
        val kb = Keyboard(context, digits = false) { k ->
            text = when (k) {
                Keyboard.DEL -> text.dropLast(1)
                Keyboard.CLEAR -> ""
                else -> if (text.length < 40) text + k else text
            }
            field.text = text
        }
        col.addView(kb, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dpi(12f) })
        val buttons = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; clipChildren = false }
        fun button(label: String, click: () -> Unit): RowView {
            val b = RowView(context, label).apply {
                id = View.generateViewId()
                titleView.gravity = Gravity.CENTER
                titleView.textSize = 18f
                onClick = click
            }
            buttons.addView(b, LinearLayout.LayoutParams(dpi(164f), dpi(46f)).apply { leftMargin = dpi(8f); rightMargin = dpi(8f) })
            return b
        }
        button("Cancel") { close() }
        button("No weather") {
            NightStyle.setCity(context, "")
            close()
            home.night.refreshWeather(true)
        }
        val save = button("Save") {
            NightStyle.setCity(context, text)
            close()
            home.night.refreshWeather(true)
        }
        col.addView(buttons, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dpi(14f) })
        kb.downTo(save)
        panel.addView(col, LayoutParams(-2, -2))
        addView(panel, LayoutParams(-2, -2, Gravity.CENTER))
        firstKey = { kb.firstKey() }
    }

    fun open(closed: () -> Unit) {
        if (isOpen) return
        isOpen = true
        onClosed = closed
        text = NightStyle.city(context)
        field.text = text
        visibility = View.VISIBLE
        firstKey()?.requestFocus()
        invalidateDeep(panel)
    }

    fun close() {
        if (!isOpen) return
        isOpen = false
        visibility = View.GONE
        val c = onClosed
        onClosed = null
        c?.invoke()
    }
}

/**
 * Photo backgrounds that ship inside the app (the assets/night folder). They appear in Settings > Background next to the
 * drawn scenes, with ids like "scene:p-night". If a file is missing the desert scene is drawn instead.
 */
object NightPhotos {
    val ALL = listOf(
        "scene:p-night" to "Lake dusk",
        "scene:p-dawn" to "Misty dawn",
        "scene:p-golden" to "Golden volcano",
        "scene:p-fog" to "Pine fog",
        "scene:p-water" to "Clear lake"
    )

    fun render(ctx: Context, name: String, w: Int, h: Int): Bitmap {
        if (name.startsWith("p-")) photo(ctx, name.removePrefix("p-"), w, h)?.let { return it }
        return WallpaperGen.render(if (name.startsWith("p-")) "desert" else name, w, h)
    }

    /**
     * The part of the photo that lies in the clock's rectangle, with only the foreground opaque (the mask is
     * assets/night/<key>_mask.png, white where the foreground is). Drawn over the clock it puts the digits behind it.
     */
    fun cutout(ctx: Context, key: String, sw: Int, sh: Int, left: Int, top: Int, w: Int, h: Int): Bitmap? = try {
        val photo = ctx.assets.open("night/$key.jpg").use { BitmapFactory.decodeStream(it) }
        val mask = ctx.assets.open("night/${key}_mask.png").use { BitmapFactory.decodeStream(it) }
        if (photo == null || mask == null) null
        else {
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val p = Paint(Paint.FILTER_BITMAP_FLAG)
            val m = Matrix()
            m.setScale(sw / photo.width.toFloat(), sh / photo.height.toFloat())
            m.postTranslate(-left.toFloat(), -top.toFloat())
            Canvas(out).drawBitmap(photo, m, p)
            val alpha = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val mm = Matrix()
            mm.setScale(sw / mask.width.toFloat(), sh / mask.height.toFloat())
            mm.postTranslate(-left.toFloat(), -top.toFloat())
            val ap = Paint(Paint.FILTER_BITMAP_FLAG)
            ap.colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
                0f, 0f, 0f, 0f, 0f,
                0f, 0f, 0f, 0f, 0f,
                0f, 0f, 0f, 0f, 0f,
                1f, 0f, 0f, 0f, 0f
            )))
            Canvas(alpha).drawBitmap(mask, mm, ap)
            val dst = Paint()
            dst.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            Canvas(out).drawBitmap(alpha, 0f, 0f, dst)
            photo.recycle(); mask.recycle(); alpha.recycle()
            out
        }
    } catch (e: Throwable) { null }

    private fun photo(ctx: Context, key: String, w: Int, h: Int): Bitmap? = try {
        val src = ctx.assets.open("night/$key.jpg").use { BitmapFactory.decodeStream(it) }
        if (src == null) null
        else if (src.width == w && src.height == h) src
        else {
            val out = Bitmap.createScaledBitmap(src, w, h, true)
            if (out !== src) src.recycle()
            out
        }
    } catch (e: Throwable) { null }
}

/**
 * The opening screen, once each time GlassOS starts: black, "GlassOS" in white and a thin progress line that fills,
 * then everything fades into the home, like the macOS boot screen. It swallows keys while it is up (about 3 s).
 */
class Splash(ctx: Context) : View(ctx) {
    private val word = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Fonts.medium; color = Color.WHITE; textAlign = Paint.Align.CENTER; letterSpacing = 0.03f
    }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var t = 0f

    init {
        setBackgroundColor(Color.BLACK)
        isFocusable = true
        isFocusableInTouchMode = true
        isClickable = true
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean = true
    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean = true

    private fun easeOut(x: Float): Float { val v = x.coerceIn(0f, 1f); val u = 1f - v; return 1f - u * u * u }
    private fun easeInOut(x: Float): Float { val v = x.coerceIn(0f, 1f); return v * v * (3f - 2f * v) }

    fun start() {
        requestFocus()
        android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 3000
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                t = it.animatedValue as Float
                this@Splash.alpha = if (t > 0.86f) 1f - (t - 0.86f) / 0.14f else 1f
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { (parent as? android.view.ViewGroup)?.removeView(this@Splash) }
            })
            start()
        }
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val a = easeOut(t / 0.28f)
        val s = 0.92f + 0.08f * easeOut(t / 0.4f) + 0.03f * t
        word.textSize = h * 0.075f
        word.alpha = (255 * a).toInt()
        val cy = h * 0.47f
        c.save()
        c.scale(s, s, w / 2f, cy)
        c.drawText("GlassOS", w / 2f, cy - (word.ascent() + word.descent()) / 2f, word)
        c.restore()
        if (t > 0.22f) {
            val ba = easeOut((t - 0.22f) / 0.1f)
            val bw = w * 0.14f
            val bh = dp(3f)
            val top = cy + h * 0.11f
            track.color = alphaOf(Color.WHITE, 0.22f * ba)
            rect.set(w / 2f - bw / 2f, top, w / 2f + bw / 2f, top + bh)
            c.drawRoundRect(rect, bh / 2f, bh / 2f, track)
            val p = easeInOut((t - 0.25f) / 0.6f)
            fillP.color = alphaOf(Color.WHITE, ba)
            rect.set(w / 2f - bw / 2f, top, w / 2f - bw / 2f + bw * p, top + bh)
            c.drawRoundRect(rect, bh / 2f, bh / 2f, fillP)
        }
    }

    companion object {
        @Volatile private var shown = false

        /** Puts the opening screen over the activity's content; only the first call in a process does anything. */
        fun show(a: android.app.Activity) {
            if (shown) return
            shown = true
            val s = Splash(a)
            a.addContentView(s, android.view.ViewGroup.LayoutParams(-1, -1))
            s.post { s.start() }
        }
    }
}
