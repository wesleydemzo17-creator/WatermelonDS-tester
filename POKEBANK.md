# WatermelonDS + PokeBank

Fork do [WatermelonDS](https://github.com/SapphireRhodonite/melonDS-android) (melonDS para Android) com o
**servidor Nintendo WFC do PokeBank embutido**. O objetivo é batalhar e trocar no **Wi-Fi Club** dos
jogos Pokémon de 4ª geração entre o emulador, outros emuladores e um **Nintendo DS de verdade**, sem
internet e sem servidores de terceiros.

## O que este fork adiciona

| Parte | Onde | O que faz |
|---|---|---|
| Servidor WFC | `app/src/main/java/br/pokebank/wfc` | DNS, conntest, NAS (login), GPCM (perfis, Pal Pad, status), GPSP, QR2, Server Browser (enctypex) e NATNEG. Porte em Kotlin do AltWFC. |
| Ligação com o emulador | `app/src/main/cpp/pokebank/PokeBankNet.*` | Driver de rede que envolve o `Net_Slirp` do melonDS: os domínios da Nintendo vão para o servidor local e a porta 80 vira 8080. **O emulador não precisa de root nem de DNS no jogo.** |
| Patch NoSSL automático | `app/src/main/cpp/pokebank/PokeBankCore.cpp` | Troca `https://` por `http://` na memória do jogo enquanto ele roda, como o WfcPatcher faz na ROM. A ROM não é alterada. Só fica ativo com o servidor ligado. |
| Tela PokeBank WFC | menu da lista de jogos → "PokeBank WFC" | Iniciar/parar, opções, DNS para o DS, jogadores online, partidas abertas, códigos de amigo e registro. |
| Serviço em primeiro plano | `PokeBankWfcService` | Mantém o servidor ativo enquanto você joga. |
| Root (opcional) | opção "Liberar para o DS de verdade" | Regras de `iptables` (53→5353, 80→8080) para o DS real alcançar o servidor no celular. |

O resto do app (renderizadores, conquistas, multiplayer local por Wi-Fi Direct etc.) é o WatermelonDS original.

## Como usar

### Emulador contra emulador (sem root)

1. Menu da lista de jogos → **PokeBank WFC** → **Iniciar**.
2. Abra o jogo. Na configuração Nintendo WFC do jogo, deixe o **DNS automático**.
3. Entre no Wi-Fi Club. Os códigos de amigo aparecem na tela PokeBank WFC.

### Emulador contra DS de verdade (com root)

1. Na tela PokeBank WFC, ligue **"Liberar para o DS de verdade (root)"** e toque em **Iniciar**. Aceite o root.
2. Ligue o roteador do celular **sem senha**, em 2,4 GHz.
3. No DS: o jogo precisa estar com **patch NoSSL** (WfcPatcher ou Action Replay). Em Nintendo WFC
   Settings, coloque como DNS primário e secundário o IP mostrado na tela.
4. Registrem um ao outro no Pal Pad e entrem no Wi-Fi Club.

## Compilação

`.github/workflows/pokebank.yml` compila o APK de debug a cada envio para a branch `pokebank` (sem chave
secreta) e publica o arquivo na branch `pokebank-builds`. Ele também roda os testes nativos de
`pokebank-tests/`.

## Licenças

WatermelonDS e melonDS: GPLv3. Servidor WFC: porte do AltWFC (AGPLv3). O conjunto segue a AGPLv3.
