package io.github.abhishekkaisar.glassos

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.KeyEvent
import android.view.ViewTreeObserver
import android.animation.AnimatorSet
import android.animation.ValueAnimator
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.ComposeShader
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
    private val fadePaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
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
        // Opaque in the middle, transparent at every edge (a rounded-rectangle-like fade built from two gradients).
        fadePaint.shader = ComposeShader(
            LinearGradient(0f, 0f, 0f, h.toFloat(), intArrayOf(0, -1, -1, 0), floatArrayOf(0f, 0.22f, 0.78f, 1f), Shader.TileMode.CLAMP),
            LinearGradient(0f, 0f, w.toFloat(), 0f, intArrayOf(0, -1, -1, 0), floatArrayOf(0f, 0.08f, 0.92f, 1f), Shader.TileMode.CLAMP),
            PorterDuff.Mode.MULTIPLY)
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
        // The soft shadow, faded to nothing before the view's edges so it is never cut off in a straight line.
        val sl = c.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
        body.color = 0x01FFFFFF
        body.setShadowLayer(dp(20f), 0f, dp(8f), 0x80000000.toInt())
        c.drawText(text, x, y, body)
        body.clearShadowLayer()
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fadePaint)
        c.restoreToCount(sl)
        body.color = 0x2EFFFFFF
        c.drawText(text, x, y, body)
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
/** What the genie animation needs to know across screens: the app that was opened from the dock. */
internal object Genie {
    @Volatile var pending: String? = null
    /** Set while the Night home is on screen: folds the full-screen card back into the gear. */
    @Volatile var settingsFold: (() -> Unit)? = null
}

/**
 * The macOS genie effect: a window-sized card is drawn as a mesh that is pinched into the dock icon at one end and full
 * screen at the other. [p] = 0 is folded into the icon, 1 is the whole screen; rows near the top lead, so the sides curve.
 */
internal class GenieView(ctx: Context, private val card: Bitmap, var rect: RectF) : View(ctx) {
    var p = 0f
        set(v) { field = v; invalidate() }
    private val cols = 10
    private val rows = 24
    private val verts = FloatArray((cols + 1) * (rows + 1) * 2)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    private fun ease(x: Float): Float { val v = x.coerceIn(0f, 1f); return v * v * (3f - 2f * v) }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || p <= 0.001f) return
        val k = 0.7f
        val iw = Math.max(rect.width(), 4f)
        val icx = rect.centerX(); val icy = rect.centerY()
        var i = 0
        for (r in 0..rows) {
            val v = r / rows.toFloat()
            val e = ease(p * (1f + k) - v * k)
            val y = icy + (h * v - icy) * e
            val cx = icx + (w / 2f - icx) * e
            val ww = iw + (w - iw) * e
            for (q in 0..cols) {
                verts[i++] = cx + (q / cols.toFloat() - 0.5f) * ww
                verts[i++] = y
            }
        }
        c.drawBitmapMesh(card, cols, rows, verts, 0, null, 0, paint)
    }
}

