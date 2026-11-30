// PokeBank: funcoes puras (DNS, portas, patch NoSSL). Testaveis fora do Android. Veja PokeBankNet.h.
#include "PokeBankNet.h"

#include <arpa/inet.h>
#include <cstring>
#include <cctype>


using melonDS::u8;
using melonDS::u16;
using melonDS::u32;

namespace pokebank
{
namespace
{
inline u16 rd16(const u8* p) { return (u16)((p[0] << 8) | p[1]); }   // ordem de rede
inline void wr16(u8* p, u16 v) { p[0] = (u8)(v >> 8); p[1] = (u8)v; }
inline u32 rd32(const u8* p) { return ((u32)p[0] << 24) | ((u32)p[1] << 16) | ((u32)p[2] << 8) | p[3]; }
inline void wr32(u8* p, u32 v) { p[0] = (u8)(v >> 24); p[1] = (u8)(v >> 16); p[2] = (u8)(v >> 8); p[3] = (u8)v; }

u32 sum16(const u8* p, int len, u32 acc)
{
    for (int i = 0; i + 1 < len; i += 2) acc += rd16(p + i);
    if (len & 1) acc += (u32)p[len - 1] << 8;
    return acc;
}

u16 fold(u32 acc)
{
    while (acc >> 16) acc = (acc & 0xFFFF) + (acc >> 16);
    return (u16)~acc;
}

// RFC 1624: atualiza um checksum quando um campo de 16 bits muda de 'from' para 'to'.
u16 adjust(u16 check, u16 from, u16 to)
{
    u32 acc = (u16)~check;
    acc += (u16)~from;
    acc += to;
    while (acc >> 16) acc = (acc & 0xFFFF) + (acc >> 16);
    return (u16)~acc;
}

bool endsWith(const char* s, const char* suffix)
{
    size_t ls = strlen(s), lx = strlen(suffix);
    if (lx > ls) return false;
    for (size_t i = 0; i < lx; i++)
        if (tolower((unsigned char)s[ls - lx + i]) != suffix[i]) return false;
    return ls == lx || s[ls - lx - 1] == '.';
}
}

Config& GetConfig()
{
    static Config c;
    return c;
}

bool IsNintendoDomain(const char* name)
{
    static const char* const kSuffixes[] = { "nintendowifi.net", "nintendo.net", "gamespy.com" };
    for (const char* s : kSuffixes)
        if (endsWith(name, s)) return true;
    return false;
}

int BuildDnsRedirect(const u8* f, int len, u32 answerIpNet, u8* out, int outCap)
{
    if (len < 14 + 20 + 8 + 12) return 0;
    if (rd16(f + 12) != 0x0800) return 0;                 // IPv4
    const u8* ip = f + 14;
    int ihl = (ip[0] & 0x0F) * 4;
    if ((ip[0] >> 4) != 4 || ihl < 20 || ip[9] != 17) return 0; // UDP
    const u8* udp = ip + ihl;
    if (udp + 8 > f + len || rd16(udp + 2) != 53) return 0;
    const u8* dns = udp + 8;
    int dnsLen = (int)(f + len - dns);
    if (dnsLen < 12) return 0;
    if (dns[2] & 0x80) return 0;                         // e resposta
    if (rd16(dns + 4) != 1) return 0;                    // so 1 pergunta

    // nome da pergunta
    char name[256];
    int o = 0, p = 12;
    while (p < dnsLen && dns[p] != 0)
    {
        int l = dns[p];
        if (l > 63 || p + 1 + l > dnsLen || o + l + 1 >= (int)sizeof(name)) return 0;
        if (o) name[o++] = '.';
        memcpy(name + o, dns + p + 1, l);
        o += l;
        p += 1 + l;
    }
    name[o] = 0;
    if (p + 5 > dnsLen) return 0;
    int qEnd = p + 5; // zero final + tipo + classe
    u16 qtype = rd16(dns + p + 1);
    if (!IsNintendoDomain(name)) return 0;

    bool answer = qtype == 1; // A
    int dnsOut = qEnd + (answer ? 16 : 0);
    int total = 14 + 20 + 8 + dnsOut;
    if (total > outCap) return 0;
    memset(out, 0, total);
    // Ethernet: devolve para quem perguntou
    memcpy(out, f + 6, 6);
    memcpy(out + 6, f, 6);
    wr16(out + 12, 0x0800);
    // IP
    u8* oip = out + 14;
    oip[0] = 0x45;
    wr16(oip + 2, (u16)(20 + 8 + dnsOut));
    wr16(oip + 4, rd16(ip + 4));
    oip[8] = 64;
    oip[9] = 17;
    memcpy(oip + 12, ip + 16, 4); // origem = o DNS que foi consultado
    memcpy(oip + 16, ip + 12, 4); // destino = o jogo
    wr16(oip + 10, fold(sum16(oip, 20, 0)));
    // UDP
    u8* oudp = oip + 20;
    wr16(oudp, 53);
    wr16(oudp + 2, rd16(udp));
    wr16(oudp + 4, (u16)(8 + dnsOut));
    // DNS
    u8* od = oudp + 8;
    memcpy(od, dns, qEnd);
    od[2] = 0x81; od[3] = 0x80;          // resposta, recursao disponivel, sem erro
    wr16(od + 6, answer ? 1 : 0);
    wr16(od + 8, 0); wr16(od + 10, 0);
    if (answer)
    {
        u8* a = od + qEnd;
        wr16(a, 0xC00C); wr16(a + 2, 1); wr16(a + 4, 1);
        wr32(a + 6, 60); wr16(a + 10, 4);
        memcpy(a + 12, &answerIpNet, 4);
    }
    // checksum UDP (pseudo-cabecalho)
    u32 acc = sum16(oip + 12, 8, 0) + 17 + (u32)(8 + dnsOut);
    acc = sum16(oudp, 8 + dnsOut, acc);
    u16 c = fold(acc);
    wr16(oudp + 6, c == 0 ? 0xFFFF : c);
    GetConfig().dnsRedirected++;
    melonDS::Platform::Log(melonDS::Platform::LogLevel::Info, "PokeBank DNS: %s -> servidor local\n", name);
    return total;
}

bool RewriteTcpPort(u8* f, int len, u32 hostIpNet, bool toHost, int httpPort)
{
    if (len < 14 + 20 + 20 || rd16(f + 12) != 0x0800) return false;
    u8* ip = f + 14;
    int ihl = (ip[0] & 0x0F) * 4;
    if ((ip[0] >> 4) != 4 || ihl < 20 || ip[9] != 6) return false; // TCP
    u8* tcp = ip + ihl;
    if (tcp + 20 > f + len) return false;
    u32 host = 0;
    memcpy(&host, toHost ? ip + 16 : ip + 12, 4);
    if (host != hostIpNet) return false;
    u8* port = toHost ? tcp + 2 : tcp;
    u16 from = rd16(port);
    u16 to;
    if (toHost && from == 80) to = (u16)httpPort;
    else if (!toHost && from == (u16)httpPort) to = 80;
    else return false;
    wr16(port, to);
    wr16(tcp + 16, adjust(rd16(tcp + 16), from, to));
    return true;
}

int PatchRam(u8* ram, u32 size)
{
    static const char kHttps[] = "https://";
    int count = 0;
    if (!ram || size < 16) return 0;
    u32 i = 0;
    while (i + 9 < size)
    {
        u8* hit = (u8*)memchr(ram + i, 'h', size - i - 9);
        if (!hit) break;
        u32 pos = (u32)(hit - ram);
        i = pos + 1;
        if (memcmp(hit, kHttps, 8) != 0) continue;
        // o texto inteiro precisa ser ASCII imprimivel ate o zero, e ter algo depois de "https://"
        u32 end = pos + 8;
        while (end < size && end - pos < 256 && ram[end] >= 0x21 && ram[end] < 0x7F) end++;
        if (end >= size || ram[end] != 0 || end - pos <= 8) continue;
        // "https://resto" -> "http://resto" + zero extra
        memmove(hit + 4, hit + 5, end - pos - 5);
        ram[end - 1] = 0;
        count++;
        i = end;
    }
    if (count)
    {
        GetConfig().stringsPatched += count;
        melonDS::Platform::Log(melonDS::Platform::LogLevel::Info, "PokeBank NoSSL: %d endereco(s) https -> http\n", count);
    }
    return count;
}

void OnFrame(u8* ram, u32 size)
{
    static thread_local unsigned frames = 0;
    if (!GetConfig().noSslPatch.load()) return;
    if (++frames % 30 != 0) return; // ~2x por segundo
    PatchRam(ram, size);
}
}
