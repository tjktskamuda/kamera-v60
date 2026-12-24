// Menempatkan utas yang dikejar waktu di inti prosesor yang cepat.
//
// Android menaruh pekerjaan yang "muat" di inti kecil supaya hemat baterai, walau di sana ia selesai lima kali lebih lama. Di V60
// analisis Sinematik memakan 19 ms per bingkai dan model kedalaman 519 ms, padahal di inti yang setara dengan inti besarnya 3 dan 60 ms.

#include <cstdio>
#include <cstdlib>
#include <sched.h>
#include <sys/types.h>

extern "C" {

/** Inti yang jelas lebih cepat daripada inti terlambat, satu bit per inti. 0 bila semuanya setara atau kecepatannya tidak bisa dibaca. */
unsigned long long prosesor_cepat(const char* akar) {
    long laju[64] = {}, terendah = 0;
    int banyak = 0;
    for (; banyak < 64; banyak++) {
        char jalan[160];
        snprintf(jalan, sizeof jalan, "%s/cpu%d/cpufreq/cpuinfo_max_freq", akar, banyak);
        FILE* f = fopen(jalan, "r");
        if (!f) break;
        const bool ada = fscanf(f, "%ld", &laju[banyak]) == 1 && laju[banyak] > 0;
        fclose(f);
        if (!ada) return 0;
        if (!terendah || laju[banyak] < terendah) terendah = laju[banyak];
    }
    unsigned long long hasil = 0;
    int cepat = 0;
    for (int i = 0; i < banyak; i++) if (laju[i] * 10 > terendah * 11) { hasil |= 1ull << i; cepat++; }
    return cepat >= 2 ? hasil : 0; // satu inti saja akan diperebutkan
}

/** Batasi utas [tid] (0 = yang memanggil) ke inti dalam [topeng]. */
int prosesor_batasi(pid_t tid, unsigned long long topeng) {
    cpu_set_t s;
    CPU_ZERO(&s);
    for (int i = 0; i < 64; i++) if (topeng >> i & 1) CPU_SET(i, &s);
    return sched_setaffinity(tid, sizeof s, &s) == 0;
}

} // extern "C"

#ifdef __ANDROID__
#include <jni.h>

static unsigned long long cepat() { static const unsigned long long t = prosesor_cepat("/sys/devices/system/cpu"); return t; }

extern "C" {

/** Pindahkan [utas] (null = yang memanggil) ke inti cepat, atau bebaskan lagi. Mengembalikan topeng inti cepatnya, 0 = tidak ada bedanya. */
JNIEXPORT jlong JNICALL Java_id_tjktskamuda_kamerav60pro_Prosesor_tempatkan(JNIEnv* env, jobject, jintArray utas, jboolean diCepat) {
    const unsigned long long t = cepat(), topeng = diCepat ? t : ~0ull;
    if (!t) return 0;
    if (!utas) { prosesor_batasi(0, topeng); return (jlong) t; }
    const jsize n = env->GetArrayLength(utas);
    jint* u = env->GetIntArrayElements(utas, nullptr);
    if (!u) return 0;
    for (jsize i = 0; i < n; i++) prosesor_batasi(u[i], topeng);
    env->ReleaseIntArrayElements(utas, u, JNI_ABORT);
    return (jlong) t;
}

JNIEXPORT jint JNICALL Java_id_tjktskamuda_kamerav60pro_Prosesor_kini(JNIEnv*, jobject) { return sched_getcpu(); }

}
#endif
