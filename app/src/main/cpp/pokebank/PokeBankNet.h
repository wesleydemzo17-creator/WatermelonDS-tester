// PokeBank: integracao do servidor WFC proprio com a rede do melonDS.
//
// PokeBankNetDriver envolve o Net_Slirp original (sem alterar o submodulo do melonDS):
//  - responde as consultas DNS dos dominios da Nintendo/GameSpy com o "host" do slirp
//    (10.64.0.1), que o slirp liga ao 127.0.0.1 do celular, onde roda o servidor PokeBank;
//  - troca a porta 80 por httpPort (8080) nas conexoes para esse host, porque um app sem
//    root nao pode abrir a porta 80. Assim o EMULADOR nao precisa de root nem de DNS no jogo.
//
// PokeBankPatchRam faz o patch "NoSSL" na memoria do jogo (como o WfcPatcher faz na ROM):
// "https://..." vira "http://..." para o login (NAS) funcionar com um servidor que nao e da Nintendo.
#pragma once

#include <atomic>
#include <functional>
#include <memory>

#include "net/NetDriver.h"
#include "Platform.h"
#include "types.h"

namespace pokebank
{
struct Config
{
    std::atomic<bool> wfcEnabled{false};   // desviar dominios da Nintendo para o servidor local
    std::atomic<bool> noSslPatch{false};   // patch https -> http na memoria do jogo
    std::atomic<int> httpPort{8080};
    // estatisticas para a interface
    std::atomic<int> dnsRedirected{0};
    std::atomic<int> httpRewritten{0};
    std::atomic<int> stringsPatched{0};
};

Config& GetConfig();

// Funcoes puras (testaveis fora do Android)
bool IsNintendoDomain(const char* name);
// Se o pacote Ethernet for uma consulta DNS de dominio da Nintendo, monta a resposta em 'out'
// (apontando para 'answerIp', em ordem de rede) e retorna o tamanho; senao retorna 0.
int BuildDnsRedirect(const melonDS::u8* frame, int len, melonDS::u32 answerIpNet, melonDS::u8* out, int outCap);
// Reescreve portas TCP (guest -> host: dst 80 -> httpPort; host -> guest: src httpPort -> 80).
bool RewriteTcpPort(melonDS::u8* frame, int len, melonDS::u32 hostIpNet, bool toHost, int httpPort);
// Patch NoSSL: retorna quantos textos foram trocados.
int PatchRam(melonDS::u8* ram, melonDS::u32 size);
// Chamado a cada quadro emulado: aplica o PatchRam de tempos em tempos se o NoSSL estiver ligado.
void OnFrame(melonDS::u8* ram, melonDS::u32 size);

class PokeBankNetDriver : public melonDS::NetDriver
{
public:
    explicit PokeBankNetDriver(const melonDS::Platform::SendPacketCallback& callback);
    ~PokeBankNetDriver() override;
    int SendPacket(melonDS::u8* data, int len) noexcept override;
    void RecvCheck() noexcept override;

private:
    melonDS::Platform::SendPacketCallback Callback;
    std::unique_ptr<melonDS::NetDriver> Inner;
};
}
