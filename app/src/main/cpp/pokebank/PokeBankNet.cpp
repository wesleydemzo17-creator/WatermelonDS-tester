// PokeBank: driver de rede que envolve o Net_Slirp do melonDS. Veja PokeBankNet.h.
#include "PokeBankNet.h"

#include <arpa/inet.h>
#include <cstring>

#include "net/Net_Slirp.h"

using melonDS::u8;
using melonDS::u32;

namespace pokebank
{
namespace
{
constexpr u32 kSlirpHostIp = 0x0A400001; // 10.64.0.1 = 127.0.0.1 do celular
}

PokeBankNetDriver::PokeBankNetDriver(const melonDS::Platform::SendPacketCallback& callback) : Callback(callback)
{
    // Pacotes que o slirp devolve ao jogo passam por aqui (porta 8080 -> 80).
    Inner = std::make_unique<melonDS::Net_Slirp>([this](const u8* data, int len) {
        Config& c = GetConfig();
        if (c.wfcEnabled.load() && len > 0 && len <= 2048)
        {
            u8 buf[2048];
            memcpy(buf, data, len);
            u32 host = htonl(kSlirpHostIp);
            if (RewriteTcpPort(buf, len, host, false, c.httpPort.load()))
            {
                if (Callback) Callback(buf, len);
                return;
            }
        }
        if (Callback) Callback(data, len);
    });
}

PokeBankNetDriver::~PokeBankNetDriver() = default;

int PokeBankNetDriver::SendPacket(u8* data, int len) noexcept
{
    Config& c = GetConfig();
    if (c.wfcEnabled.load())
    {
        u8 reply[1024];
        int n = BuildDnsRedirect(data, len, htonl(kSlirpHostIp), reply, sizeof(reply));
        if (n > 0)
        {
            if (Callback) Callback(reply, n);
            return len;
        }
        if (RewriteTcpPort(data, len, htonl(kSlirpHostIp), true, c.httpPort.load())) c.httpRewritten++;
    }
    return Inner->SendPacket(data, len);
}

void PokeBankNetDriver::RecvCheck() noexcept
{
    Inner->RecvCheck();
}
}
