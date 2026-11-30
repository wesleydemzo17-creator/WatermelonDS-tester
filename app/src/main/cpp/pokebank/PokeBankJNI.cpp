// PokeBank: ponte Kotlin <-> configuracao nativa (br.pokebank.emu.PokeBankNative).
#include <jni.h>
#include "PokeBankNet.h"

extern "C" {

JNIEXPORT void JNICALL
Java_br_pokebank_emu_PokeBankNative_configure(JNIEnv*, jclass, jboolean wfc, jboolean noSsl, jint httpPort)
{
    auto& c = pokebank::GetConfig();
    c.httpPort.store(httpPort > 0 && httpPort < 65536 ? httpPort : 8080);
    c.wfcEnabled.store(wfc == JNI_TRUE);
    c.noSslPatch.store(noSsl == JNI_TRUE);
}

JNIEXPORT jintArray JNICALL
Java_br_pokebank_emu_PokeBankNative_stats(JNIEnv* env, jclass)
{
    auto& c = pokebank::GetConfig();
    jint v[3] = { c.dnsRedirected.load(), c.httpRewritten.load(), c.stringsPatched.load() };
    jintArray out = env->NewIntArray(3);
    if (out) env->SetIntArrayRegion(out, 0, 3, v);
    return out;
}

}
