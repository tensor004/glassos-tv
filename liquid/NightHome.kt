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
import android.graphics.PathMeasure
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

    /** Lets the edge fade apply alpha straight to the drawing, without an offscreen layer per icon. */
    override fun hasOverlappingRendering(): Boolean = false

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
    /** The dock is scrolled by the magnification engine, not by Android's focus scrolling. */
    override fun computeScrollDeltaToGetChildRectOnScreen(rect: android.graphics.Rect): Int = 0

    override fun arrowScroll(direction: Int): Boolean {
        val cur = findFocus()
        val next = android.view.FocusFinder.getInstance().findNextFocus(this, if (cur === this) null else cur, direction)
        return next != null && next.requestFocus(direction)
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
    /** Dock magnification as on macOS: the icon under the cursor grows to [magMax] times, its neighbours follow a Gaussian bell (sigma [magSigma] icons, cut off at [magReach]). */
    private val magMax = 1.8f
    private val magSigma = 1.1f
    private val magReach = 3.2f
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
        isHorizontalFadingEdgeEnabled = false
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
    // One spring-driven state moves the magnification, the spacing and the scrolling of the dock together.
    private var magCursor = 0f
    private var cursorV = 0f
    private var cursorTarget = 0f
    private var magAmt = 0f
    private var amtV = 0f
    private var amtTarget = 0f
    private var loopOn = false
    private var lastNs = 0L
    private val tick = Runnable { step() }
    private var scales = FloatArray(0)
    private var lefts = FloatArray(0)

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
        // Re-apply the dock layout whenever Android lays the bar or its scroller out (first layout, a changed app list).
        scroll.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyMag() }
        bar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (magAmt > 0f) applyMag() }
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
        magAmt = 0f; amtV = 0f; amtTarget = 0f; magCursor = 0f; cursorV = 0f; cursorTarget = 0f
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
        row.post { applyMag() }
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
                main.post { if (focusedIcon == null) { amtTarget = 0f; kick() } }
            }
        }
    }

    private fun magnifyTo(index: Int) {
        if (index < 0) return
        cursorTarget = index.toFloat()
        amtTarget = 1f
        kick()
    }

    private fun kick() {
        if (loopOn) return
        loopOn = true
        lastNs = 0L
        postOnAnimation(tick)
    }

    /** Critically damped springs (no overshoot) for the cursor position and the overall magnification. */
    private fun step() {
        val now = System.nanoTime()
        var dt = if (lastNs == 0L) 1f / 60f else (now - lastNs) / 1e9f
        lastNs = now
        dt = dt.coerceIn(0.001f, 0.05f)
        val sub = if (dt > 0.02f) 2 else 1
        val h = dt / sub
        repeat(sub) {
            cursorV += (300f * (cursorTarget - magCursor) - 34.6f * cursorV) * h
            magCursor += cursorV * h
            amtV += (240f * (amtTarget - magAmt) - 31f * amtV) * h
            magAmt += amtV * h
        }
        magAmt = magAmt.coerceIn(0f, 1f)
        val settled = Math.abs(cursorTarget - magCursor) < 0.002f && Math.abs(cursorV) < 0.01f &&
            Math.abs(amtTarget - magAmt) < 0.002f && Math.abs(amtV) < 0.01f
        if (settled) {
            magCursor = cursorTarget; magAmt = amtTarget; cursorV = 0f; amtV = 0f
            applyMag()
            loopOn = false
        } else {
            applyMag()
            postOnAnimation(tick)
        }
    }

    /**
     * The whole dock layout for one frame. Each icon's scale falls off as a Gaussian of its distance (in icons) from the
     * cursor; the icons are then laid out edge to edge at their scaled widths, and the dock is scrolled so the cursor
     * stays in view (centred, clamped at both ends). Icons sit on the bottom line and grow upward; those near the dock's
     * edges fade out instead of being cut off.
     */
    private fun applyMag() {
        val n = row.childCount
        val viewW = scroll.width.toFloat()
        if (n == 0 || viewW <= 0f) return
        if (scales.size != n) { scales = FloatArray(n); lefts = FloatArray(n) }
        val twoS2 = 2f * magSigma * magSigma
        val e0 = Math.exp(-(magReach * magReach / twoS2).toDouble()).toFloat()
        for (i in 0 until n) {
            val d = Math.abs(i - magCursor)
            val g = if (d >= magReach) 0f else ((Math.exp(-(d * d / twoS2).toDouble()).toFloat() - e0) / (1f - e0))
            scales[i] = 1f + (magMax - 1f) * g * magAmt
        }
        val l0 = row.getChildAt(0).left.toFloat()
        var x = l0
        for (i in 0 until n) { lefts[i] = x; x += iconPx * scales[i] + gapPx }
        val contentL = l0 - padH
        val contentR = x - gapPx + padH
        val c = magCursor.coerceIn(0f, (n - 1).toFloat())
        val lo = c.toInt().coerceAtMost(n - 1)
        val hi = (lo + 1).coerceAtMost(n - 1)
        val t = c - lo
        val cLo = lefts[lo] + iconPx * scales[lo] / 2f
        val cHi = lefts[hi] + iconPx * scales[hi] / 2f
        val center = cLo + (cHi - cLo) * t
        val wc = contentR - contentL
        val off = if (wc <= viewW) contentL - (viewW - wc) / 2f else (center - viewW / 2f).coerceIn(contentL, contentR - viewW)
        val fz = iconPx * 0.8f
        for (i in 0 until n) {
            val v = row.getChildAt(i)
            val s = scales[i]
            val cx = lefts[i] + iconPx * s / 2f - off
            v.pivotX = v.width / 2f
            v.pivotY = v.height.toFloat()
            v.scaleX = s
            v.scaleY = s
            v.translationX = cx - (v.left + v.width / 2f)
            val d = Math.min(cx, viewW - cx)
            val a = ((d + iconPx * 0.1f) / fz).coerceIn(0f, 1f)
            v.alpha = a * a * (3f - 2f * a)
        }
        // The glass grows upward with the icons and settles back when the dock loses focus (no layout pass).
        val want = barH + (iconPx * 0.24f * magAmt).toInt()
        val top = bar.bottom - want
        if (bar.top != top) bar.top = top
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
 * The opening screen, once each time GlassOS starts: black, with "glassOS" written out in white in one-line script, as
 * if by hand (a pen path drawn with PathMeasure), then held and faded into the home. It swallows keys while it is up
 * (about 3.6 s).
 */
class Splash(ctx: Context) : View(ctx) {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 24f
        color = Color.WHITE
    }
    private val full = Path()
    private val part = Path()
    private val bounds = RectF()
    private val measure: PathMeasure
    private val total: Float
    private var t = 0f

    init {
        setBackgroundColor(Color.BLACK)
        isFocusable = true
        isFocusableInTouchMode = true
        isClickable = true
        val p = full
        p.moveTo(215.0f, 214.0f)
        p.cubicTo(207.2f, 212.3f, 183.2f, 201.7f, 168.0f, 204.0f)
        p.cubicTo(152.8f, 206.3f, 132.7f, 218.3f, 124.0f, 228.0f)
        p.cubicTo(115.3f, 237.7f, 112.3f, 250.7f, 116.0f, 262.0f)
        p.cubicTo(119.7f, 273.3f, 133.3f, 291.3f, 146.0f, 296.0f)
        p.cubicTo(158.7f, 300.7f, 180.7f, 297.3f, 192.0f, 290.0f)
        p.cubicTo(203.3f, 282.7f, 210.0f, 264.7f, 214.0f, 252.0f)
        p.cubicTo(218.0f, 239.3f, 215.5f, 206.0f, 216.0f, 214.0f)
        p.cubicTo(216.5f, 222.0f, 217.7f, 273.7f, 217.0f, 300.0f)
        p.cubicTo(216.3f, 326.3f, 217.5f, 352.3f, 212.0f, 372.0f)
        p.cubicTo(206.5f, 391.7f, 196.3f, 408.7f, 184.0f, 418.0f)
        p.cubicTo(171.7f, 427.3f, 151.7f, 429.7f, 138.0f, 428.0f)
        p.cubicTo(124.3f, 426.3f, 107.3f, 415.7f, 102.0f, 408.0f)
        p.cubicTo(96.7f, 400.3f, 102.3f, 387.0f, 106.0f, 382.0f)
        p.cubicTo(109.7f, 377.0f, 121.0f, 378.7f, 124.0f, 378.0f)
        p.moveTo(228.0f, 302.0f)
        p.cubicTo(235.0f, 293.3f, 256.7f, 275.3f, 270.0f, 250.0f)
        p.cubicTo(283.3f, 224.7f, 297.3f, 177.3f, 308.0f, 150.0f)
        p.cubicTo(318.7f, 122.7f, 325.0f, 100.0f, 334.0f, 86.0f)
        p.cubicTo(343.0f, 72.0f, 354.0f, 65.7f, 362.0f, 66.0f)
        p.cubicTo(370.0f, 66.3f, 381.0f, 74.0f, 382.0f, 88.0f)
        p.cubicTo(383.0f, 102.0f, 374.7f, 127.0f, 368.0f, 150.0f)
        p.cubicTo(361.3f, 173.0f, 347.7f, 204.3f, 342.0f, 226.0f)
        p.cubicTo(336.3f, 247.7f, 332.3f, 267.7f, 334.0f, 280.0f)
        p.cubicTo(335.7f, 292.3f, 343.0f, 299.3f, 352.0f, 300.0f)
        p.cubicTo(361.0f, 300.7f, 376.7f, 294.7f, 388.0f, 284.0f)
        p.cubicTo(399.3f, 273.3f, 407.7f, 247.7f, 420.0f, 236.0f)
        p.cubicTo(432.3f, 224.3f, 448.7f, 216.0f, 462.0f, 214.0f)
        p.cubicTo(475.3f, 212.0f, 494.3f, 216.0f, 500.0f, 224.0f)
        p.cubicTo(505.7f, 232.0f, 501.3f, 250.0f, 496.0f, 262.0f)
        p.cubicTo(490.7f, 274.0f, 478.3f, 291.0f, 468.0f, 296.0f)
        p.cubicTo(457.7f, 301.0f, 440.0f, 297.7f, 434.0f, 292.0f)
        p.cubicTo(428.0f, 286.3f, 426.0f, 272.7f, 432.0f, 262.0f)
        p.cubicTo(438.0f, 251.3f, 458.0f, 229.7f, 470.0f, 228.0f)
        p.cubicTo(482.0f, 226.3f, 497.3f, 241.3f, 504.0f, 252.0f)
        p.cubicTo(510.7f, 262.7f, 505.0f, 284.0f, 510.0f, 292.0f)
        p.cubicTo(515.0f, 300.0f, 526.3f, 300.7f, 534.0f, 300.0f)
        p.cubicTo(541.7f, 299.3f, 552.3f, 290.0f, 556.0f, 288.0f)
        p.moveTo(634.0f, 224.0f)
        p.cubicTo(630.0f, 221.2f, 618.7f, 208.0f, 610.0f, 207.0f)
        p.cubicTo(601.3f, 206.0f, 587.3f, 211.8f, 582.0f, 218.0f)
        p.cubicTo(576.7f, 224.2f, 574.0f, 237.0f, 578.0f, 244.0f)
        p.cubicTo(582.0f, 251.0f, 597.0f, 254.7f, 606.0f, 260.0f)
        p.cubicTo(615.0f, 265.3f, 627.7f, 269.7f, 632.0f, 276.0f)
        p.cubicTo(636.3f, 282.3f, 636.7f, 292.7f, 632.0f, 298.0f)
        p.cubicTo(627.3f, 303.3f, 613.7f, 308.7f, 604.0f, 308.0f)
        p.cubicTo(594.3f, 307.3f, 579.0f, 296.3f, 574.0f, 294.0f)
        p.moveTo(724.0f, 224.0f)
        p.cubicTo(720.0f, 221.2f, 708.7f, 208.0f, 700.0f, 207.0f)
        p.cubicTo(691.3f, 206.0f, 677.3f, 211.8f, 672.0f, 218.0f)
        p.cubicTo(666.7f, 224.2f, 664.0f, 237.0f, 668.0f, 244.0f)
        p.cubicTo(672.0f, 251.0f, 687.0f, 254.7f, 696.0f, 260.0f)
        p.cubicTo(705.0f, 265.3f, 717.7f, 269.7f, 722.0f, 276.0f)
        p.cubicTo(726.3f, 282.3f, 726.7f, 292.7f, 722.0f, 298.0f)
        p.cubicTo(717.3f, 303.3f, 703.7f, 308.7f, 694.0f, 308.0f)
        p.cubicTo(684.3f, 307.3f, 669.0f, 296.3f, 664.0f, 294.0f)
        p.moveTo(823.0f, 106.0f)
        p.cubicTo(820.7f, 105.2f, 813.7f, 102.0f, 809.0f, 101.0f)
        p.cubicTo(804.3f, 100.0f, 799.5f, 99.5f, 795.0f, 100.0f)
        p.cubicTo(790.5f, 100.5f, 786.3f, 102.0f, 782.0f, 104.0f)
        p.cubicTo(777.7f, 106.0f, 773.0f, 108.8f, 769.0f, 112.0f)
        p.cubicTo(765.0f, 115.2f, 761.5f, 118.7f, 758.0f, 123.0f)
        p.cubicTo(754.5f, 127.3f, 750.8f, 132.5f, 748.0f, 138.0f)
        p.cubicTo(745.2f, 143.5f, 743.0f, 149.7f, 741.0f, 156.0f)
        p.cubicTo(739.0f, 162.3f, 737.2f, 169.2f, 736.0f, 176.0f)
        p.cubicTo(734.8f, 182.8f, 734.2f, 190.2f, 734.0f, 197.0f)
        p.cubicTo(733.8f, 203.8f, 734.2f, 210.3f, 735.0f, 217.0f)
        p.cubicTo(735.8f, 223.7f, 737.3f, 230.5f, 739.0f, 237.0f)
        p.cubicTo(740.7f, 243.5f, 742.5f, 250.2f, 745.0f, 256.0f)
        p.cubicTo(747.5f, 261.8f, 750.7f, 267.2f, 754.0f, 272.0f)
        p.cubicTo(757.3f, 276.8f, 761.2f, 281.3f, 765.0f, 285.0f)
        p.cubicTo(768.8f, 288.7f, 772.7f, 291.7f, 777.0f, 294.0f)
        p.cubicTo(781.3f, 296.3f, 786.3f, 298.0f, 791.0f, 299.0f)
        p.cubicTo(795.7f, 300.0f, 800.5f, 300.5f, 805.0f, 300.0f)
        p.cubicTo(809.5f, 299.5f, 813.7f, 298.0f, 818.0f, 296.0f)
        p.cubicTo(822.3f, 294.0f, 827.0f, 291.2f, 831.0f, 288.0f)
        p.cubicTo(835.0f, 284.8f, 838.5f, 281.3f, 842.0f, 277.0f)
        p.cubicTo(845.5f, 272.7f, 849.2f, 267.5f, 852.0f, 262.0f)
        p.cubicTo(854.8f, 256.5f, 857.0f, 250.3f, 859.0f, 244.0f)
        p.cubicTo(861.0f, 237.7f, 862.8f, 230.8f, 864.0f, 224.0f)
        p.cubicTo(865.2f, 217.2f, 865.8f, 209.8f, 866.0f, 203.0f)
        p.cubicTo(866.2f, 196.2f, 865.8f, 189.7f, 865.0f, 183.0f)
        p.cubicTo(864.2f, 176.3f, 862.7f, 169.5f, 861.0f, 163.0f)
        p.cubicTo(859.3f, 156.5f, 857.8f, 149.3f, 855.0f, 144.0f)
        p.cubicTo(852.2f, 138.7f, 848.0f, 134.2f, 844.0f, 131.0f)
        p.cubicTo(840.0f, 127.8f, 835.3f, 126.2f, 831.0f, 125.0f)
        p.cubicTo(826.7f, 123.8f, 822.0f, 123.7f, 818.0f, 124.0f)
        p.cubicTo(814.0f, 124.3f, 810.5f, 125.3f, 807.0f, 127.0f)
        p.cubicTo(803.5f, 128.7f, 798.7f, 132.8f, 797.0f, 134.0f)
        p.moveTo(988.0f, 128.0f)
        p.cubicTo(983.0f, 123.3f, 969.3f, 103.3f, 958.0f, 100.0f)
        p.cubicTo(946.7f, 96.7f, 928.0f, 101.3f, 920.0f, 108.0f)
        p.cubicTo(912.0f, 114.7f, 908.3f, 129.3f, 910.0f, 140.0f)
        p.cubicTo(911.7f, 150.7f, 920.3f, 162.7f, 930.0f, 172.0f)
        p.cubicTo(939.7f, 181.3f, 958.3f, 186.0f, 968.0f, 196.0f)
        p.cubicTo(977.7f, 206.0f, 986.3f, 219.0f, 988.0f, 232.0f)
        p.cubicTo(989.7f, 245.0f, 985.3f, 263.0f, 978.0f, 274.0f)
        p.cubicTo(970.7f, 285.0f, 956.0f, 295.3f, 944.0f, 298.0f)
        p.cubicTo(932.0f, 300.7f, 914.3f, 295.7f, 906.0f, 290.0f)
        p.cubicTo(897.7f, 284.3f, 896.0f, 268.3f, 894.0f, 264.0f)
        full.computeBounds(bounds, true)
        measure = PathMeasure(full, false)
        var sum = 0f
        do { sum += measure.length } while (measure.nextContour())
        total = sum
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean = true
    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean = true

    private fun ease(x: Float): Float { val v = x.coerceIn(0f, 1f); return (1f - Math.cos(Math.PI * v).toFloat()) / 2f }

    fun start() {
        requestFocus()
        android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 3600
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                t = it.animatedValue as Float
                this@Splash.alpha = if (t > 0.88f) 1f - (t - 0.88f) / 0.12f else 1f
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
        // Writing runs from 8% to 74% of the time, slowing a little at the start and end like a pen.
        val progress = ease(((t - 0.08f) / 0.66f))
        var left = total * progress
        part.reset()
        measure.setPath(full, false)
        do {
            val len = measure.length
            if (left <= 0f) break
            measure.getSegment(0f, minOf(len, left), part, true)
            left -= len
        } while (measure.nextContour())
        val sc = w * 0.36f / bounds.width()
        c.save()
        c.translate(w / 2f - sc * bounds.centerX(), h * 0.5f - sc * bounds.centerY())
        c.scale(sc, sc)
        ink.strokeWidth = 24f
        c.drawPath(part, ink)
        c.restore()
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
