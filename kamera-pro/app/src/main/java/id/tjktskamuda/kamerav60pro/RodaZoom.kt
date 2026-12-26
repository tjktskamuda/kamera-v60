package id.tjktskamuda.kamerav60pro

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** Roda zoom melengkung. Berputar mengikuti jari, zoom yang sedang dipakai berada di puncaknya, lalu hilang sendiri setelah dilepas. */
@SuppressLint("ViewConstructor")
class RodaZoom(ctx: Context, private val dengar: Pendengar) : View(ctx), GeserZoom {
    interface Pendengar {
        /** Zoom saat roda mulai dipegang, dan skalanya sekarang. */
        fun zoomKini(): Float
        fun skalaKini(): SkalaZoom
        fun putar(z: Float)
        /** Rodanya muncul atau hilang; tombol di sekitarnya menyesuaikan. */
        fun tampak(ya: Boolean)
    }

    /** Tinggi puncak roda di dalam view ini. */
    var puncak = 0f
        set(v) { if (field != v) { field = v; invalidate() } }
    private var skala = SkalaZoom(1f, 1f, emptyList())
    private var mentah = 1f // sebelum ditempelkan ke angka bulat
    private var z = 1f
    private var tampil = false
    private var xLalu = 0f
    private val garis = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.BUTT }
    private val isi = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000 }
    private val cincin = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = ctx.dp(17f); color = 0x4D000000 }
    private val pita = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = ctx.dp(9f); color = 0x33FFFFFF }
    private fun huruf(sp: Float, warna: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = TEBAL; textAlign = Paint.Align.CENTER; textSize = context.huruf(sp); color = warna }
    private val nilai = huruf(22f, Warna.AMBER).apply { fontFeatureSettings = "tnum"; setShadowLayer(ctx.dp(4f), 0f, 0f, 0x80000000.toInt()) }
    private val angka = huruf(12.5f, Warna.PUTIH)
    private val mm = huruf(8.5f, 0x99FFFFFF.toInt())
    private val jari get() = width * 0.564f

    init { visibility = GONE; contentDescription = "Roda zoom" }

    private val hilang = Runnable { tutup(true) }

    override fun mulai() {
        removeCallbacks(hilang)
        skala = dengar.skalaKini()
        mentah = dengar.zoomKini()
        z = mentah
        stateDescription = labelRoda(z)
        if (!tampil) {
            tampil = true
            visibility = VISIBLE
            animate().cancel()
            alpha = 0f
            translationY = context.dp(10f)
            animate().alpha(1f).translationY(0f).setDuration(130).setInterpolator(DecelerateInterpolator()).withEndAction(null).start()
            // Memutar roda dari tepi layar bukan perintah kembali
            systemGestureExclusionRects = listOf(Rect(0, puncak.toInt(), width, puncak.toInt() + context.dp(195)))
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            dengar.tampak(true)
        }
        invalidate()
    }

    /** Pinggir roda bergerak sejauh jarinya. */
    override fun geser(dx: Float) {
        if (jari <= 0f) return
        mentah = skala.geser(mentah, -Math.toDegrees(dx.toDouble() / jari).toFloat())
        val baru = skala.tempel(mentah)
        if (baru == z) return
        if (skala.melewati(z, baru)) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        z = baru
        stateDescription = labelRoda(z)
        invalidate()
        dengar.putar(z)
    }

    override fun lepas(segera: Boolean) { removeCallbacks(hilang); if (segera) tutup(true) else if (tampil) postDelayed(hilang, 1400) }

    fun tutup(halus: Boolean = false) {
        removeCallbacks(hilang)
        if (!tampil) return
        tampil = false
        animate().cancel()
        if (halus) animate().alpha(0f).setDuration(180).withEndAction { visibility = GONE }.start() else visibility = GONE
        systemGestureExclusionRects = emptyList()
        dengar.tampak(false)
    }

    /** Selama masih terlihat, rodanya bisa langsung dipegang lagi. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!tampil || hypot(e.x - width / 2f, e.y - puncak - jari) > jari + context.dp(24f)) return false
                xLalu = e.x
                mulai()
            }
            MotionEvent.ACTION_MOVE -> { geser(e.x - xLalu); xLalu = e.x }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> lepas()
        }
        return true
    }

    override fun onDraw(c: Canvas) {
        val r = jari
        val cx = width / 2f
        val cy = puncak + r
        c.drawCircle(cx, cy, r, isi)
        val tengah = r - cincin.strokeWidth / 2
        c.drawCircle(cx, cy, tengah, cincin)
        val luar = r - context.dp(3f)
        val dalam = r - context.dp(12f)
        fun pudar(a: Float) = ((TEPI - abs(a)) / 14f).coerceIn(0f, 1f)
        // Di atas 10x garisnya terlalu rapat untuk dipisah
        if (skala.maks > 10f) {
            val a = skala.sudut(10f, z).coerceIn(-TEPI, TEPI)
            val b = skala.sudut(skala.maks, z).coerceIn(-TEPI, TEPI)
            val p = (luar + dalam) / 2
            if (b > a) c.drawArc(cx - p, cy - p, cx + p, cy + p, a - 90f, b - a, false, pita)
        }
        fun goresan(nilai: Float, utama: Boolean) {
            val a = skala.sudut(nilai, z)
            if (abs(a) >= TEPI) return
            val t = Math.toRadians(a.toDouble())
            val s = sin(t).toFloat()
            val k = cos(t).toFloat()
            garis.color = Warna.PUTIH
            garis.alpha = ((if (utama) 255 else 110) * pudar(a)).toInt()
            garis.strokeWidth = context.dp(if (utama) 1.6f else 1f)
            c.drawLine(cx + s * dalam, cy - k * dalam, cx + s * luar, cy - k * luar, garis)
        }
        for (i in (skala.min * 10).roundToInt()..(minOf(skala.maks, 10f) * 10).roundToInt()) goresan(i / 10f, i % 10 == 0 || i / 10f == skala.min)
        if (skala.maks > 10f) goresan(skala.maks, true)
        for (t in skala.tanda) {
            val a = skala.sudut(t.nilai, z)
            val p = pudar(a)
            if (p <= 0f) continue
            c.save()
            c.rotate(a, cx, cy)
            angka.alpha = (255 * p).toInt()
            c.drawText(labelRoda(t.nilai).dropLast(1), cx, puncak + context.dp(34f), angka)
            t.mm?.let { mm.alpha = (150 * p).toInt(); c.drawText("$it mm", cx, puncak + context.dp(46f), mm) }
            c.restore()
        }
        garis.color = Warna.AMBER
        garis.strokeWidth = context.dp(2.2f)
        c.drawLine(cx, puncak + context.dp(1.5f), cx, puncak + context.dp(17f), garis)
        c.drawText(labelRoda(z), cx, puncak - context.dp(10f), nilai)
    }

    private companion object { const val TEPI = 62f }
}

/** Yang digerakkan oleh geseran jari pada deretan angka zoom. */
interface GeserZoom { fun mulai(); fun geser(dx: Float); fun lepas(segera: Boolean = false) }

