package id.tjktskamuda.kamerav60pro

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller
import kotlin.math.abs
import kotlin.math.roundToInt

object Warna {
    const val PUTIH = Color.WHITE
    const val REDUP = 0xFFB4B4B4.toInt()
    const val AMBER = 0xFFFFC84A.toInt()
    const val MERAH = 0xFFF0382B.toInt()
    const val PANEL = 0xB3000000.toInt()
    const val KEPING = 0x73000000
    const val LEMBAR = 0xFF161616.toInt()
}

fun Context.dp(v: Float): Float = v * resources.displayMetrics.density
fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

/** Ukuran huruf mengikuti setelan HP, tetapi dibatasi agar kontrol kamera tidak saling menutupi. */
fun Context.huruf(sp: Float): Float =
    sp * resources.displayMetrics.density * resources.configuration.fontScale.coerceIn(0.9f, 1.15f)

val TEBAL: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

/** Tombol ikon dengan tulisan kecil opsional. Hanya isinya yang berputar mengikuti arah HP. */
@SuppressLint("ViewConstructor")
class TombolIkon(ctx: Context, ikon: Int, nama: String, private val berlatar: Boolean = false) : View(ctx) {
    private val cat = Paint(Paint.ANTI_ALIAS_FLAG)
    private val catHuruf = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = TEBAL; textAlign = Paint.Align.CENTER; textSize = ctx.huruf(11f)
    }
    private var gambar: Drawable = ctx.getDrawable(ikon)!!.mutate()
    var tanda: String? = null
        set(v) { if (field != v) { field = v; invalidate() } }
    var menyala = false
        set(v) { if (field != v) { field = v; invalidate() } }
    var putaran = 0f
        set(v) { field = v; invalidate() }

    init {
        contentDescription = nama
        isClickable = true
        isFocusable = true
    }

    fun ikon(res: Int) { gambar = context.getDrawable(res)!!.mutate(); invalidate() }

    override fun drawableStateChanged() { super.drawableStateChanged(); invalidate() }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        if (berlatar) {
            cat.color = if (menyala) Warna.PUTIH else Warna.KEPING
            c.drawCircle(cx, cy, minOf(cx, cy, context.dp(21f)), cat)
        }
        val warna = if (menyala) (if (berlatar) Color.BLACK else Warna.AMBER) else Warna.PUTIH
        c.save()
        c.rotate(putaran, cx, cy)
        val s = context.dp(12f)
        val geser = if (tanda != null && !berlatar) context.dp(6f) else 0f
        gambar.setTint(warna)
        gambar.alpha = if (!isEnabled) 90 else if (isPressed) 150 else 255
        gambar.setBounds((cx - s - geser).toInt(), (cy - s).toInt(), (cx + s - geser).toInt(), (cy + s).toInt())
        gambar.draw(c)
        tanda?.let {
            catHuruf.color = warna
            c.drawText(it, cx + s + context.dp(1f), cy + s * 0.35f, catHuruf)
        }
        c.restore()
    }
}

/** Tombol rana: putih untuk foto, merah untuk video, kotak merah saat merekam. */
class TombolRana(ctx: Context) : View(ctx) {
    private val cat = Paint(Paint.ANTI_ALIAS_FLAG)
    private val kotak = RectF()
    private var tekan = 1f
    private var bentuk = 0f // 0 = bulat, 1 = kotak
    var video = false
        set(v) { field = v; perbarui() }
    var merekam = false
        set(v) { field = v; animasi(if (v) 1f else 0f); perbarui() }
    var sibuk = false
        set(v) { field = v; invalidate() }

    init { isClickable = true; isFocusable = true; perbarui() }

    private fun perbarui() {
        contentDescription = if (merekam) "Berhenti merekam" else if (video) "Mulai merekam" else "Ambil foto"
        invalidate()
    }

    private fun animasi(ke: Float) = android.animation.ValueAnimator.ofFloat(bentuk, ke).apply {
        duration = 180
        interpolator = DecelerateInterpolator()
        addUpdateListener { bentuk = it.animatedValue as Float; invalidate() }
    }.start()

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        tekan = if (isPressed) 0.9f else 1f
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(cx, cy) - context.dp(2f)
        cat.style = Paint.Style.STROKE
        cat.strokeWidth = context.dp(3.5f)
        cat.color = Warna.PUTIH
        c.drawCircle(cx, cy, r, cat)
        cat.style = Paint.Style.FILL
        cat.color = if (video) Warna.MERAH else Warna.PUTIH
        if (sibuk) cat.alpha = 130
        val isi = (r - context.dp(6f)) * tekan
        val sisi = isi + (context.dp(14f) - isi) * bentuk
        val sudut = sisi + (context.dp(5f) - sisi) * bentuk
        kotak.set(cx - sisi, cy - sisi, cx + sisi, cy + sisi)
        c.drawRoundRect(kotak, sudut, sudut, cat)
        cat.alpha = 255
    }
}

