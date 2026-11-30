// Teste no PC das funcoes puras do PokeBank (DNS, portas, NoSSL).
#include "PokeBankNet.h"
#include <arpa/inet.h>
#include <cassert>
#include <cstdio>
#include <cstring>
#include <vector>
namespace melonDS { namespace Platform { void Log(LogLevel, const char*, ...) {} } }
using namespace melonDS;
static u16 csum(const u8* p, int n, u32 acc = 0) { for (int i = 0; i + 1 < n; i += 2) acc += (p[i] << 8) | p[i+1]; if (n & 1) acc += p[n-1] << 8; while (acc >> 16) acc = (acc & 0xFFFF) + (acc >> 16); return (u16)~acc; }
static std::vector<u8> dnsQuery(const char* name, u16 type, u32 dstIp) {
    std::vector<u8> f(14 + 20 + 8);
    u8 mac_gw[6] = {0,0xAB,0x33,0x28,0x99,0x44}, mac_ds[6] = {0,9,0xBF,1,2,3};
    memcpy(&f[0], mac_gw, 6); memcpy(&f[6], mac_ds, 6); f[12] = 8; f[13] = 0;
    std::vector<u8> dns = {0x12,0x34,1,0,0,1,0,0,0,0,0,0};
    const char* p = name; while (*p) { const char* d = strchr(p, '.'); int l = d ? d - p : strlen(p); dns.push_back(l); dns.insert(dns.end(), p, p + l); p += l; if (*p) p++; }
    dns.push_back(0); dns.push_back(type >> 8); dns.push_back(type & 0xFF); dns.push_back(0); dns.push_back(1);
    f.insert(f.end(), dns.begin(), dns.end());
    u8* ip = &f[14]; ip[0] = 0x45; int tot = 20 + 8 + dns.size(); ip[2] = tot >> 8; ip[3] = tot; ip[8] = 64; ip[9] = 17;
    u32 src = htonl(0x0A400010); memcpy(ip + 12, &src, 4); memcpy(ip + 16, &dstIp, 4);
    u8* udp = ip + 20; udp[0] = 0xC0; udp[1] = 0x00; udp[2] = 0; udp[3] = 53; int ul = 8 + dns.size(); udp[4] = ul >> 8; udp[5] = ul;
    return f;
}
int main() {
    assert(pokebank::IsNintendoDomain("nas.nintendowifi.net"));
    assert(pokebank::IsNintendoDomain("pokemondpds.available.gs.nintendowifi.net"));
    assert(pokebank::IsNintendoDomain("GPCM.GS.NINTENDOWIFI.NET"));
    assert(!pokebank::IsNintendoDomain("evilnintendowifi.net"));
    assert(!pokebank::IsNintendoDomain("google.com"));
    // DNS: consulta ao DNS do slirp (10.64.0.2) e a um DNS manual (8.8.8.8)
    for (u32 dnsIp : {htonl(0x0A400002), htonl(0x08080808)}) {
        auto q = dnsQuery("conntest.nintendowifi.net", 1, dnsIp);
        u8 out[1024]; u32 host = htonl(0x0A400001);
        int n = pokebank::BuildDnsRedirect(q.data(), q.size(), host, out, sizeof(out));
        assert(n > 0);
        assert(memcmp(out, q.data() + 6, 6) == 0);               // volta para o DS
        assert(memcmp(out + 14 + 12, &dnsIp, 4) == 0);           // origem = DNS consultado
        assert(csum(out + 14, 20) == 0);                          // checksum IP valido
        u8* udp = out + 34; int ul = (udp[4] << 8) | udp[5];
        u32 acc = 0; for (int i = 0; i < 8; i += 2) acc += (out[26 + i] << 8) | out[27 + i]; acc += 17 + ul;
        assert(csum(udp, ul, acc) == 0);                          // checksum UDP valido
        u8* dns = udp + 8; assert(dns[0] == 0x12 && dns[1] == 0x34 && (dns[2] & 0x80) && dns[7] == 1);
        assert(memcmp(out + n - 4, &host, 4) == 0);               // resposta = 10.64.0.1
    }
    { auto q = dnsQuery("www.google.com", 1, htonl(0x0A400002)); u8 out[1024];
      assert(pokebank::BuildDnsRedirect(q.data(), q.size(), 1, out, sizeof(out)) == 0); }
    { auto q = dnsQuery("nas.nintendowifi.net", 28, htonl(0x0A400002)); u8 out[1024];   // AAAA: sem resposta
      int n = pokebank::BuildDnsRedirect(q.data(), q.size(), 1, out, sizeof(out)); assert(n > 0 && out[34 + 8 + 7] == 0); }
    // TCP 80 <-> 8080 com checksum correto
    {
        std::vector<u8> f(14 + 20 + 20 + 5, 0); f[12] = 8; u8* ip = &f[14]; ip[0] = 0x45; ip[9] = 6; ip[3] = 45;
        u32 src = htonl(0x0A400010), dst = htonl(0x0A400001); memcpy(ip + 12, &src, 4); memcpy(ip + 16, &dst, 4);
        u8* tcp = ip + 20; tcp[0] = 0xC3; tcp[1] = 0x50; tcp[2] = 0; tcp[3] = 80; tcp[12] = 0x50; memcpy(tcp + 20, "GET /", 5);
        auto tcpsum = [&](u8* t) { u32 a = 0; for (int i = 0; i < 8; i += 2) a += (ip[12+i] << 8) | ip[13+i]; a += 6 + 25; return csum(t, 25, a); };
        u16 c = tcpsum(tcp); tcp[16] = c >> 8; tcp[17] = c; assert(tcpsum(tcp) == 0);
        assert(pokebank::RewriteTcpPort(f.data(), f.size(), dst, true, 8080));
        assert(((tcp[2] << 8) | tcp[3]) == 8080 && tcpsum(tcp) == 0);
        assert(!pokebank::RewriteTcpPort(f.data(), f.size(), htonl(0x01020304), true, 8080)); // outro destino: nao mexe
        // volta: host:8080 -> jogo vira host:80
        memcpy(ip + 12, &dst, 4); memcpy(ip + 16, &src, 4); tcp[0] = 8080 >> 8; tcp[1] = 8080 & 0xFF; tcp[2] = 0xC3; tcp[3] = 0x50;
        tcp[16] = tcp[17] = 0; c = tcpsum(tcp); tcp[16] = c >> 8; tcp[17] = c;
        assert(pokebank::RewriteTcpPort(f.data(), f.size(), dst, false, 8080));
        assert(((tcp[0] << 8) | tcp[1]) == 80 && tcpsum(tcp) == 0);
    }
    // NoSSL na memoria
    {
        std::vector<u8> ram(4096, 0xEE);
        const char* a = "https://nas.nintendowifi.net/ac"; memcpy(&ram[100], a, strlen(a) + 1);
        const char* b = "https://"; memcpy(&ram[300], b, 9);                         // sozinho: nao mexe
        const char* c = "https://example.com/x"; memcpy(&ram[500], c, strlen(c) + 1);
        memcpy(&ram[900], "https://abc", 11); ram[911] = 0xEE;                       // sem zero final: nao mexe
        int n = pokebank::PatchRam(ram.data(), ram.size());
        assert(n == 2);
        assert(strcmp((char*)&ram[100], "http://nas.nintendowifi.net/ac") == 0 && ram[100 + strlen(a)] == 0);
        assert(strcmp((char*)&ram[300], "https://") == 0);
        assert(strcmp((char*)&ram[500], "http://example.com/x") == 0);
        assert(memcmp(&ram[900], "https://abc", 11) == 0);
        assert(ram[100 + strlen(a) + 1] == 0xEE);                                     // nao passa do fim
        assert(pokebank::PatchRam(ram.data(), ram.size()) == 0);                        // idempotente
    }
    printf("PokeBank nativo: todos os testes passaram\n");
}