/** Deretan angka zoom. Diketuk = langsung ke angka itu; ditahan sebentar atau digeser = memutar [roda]. */
@SuppressLint("ViewConstructor")
class BarisKeping(ctx: Context, private val roda: GeserZoom) : LinearLayout(ctx) {
    private val ambang = ViewConfiguration.get(ctx).scaledTouchSlop
    private var awal = 0f
    private var lalu = 0f
    private var aktif = false
    private var digeser = false
    private val tahan = Runnable { nyalakan() }

    private fun nyalakan() { removeCallbacks(tahan); if (!aktif) { aktif = true; roda.mulai() } }

    /** Mengembalikan true bila sentuhannya sudah menjadi geseran, jadi tidak lagi milik angka yang disentuh. */
    private fun olah(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { aktif = false; digeser = false; awal = e.x; lalu = e.x; removeCallbacks(tahan); postDelayed(tahan, 250) }
            MotionEvent.ACTION_MOVE -> {
                if (abs(e.x - awal) > ambang) { digeser = true; if (!aktif) { nyalakan(); lalu = e.x } }
                if (aktif) roda.geser(e.x - lalu)
                lalu = e.x
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(tahan)
                if (aktif) {
                    aktif = false
                    // Ketukan yang agak lama tetap ketukan; tanpa ini tombolnya seolah tidak menyahut
                    val ketukan = !digeser && e.actionMasked == MotionEvent.ACTION_UP && e.eventTime - e.downTime < 500
                    roda.lepas(ketukan)
                    if (ketukan)
                        (0 until childCount).map(::getChildAt).firstOrNull { it.hasOnClickListeners() && awal >= it.left && awal < it.right }?.performClick()
                    return true
                }
            }
        }
        return aktif
    }

    override fun onInterceptTouchEvent(e: MotionEvent) = olah(e)
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean { if (e.actionMasked != MotionEvent.ACTION_DOWN) olah(e); return true }
}

/** Tiga titik kecil di antara dua angka zoom. */
class TitikAntara(ctx: Context) : View(ctx) {
    private val cat = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x99FFFFFF.toInt() }
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onDraw(c: Canvas) { for (i in -1..1) c.drawCircle(width / 2f + i * context.dp(4.5f), height / 2f, context.dp(0.9f), cat) }
}
