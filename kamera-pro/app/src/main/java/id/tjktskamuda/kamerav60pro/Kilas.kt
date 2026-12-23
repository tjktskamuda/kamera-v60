package id.tjktskamuda.kamerav60pro

import android.opengl.GLES30

private const val BURAMKAN = """#version 300 es
precision highp float;
in vec2 vP; out vec4 o; uniform sampler2D uGambar; uniform vec2 uGeser;
void main(){
  vec3 c = vec3(0.0); float n = 0.0;
  for (int i = -9; i <= 9; i++) { float w = exp(-float(i*i)/32.0); c += texture(uGambar, vP + uGeser*float(i)).rgb*w; n += w; }
  o = vec4(c/n, 1.0);
}"""

private const val TAMPILKAN = """#version 300 es
precision highp float;
in vec2 vP; out vec4 o; uniform sampler2D uTajam; uniform sampler2D uBuram; uniform float uKe; uniform float uAlfa;
void main(){ o = vec4(mix(texture(uTajam, vP).rgb, texture(uBuram, vP).rgb, uKe)*(1.0 - 0.12*uKe), uAlfa); }"""

/** Alat gambar yang dipakai bersama oleh semua [Kilas]. */
class PelukisKilas {
    val buramkan = Program(BURAMKAN)
    val tampilkan = Program(TAMPILKAN)
}

/**
 * Salinan kecil dari gambar terakhir sebuah keluaran (layar atau perekam). Selama kamera depan dan belakang bertukar,
 * tidak ada gambar baru sekitar satu detik; salinan ini memburam sebagai gantinya, lalu dilebur ke kamera berikutnya.
 */
class Kilas(private val lebar: Int, private val tinggi: Int, private val pelukis: PelukisKilas) {
    private val kecil = 960f / maxOf(lebar, tinggi)
    private val tajam = Kanvas((lebar * kecil).toInt(), (tinggi * kecil).toInt())
    private val a = Kanvas(tajam.lebar / 4, tajam.tinggi / 4)
    private val b = Kanvas(tajam.lebar / 4, tajam.tinggi / 4)

    /** Salin permukaan yang sedang digambari, sebelum dikirim. */
    fun tangkap() {
        tajam.pasang()
        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, 0)
        GLES30.glBlitFramebuffer(0, 0, lebar, tinggi, 0, 0, tajam.lebar, tajam.tinggi, GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_LINEAR)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    fun siapkan() {
        val p = pelukis.buramkan
        fun lewat(dari: Kanvas, ke: Kanvas, x: Float, y: Float) = ke.gambari {
            p.mulai(ke.lebar, ke.tinggi, Arah.LAYAR)
            p.tekstur(0, dari.tekstur, "uGambar")
            GLES30.glUniform2f(p.u("uGeser"), x / ke.lebar, y / ke.tinggi)
            p.lukis()
        }
        lewat(tajam, a, 1f, 0f); lewat(a, b, 0f, 1f); lewat(b, a, 1f, 0f); lewat(a, b, 0f, 1f)
    }

    /** Gambar ke permukaan yang sedang dipakai. [buram] 0..1, [alfa] < 1 = menindih gambar yang sudah ada. */
    fun gambar(buram: Float, alfa: Float) {
        val p = pelukis.tampilkan
        p.mulai(lebar, tinggi, Arah.LAYAR)
        p.tekstur(0, tajam.tekstur, "uTajam")
        p.tekstur(1, b.tekstur, "uBuram")
        GLES30.glUniform1f(p.u("uKe"), buram)
        GLES30.glUniform1f(p.u("uAlfa"), alfa)
        if (alfa < 1f) { GLES30.glEnable(GLES30.GL_BLEND); GLES30.glBlendFuncSeparate(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA, GLES30.GL_ONE, GLES30.GL_ONE) }
        p.lukis()
        if (alfa < 1f) GLES30.glDisable(GLES30.GL_BLEND)
    }

    fun hapus() { tajam.hapus(); a.hapus(); b.hapus() }
}
