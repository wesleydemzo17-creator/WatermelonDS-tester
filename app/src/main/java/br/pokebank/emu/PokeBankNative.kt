package br.pokebank.emu

import me.magnum.melonds.NativeCoreLoader

/**
 * Ponte com o codigo nativo do PokeBank (app/src/main/cpp/pokebank).
 * - wfc: desvia os dominios da Nintendo do jogo emulado para o servidor WFC local (sem root, sem DNS no jogo)
 * - noSsl: patch https -> http na memoria do jogo (o login do WFC funciona sem alterar a ROM)
 */
object PokeBankNative {
    @JvmStatic private external fun configure(wfc: Boolean, noSsl: Boolean, httpPort: Int)
    @JvmStatic private external fun stats(): IntArray

    fun apply(wfc: Boolean, noSsl: Boolean, httpPort: Int = 8080) {
        NativeCoreLoader.load()
        configure(wfc, noSsl, httpPort)
    }

    data class Stats(val dnsRedirected: Int, val httpRewritten: Int, val stringsPatched: Int)

    fun readStats(): Stats {
        NativeCoreLoader.load()
        val s = stats()
        return Stats(s.getOrElse(0) { 0 }, s.getOrElse(1) { 0 }, s.getOrElse(2) { 0 })
    }
}