/** Penggaris geser untuk memilih satu nilai dari daftar. */
class Penggaris(ctx: Context) : View(ctx) {
    private val cat = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val gulir = OverScroller(ctx)
    private var laju: VelocityTracker? = null
    private val jarak = ctx.dp(11f)
    private var geser = 0f
    private var xLalu = 0f
    private var jumlah = 1
    private var tebalSetiap = 5
    private var indeks = 0
    private var berubah: ((Int) -> Unit)? = null
    private var keterangan: ((Int) -> String)? = null

    init { isFocusable = true }

    fun atur(jumlah: Int, indeks: Int, tebalSetiap: Int, keterangan: (Int) -> String, berubah: (Int) -> Unit) {
        gulir.forceFinished(true)
        this.berubah = null
        this.jumlah = maxOf(1, jumlah)
        this.tebalSetiap = tebalSetiap
        this.indeks = indeks.coerceIn(0, this.jumlah - 1)
        geser = this.indeks * jarak
        this.keterangan = keterangan
        this.berubah = berubah
        stateDescription = keterangan(this.indeks)
        invalidate()
    }

    private fun pindah(x: Float) {
        geser = x.coerceIn(0f, (jumlah - 1) * jarak)
        val i = (geser / jarak).roundToInt()
        if (i != indeks) {
            indeks = i
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            stateDescription = keterangan?.invoke(i)
            berubah?.invoke(i)
        }
        postInvalidateOnAnimation()
    }

    override fun computeScroll() {
        if (gulir.computeScrollOffset()) pindah(gulir.currX.toFloat())
        else if (laju == null && abs(geser - indeks * jarak) > 0.5f) pindah(geser + (indeks * jarak - geser) * 0.35f)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                gulir.forceFinished(true)
                xLalu = e.x
                laju = VelocityTracker.obtain().apply { addMovement(e) }
            }
            MotionEvent.ACTION_MOVE -> {
                laju?.addMovement(e)
                pindah(geser + xLalu - e.x)
                xLalu = e.x
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                laju?.computeCurrentVelocity(1000)
                val v = laju?.xVelocity ?: 0f
                laju?.recycle()
                laju = null
                if (abs(v) > 300) gulir.fling(geser.toInt(), 0, (-v * 0.6f).toInt(), 0, 0, ((jumlah - 1) * jarak).toInt(), 0, 0)
                postInvalidateOnAnimation()
            }
        }
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.SeekBar"
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(aksi: Int, arg: android.os.Bundle?): Boolean = when (aksi) {
        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> { pindah((indeks + 1) * jarak); true }
        AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> { pindah((indeks - 1) * jarak); true }
        else -> super.performAccessibilityAction(aksi, arg)
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val dari = ((geser - cx) / jarak).toInt().coerceAtLeast(0)
        val sampai = ((geser + cx) / jarak).toInt().coerceAtMost(jumlah - 1)
        cat.strokeWidth = context.dp(1.5f)
        for (i in dari..sampai) {
            val x = cx + i * jarak - geser
            val besar = i % tebalSetiap == 0
            cat.color = Warna.PUTIH
            cat.alpha = ((1f - abs(x - cx) / cx) * if (besar) 255 else 140).toInt().coerceIn(0, 255)
            val t = context.dp(if (besar) 9f else 5.5f)
            c.drawLine(x, cy - t, x, cy + t, cat)
        }
        cat.color = Warna.AMBER
        cat.strokeWidth = context.dp(2.5f)
        c.drawLine(cx, cy - context.dp(14f), cx, cy + context.dp(14f), cat)
    }
}