class DockIcon(ctx: Context, private val size: Int, val label: String, val pkg: String?, private val gear: Boolean = false) : View(ctx) {
    var onClick: (() -> Unit)? = null
    var onFocus: ((Boolean) -> Unit)? = null
    var onLongPress: (() -> Unit)? = null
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
        setOnLongClickListener { if (onLongPress != null) { onLongPress?.invoke(); true } else false }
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
    private val dateRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }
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
    /** While icons are magnified the glass widens with them, up to nearly the full screen width. */
    private val barWideW = (sw * 96 / 100)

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
        val greeting = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; clipChildren = false; clipToPadding = false }
        // The soft text shadow is wider than the text itself. Each line gets room around it (and the same amount of negative margin, so
        // nothing moves), so the blur is never cut off by the view's edge, which showed as a box behind each line.
        val room = dpi(16f)
        for (t in listOf(hello, dateLine, wxSep, wxText)) t.setPadding(room, room, room, room)
        fun roomLp(left: Int = 0) = LinearLayout.LayoutParams(-2, -2).apply { setMargins(-room + left, -room, -room, -room) }
        greeting.addView(hello, roomLp())
        dateRow.addView(dateLine, roomLp())
        dateRow.addView(wxSep, roomLp(dpi(8f)))
        dateRow.addView(wxIcon, LinearLayout.LayoutParams(sh * 24 / 1080, sh * 24 / 1080).apply { leftMargin = dpi(8f) })
        dateRow.addView(wxText, roomLp(dpi(5f)))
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
        if (visibility == View.VISIBLE && active) {
            updateTime(); refreshWeather(false)
            // The full-screen card is already up (see onAttachedToWindow or kept from the launch): fold it on the next frame.
            if (Genie.pending != null) postOnAnimation { genieClose() }
        } else if (visibility != View.VISIBLE && Genie.pending == null) {
            dropGenie()
        }
        if (visibility != View.VISIBLE && busy) leaveMenuAndMove()
    }

    // ---------- Genie (open and close animation) ----------

    private var genie: GenieView? = null
    private var genieAnim: android.animation.ValueAnimator? = null
    private val genieGiveUp = Runnable { if (genie != null && windowVisibility == View.VISIBLE) genieClose() }

    private fun dropGenie() {
        removeCallbacks(genieGiveUp)
        genieAnim?.cancel(); genieAnim = null
        genie?.let { removeView(it) }
        genie = null
    }

    private fun iconRect(icon: View?): RectF {
        if (icon == null || icon.width == 0) {
            val w = sw * 0.04f
            return RectF(sw / 2f - w, sh - sh * 0.06f, sw / 2f + w, sh - sh * 0.03f)
        }
        val a = IntArray(2); val b = IntArray(2)
        icon.getLocationInWindow(a); getLocationInWindow(b)
        val l = (a[0] - b[0]).toFloat(); val t = (a[1] - b[1]).toFloat()
        return RectF(l, t, l + icon.width * icon.scaleX, t + icon.height * icon.scaleY)
    }

    private fun cardFor(icon: Bitmap?): Bitmap {
        val w = sw; val h = sh
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val r = RectF(0f, 0f, w.toFloat(), h.toFloat())
        p.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), 0xFF202228.toInt(), 0xFF0E0F12.toInt(), Shader.TileMode.CLAMP)
        c.drawRect(r, p)
        p.shader = null
        p.style = Paint.Style.STROKE; p.strokeWidth = 6f; p.color = 0x33FFFFFF
        c.drawRect(3f, 3f, w - 3f, h - 3f, p)
        if (icon != null) {
            val s = h * 0.22f
            c.drawBitmap(icon, null, RectF((w - s) / 2f, (h - s) / 2f, (w + s) / 2f, (h + s) / 2f), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        return b
    }

    private fun playGenie(from: Float, to: Float, ms: Long, interp: android.view.animation.Interpolator, end: () -> Unit) {
        val v = genie ?: return
        genieAnim?.cancel()
        genieAnim = android.animation.ValueAnimator.ofFloat(from, to).apply {
            duration = ms
            interpolator = interp
            addUpdateListener { v.p = it.animatedValue as Float }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(a: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(a: android.animation.Animator) { if (!cancelled) end() }
            })
            start()
        }
    }

    /** Opening: a card folded into the dock icon unfolds to the full screen, then the app starts underneath. */
    private fun genieLaunch(icon: DockIcon, pkg: String) {
        if (genie != null) return
        val v = GenieView(context, cardFor(icon.bitmap), iconRect(icon))
        v.p = 0f
        genie = v
        addView(v, LayoutParams(-1, -1))
        Genie.pending = pkg
        playGenie(0f, 1f, 820, android.view.animation.PathInterpolator(0.4f, 0f, 0.15f, 1f)) {
            home.launch(pkg, null)
            postDelayed(genieGiveUp, 2600)
        }
    }

    private fun gearCard(): Bitmap {
        val b = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        Glyphs.draw(Canvas(b), Glyph.GEAR, 128f, 128f, 150f, 0xFFE8E8EC.toInt(), Paint(Paint.ANTI_ALIAS_FLAG))
        return b
    }

    /** The gear in the dock opens Settings the same way: the card unfolds, Settings fades in over it. */
    private fun genieSettings(gear: DockIcon) {
        if (genie != null) return
        val v = GenieView(context, cardFor(gearCard()), iconRect(gear))
        v.p = 0f
        genie = v
        addView(v, LayoutParams(-1, -1))
        playGenie(0f, 1f, 820, android.view.animation.PathInterpolator(0.4f, 0f, 0.15f, 1f)) {
            home.openSettings()
            postDelayed({ dropGenie() }, 320)
        }
    }

    /** Settings closed: the card is full screen again, then folds back into the gear. */
    private fun genieFoldSettings() {
        dropGenie()
        val gear = (0 until row.childCount).map { row.getChildAt(it) as DockIcon }.firstOrNull { it.pkg == null }
        val v = GenieView(context, cardFor(gearCard()), iconRect(gear))
        genie = v
        addView(v, LayoutParams(-1, -1))
        v.p = 1f
        playGenie(1f, 0f, 740, android.view.animation.PathInterpolator(0.3f, 0f, 0.2f, 1f)) { dropGenie() }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        Genie.settingsFold = { genieFoldSettings() }
        // Coming back from an app: cover the home with the card before its first frame, so nothing blinks.
        val pkg = Genie.pending
        if (pkg != null && genie == null && active) {
            val icon = (0 until row.childCount).map { row.getChildAt(it) as DockIcon }.firstOrNull { it.pkg == pkg }
            val v = GenieView(context, cardFor(icon?.bitmap), iconRect(icon))
            v.p = 1f
            genie = v
            addView(v, LayoutParams(-1, -1))
        }
    }

    override fun onDetachedFromWindow() {
        Genie.settingsFold = null
        super.onDetachedFromWindow()
    }

    /** Closing: back on the home screen, the card folds into the icon of the app that was just left. */
    private fun genieClose() {
        val pkg = Genie.pending
        Genie.pending = null
        removeCallbacks(genieGiveUp)
        val icon = (0 until row.childCount).map { row.getChildAt(it) as DockIcon }.firstOrNull { it.pkg == pkg }
        val v = genie ?: GenieView(context, cardFor(icon?.bitmap), iconRect(icon)).also {
            genie = it
            addView(it, LayoutParams(-1, -1))
        }
        v.rect = iconRect(icon)
        v.p = 1f
        playGenie(v.p, 0f, 740, android.view.animation.PathInterpolator(0.3f, 0f, 0.2f, 1f)) { dropGenie() }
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
            icon.onClick = { genieLaunch(icon, e.pkg) }
            icon.onLongPress = { openMenu(icon) }
            wire(icon)
            addIcon(icon)
        }
        val gear = DockIcon(context, iconPx, "Settings", null, gear = true)
        gear.onClick = { genieSettings(gear) }
        wire(gear)
        addIcon(gear)
        val n = order.size + 1
        val content = n * iconPx + (n - 1) * gapPx + 2 * padH
        val lp = bar.layoutParams
        lp.width = minOf(content, barWideW)
        bar.layoutParams = lp
        if (missing.isNotEmpty()) loadIcons(order, missing)
        if (hadFocus) {
            val again = (0 until row.childCount).map { row.getChildAt(it) as DockIcon }
            (again.firstOrNull { it.pkg != null && it.pkg == keep } ?: again.firstOrNull())?.requestFocus()
        }
        bar.invalidate()
        row.post {
            applyMag()
            // Nothing holds the focus yet (the home has just come up): the selector goes to the first app, so the remote works at once.
            if (!Splash.isBusy && !hadFocus && focusedIcon == null && !busy && windowVisibility == View.VISIBLE && home.resumed) focusFirst()
        }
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
        bar.glass.cacheStatic = false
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
            bar.glass.cacheStatic = true
            bar.invalidate()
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
        if (n == 0 || scroll.width <= 0 || width <= 0) return
        if (scales.size != n) { scales = FloatArray(n); lefts = FloatArray(n) }
        // When every icon does not fit the screen at rest, they all shrink a little (as the macOS dock does) instead of being cropped.
        val full = n * iconPx + (n - 1) * gapPx
        val fit = Math.min(1f, (barWideW - 2f * padH) / full)
        val twoS2 = 2f * magSigma * magSigma
        val e0 = Math.exp(-(magReach * magReach / twoS2).toDouble()).toFloat()
        for (i in 0 until n) {
            val d = Math.abs(i - magCursor)
            val g = if (d >= magReach) 0f else ((Math.exp(-(d * d / twoS2).toDouble()).toFloat() - e0) / (1f - e0))
            scales[i] = fit * (1f + (magMax - 1f) * g * magAmt)
        }
        val l0 = row.getChildAt(0).left.toFloat()
        var x = l0
        for (i in 0 until n) { lefts[i] = x; x += iconPx * scales[i] + gapPx * fit }
        val contentL = l0 - padH
        val contentR = x - gapPx * fit + padH
        // The glass is as wide as the magnified icons need (macOS: the dock widens as icons grow), centred on screen.
        val bw = Math.min(contentR - contentL, barWideW.toFloat()).toInt().coerceAtLeast(1)
        val bl = (width - bw) / 2
        if (bar.left != bl || bar.right != bl + bw) { bar.left = bl; bar.right = bl + bw }
        if (scroll.left != 0 || scroll.right != bw) { scroll.left = 0; scroll.right = bw }
        // The glass is only as tall as the (shrunk) icons need; the icon row keeps its bottom line.
        val pad = (barH - iconPx) / 2
        val bh = (iconPx * fit).toInt() + 2 * pad
        val sTop = bh - (barH + headroom)
        if (bar.top != bar.bottom - bh) bar.top = bar.bottom - bh
        if (scroll.top != sTop || scroll.bottom != bh) { scroll.top = sTop; scroll.bottom = bh }
        val viewW = bw.toFloat()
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
            v.translationX = cx - (v.left + v.width / 2f) + (slide[v] ?: 0f)
            val d = Math.min(cx, viewW - cx)
            val a = ((d + iconPx * 0.1f) / fz).coerceIn(0f, 1f)
            v.alpha = a * a * (3f - 2f * a)
        }
        focusedIcon?.let { placeTooltip(it) }
    }

    private val iconQueue = java.util.ArrayDeque<Pair<DockIcon, Bitmap?>>()
    private var draining = false
    private fun drainIcons() {
        var k = 0
        while (k < 2) { val q = iconQueue.poll() ?: break; q.first.bitmap = q.second; k++ }
        if (iconQueue.isNotEmpty()) postOnAnimation { drainIcons() } else draining = false
    }

    /** The app's icon in its largest density (xxxhdpi), where the app has one; null falls back to the default icon. */
    private fun hiResIcon(pm: android.content.pm.PackageManager, pkg: String): android.graphics.drawable.Drawable? = try {
        val ai = pm.getApplicationInfo(pkg, 0)
        if (ai.icon == 0) null else pm.getResourcesForApplication(ai).getDrawableForDensity(ai.icon, 640, null)
    } catch (e: Throwable) { null }

    /** Apps whose art is a wide banner get their launcher icon instead, loaded off the main thread. */
    private fun loadIcons(order: List<AppEntry>, missing: List<Pair<DockIcon, String>>) {
        val byPkg = order.associateBy { it.pkg }
        val pm = context.packageManager
        // Twice the shown size, so the icon is still sharp when the dock magnifies it (the 2:1 step down at rest is clean).
        val px = iconPx * 2
        Thread {
            for ((icon, pkg) in missing) {
                val b: Bitmap? = try {
                    val d = hiResIcon(pm, pkg) ?: pm.getApplicationIcon(pkg)
                    val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
                    d.setBounds(0, 0, px, px)
                    d.draw(Canvas(bmp))
                    bmp
                } catch (e: Throwable) { null }
                main.post { iconQueue.add(icon to (b ?: byPkg[pkg]?.art)); if (!draining) { draining = true; postOnAnimation { drainIcons() } } }
            }
        }.apply { priority = Thread.MIN_PRIORITY; isDaemon = true }.start()
    }

    private fun showTooltip(icon: DockIcon) {
        tooltip.text = if (moving === icon) "Left or right to move, OK to place" else icon.label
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

    // ---------- Long-press menu and reposition ----------

    private val menuLayer = FrameLayout(context).apply { visibility = View.GONE; clipChildren = false }
    private val menuScrim = View(context).apply { setBackgroundColor(0x73000000) }
    private val menuPanel = GlassBox(context, sh * 30f / 1080f).apply {
        glass.tint = 0.10f
        glass.dark = 0.30f
        glass.sheen = 0.10f
        shadowAlpha = 0.5f
    }
    private val menuTitle = TextView(context).apply {
        textSize = 15f; typeface = Fonts.medium; setTextColor(0x99FFFFFF.toInt()); gravity = Gravity.CENTER
        maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private var menuList: MenuList? = null
    private var menuOpen = false
    private var menuActions: List<() -> Unit> = emptyList()
    private var menuAnim: AnimatorSet? = null
    private var swallowOk = false
    private var moving: DockIcon? = null
    private var moveStart: List<DockIcon> = emptyList()
    private var wiggle: ValueAnimator? = null
    private var liftAnim: ValueAnimator? = null
    private var slideAnim: ValueAnimator? = null
    private var lastShift = 0L
    private val slide = HashMap<View, Float>()

    init {
        menuLayer.addView(menuScrim, FrameLayout.LayoutParams(-1, -1))
        menuLayer.addView(menuPanel, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
        addView(menuLayer, LayoutParams(-1, -1))
    }

    /** True while the long-press menu is up or an icon is being repositioned: the keys belong to them. */
    val busy: Boolean get() = menuOpen || moving != null

    fun back() { if (menuOpen) closeMenu() else if (moving != null) cancelMove() }

    private fun leaveMenuAndMove() {
        menuAnim?.cancel()
        menuOpen = false
        menuLayer.visibility = View.GONE
        menuPanel.setLayerType(View.LAYER_TYPE_NONE, null)
        if (moving != null) cancelMove()
    }

    private fun openMenu(icon: DockIcon) {
        val pkg = icon.pkg ?: return
        if (menuOpen || moving != null || genie != null) return
        val ai = try { context.packageManager.getApplicationInfo(pkg, 0) } catch (e: Throwable) { null }
        val system = ai != null && (ai.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0 &&
            (ai.flags and android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
        val labels = listOf("Info", "Reposition", if (system) "Hide" else "Uninstall")
        menuActions = listOf({ appInfo(pkg) }, { startMove(icon) }, { if (system) hideApp(pkg) else uninstall(pkg) })
        menuTitle.text = icon.label
        val list = MenuList(context, labels, 2)
        menuList = list
        menuPanel.removeAllViews()
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpi(16f), dpi(14f), dpi(16f), dpi(14f))
        }
        (menuTitle.parent as? android.view.ViewGroup)?.removeView(menuTitle)
        col.addView(menuTitle, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dpi(8f) })
        col.addView(list, LinearLayout.LayoutParams(dpi(250f), -2))
        menuPanel.addView(col, FrameLayout.LayoutParams(-2, -2))
        menuOpen = true
        menuAnim?.cancel()
        menuLayer.visibility = View.VISIBLE
        menuPanel.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val pw = menuPanel.measuredWidth
        val ph = menuPanel.measuredHeight
        val r = iconRect(icon)
        val tx = (r.centerX() - pw / 2f).coerceIn(dp(12f), (width - pw - dp(12f)).coerceAtLeast(dp(12f)))
        val ty = (r.top - ph - dp(16f)).coerceAtLeast(dp(12f))
        menuPanel.translationX = tx
        menuPanel.pivotX = pw / 2f
        menuPanel.pivotY = ph.toFloat()
        menuPanel.alpha = 0f
        menuScrim.alpha = 0f
        menuPanel.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        // The card springs up out of the icon: it grows from its bottom edge with a little overshoot while the home dims behind it.
        val grow = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420
            interpolator = OvershootInterpolator(1.35f)
            addUpdateListener {
                val v = it.animatedValue as Float
                val sc = 0.5f + 0.5f * v
                menuPanel.scaleX = sc; menuPanel.scaleY = sc
                menuPanel.translationY = ty + dp(18f) * (1f - v)
            }
        }
        val fade = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220
            interpolator = DecelerateInterpolator()
            addUpdateListener { menuPanel.alpha = it.animatedValue as Float }
        }
        val dim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 340
            addUpdateListener { menuScrim.alpha = it.animatedValue as Float }
        }
        menuAnim = AnimatorSet().apply {
            playTogether(grow, fade, dim)
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) {
                    menuPanel.setLayerType(View.LAYER_TYPE_NONE, null)
                    invalidateDeep(menuPanel)
                }
            })
            start()
        }
        invalidateDeep(menuPanel)
    }

    private fun closeMenu(then: (() -> Unit)? = null) {
        if (!menuOpen) { then?.invoke(); return }
        menuOpen = false
        menuAnim?.cancel()
        then?.invoke()
        val s0 = menuPanel.scaleX
        val a0 = menuPanel.alpha
        val y0 = menuPanel.translationY
        val d0 = menuScrim.alpha
        menuPanel.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        menuAnim = AnimatorSet().apply {
            val v = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 200
                interpolator = AccelerateInterpolator(1.3f)
                addUpdateListener {
                    val f = it.animatedValue as Float
                    val sc = s0 + (0.62f - s0) * f
                    menuPanel.scaleX = sc; menuPanel.scaleY = sc
                    menuPanel.alpha = a0 * (1f - f)
                    menuPanel.translationY = y0 + dp(12f) * f
                    menuScrim.alpha = d0 * (1f - f)
                }
            }
            play(v)
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(a: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(a: android.animation.Animator) {
                    if (cancelled || menuOpen) return
                    menuLayer.visibility = View.GONE
                    menuPanel.setLayerType(View.LAYER_TYPE_NONE, null)
                }
            })
            start()
        }
    }

    private fun pickMenu() {
        val i = menuList?.sel ?: return
        val action = menuActions.getOrNull(i) ?: return
        swallowOk = true
        closeMenu { action() }
    }

    private fun appInfo(pkg: String) {
        try {
            context.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Throwable) {
            android.widget.Toast.makeText(context, "This TV has no app info screen", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun uninstall(pkg: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Throwable) {
            android.widget.Toast.makeText(context, "Open Info to uninstall this app", android.widget.Toast.LENGTH_SHORT).show()
            appInfo(pkg)
        }
    }

    private fun hideApp(pkg: String) {
        home.prefs.hidden = home.prefs.hidden + pkg
        android.widget.Toast.makeText(context, "Hidden. Settings > Hidden apps shows it again.", android.widget.Toast.LENGTH_LONG).show()
        home.reloadDock()
    }

    // Reposition: the icon lifts and wiggles, left and right move it, OK places it, Back puts everything back.

    private fun startMove(icon: DockIcon) {
        moving = icon
        moveStart = (0 until row.childCount).map { row.getChildAt(it) as DockIcon }
        lastShift = 0L
        showTooltip(icon)
        icon.requestFocus()
        liftAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 300
            interpolator = OvershootInterpolator(2.2f)
            addUpdateListener { icon.translationY = -(it.animatedValue as Float) * dp(14f) }
            start()
        }
        wiggle = ValueAnimator.ofFloat(-1f, 1f).apply {
            duration = 230
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { icon.rotation = (it.animatedValue as Float) * 2.4f }
            start()
        }
    }

    private fun endMove() {
        val ic = moving ?: return
        moving = null
        wiggle?.cancel(); wiggle = null
        liftAnim?.cancel(); liftAnim = null
        ic.animate().rotation(0f).translationY(0f).setDuration(260).setInterpolator(OvershootInterpolator(1.6f)).start()
        if (ic.isFocused) showTooltip(ic)
    }

    private fun fixMargins() {
        for (i in 0 until row.childCount) (row.getChildAt(i).layoutParams as LinearLayout.LayoutParams).leftMargin = if (i == 0) 0 else gapPx
    }

    private fun afterLayout(block: () -> Unit) {
        row.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                row.viewTreeObserver.removeOnPreDrawListener(this)
                block()
                return true
            }
        })
        row.requestLayout()
    }

    private fun shift(dir: Int) {
        val ic = moving ?: return
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastShift < 130) return
        val i = row.indexOfChild(ic)
        val j = i + dir
        if (j < 0 || j > row.childCount - 2) return   // the Settings icon stays last
        lastShift = now
        val other = row.getChildAt(j)
        fun cx(v: View) = v.left + v.width / 2f + v.translationX
        val pa = cx(ic)
        val pb = cx(other)
        row.removeView(ic)
        row.addView(ic, j)
        fixMargins()
        ic.requestFocus()
        magnifyTo(j)
        afterLayout {
            slide.clear()
            applyMag()
            val da = pa - cx(ic)
            val db = pb - cx(other)
            slide[ic] = da; slide[other] = db
            slideAnim?.cancel()
            slideAnim = ValueAnimator.ofFloat(1f, 0f).apply {
                duration = 280
                interpolator = DecelerateInterpolator(1.8f)
                addUpdateListener {
                    val f = it.animatedValue as Float
                    slide[ic] = da * f; slide[other] = db * f
                    applyMag()
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(a: android.animation.Animator) { slide.clear() }
                })
                start()
            }
            applyMag()
        }
    }

    private fun dropMove() {
        val keys = (0 until row.childCount).mapNotNull { (row.getChildAt(it) as DockIcon).pkg }
        endMove()
        if (keys == shownPkgs) return
        val shown = keys.toSet()
        val topN = (home.prefs.dock?.filter { it in shown }?.distinct()?.size ?: HomeScreen.COLS).coerceIn(1, keys.size.coerceAtLeast(1))
        shownPkgs = keys
        home.prefs.dock = keys.take(topN)
        home.prefs.order = keys.drop(topN)
        home.reloadDock()
    }

    private fun cancelMove() {
        val ic = moving ?: return
        slideAnim?.cancel(); slide.clear()
        row.removeAllViews()
        for (v in moveStart) row.addView(v)
        fixMargins()
        ic.requestFocus()
        endMove()
        magnifyTo(row.indexOfChild(ic))
        afterLayout { applyMag() }
    }

    /** Keys while the menu is up or an icon is being moved. Returns true when the key was used. */
    fun handleKey(e: KeyEvent): Boolean {
        val code = e.keyCode
        val down = e.action == KeyEvent.ACTION_DOWN
        val ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
        // The press that picked an item (or placed the icon) must not then launch the app when it is let go.
        if (ok && swallowOk) {
            if (down && e.repeatCount == 0) swallowOk = false
            else { if (!down) swallowOk = false; return true }
        }
        if (menuOpen) {
            when {
                code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_MENU -> return false
                code == KeyEvent.KEYCODE_DPAD_UP -> { if (down) menuList?.move(-1) }
                code == KeyEvent.KEYCODE_DPAD_DOWN -> { if (down) menuList?.move(1) }
                ok -> { if (down && e.repeatCount == 0) pickMenu() }
                else -> return false
            }
            return true
        }
        if (moving != null) {
            when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { if (down) shift(-1); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { if (down) shift(1); return true }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> return true
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (down && e.repeatCount == 0) { dropMove(); swallowOk = true }
                    return true
                }
            }
        }
        return false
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

