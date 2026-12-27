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
unsigned long long prosesor_cepat(const char* akar, long* laju) {
    long sendiri[64], terendah = 0;
    if (!laju) laju = sendiri;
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

/**
 * Inti cepat untuk hitungan panjang yang tidak dikejar waktu (model kedalaman: 2 utas, seperempat detik sekali jalan). Inti yang tercepat
 * disisakan untuk pekerjaan tiap bingkai: di V60 pelacak Sinematik yang hitungannya 7 ms sempat menunggu inti sampai 77 ms.
 */
unsigned long long prosesor_berat(const char* akar) {
    long laju[64];
    unsigned long long hasil = prosesor_cepat(akar, laju);
    int banyak = 0;
    for (int i = 0; i < 64; i++) banyak += hasil >> i & 1;
    if (banyak < 4) return hasil;
    int t = -1;
    for (int i = 0; i < 64; i++) if (hasil >> i & 1 && (t < 0 || laju[i] >= laju[t])) t = i;
    return hasil & ~(1ull << t); // disisakan dua pun pelacaknya tetap menunggu, sedangkan modelnya menjadi dua kali lebih lama (7.1)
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
#include <cstdio>
#include <fcntl.h>
#include <unistd.h>

static unsigned long long cepat() { static const unsigned long long t = prosesor_cepat("/sys/devices/system/cpu", nullptr); return t; }
static unsigned long long berat() { static const unsigned long long t = prosesor_berat("/sys/devices/system/cpu"); return t; }

static void pindahkan(JNIEnv* env, jintArray utas, unsigned long long topeng) {
    if (!utas) { prosesor_batasi(0, topeng); return; }
    const jsize n = env->GetArrayLength(utas);
    jint* u = env->GetIntArrayElements(utas, nullptr);
    if (!u) return;
    for (jsize i = 0; i < n; i++) prosesor_batasi(u[i], topeng);
    env->ReleaseIntArrayElements(utas, u, JNI_ABORT);
}

extern "C" {

/** Pindahkan [utas] (null = yang memanggil) ke inti cepat, atau bebaskan lagi. Mengembalikan topeng inti cepatnya, 0 = tidak ada bedanya. */
JNIEXPORT jlong JNICALL Java_id_tjktskamuda_kamerav60pro_Prosesor_tempatkan(JNIEnv* env, jobject, jintArray utas, jboolean diCepat) {
    const unsigned long long t = cepat();
    if (t) pindahkan(env, utas, diCepat ? t : ~0ull);
    return (jlong) t;
}

/** Pindahkan [utas] (null = yang memanggil) ke inti untuk hitungan panjang, lihat [prosesor_berat]. */
JNIEXPORT void JNICALL Java_id_tjktskamuda_kamerav60pro_Prosesor_sisihkan(JNIEnv* env, jobject, jintArray utas) { if (berat()) pindahkan(env, utas, berat()); }

/** Batasi pemanggilnya ke inti cepat selain [topeng]; bila tidak ada yang tersisa, bebaskan ke semua inti. */
JNIEXPORT void JNICALL Java_id_tjktskamuda_kamerav60pro_Prosesor_hindari(JNIEnv*, jobject, jlong topeng) {
    if (const unsigned long long t = cepat()) { const unsigned long long sisa = t & ~(unsigned long long) topeng; prosesor_batasi(0, sisa ? sisa : ~0ull); }
}

JNIEXPORT jint JNICALL Java_id_tjktskamuda_kamerav60pro_Prosesor_kini(JNIEnv*, jobject) { return sched_getcpu(); }

/** Berapa lama pemanggilnya sudah mengantre inti prosesor sejak utasnya dibuat (nanodetik), 0 bila tidak diketahui. */
JNIEXPORT jlong JNICALL Java_id_tjktskamuda_kamerav60pro_Prosesor_antre(JNIEnv*, jobject) {
    static thread_local struct Berkas { int f = open("/proc/thread-self/schedstat", O_RDONLY | O_CLOEXEC); ~Berkas() { if (f >= 0) close(f); } } b;
    char isi[96];
    const ssize_t n = b.f < 0 ? -1 : pread(b.f, isi, sizeof(isi) - 1, 0);
    if (n <= 0) return 0;
    isi[n] = 0;
    long long jalan = 0, antre = 0;
    return sscanf(isi, "%lld %lld", &jalan, &antre) == 2 ? (jlong) antre : 0;
}

}
#endif