/** Kotak geser Photographic Styles: kiri-kanan mengatur Color, atas-bawah mengatur Tone. Ketuk dua kali untuk mengembalikannya ke nol. */
@SuppressLint("ViewConstructor")
class KotakGaya(ctx: Context) : View(ctx) {
    private val cat = Paint(Paint.ANTI_ALIAS_FLAG)
    private val kotak = RectF()
    private var tone = 0
    private var color = 0
    var berubah: ((tone: Int, color: Int) -> Unit)? = null
    private val tepi = ctx.dp(13f)
    private val ketukan = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean { ubah(0, 0); return true }
    })

    init {
        contentDescription = "Tone dan Color"
        isFocusable = true
    }

    fun atur(tone: Int, color: Int) {
        this.tone = tone
        this.color = color
        stateDescription = "Tone $tone, Color $color"
        invalidate()
    }

    private fun ubah(t: Int, c: Int) {
        val baruT = t.coerceIn(-100, 100)
        val baruC = c.coerceIn(-100, 100)
        if (baruT == tone && baruC == color) return
        if ((baruT == 0 && tone != 0) || (baruC == 0 && color != 0)) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        atur(baruT, baruC)
        berubah?.invoke(baruT, baruC)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        parent.requestDisallowInterceptTouchEvent(true)
        if (ketukan.onTouchEvent(e)) return true
        if (e.actionMasked != MotionEvent.ACTION_DOWN && e.actionMasked != MotionEvent.ACTION_MOVE) return true
        val (c, t) = gayaDariKotak(((e.x - tepi) / (width - 2 * tepi)).coerceIn(0f, 1f), ((e.y - tepi) / (height - 2 * tepi)).coerceIn(0f, 1f))
        ubah(t, c)
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        for ((id, nama) in listOf(R.id.tone_naik to "Naikkan Tone", R.id.tone_turun to "Turunkan Tone", R.id.color_naik to "Naikkan Color", R.id.color_turun to "Turunkan Color"))
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(id, nama))
    }

    override fun performAccessibilityAction(aksi: Int, arg: android.os.Bundle?): Boolean {
        when (aksi) {
            R.id.tone_naik -> ubah(tone + 10, color)
            R.id.tone_turun -> ubah(tone - 10, color)
            R.id.color_naik -> ubah(tone, color + 10)
            R.id.color_turun -> ubah(tone, color - 10)
            else -> return super.performAccessibilityAction(aksi, arg)
        }
        return true
    }

    override fun onDraw(c: Canvas) {
        kotak.set(0f, 0f, width.toFloat(), height.toFloat())
        cat.color = 0x26FFFFFF
        c.drawRoundRect(kotak, context.dp(14f), context.dp(14f), cat)
        val l = width - 2 * tepi
        val t = height - 2 * tepi
        val px = tepi + (color + 100) / 200f * l
        val py = tepi + (100 - tone) / 200f * t
        for (j in 0 until BARIS) for (i in 0 until KOLOM) {
            val x = i / (KOLOM - 1f)
            val y = j / (BARIS - 1f)
            val cx = tepi + x * l
            val cy = tepi + y * t
            // Kanan makin berwarna, atas makin terang: kotaknya menunjukkan sendiri arah pengaruhnya
            val r = 255
            val g = (255 - x * 55).toInt()
            val b = (255 - x * 181).toInt()
            val garis = abs(cx - px) < l / (KOLOM - 1) / 2 || abs(cy - py) < t / (BARIS - 1) / 2
            cat.color = Color.argb(if (garis) 235 else (150 - 95 * y).toInt(), r, g, b)
            c.drawCircle(cx, cy, context.dp(if (garis) 1.6f else 1.2f), cat)
        }
        cat.color = 0x66000000
        c.drawCircle(px, py, context.dp(9f), cat)
        cat.color = Warna.PUTIH
        c.drawCircle(px, py, context.dp(6.5f), cat)
    }

    private companion object { const val KOLOM = 15; const val BARIS = 9 }
}

/** Lapisan di atas pratinjau: garis bantu, tanda fokus, dan semua gerakan jari. */
@SuppressLint("ViewConstructor")
class LapisanSentuh(ctx: Context, private val dengar: Pendengar) : View(ctx) {
    interface Pendengar {
        fun sentuh(x: Float, y: Float, kunci: Boolean)
        fun cubit(kali: Float)
        fun cubitSelesai()
        fun usap(maju: Boolean)
        fun geserTerang(langkah: Int)
    }