/** The rows of the long-press menu: a white glass highlight slides between them, and the text under it turns dark. */
internal class MenuList(ctx: Context, private val labels: List<String>, private val dangerIndex: Int) : View(ctx) {
    var sel = 0
        private set
    private var hy = 0f
    private var anim: ValueAnimator? = null
    private val rowH = ctx.dp(48f)
    private val gap = ctx.dp(4f)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.medium; textSize = ctx.dp(18f) }
    private val rect = RectF()

    override fun onMeasure(w: Int, h: Int) {
        val n = labels.size
        setMeasuredDimension(MeasureSpec.getSize(w), (n * rowH + (n - 1) * gap).toInt())
    }

    fun move(d: Int) {
        val n = (sel + d).coerceIn(0, labels.size - 1)
        if (n == sel) return
        sel = n
        anim?.cancel()
        anim = ValueAnimator.ofFloat(hy, n * (rowH + gap)).apply {
            duration = 240
            interpolator = OvershootInterpolator(0.9f)
            addUpdateListener { hy = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDraw(c: Canvas) {
        val r = context.dp(16f)
        rect.set(0f, hy, width.toFloat(), hy + rowH)
        fill.color = 0xEBFFFFFF.toInt()
        c.drawRoundRect(rect, r, r, fill)
        for (i in labels.indices) {
            val y = i * (rowH + gap)
            val f = (1f - Math.abs(hy - y) / (rowH + gap)).coerceIn(0f, 1f)
            val base = if (i == dangerIndex) 0xFFFF7B72.toInt() else 0xF2FFFFFF.toInt()
            txt.color = lerpColor(base, if (i == dangerIndex) 0xFFD1242F.toInt() else 0xFF101218.toInt(), f)
            val by = y + rowH / 2f - (txt.descent() + txt.ascent()) / 2f
            c.drawText(labels[i], context.dp(20f), by, txt)
        }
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
        strokeWidth = 27f
        color = Color.WHITE
    }
    private val full = Path()
    private val part = Path()
    private val bounds = RectF()
    private val measure: PathMeasure
    private val total: Float
    private var t = 0f
    private val mask = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = 40f; color = Color.WHITE
    }
    private val through = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_IN) }
    /** The supplied lettering (white on transparent), placed at its position in the traced path's coordinates. */
    private val logo: Bitmap? = try { ctx.assets.open("night/glass_logo.png").use { android.graphics.BitmapFactory.decodeStream(it) } } catch (e: Throwable) { null }

    init {
        setBackgroundColor(Color.BLACK)
        isFocusable = true
        isFocusableInTouchMode = true
        isClickable = true
        val p = full
        p.moveTo(291.7f, 459.7f)
        p.cubicTo(292.0f, 457.9f, 293.1f, 452.5f, 293.7f, 448.8f)
        p.cubicTo(294.3f, 445.2f, 294.7f, 441.6f, 295.2f, 437.9f)
        p.cubicTo(295.8f, 434.3f, 296.4f, 430.7f, 296.9f, 427.0f)
        p.cubicTo(297.4f, 423.4f, 297.8f, 419.7f, 298.1f, 416.1f)
        p.cubicTo(298.5f, 412.4f, 298.8f, 408.8f, 299.0f, 405.1f)
        p.cubicTo(299.2f, 401.4f, 299.9f, 397.7f, 299.5f, 394.1f)
        p.cubicTo(299.2f, 390.5f, 298.5f, 386.7f, 296.9f, 383.5f)
        p.cubicTo(295.3f, 380.3f, 292.5f, 377.6f, 290.0f, 375.0f)
        p.cubicTo(287.4f, 372.3f, 284.8f, 369.6f, 281.7f, 367.7f)
        p.cubicTo(278.7f, 365.8f, 275.1f, 364.4f, 271.6f, 363.7f)
        p.cubicTo(268.0f, 363.0f, 264.2f, 363.0f, 260.6f, 363.4f)
        p.cubicTo(257.0f, 363.8f, 253.3f, 364.6f, 249.9f, 366.1f)
        p.cubicTo(246.6f, 367.5f, 243.5f, 369.6f, 240.6f, 371.9f)
        p.cubicTo(237.8f, 374.2f, 235.2f, 376.9f, 232.8f, 379.6f)
        p.cubicTo(230.4f, 382.4f, 228.3f, 385.5f, 226.4f, 388.6f)
        p.cubicTo(224.4f, 391.7f, 222.7f, 395.0f, 221.2f, 398.3f)
        p.cubicTo(219.6f, 401.6f, 218.2f, 405.0f, 217.0f, 408.5f)
        p.cubicTo(215.8f, 412.0f, 214.8f, 415.5f, 214.0f, 419.1f)
        p.cubicTo(213.1f, 422.7f, 212.4f, 426.3f, 211.9f, 429.9f)
        p.cubicTo(211.4f, 433.5f, 211.0f, 437.2f, 211.0f, 440.9f)
        p.cubicTo(211.0f, 444.5f, 211.3f, 448.2f, 211.8f, 451.9f)
        p.cubicTo(212.3f, 455.5f, 212.9f, 459.2f, 214.0f, 462.6f)
        p.cubicTo(215.2f, 466.1f, 216.5f, 469.8f, 218.6f, 472.6f)
        p.cubicTo(220.8f, 475.5f, 223.7f, 478.1f, 226.8f, 479.8f)
        p.cubicTo(230.0f, 481.5f, 233.9f, 482.2f, 237.5f, 482.5f)
        p.cubicTo(241.1f, 482.9f, 244.9f, 482.6f, 248.4f, 481.9f)
        p.cubicTo(252.0f, 481.2f, 255.6f, 480.1f, 258.9f, 478.5f)
        p.cubicTo(262.1f, 476.9f, 264.8f, 474.2f, 267.9f, 472.2f)
        p.cubicTo(271.0f, 470.2f, 274.1f, 468.3f, 277.4f, 466.6f)
        p.cubicTo(280.6f, 465.0f, 284.5f, 462.3f, 287.6f, 462.5f)
        p.cubicTo(290.6f, 462.6f, 294.3f, 464.9f, 295.7f, 467.6f)
        p.cubicTo(297.1f, 470.3f, 296.3f, 474.9f, 296.0f, 478.6f)
        p.cubicTo(295.8f, 482.2f, 294.8f, 485.8f, 294.2f, 489.4f)
        p.cubicTo(293.6f, 493.1f, 293.3f, 496.7f, 292.6f, 500.3f)
        p.cubicTo(291.9f, 503.9f, 290.7f, 507.4f, 290.1f, 511.1f)
        p.cubicTo(289.6f, 514.7f, 289.5f, 518.4f, 289.2f, 522.0f)
        p.cubicTo(288.9f, 525.7f, 288.7f, 529.4f, 288.3f, 533.0f)
        p.cubicTo(287.9f, 536.7f, 287.3f, 540.3f, 286.8f, 543.9f)
        p.cubicTo(286.2f, 547.6f, 285.6f, 551.2f, 284.9f, 554.8f)
        p.cubicTo(284.3f, 558.4f, 283.5f, 562.0f, 282.7f, 565.6f)
        p.cubicTo(281.9f, 569.2f, 280.9f, 572.7f, 279.9f, 576.3f)
        p.cubicTo(278.9f, 579.8f, 277.9f, 583.3f, 276.8f, 586.8f)
        p.cubicTo(275.7f, 590.4f, 274.7f, 593.9f, 273.5f, 597.4f)
        p.cubicTo(272.4f, 600.8f, 271.1f, 604.3f, 269.7f, 607.7f)
        p.cubicTo(268.2f, 611.0f, 266.5f, 614.3f, 264.7f, 617.5f)
        p.cubicTo(262.9f, 620.7f, 261.1f, 624.0f, 258.9f, 626.9f)
        p.cubicTo(256.7f, 629.8f, 254.2f, 632.7f, 251.3f, 634.8f)
        p.cubicTo(248.4f, 636.9f, 244.8f, 638.3f, 241.3f, 639.3f)
        p.cubicTo(237.8f, 640.2f, 234.0f, 640.7f, 230.4f, 640.6f)
        p.cubicTo(226.8f, 640.4f, 222.9f, 639.7f, 219.6f, 638.3f)
        p.cubicTo(216.3f, 636.9f, 213.0f, 634.8f, 210.6f, 632.2f)
        p.cubicTo(208.1f, 629.6f, 206.3f, 626.2f, 204.9f, 622.8f)
        p.cubicTo(203.6f, 619.5f, 203.1f, 615.7f, 202.7f, 612.1f)
        p.cubicTo(202.4f, 608.4f, 202.4f, 604.7f, 202.7f, 601.1f)
        p.cubicTo(203.0f, 597.4f, 203.5f, 593.7f, 204.4f, 590.2f)
        p.cubicTo(205.3f, 586.6f, 206.5f, 583.1f, 207.9f, 579.8f)
        p.cubicTo(209.4f, 576.4f, 211.1f, 573.2f, 213.0f, 570.0f)
        p.cubicTo(214.9f, 566.8f, 217.0f, 563.8f, 219.2f, 560.9f)
        p.cubicTo(221.4f, 557.9f, 223.8f, 555.1f, 226.2f, 552.4f)
        p.cubicTo(228.6f, 549.6f, 231.1f, 546.9f, 233.7f, 544.3f)
        p.cubicTo(236.3f, 541.7f, 239.1f, 539.3f, 241.8f, 536.8f)
        p.cubicTo(244.6f, 534.4f, 247.3f, 532.0f, 250.1f, 529.6f)
        p.cubicTo(252.9f, 527.2f, 255.7f, 524.7f, 258.6f, 522.5f)
        p.cubicTo(261.5f, 520.3f, 264.4f, 518.0f, 267.7f, 516.3f)
        p.cubicTo(270.9f, 514.7f, 274.6f, 514.0f, 278.1f, 512.9f)
        p.cubicTo(281.6f, 511.8f, 286.9f, 510.2f, 288.7f, 509.7f)
        p.moveTo(297.3f, 481.3f)
        p.cubicTo(299.1f, 480.8f, 304.3f, 479.1f, 307.8f, 477.9f)
        p.cubicTo(311.3f, 476.8f, 315.1f, 476.1f, 318.4f, 474.5f)
        p.cubicTo(321.6f, 472.8f, 324.5f, 470.4f, 327.4f, 468.1f)
        p.cubicTo(330.2f, 465.8f, 332.8f, 463.1f, 335.6f, 460.7f)
        p.cubicTo(338.3f, 458.2f, 340.9f, 455.5f, 343.8f, 453.2f)
        p.cubicTo(346.6f, 450.9f, 349.6f, 448.7f, 352.8f, 446.9f)
        p.cubicTo(356.0f, 445.1f, 360.5f, 444.7f, 362.8f, 442.3f)
        p.cubicTo(365.2f, 439.9f, 366.3f, 436.0f, 367.0f, 432.5f)
        p.cubicTo(367.7f, 429.0f, 366.9f, 425.1f, 367.0f, 421.4f)
        p.cubicTo(367.1f, 417.7f, 368.0f, 414.1f, 367.8f, 410.4f)
        p.cubicTo(367.7f, 406.7f, 366.5f, 403.1f, 366.2f, 399.5f)
        p.cubicTo(365.9f, 395.8f, 366.0f, 392.1f, 366.0f, 388.4f)
        p.cubicTo(366.0f, 384.7f, 365.9f, 381.0f, 366.0f, 377.3f)
        p.cubicTo(366.2f, 373.6f, 366.6f, 370.0f, 366.9f, 366.3f)
        p.cubicTo(367.1f, 362.6f, 367.3f, 358.9f, 367.7f, 355.3f)
        p.cubicTo(368.0f, 351.6f, 368.6f, 347.9f, 369.1f, 344.3f)
        p.cubicTo(369.6f, 340.6f, 369.9f, 336.9f, 370.4f, 333.3f)
        p.cubicTo(370.9f, 329.6f, 371.4f, 326.0f, 372.0f, 322.3f)
        p.cubicTo(372.5f, 318.7f, 373.1f, 315.0f, 373.7f, 311.4f)
        p.cubicTo(374.3f, 307.7f, 374.9f, 304.1f, 375.7f, 300.5f)
        p.cubicTo(376.5f, 296.9f, 377.4f, 293.3f, 378.3f, 289.7f)
        p.cubicTo(379.2f, 286.1f, 380.0f, 282.5f, 380.9f, 279.0f)
        p.cubicTo(381.8f, 275.4f, 382.6f, 271.8f, 383.7f, 268.3f)
        p.cubicTo(384.8f, 264.7f, 386.1f, 261.3f, 387.5f, 257.8f)
        p.cubicTo(388.8f, 254.4f, 390.2f, 251.0f, 391.6f, 247.6f)
        p.cubicTo(393.1f, 244.2f, 394.5f, 240.8f, 396.4f, 237.6f)
        p.cubicTo(398.2f, 234.4f, 400.2f, 231.2f, 402.5f, 228.4f)
        p.cubicTo(404.9f, 225.6f, 407.4f, 222.7f, 410.4f, 220.7f)
        p.cubicTo(413.5f, 218.8f, 417.2f, 217.3f, 420.7f, 216.8f)
        p.cubicTo(424.2f, 216.2f, 428.4f, 216.2f, 431.6f, 217.4f)
        p.cubicTo(434.9f, 218.6f, 438.2f, 221.1f, 440.3f, 223.9f)
        p.cubicTo(442.4f, 226.7f, 443.3f, 230.6f, 444.2f, 234.2f)
        p.cubicTo(445.2f, 237.7f, 445.6f, 241.4f, 445.9f, 245.1f)
        p.cubicTo(446.2f, 248.8f, 446.1f, 252.5f, 446.0f, 256.2f)
        p.cubicTo(445.9f, 259.9f, 445.7f, 263.6f, 445.3f, 267.2f)
        p.cubicTo(444.9f, 270.9f, 444.4f, 274.6f, 443.7f, 278.2f)
        p.cubicTo(443.1f, 281.8f, 442.3f, 285.4f, 441.4f, 289.0f)
        p.cubicTo(440.6f, 292.6f, 439.7f, 296.2f, 438.7f, 299.7f)
        p.cubicTo(437.7f, 303.3f, 436.7f, 306.8f, 435.6f, 310.3f)
        p.cubicTo(434.4f, 313.9f, 433.2f, 317.3f, 431.9f, 320.8f)
        p.cubicTo(430.5f, 324.2f, 428.9f, 327.6f, 427.5f, 330.9f)
        p.cubicTo(426.0f, 334.3f, 424.5f, 337.7f, 423.0f, 341.1f)
        p.cubicTo(421.4f, 344.4f, 419.9f, 347.8f, 418.2f, 351.1f)
        p.cubicTo(416.6f, 354.4f, 414.9f, 357.7f, 413.2f, 360.9f)
        p.cubicTo(411.4f, 364.1f, 409.5f, 367.3f, 407.7f, 370.5f)
        p.cubicTo(405.8f, 373.7f, 403.9f, 376.9f, 402.0f, 380.0f)
        p.cubicTo(400.1f, 383.2f, 398.2f, 386.4f, 396.1f, 389.4f)
        p.cubicTo(394.0f, 392.4f, 392.1f, 395.9f, 389.4f, 398.2f)
        p.cubicTo(386.6f, 400.5f, 383.0f, 401.8f, 379.7f, 403.3f)
        p.cubicTo(376.3f, 404.9f, 371.1f, 406.7f, 369.3f, 407.3f)
        p.moveTo(365.7f, 441.7f)
        p.cubicTo(366.6f, 443.3f, 369.6f, 447.9f, 371.0f, 451.3f)
        p.cubicTo(372.5f, 454.7f, 372.9f, 458.6f, 374.4f, 462.0f)
        p.cubicTo(375.8f, 465.4f, 377.5f, 468.8f, 379.7f, 471.8f)
        p.cubicTo(381.9f, 474.7f, 384.6f, 477.6f, 387.6f, 479.6f)
        p.cubicTo(390.7f, 481.6f, 394.3f, 482.9f, 397.9f, 483.8f)
        p.cubicTo(401.5f, 484.6f, 405.3f, 484.9f, 409.0f, 484.9f)
        p.cubicTo(412.7f, 484.8f, 416.5f, 484.2f, 420.1f, 483.3f)
        p.cubicTo(423.6f, 482.4f, 427.3f, 481.3f, 430.6f, 479.7f)
        p.cubicTo(433.9f, 478.0f, 436.9f, 475.7f, 439.9f, 473.5f)
        p.cubicTo(442.8f, 471.2f, 445.2f, 468.3f, 448.2f, 466.0f)
        p.cubicTo(451.1f, 463.7f, 454.3f, 461.8f, 457.4f, 459.8f)
        p.cubicTo(460.5f, 457.8f, 464.7f, 456.8f, 467.0f, 454.2f)
        p.cubicTo(469.3f, 451.6f, 470.2f, 447.6f, 471.1f, 444.0f)
        p.cubicTo(472.1f, 440.5f, 472.2f, 436.6f, 472.8f, 433.0f)
        p.cubicTo(473.5f, 429.3f, 474.2f, 425.6f, 475.1f, 422.0f)
        p.cubicTo(476.0f, 418.4f, 477.0f, 414.8f, 478.2f, 411.3f)
        p.cubicTo(479.4f, 407.8f, 480.9f, 404.3f, 482.5f, 401.0f)
        p.cubicTo(484.1f, 397.6f, 485.9f, 394.4f, 487.9f, 391.2f)
        p.cubicTo(489.9f, 388.1f, 492.0f, 384.9f, 494.4f, 382.1f)
        p.cubicTo(496.8f, 379.3f, 499.5f, 376.6f, 502.4f, 374.3f)
        p.cubicTo(505.3f, 372.0f, 508.4f, 369.9f, 511.8f, 368.4f)
        p.cubicTo(515.2f, 366.9f, 518.9f, 366.0f, 522.6f, 365.5f)
        p.cubicTo(526.2f, 365.0f, 530.2f, 364.7f, 533.7f, 365.4f)
        p.cubicTo(537.3f, 366.1f, 540.8f, 367.7f, 543.9f, 369.7f)
        p.cubicTo(546.9f, 371.7f, 549.5f, 374.6f, 552.1f, 377.2f)
        p.cubicTo(554.7f, 379.9f, 557.9f, 382.5f, 559.3f, 385.8f)
        p.cubicTo(560.6f, 389.0f, 560.2f, 393.0f, 560.1f, 396.7f)
        p.cubicTo(560.0f, 400.4f, 559.1f, 404.1f, 558.6f, 407.8f)
        p.cubicTo(558.0f, 411.4f, 557.2f, 415.1f, 556.7f, 418.8f)
        p.cubicTo(556.2f, 422.5f, 555.9f, 426.2f, 555.4f, 429.9f)
        p.cubicTo(555.0f, 433.6f, 554.5f, 437.3f, 554.1f, 441.0f)
        p.cubicTo(553.6f, 444.7f, 552.5f, 448.5f, 552.9f, 452.1f)
        p.cubicTo(553.3f, 455.7f, 555.4f, 459.0f, 556.6f, 462.5f)
        p.cubicTo(557.9f, 466.0f, 558.7f, 469.8f, 560.5f, 473.0f)
        p.cubicTo(562.3f, 476.2f, 564.6f, 479.6f, 567.5f, 481.6f)
        p.cubicTo(570.4f, 483.6f, 574.4f, 484.6f, 578.0f, 485.0f)
        p.cubicTo(581.6f, 485.3f, 585.5f, 484.8f, 589.1f, 483.8f)
        p.cubicTo(592.6f, 482.9f, 596.1f, 481.3f, 599.3f, 479.4f)
        p.cubicTo(602.5f, 477.6f, 605.4f, 475.1f, 608.2f, 472.7f)
        p.cubicTo(610.9f, 470.2f, 613.5f, 467.4f, 615.9f, 464.6f)
        p.cubicTo(618.4f, 461.8f, 620.7f, 458.9f, 622.9f, 455.9f)
        p.cubicTo(625.1f, 452.9f, 627.2f, 449.8f, 629.2f, 446.7f)
        p.cubicTo(631.3f, 443.6f, 633.3f, 440.4f, 635.2f, 437.2f)
        p.cubicTo(637.2f, 434.1f, 639.0f, 430.8f, 640.9f, 427.6f)
        p.cubicTo(642.7f, 424.4f, 644.7f, 421.2f, 646.5f, 417.9f)
        p.cubicTo(648.3f, 414.7f, 650.0f, 411.4f, 651.7f, 408.0f)
        p.cubicTo(653.4f, 404.7f, 654.5f, 401.0f, 656.6f, 398.0f)
        p.cubicTo(658.8f, 395.1f, 662.8f, 393.3f, 664.7f, 390.3f)
        p.cubicTo(666.6f, 387.3f, 667.3f, 383.6f, 668.0f, 380.0f)
        p.cubicTo(668.7f, 376.5f, 668.2f, 372.6f, 668.7f, 368.9f)
        p.cubicTo(669.2f, 365.2f, 670.6f, 359.8f, 671.0f, 358.0f)
        p.moveTo(551.7f, 455.7f)
        p.cubicTo(549.9f, 456.6f, 544.6f, 459.3f, 541.3f, 461.5f)
        p.cubicTo(538.0f, 463.6f, 534.9f, 466.1f, 531.9f, 468.7f)
        p.cubicTo(528.9f, 471.3f, 526.5f, 474.6f, 523.3f, 476.9f)
        p.cubicTo(520.2f, 479.2f, 516.6f, 481.2f, 512.9f, 482.5f)
        p.cubicTo(509.2f, 483.7f, 505.1f, 484.6f, 501.2f, 484.5f)
        p.cubicTo(497.3f, 484.5f, 493.1f, 483.9f, 489.6f, 482.4f)
        p.cubicTo(486.0f, 480.8f, 482.6f, 478.2f, 480.2f, 475.3f)
        p.cubicTo(477.7f, 472.4f, 476.7f, 468.2f, 474.8f, 464.8f)
        p.cubicTo(472.8f, 461.3f, 469.7f, 456.3f, 468.7f, 454.7f)
        p.moveTo(668.3f, 388.7f)
        p.cubicTo(669.9f, 389.7f, 675.2f, 392.3f, 678.0f, 394.8f)
        p.cubicTo(680.9f, 397.4f, 683.0f, 400.7f, 685.3f, 403.8f)
        p.cubicTo(687.6f, 406.8f, 689.7f, 410.0f, 691.8f, 413.2f)
        p.cubicTo(693.9f, 416.5f, 696.1f, 419.7f, 697.9f, 423.0f)
        p.cubicTo(699.7f, 426.4f, 701.4f, 429.9f, 702.8f, 433.4f)
        p.cubicTo(704.3f, 437.0f, 706.0f, 440.5f, 706.7f, 444.3f)
        p.cubicTo(707.4f, 448.0f, 707.1f, 451.9f, 706.9f, 455.7f)
        p.cubicTo(706.6f, 459.5f, 706.1f, 463.4f, 705.1f, 467.1f)
        p.cubicTo(704.1f, 470.8f, 703.0f, 474.7f, 700.9f, 477.7f)
        p.cubicTo(698.8f, 480.8f, 695.8f, 483.7f, 692.6f, 485.6f)
        p.cubicTo(689.4f, 487.5f, 685.4f, 488.3f, 681.6f, 488.9f)
        p.cubicTo(677.9f, 489.5f, 673.9f, 489.5f, 670.2f, 489.0f)
        p.cubicTo(666.4f, 488.5f, 662.5f, 487.7f, 659.1f, 486.0f)
        p.cubicTo(655.7f, 484.3f, 651.5f, 480.2f, 650.0f, 479.0f)
        p.moveTo(708.0f, 443.2f)
        p.cubicTo(709.9f, 442.7f, 715.8f, 441.2f, 719.6f, 440.0f)
        p.cubicTo(723.4f, 438.8f, 727.3f, 437.7f, 730.9f, 435.9f)
        p.cubicTo(734.4f, 434.1f, 737.7f, 431.6f, 740.8f, 429.1f)
        p.cubicTo(744.0f, 426.6f, 747.0f, 423.9f, 749.7f, 420.9f)
        p.cubicTo(752.5f, 418.0f, 754.9f, 414.7f, 757.2f, 411.5f)
        p.cubicTo(759.5f, 408.2f, 761.3f, 404.5f, 763.6f, 401.2f)
        p.cubicTo(765.9f, 398.0f, 769.0f, 395.2f, 771.2f, 392.0f)
        p.cubicTo(773.4f, 388.8f, 775.9f, 385.5f, 776.9f, 381.8f)
        p.cubicTo(778.0f, 378.1f, 777.0f, 373.7f, 777.6f, 369.8f)
        p.cubicTo(778.1f, 365.8f, 779.6f, 360.0f, 780.0f, 358.0f)
        p.moveTo(777.3f, 387.7f)
        p.cubicTo(778.9f, 388.7f, 783.9f, 391.4f, 786.6f, 393.9f)
        p.cubicTo(789.3f, 396.4f, 791.3f, 399.7f, 793.5f, 402.7f)
        p.cubicTo(795.7f, 405.7f, 797.6f, 408.9f, 799.7f, 412.0f)
        p.cubicTo(801.7f, 415.2f, 803.9f, 418.2f, 805.7f, 421.5f)
        p.cubicTo(807.6f, 424.7f, 809.5f, 428.0f, 810.9f, 431.4f)
        p.cubicTo(812.3f, 434.8f, 813.3f, 438.5f, 814.1f, 442.1f)
        p.cubicTo(814.8f, 445.7f, 815.5f, 449.5f, 815.5f, 453.2f)
        p.cubicTo(815.6f, 456.9f, 815.2f, 460.7f, 814.5f, 464.3f)
        p.cubicTo(813.7f, 468.0f, 812.9f, 471.8f, 811.2f, 475.0f)
        p.cubicTo(809.5f, 478.3f, 807.2f, 481.6f, 804.4f, 483.8f)
        p.cubicTo(801.5f, 485.9f, 797.7f, 487.2f, 794.2f, 488.2f)
        p.cubicTo(790.7f, 489.1f, 786.8f, 489.4f, 783.1f, 489.4f)
        p.cubicTo(779.4f, 489.3f, 775.5f, 488.9f, 772.0f, 487.6f)
        p.cubicTo(768.6f, 486.4f, 765.2f, 484.5f, 762.5f, 482.0f)
        p.cubicTo(759.8f, 479.6f, 757.1f, 474.5f, 756.0f, 473.0f)
        p.moveTo(910.0f, 290.0f)
        p.cubicTo(908.8f, 291.4f, 905.1f, 295.5f, 903.0f, 298.4f)
        p.cubicTo(900.8f, 301.4f, 898.9f, 304.6f, 897.1f, 307.8f)
        p.cubicTo(895.2f, 310.9f, 893.5f, 314.2f, 891.9f, 317.5f)
        p.cubicTo(890.3f, 320.8f, 888.7f, 324.2f, 887.4f, 327.6f)
        p.cubicTo(886.0f, 331.0f, 885.0f, 334.6f, 884.0f, 338.1f)
        p.cubicTo(882.9f, 341.6f, 881.9f, 345.2f, 881.0f, 348.7f)
        p.cubicTo(880.1f, 352.3f, 879.3f, 355.9f, 878.6f, 359.5f)
        p.cubicTo(877.9f, 363.1f, 877.4f, 366.8f, 877.0f, 370.5f)
        p.cubicTo(876.6f, 374.1f, 876.2f, 377.8f, 876.0f, 381.4f)
        p.cubicTo(875.8f, 385.1f, 875.6f, 388.8f, 875.6f, 392.5f)
        p.cubicTo(875.6f, 396.2f, 875.8f, 399.9f, 876.0f, 403.5f)
        p.cubicTo(876.3f, 407.2f, 876.6f, 410.9f, 877.1f, 414.5f)
        p.cubicTo(877.6f, 418.1f, 878.1f, 421.8f, 878.9f, 425.4f)
        p.cubicTo(879.6f, 429.0f, 880.6f, 432.6f, 881.7f, 436.1f)
        p.cubicTo(882.7f, 439.6f, 883.8f, 443.2f, 885.2f, 446.5f)
        p.cubicTo(886.6f, 449.9f, 888.3f, 453.2f, 890.1f, 456.4f)
        p.cubicTo(892.0f, 459.6f, 894.0f, 462.7f, 896.3f, 465.6f)
        p.cubicTo(898.6f, 468.4f, 901.1f, 471.1f, 903.9f, 473.6f)
        p.cubicTo(906.6f, 476.0f, 909.5f, 478.3f, 912.6f, 480.3f)
        p.cubicTo(915.8f, 482.2f, 919.1f, 483.9f, 922.5f, 485.2f)
        p.cubicTo(925.9f, 486.5f, 929.5f, 487.5f, 933.1f, 488.1f)
        p.cubicTo(936.8f, 488.8f, 940.5f, 489.0f, 944.1f, 489.0f)
        p.cubicTo(947.8f, 489.0f, 951.5f, 488.9f, 955.2f, 488.3f)
        p.cubicTo(958.8f, 487.8f, 962.4f, 487.0f, 965.9f, 485.9f)
        p.cubicTo(969.4f, 484.7f, 972.8f, 483.2f, 976.1f, 481.5f)
        p.cubicTo(979.3f, 479.8f, 982.5f, 477.9f, 985.5f, 475.8f)
        p.cubicTo(988.5f, 473.6f, 991.3f, 471.3f, 994.0f, 468.8f)
        p.cubicTo(996.7f, 466.2f, 999.2f, 463.5f, 1001.5f, 460.6f)
        p.cubicTo(1003.8f, 457.8f, 1005.9f, 454.7f, 1007.9f, 451.6f)
        p.cubicTo(1009.9f, 448.6f, 1011.8f, 445.4f, 1013.6f, 442.2f)
        p.cubicTo(1015.3f, 438.9f, 1017.0f, 435.6f, 1018.5f, 432.3f)
        p.cubicTo(1020.0f, 428.9f, 1021.3f, 425.5f, 1022.6f, 422.0f)
        p.cubicTo(1023.9f, 418.6f, 1025.3f, 415.2f, 1026.4f, 411.6f)
        p.cubicTo(1027.5f, 408.1f, 1028.4f, 404.6f, 1029.3f, 401.0f)
        p.cubicTo(1030.2f, 397.4f, 1030.9f, 393.8f, 1031.6f, 390.2f)
        p.cubicTo(1032.3f, 386.6f, 1033.2f, 383.0f, 1033.7f, 379.4f)
        p.cubicTo(1034.2f, 375.7f, 1034.3f, 372.0f, 1034.6f, 368.4f)
        p.cubicTo(1035.0f, 364.7f, 1035.7f, 361.0f, 1035.9f, 357.4f)
        p.cubicTo(1036.0f, 353.7f, 1035.9f, 350.0f, 1035.8f, 346.3f)
        p.cubicTo(1035.6f, 342.7f, 1035.3f, 339.0f, 1035.0f, 335.3f)
        p.cubicTo(1034.7f, 331.7f, 1034.4f, 328.0f, 1033.7f, 324.4f)
        p.cubicTo(1033.1f, 320.8f, 1032.0f, 317.2f, 1031.2f, 313.6f)
        p.cubicTo(1030.4f, 310.0f, 1029.8f, 306.4f, 1028.8f, 302.8f)
        p.cubicTo(1027.8f, 299.3f, 1026.8f, 295.8f, 1025.4f, 292.3f)
        p.cubicTo(1024.1f, 288.9f, 1022.6f, 285.5f, 1020.8f, 282.3f)
        p.cubicTo(1019.0f, 279.1f, 1016.9f, 276.1f, 1014.6f, 273.2f)
        p.cubicTo(1012.3f, 270.3f, 1009.7f, 267.6f, 1007.0f, 265.2f)
        p.cubicTo(1004.2f, 262.8f, 1001.2f, 260.5f, 998.0f, 258.9f)
        p.cubicTo(994.7f, 257.2f, 991.1f, 256.3f, 987.5f, 255.5f)
        p.cubicTo(983.9f, 254.8f, 980.2f, 254.4f, 976.5f, 254.5f)
        p.cubicTo(972.9f, 254.6f, 969.1f, 255.1f, 965.6f, 256.1f)
        p.cubicTo(962.1f, 257.1f, 958.5f, 258.4f, 955.5f, 260.4f)
        p.cubicTo(952.6f, 262.5f, 949.9f, 265.4f, 948.0f, 268.4f)
        p.cubicTo(946.1f, 271.5f, 944.8f, 275.1f, 944.0f, 278.7f)
        p.cubicTo(943.2f, 282.2f, 943.0f, 286.0f, 943.2f, 289.6f)
        p.cubicTo(943.4f, 293.3f, 944.0f, 297.1f, 945.2f, 300.5f)
        p.cubicTo(946.4f, 303.9f, 948.4f, 307.1f, 950.6f, 310.0f)
        p.cubicTo(952.7f, 312.9f, 955.5f, 315.6f, 958.3f, 317.9f)
        p.cubicTo(961.2f, 320.1f, 964.5f, 322.0f, 967.8f, 323.5f)
        p.cubicTo(971.1f, 325.1f, 974.7f, 326.2f, 978.2f, 327.1f)
        p.cubicTo(981.8f, 327.9f, 985.5f, 328.4f, 989.2f, 328.7f)
        p.cubicTo(992.8f, 329.0f, 996.5f, 329.0f, 1000.2f, 328.9f)
        p.cubicTo(1003.9f, 328.8f, 1007.5f, 328.2f, 1011.2f, 328.0f)
        p.cubicTo(1014.9f, 327.9f, 1018.7f, 328.4f, 1022.3f, 327.9f)
        p.cubicTo(1025.8f, 327.3f, 1030.9f, 325.2f, 1032.7f, 324.7f)
        p.moveTo(1033.0f, 315.2f)
        p.cubicTo(1034.8f, 314.7f, 1040.4f, 313.3f, 1044.0f, 312.1f)
        p.cubicTo(1047.6f, 310.9f, 1051.5f, 310.0f, 1054.7f, 308.1f)
        p.cubicTo(1057.9f, 306.2f, 1060.7f, 303.3f, 1063.3f, 300.6f)
        p.cubicTo(1066.0f, 297.8f, 1067.9f, 294.3f, 1070.5f, 291.7f)
        p.cubicTo(1073.2f, 289.0f, 1075.9f, 286.0f, 1079.3f, 284.7f)
        p.cubicTo(1082.7f, 283.4f, 1087.1f, 284.7f, 1090.7f, 284.0f)
        p.cubicTo(1094.3f, 283.3f, 1098.4f, 282.6f, 1101.0f, 280.4f)
        p.cubicTo(1103.7f, 278.1f, 1104.6f, 273.6f, 1106.8f, 270.5f)
        p.cubicTo(1109.1f, 267.4f, 1111.6f, 264.4f, 1114.4f, 261.9f)
        p.cubicTo(1117.3f, 259.5f, 1120.5f, 257.2f, 1123.9f, 255.6f)
        p.cubicTo(1127.3f, 253.9f, 1131.1f, 252.9f, 1134.8f, 252.1f)
        p.cubicTo(1138.5f, 251.3f, 1142.4f, 250.8f, 1146.2f, 250.8f)
        p.cubicTo(1150.0f, 250.8f, 1153.9f, 251.3f, 1157.6f, 252.1f)
        p.cubicTo(1161.3f, 252.9f, 1165.1f, 254.0f, 1168.4f, 255.7f)
        p.cubicTo(1171.8f, 257.4f, 1175.2f, 259.6f, 1177.7f, 262.3f)
        p.cubicTo(1180.2f, 265.1f, 1182.3f, 268.5f, 1183.6f, 272.0f)
        p.cubicTo(1185.0f, 275.5f, 1185.6f, 279.5f, 1185.7f, 283.3f)
        p.cubicTo(1185.9f, 287.0f, 1185.6f, 291.0f, 1184.6f, 294.6f)
        p.cubicTo(1183.7f, 298.3f, 1180.8f, 303.3f, 1180.0f, 305.0f)
        p.moveTo(1098.0f, 285.0f)
        p.cubicTo(1098.1f, 286.9f, 1098.3f, 292.4f, 1098.6f, 296.1f)
        p.cubicTo(1098.9f, 299.8f, 1099.2f, 303.5f, 1099.7f, 307.2f)
        p.cubicTo(1100.3f, 310.8f, 1100.8f, 314.6f, 1101.8f, 318.1f)
        p.cubicTo(1102.9f, 321.6f, 1104.5f, 325.0f, 1106.2f, 328.3f)
        p.cubicTo(1107.9f, 331.6f, 1110.0f, 334.7f, 1112.1f, 337.7f)
        p.cubicTo(1114.3f, 340.7f, 1116.7f, 343.6f, 1119.1f, 346.4f)
        p.cubicTo(1121.5f, 349.2f, 1124.0f, 351.9f, 1126.6f, 354.6f)
        p.cubicTo(1129.2f, 357.3f, 1131.9f, 359.8f, 1134.4f, 362.5f)
        p.cubicTo(1137.0f, 365.2f, 1139.4f, 368.0f, 1142.0f, 370.7f)
        p.cubicTo(1144.5f, 373.4f, 1147.1f, 376.0f, 1149.7f, 378.7f)
        p.cubicTo(1152.2f, 381.4f, 1154.7f, 384.1f, 1157.1f, 387.0f)
        p.cubicTo(1159.4f, 389.9f, 1161.6f, 392.9f, 1163.7f, 396.0f)
        p.cubicTo(1165.7f, 399.1f, 1167.7f, 402.2f, 1169.4f, 405.5f)
        p.cubicTo(1171.0f, 408.8f, 1172.4f, 412.3f, 1173.5f, 415.8f)
        p.cubicTo(1174.6f, 419.4f, 1175.3f, 423.0f, 1175.9f, 426.7f)
        p.cubicTo(1176.4f, 430.4f, 1176.7f, 434.1f, 1176.7f, 437.8f)
        p.cubicTo(1176.6f, 441.5f, 1176.1f, 445.2f, 1175.4f, 448.8f)
        p.cubicTo(1174.7f, 452.5f, 1173.9f, 456.1f, 1172.5f, 459.6f)
        p.cubicTo(1171.2f, 463.0f, 1169.5f, 466.4f, 1167.5f, 469.5f)
        p.cubicTo(1165.5f, 472.5f, 1163.1f, 475.5f, 1160.5f, 478.0f)
        p.cubicTo(1157.8f, 480.6f, 1154.7f, 482.8f, 1151.6f, 484.7f)
        p.cubicTo(1148.4f, 486.6f, 1145.0f, 488.2f, 1141.5f, 489.4f)
        p.cubicTo(1138.0f, 490.6f, 1134.4f, 491.4f, 1130.7f, 492.0f)
        p.cubicTo(1127.1f, 492.6f, 1123.3f, 493.0f, 1119.6f, 493.0f)
        p.cubicTo(1115.9f, 493.0f, 1112.2f, 492.7f, 1108.5f, 492.2f)
        p.cubicTo(1104.9f, 491.7f, 1101.2f, 491.0f, 1097.7f, 489.8f)
        p.cubicTo(1094.2f, 488.6f, 1090.8f, 487.1f, 1087.7f, 485.1f)
        p.cubicTo(1084.6f, 483.1f, 1081.6f, 480.6f, 1079.2f, 477.9f)
        p.cubicTo(1076.7f, 475.2f, 1074.4f, 472.1f, 1072.8f, 468.9f)
        p.cubicTo(1071.2f, 465.6f, 1070.2f, 461.9f, 1069.5f, 458.3f)
        p.cubicTo(1068.9f, 454.6f, 1068.8f, 450.8f, 1069.1f, 447.2f)
        p.cubicTo(1069.5f, 443.5f, 1070.4f, 439.8f, 1071.7f, 436.4f)
        p.cubicTo(1073.0f, 433.0f, 1074.8f, 429.6f, 1077.0f, 426.7f)
        p.cubicTo(1079.3f, 423.8f, 1083.7f, 420.3f, 1085.0f, 419.0f)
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
            duration = 4400
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                t = it.animatedValue as Float
                if (t >= 0.9f) flush()
                this@Splash.alpha = if (t > 0.9f) 1f - (t - 0.9f) / 0.1f else 1f
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { flush(); (parent as? android.view.ViewGroup)?.removeView(this@Splash) }
            })
            start()
        }
    }

    // The written part is kept in a bitmap of its own that only grows: each frame adds the newly written piece of the
    // lettering (the original artwork, clipped to a short stretch of the pen path) and the screen just draws the bitmap.
    private var sc = 1f
    private var reveal: Bitmap? = null
    private var revealCanvas: Canvas? = null
    private var art: Bitmap? = null
    private var doneLen = 0f
    private val delta = Path()
    private val outline = Path()
    private val clipM = Matrix()
    private val copy = Paint().apply { xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC) }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (w <= 0) return
        sc = w * 0.40f / bounds.width()
        val lg = logo ?: return
        val bw = Math.max(1, (lg.width * sc).toInt())
        val bh = Math.max(1, (lg.height * sc).toInt())
        art = Bitmap.createScaledBitmap(lg, bw, bh, true)
        reveal = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).also { revealCanvas = Canvas(it) }
        doneLen = 0f
    }

    /** Adds the stretch of pen path between what is already written and [target] to the revealed bitmap. */
    private fun writeTo(target: Float) {
        val rc = revealCanvas ?: return
        val a = art ?: return
        if (target <= doneLen) return
        delta.reset()
        measure.setPath(full, false)
        var off = 0f
        do {
            val len = measure.length
            val from = Math.max(doneLen - off, 0f)
            val to = Math.min(len, target - off)
            if (to > from) measure.getSegment(from, to, delta, true)
            off += len
        } while (measure.nextContour() && off < target)
        mask.getFillPath(delta, outline)
        rc.save()
        clipM.setScale(sc, sc); clipM.postTranslate(-150f * sc, -170f * sc)
        outline.transform(clipM)
        rc.clipPath(outline)
        rc.drawBitmap(a, 0f, 0f, copy)
        rc.restore()
        doneLen = target
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        // Writing runs from 6% to 80% of the time, slowing a little at the start and end like a pen.
        val progress = ease(((t - 0.06f) / 0.74f))
        val r = reveal
        if (r != null) {
            writeTo(total * progress)
            val left = w / 2f + sc * (150f - bounds.centerX())
            val top = h * 0.5f + sc * (170f - bounds.centerY())
            c.drawBitmap(r, left, top, null)
            return
        }
        // No artwork found: plain pen stroke.
        var left = total * progress
        part.reset()
        measure.setPath(full, false)
        do {
            val len = measure.length
            if (left <= 0f) break
            measure.getSegment(0f, minOf(len, left), part, true)
            left -= len
        } while (measure.nextContour())
        c.save()
        c.translate(w / 2f - sc * bounds.centerX(), h * 0.5f - sc * bounds.centerY())
        c.scale(sc, sc)
        c.drawPath(part, ink)
        c.restore()
    }

    companion object {
        @Volatile private var shown = false
        private var busy = false
        val isBusy: Boolean get() = busy
        private val queued = ArrayList<() -> Unit>()

        /**
         * Heavy start-up work on the main thread (building the dock and the app lists) waits until the lettering has been
         * written, so it cannot make the writing stutter. Runs at once when no opening screen is up.
         */
        fun whenIdle(job: () -> Unit) { if (busy) queued.add(job) else job() }

        private fun flush() {
            busy = false
            if (queued.isEmpty()) return
            val q = ArrayList(queued)
            queued.clear()
            for (j in q) j()
        }

        /** Puts the opening screen over the activity's content; only the first call in a process does anything. */
        fun show(a: android.app.Activity) {
            if (shown) return
            shown = true
            busy = true
            val s = Splash(a)
            a.addContentView(s, android.view.ViewGroup.LayoutParams(-1, -1))
            s.post { s.start() }
        }
    }
}
