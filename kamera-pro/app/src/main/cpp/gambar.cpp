// Memakai buffer kamera langsung sebagai tekstur GPU, tanpa menyalinnya.

#include <android/hardware_buffer.h>
#include <android/hardware_buffer_jni.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl3.h>
#include <GLES2/gl2ext.h>
#include <android/native_window_jni.h>
#include <jni.h>

extern "C" {

/**
 * Buat semua bak gambar sebuah permukaan sekarang juga. Tanpa ini tiap bak baru dibuat saat pertama kali diisi, dan pada video 4K
 * itu menahan utas gambar sampai 0,3 detik, berkali-kali di detik pertama rekaman.
 */
JNIEXPORT void JNICALL Java_id_tjktskamuda_kamerav60pro_IntiGambar_siapkanBak(JNIEnv* env, jobject, jobject permukaan) {
    if (ANativeWindow* w = ANativeWindow_fromSurface(env, permukaan)) {
        ANativeWindow_tryAllocateBuffers(w);
        ANativeWindow_release(w);
    }
}

/** Pasang isi HardwareBuffer pada tekstur eksternal. Mengembalikan EGLImage, atau 0 bila GPU menolak. */
JNIEXPORT jlong JNICALL Java_id_tjktskamuda_kamerav60pro_IntiGambar_pasang(JNIEnv* env, jobject, jobject buffer, jint tekstur) {
    static auto klien = (PFNEGLGETNATIVECLIENTBUFFERANDROIDPROC) eglGetProcAddress("eglGetNativeClientBufferANDROID");
    static auto buat = (PFNEGLCREATEIMAGEKHRPROC) eglGetProcAddress("eglCreateImageKHR");
    static auto isi = (PFNGLEGLIMAGETARGETTEXTURE2DOESPROC) eglGetProcAddress("glEGLImageTargetTexture2DOES");
    if (!klien || !buat || !isi) return 0;
    AHardwareBuffer* b = AHardwareBuffer_fromHardwareBuffer(env, buffer);
    if (!b) return 0;
    const EGLint atribut[] = {EGL_IMAGE_PRESERVED_KHR, EGL_TRUE, EGL_NONE};
    EGLImageKHR g = buat(eglGetCurrentDisplay(), EGL_NO_CONTEXT, EGL_NATIVE_BUFFER_ANDROID, klien(b), atribut);
    if (g == EGL_NO_IMAGE_KHR) return 0;
    while (glGetError() != GL_NO_ERROR) {}
    glBindTexture(GL_TEXTURE_EXTERNAL_OES, (GLuint) tekstur);
    isi(GL_TEXTURE_EXTERNAL_OES, g);
    if (glGetError() != GL_NO_ERROR) {
        static auto hapus = (PFNEGLDESTROYIMAGEKHRPROC) eglGetProcAddress("eglDestroyImageKHR");
        hapus(eglGetCurrentDisplay(), g);
        return 0;
    }
    return (jlong) g;
}

JNIEXPORT void JNICALL Java_id_tjktskamuda_kamerav60pro_IntiGambar_lepas(JNIEnv*, jobject, jlong gambar) {
    static auto hapus = (PFNEGLDESTROYIMAGEKHRPROC) eglGetProcAddress("eglDestroyImageKHR");
    if (hapus && gambar) hapus(eglGetCurrentDisplay(), (EGLImageKHR) gambar);
}
}