    var garis = false
        set(v) { field = v; invalidate() }
    private var fx = -1f
    private var fy = -1f
    private var skala = 1f
    private var warnaFokus = Warna.PUTIH
    private var terang: String? = null
    private var geserTerang = 0f
    private var terkunci = false
    private var mencubit = false
    private var xAwal = 0f
    private var yAwal = 0f
    private var arah = 0 // 0 belum tahu, 1 tegak, 2 mendatar
    private val cat = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val catHuruf = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = TEBAL; textSize = ctx.huruf(13f); textAlign = Paint.Align.CENTER; setShadowLayer(ctx.dp(3f), 0f, 0f, 0xCC000000.toInt()) }
    val adaFokus get() = fx >= 0
    private var lx = -1f
    private var ly = -1f

    /** Tanda untuk objek yang diikuti fokus Sinematik (0..1), atau negatif untuk menghapusnya. */
    fun lacak(x: Float, y: Float) {
        if (x == lx && y == ly) return
        lx = x; ly = y
        if (x >= 0 && adaFokus) { fx = -1f; terang = null }
        invalidate()
    }

    /** Tandanya sekarang dilukis mesin gambar. */
    fun gantiTanda() {
        if (!adaFokus && lx < 0) return
        fx = -1f; terang = null; lx = -1f; ly = -1f
        invalidate()
    }

    fun hapusFokus() { fx = -1f; terkunci = false; terang = null; invalidate() }
    fun hasilFokus(tepat: Boolean) { if (adaFokus) { warnaFokus = if (tepat) Warna.AMBER else Warna.REDUP; invalidate() } }
    fun terang(teks: String?) { terang = teks; invalidate() }

    private fun tandai(x: Float, y: Float, kunci: Boolean) {
        fx = x; fy = y; terkunci = kunci; warnaFokus = Warna.PUTIH; geserTerang = 0f
        android.animation.ValueAnimator.ofFloat(1.35f, 1f).apply {
            duration = 220
            interpolator = DecelerateInterpolator()
            addUpdateListener { skala = it.animatedValue as Float; invalidate() }
        }.start()
        dengar.sentuh(x / width, y / height, kunci)
    }

    private val ketuk = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean { arah = 0; return true }
        override fun onSingleTapUp(e: MotionEvent): Boolean { if (!mencubit) { performClick(); tandai(e.x, e.y, false) }; return true }
        override fun onLongPress(e: MotionEvent) {
            if (mencubit) return
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            tandai(e.x, e.y, true)
        }
        override fun onScroll(a: MotionEvent?, b: MotionEvent, dx: Float, dy: Float): Boolean {
            if (mencubit || b.pointerCount > 1) return false
            if (arah == 0) arah = if (abs(dy) > abs(dx)) 1 else 2
            if (arah == 1 && adaFokus) {
                geserTerang += dy
                val langkah = (geserTerang / context.dp(14f)).toInt()
                if (langkah != 0) { geserTerang -= langkah * context.dp(14f); dengar.geserTerang(langkah) }
            }
            return true
        }
    })

    private val cubit = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean { mencubit = true; return true }
        override fun onScale(d: ScaleGestureDetector): Boolean { dengar.cubit(d.scaleFactor); return true }
        override fun onScaleEnd(d: ScaleGestureDetector) = dengar.cubitSelesai()
    }).apply { isQuickScaleEnabled = false }

    init { contentDescription = "Pratinjau kamera. Ketuk untuk fokus."; isClickable = true }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { mencubit = false; xAwal = e.x; yAwal = e.y }
        cubit.onTouchEvent(e)
        ketuk.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP && !mencubit && arah == 2) {
            // Berdasarkan jarak, bukan kecepatan, supaya usapan pelan pun terbaca
            val dx = e.x - xAwal
            if (abs(dx) > context.dp(64f) && abs(dx) > abs(e.y - yAwal) * 1.5f) dengar.usap(dx < 0)
        }
        return true
    }

    override fun onDraw(c: Canvas) {
        if (garis) {
            cat.color = 0x59FFFFFF
            cat.strokeWidth = maxOf(1f, context.dp(0.7f))
            for (i in 1..2) {
                c.drawLine(width * i / 3f, 0f, width * i / 3f, height.toFloat(), cat)
                c.drawLine(0f, height * i / 3f, width.toFloat(), height * i / 3f, cat)
            }
        }
        if (lx >= 0 && !adaFokus) {
            val s = context.dp(26f)
            val p = context.dp(9f)
            val x = lx * width
            val y = ly * height
            for ((warna, tebal) in listOf(0x66000000 to 3.4f, Warna.AMBER to 1.8f)) {
                cat.color = warna
                cat.strokeWidth = context.dp(tebal)
                for (i in intArrayOf(-1, 1)) for (j in intArrayOf(-1, 1)) {
                    c.drawLine(x + i * s, y + j * s, x + i * (s - p), y + j * s, cat)
                    c.drawLine(x + i * s, y + j * s, x + i * s, y + j * (s - p), cat)
                }
            }
        }
        if (!adaFokus) return
        val s = context.dp(33f) * skala
        // Garis luar gelap supaya tanda fokus terlihat di gambar terang
        cat.color = 0x66000000
        cat.strokeWidth = context.dp(3.4f)
        c.drawRoundRect(fx - s, fy - s, fx + s, fy + s, context.dp(10f), context.dp(10f), cat)
        cat.color = warnaFokus
        cat.strokeWidth = context.dp(1.6f)
        c.drawRoundRect(fx - s, fy - s, fx + s, fy + s, context.dp(10f), context.dp(10f), cat)
        catHuruf.color = Warna.AMBER
        val teks = listOfNotNull("Terkunci".takeIf { terkunci }, terang).joinToString(" · ")
        if (teks.isNotEmpty()) {
            val setengah = catHuruf.measureText(teks) / 2 + context.dp(4f)
            val y = if (fy + s + context.dp(22f) < height) fy + s + context.dp(18f) else fy - s - context.dp(8f)
            c.drawText(teks, fx.coerceIn(setengah, maxOf(setengah, width - setengah)), y, catHuruf)
        }
    }
}
