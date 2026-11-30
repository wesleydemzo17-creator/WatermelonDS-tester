package br.pokebank.wfc

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Fase B do servidor WFC: o que o Wi-Fi Club usa para os jogos se acharem e se conectarem.
 *  - QR2 (UDP 27900): cada jogo anuncia que esta aberto para partidas
 *  - Server Browser (TCP 28910): o jogo procura o amigo; resposta criptografada com enctypex
 *  - NATNEG (UDP 27901): troca os enderecos para os dois se conectarem direto
 * Porte do gamespy_qr_server.py, gamespy_server_browser_server.py, gamespy_natneg_server.py
 * e gamespy_backend_server.py do AltWFC.
 */

/** Utilitarios de bytes e IPs no mesmo formato do AltWFC. */
internal object Bin {
    fun le16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    fun be16(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
    fun le32(b: ByteArray, o: Int): Long = le16(b, o).toLong() or (le16(b, o + 2).toLong() shl 16)
    fun be32(b: ByteArray, o: Int): Long = (be16(b, o).toLong() shl 16) or be16(b, o + 2).toLong()
    fun putLe32(o: ByteArrayOutputStream, v: Long) { for (i in 0..3) o.write(((v ushr (8 * i)) and 0xFF).toInt()) }
    fun putBe32(o: ByteArrayOutputStream, v: Long) { for (i in 3 downTo 0) o.write(((v ushr (8 * i)) and 0xFF).toInt()) }
    fun putBe16(o: ByteArrayOutputStream, v: Int) { o.write((v shr 8) and 0xFF); o.write(v and 0xFF) }
    fun cstr(b: ByteArray, o: Int): String {
        var e = o
        while (e < b.size && b[e].toInt() != 0) e++
        return String(b, o, e - o, Charsets.ISO_8859_1)
    }
    fun ipBytes(ip: String): ByteArray = ip.split('.').map { it.toInt().toByte() }.toByteArray()
    fun ipStr(b: ByteArray, o: Int) = (0..3).joinToString(".") { (b[o + it].toInt() and 0xFF).toString() }
    /** "IP como int" do DS: os 4 bytes lidos em little-endian, com sinal (igual utils.get_ip do AltWFC). */
    fun dsIpInt(ip: String): String { val b = ipBytes(ip); return le32(b, 0).toInt().toString() }
    fun dsIpBytes(v: String): ByteArray { val n = v.toLong(); return ByteArray(4) { ((n ushr (8 * it)) and 0xFF).toByte() } }
}

/** Lista de partidas abertas, compartilhada entre QR, SB e NATNEG (o "backend" do AltWFC). */
class MatchRegistry {
    class Host(
        val session: Long,
        val gameId: String,
        val fields: MutableMap<String, String>,
        @Volatile var realAddr: InetSocketAddress,
    )

    private val hosts = ConcurrentHashMap<Long, Host>()
    val natnegServers = ConcurrentHashMap<Long, MutableList<Host>>()

    fun update(h: Host) { hosts[h.session] = h }
    fun delete(session: Long) { hosts.remove(session) }
    fun all(): List<Host> = hosts.values.toList()

    fun find(gameId: String, filter: String, fields: List<String>, max: Int): List<Host> {
        val out = mutableListOf<Host>()
        for (h in hosts.values) {
            if (h.gameId != gameId) continue
            val ok = filter.isBlank() || runCatching { FilterEval.matches(filter, h.fields) }.getOrDefault(false)
            if (ok) out += h
            if (max in 1..out.size) break
        }
        return out
    }

    fun byPublic(ipInt: String, port: Int): Host? =
        hosts.values.firstOrNull { it.fields["publicip"] == ipInt && (port == 0 || it.fields["publicport"] == port.toString()) }

    fun byLocal(publicIpInt: String, localIp: String, localPort: Int, gameId: String?): Host? {
        var best: Host? = null
        for (h in hosts.values) {
            if (gameId != null && h.gameId != gameId) continue
            if (h.fields["publicip"] != publicIpInt) continue
            if (h.fields["localport"] == localPort.toString()) return h
            if ((0 until 10).any { h.fields["localip$it"] == localIp }) best = h
            if (localPort == 0 && best == null) best = h
        }
        return best
    }
}

/**
 * Avaliador dos filtros do Server Browser (subconjunto de SQL que os jogos usam), no lugar do eval do AltWFC.
 * Ex.: "dwc_mver = 3 and dwc_pid != 474890913 and maxplayers = 2 and numplayers < 2 and (rk = 'vs_1')"
 */
object FilterEval {
    private sealed class Tok { data class Op(val s: String) : Tok(); data class Str(val s: String) : Tok(); data class Num(val n: Long) : Tok(); data class Id(val s: String) : Tok() }

    private fun lex(f: String): List<Tok> {
        val out = mutableListOf<Tok>()
        var i = 0
        while (i < f.length) {
            val c = f[i]
            when {
                c.isWhitespace() -> i++
                c in "()&" -> { out += Tok.Op(c.toString()); i++ }
                c == '=' -> { out += Tok.Op("="); i++ }
                c == '<' || c == '>' -> {
                    if (i + 1 < f.length && f[i + 1] == '=') { out += Tok.Op("$c="); i += 2 }
                    else if (c == '<' && i + 1 < f.length && f[i + 1] == '>') { out += Tok.Op("!="); i += 2 }
                    else { out += Tok.Op(c.toString()); i++ }
                }
                c == '!' && i + 1 < f.length && f[i + 1] == '=' -> { out += Tok.Op("!="); i += 2 }
                c == '\'' || c == '"' -> {
                    val e = f.indexOf(c, i + 1).let { if (it < 0) f.length else it }
                    out += Tok.Str(f.substring(i + 1, e)); i = e + 1
                }
                c.isDigit() || (c == '-' && i + 1 < f.length && f[i + 1].isDigit()) -> {
                    var e = i + 1
                    while (e < f.length && f[e].isDigit()) e++
                    out += Tok.Num(f.substring(i, e).toLong()); i = e
                }
                c.isLetter() || c == '_' -> {
                    var e = i + 1
                    while (e < f.length && (f[e].isLetterOrDigit() || f[e] == '_')) e++
                    val w = f.substring(i, e)
                    out += when (w.lowercase()) { "and", "or", "not", "like" -> Tok.Op(w.lowercase()); else -> Tok.Id(w) }
                    i = e
                }
                else -> throw IllegalArgumentException("caractere inesperado '$c' no filtro")
            }
        }
        return out
    }

    fun matches(filter: String, fields: Map<String, String>): Boolean {
        val t = lex(filter)
        var p = 0
        fun peek() = t.getOrNull(p)
        fun isOp(s: String) = (peek() as? Tok.Op)?.s == s

        fun value(v: Any?): Any? = when (v) {
            is String -> v.toLongOrNull() ?: v
            else -> v
        }

        lateinit var orExpr: () -> Any?
        fun primary(): Any? {
            return when (val k = t.getOrNull(p++)) {
                is Tok.Num -> k.n
                is Tok.Str -> k.s
                is Tok.Id -> value(fields[k.s]) // campo ausente -> null
                is Tok.Op -> when (k.s) {
                    "(" -> orExpr().also { if (!isOp(")")) throw IllegalArgumentException("falta )"); p++ }
                    "not" -> !(truthy(primary()))
                    else -> throw IllegalArgumentException("inesperado ${k.s}")
                }
                null -> throw IllegalArgumentException("fim inesperado")
            }
        }
        fun bitAnd(): Any? {
            var l = primary()
            while (isOp("&")) { p++; val r = primary(); l = if (l is Long && r is Long) l and r else null }
            return l
        }
        fun cmp(): Any? {
            val l = bitAnd()
            val op = (peek() as? Tok.Op)?.s
            if (op !in setOf("=", "!=", "<", ">", "<=", ">=", "like")) return l
            p++
            val r = bitAnd()
            if (l == null || r == null) return false
            return if (l is Long && r is Long) when (op) {
                "=", "like" -> l == r; "!=" -> l != r; "<" -> l < r; ">" -> l > r; "<=" -> l <= r; else -> l >= r
            } else {
                val a = l.toString(); val b = r.toString()
                when (op) {
                    "=" -> a == b
                    "like" -> Regex(Regex.escape(b).replace("%", "\\E.*\\Q").replace("_", "\\E.\\Q"), RegexOption.IGNORE_CASE).matches(a)
                    "!=" -> a != b; "<" -> a < b; ">" -> a > b; "<=" -> a <= b; else -> a >= b
                }
            }
        }
        fun andExpr(): Any? {
            var l = cmp()
            while (isOp("and")) { p++; val r = cmp(); l = truthy(l) && truthy(r) }
            return l
        }
        orExpr = {
            var l = andExpr()
            while (isOp("or")) { p++; val r = andExpr(); l = truthy(l) || truthy(r) }
            l
        }
        val res = orExpr()
        if (p != t.size) throw IllegalArgumentException("sobrou texto no filtro")
        return truthy(res)
    }

    private fun truthy(v: Any?): Boolean = when (v) {
        null -> false
        is Boolean -> v
        is Long -> v != 0L
        is String -> v.isNotEmpty()
        else -> true
    }
}

/** QR2 (master server, UDP 27900). */
class QrServer(
    private val port: Int, private val reg: MatchRegistry, private val db: WfcDb,
    private val log: (String) -> Unit, private val publicIpFor: (String) -> String,
) {
    private class Session(var addr: InetSocketAddress) {
        var gameName = ""
        var challenge = ""
        var sentChallenge = false
        var heartbeat: MutableMap<String, String>? = null
        var lastSeen = System.currentTimeMillis()
    }

    private val sessions = ConcurrentHashMap<Long, Session>()
    @Volatile private var running = false
    var socket: DatagramSocket? = null; private set

    fun start() {
        val s = DatagramSocket(null).apply { reuseAddress = true; bind(InetSocketAddress(this@QrServer.port)) }
        socket = s
        running = true
        thread(name = "wfc-qr", isDaemon = true) {
            val buf = ByteArray(2048)
            while (running) {
                try {
                    val p = DatagramPacket(buf, buf.size)
                    s.receive(p)
                    handle(p.data.copyOf(p.length), InetSocketAddress(p.address, p.port))
                } catch (e: SocketException) { if (!running) return@thread } catch (e: Exception) { log("QR: ${e.message}") }
            }
        }
        thread(name = "wfc-qr-ka", isDaemon = true) {
            while (running) {
                Thread.sleep(15_000)
                val now = System.currentTimeMillis()
                sessions.entries.removeIf { (id, s) -> (now - s.lastSeen > 90_000).also { if (it) reg.delete(id) } }
            }
        }
        log("QR2 (partidas abertas) ouvindo na porta $port")
    }

    fun stop() { running = false; socket?.close() }

    private fun send(data: ByteArray, to: InetSocketAddress) = runCatching { socket?.send(DatagramPacket(data, data.size, to)) }

    private fun handle(d: ByteArray, from: InetSocketAddress) {
        if (d.isEmpty()) return
        val cmd = d[0].toInt()
        if (cmd == 0x09) { // disponibilidade do servico
            log("QR: '${Bin.cstr(d, 5)}' perguntou se o servico esta disponivel")
            send(byteArrayOf(0xFE.toByte(), 0xFD.toByte(), 0x09, 0, 0, 0, 0), from)
            return
        }
        if (d.size < 5) return
        val sid = Bin.le32(d, 1)
        val sidRaw = d.copyOfRange(1, 5)
        val s = sessions.getOrPut(sid) { Session(from) }
        s.addr = from
        s.lastSeen = System.currentTimeMillis()
        when (cmd) {
            0x01 -> { // resposta ao desafio
                val key = GameKeys.KEYS[s.gameName]
                val expected = key?.let { rc4Base64(it, s.challenge) }
                val got = String(d, 5, (d.size - 6).coerceAtLeast(0), Charsets.ISO_8859_1)
                if (expected != null && expected != got) log("QR: desafio de ${s.gameName} diferente do esperado (aceitando mesmo assim)")
                send(byteArrayOf(0xFE.toByte(), 0xFD.toByte(), 0x0A) + sidRaw, from)
                s.heartbeat?.let { register(sid, s, it) }
            }
            0x03 -> heartbeat(sid, sidRaw, s, d, from)
            0x08 -> {} // keep alive
            0x07 -> {} // ack de mensagem
            else -> log("QR: comando 0x%02X ignorado".format(cmd))
        }
    }

    private fun heartbeat(sid: Long, sidRaw: ByteArray, s: Session, d: ByteArray, from: InetSocketAddress) {
        val parts = String(d, 5, d.size - 5, Charsets.ISO_8859_1).trimEnd('\u0000').split('\u0000')
        val k = LinkedHashMap<String, String>()
        var i = 0
        while (i + 1 < parts.size) { k[parts[i]] = parts[i + 1]; i += 2 }
        k["gamename"]?.let { s.gameName = it }
        if (!k.containsKey("ingamesn")) {
            k["dwc_pid"]?.toLongOrNull()?.let { db.profile(it) }?.ingamesn?.takeIf { it.isNotBlank() }?.let { k["ingamesn"] = it }
        }
        val announcedIp = publicIpFor(from.address.hostAddress ?: "0.0.0.0")
        if (k["publicip"] == "0") k["publicip"] = Bin.dsIpInt(announcedIp)
        if (k.containsKey("publicport") && k.containsKey("localport") && k["publicport"] != k["localport"]) k["publicport"] = from.port.toString()
        if (s.sentChallenge) {
            register(sid, s, k)
        } else {
            val hex = Bin.ipBytes(announcedIp).joinToString("") { "%02X".format(it.toInt() and 0xFF) } + "%04X".format(from.port)
            s.challenge = WfcCrypto.randomStr(6) + "00" + hex
            val out = ByteArrayOutputStream()
            out.write(byteArrayOf(0xFE.toByte(), 0xFD.toByte(), 0x01)); out.write(sidRaw)
            out.write(s.challenge.toByteArray(Charsets.ISO_8859_1)); out.write(0)
            send(out.toByteArray(), from)
            s.sentChallenge = true
            s.heartbeat = k
        }
    }

    private fun register(sid: Long, s: Session, k: MutableMap<String, String>) {
        val game = k["gamename"] ?: s.gameName
        reg.update(MatchRegistry.Host(sid, game, k, s.addr))
        log("QR: partida de ${k["ingamesn"] ?: "?"} (pid ${k["dwc_pid"]}) aberta em $game, estado ${k["statechanged"] ?: "-"}")
    }

    /** Envia uma mensagem do Server Browser para o jogo que esta hospedando (comando 0x06). */
    fun forward(host: MatchRegistry.Host, payload: ByteArray) {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFE.toByte(), 0xFD.toByte(), 0x06))
        Bin.putLe32(out, host.session)
        Bin.putLe32(out, (Math.random() * 0xFFFFFFFFL).toLong())
        out.write(payload)
        send(out.toByteArray(), host.realAddr)
    }

    companion object {
        fun rc4Base64(key: String, data: String): String {
            val k = key.toByteArray(Charsets.ISO_8859_1).map { it.toInt() and 0xFF }
            val s = IntArray(256) { it }
            var j = 0
            for (i in 0 until 256) { j = (j + s[i] + k[i % k.size]) and 0xFF; val t = s[i]; s[i] = s[j]; s[j] = t }
            var i = 0; j = 0
            val out = ByteArray(data.length + 1)
            for ((n, c) in data.withIndex()) {
                i = (i + 1 + (c.code and 0xFF)) and 0xFF   // variante "Gsmsalg" do AltWFC
                j = (j + s[i]) and 0xFF
                val t = s[i]; s[i] = s[j]; s[j] = t
                out[n] = ((c.code and 0xFF) xor s[(s[i] + s[j]) and 0xFF]).toByte()
            }
            return java.util.Base64.getEncoder().encodeToString(out)
        }
    }
}

/** Server Browser (TCP 28910). */
class ServerBrowser(
    private val port: Int, private val reg: MatchRegistry, private val qr: QrServer,
    private val log: (String) -> Unit, private val publicIpFor: (String) -> String,
) {
    @Volatile private var running = false
    private var server: ServerSocket? = null

    fun start() {
        val ss = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(this@ServerBrowser.port)) }
        server = ss
        running = true
        thread(name = "wfc-sb", isDaemon = true) {
            while (running) {
                val s = try { ss.accept() } catch (e: Exception) { if (!running) return@thread else continue }
                thread(isDaemon = true) { runCatching { serve(s) }.onFailure { log("SB: ${it.message}") }; runCatching { s.close() } }
            }
        }
        log("Server Browser (busca de partidas) ouvindo na porta $port")
    }

    fun stop() { running = false; runCatching { server?.close() } }

    private fun readFully(i: InputStream, n: Int): ByteArray? {
        val b = ByteArray(n); var r = 0
        while (r < n) { val k = i.read(b, r, n - r); if (k < 0) return null; r += k }
        return b
    }

    private fun serve(s: Socket) {
        val input = s.getInputStream()
        val out = s.getOutputStream()
        val clientIp = publicIpFor(s.inetAddress.hostAddress ?: "0.0.0.0")
        while (true) {
            val lenB = readFully(input, 2) ?: return
            val len = Bin.be16(lenB, 0)
            if (len < 3) return
            val p = lenB + (readFully(input, len - 2) ?: return)
            when (p[2].toInt()) {
                0x00 -> listRequest(p, out, clientIp, s.port)
                0x02 -> { // mensagem para o anfitriao (inicio do NATNEG)
                    val destIp = Bin.ipStr(p, 3)
                    val destPort = Bin.be16(p, 7)
                    forward(p.copyOfRange(9, p.size), destIp, destPort)
                }
                0x03 -> {}
                else -> log("SB: comando 0x%02X ignorado".format(p[2].toInt()))
            }
        }
    }

    private fun listRequest(p: ByteArray, out: java.io.OutputStream, clientIp: String, clientPort: Int) {
        var i = 3
        i += 2 // versao da lista e da codificacao
        i += 4 // versao do jogo
        val queryGame = Bin.cstr(p, i); i += queryGame.length + 1
        val gameName = Bin.cstr(p, i); i += gameName.length + 1
        val challenge = p.copyOfRange(i, i + 8); i += 8
        val filter = Bin.cstr(p, i); i += filter.length + 1
        val fieldsStr = Bin.cstr(p, i); i += fieldsStr.length + 1
        val options = Bin.be32(p, i); i += 4
        var max = 0
        val noList = options and 0x02L != 0L
        if (options and 0x80L != 0L && i + 4 <= p.size) max = Bin.le32(p, i).toInt()
        val fields = fieldsStr.split('\\').filter { it.isNotBlank() }
        val key = GameKeys.KEYS[gameName]?.toByteArray(Charsets.ISO_8859_1)
        if (key == null) { log("SB: jogo sem chave conhecida '$gameName'"); return }
        log("SB: busca em $queryGame filtro='$filter'")

        fun sendEnc(data: ByteArray) { out.write(EncTypeX.encrypt(key, challenge, data)); out.flush() }

        if ((filter.isEmpty() && fields.isEmpty()) || noList) {
            val o = ByteArrayOutputStream(); o.write(Bin.ipBytes(clientIp)); Bin.putBe16(o, 6500)
            sendEnc(o.toByteArray()); return
        }
        val hosts = reg.find(queryGame, filter, fields, max)
        val o = ByteArrayOutputStream()
        o.write(Bin.ipBytes(clientIp)); Bin.putBe16(o, clientPort)
        o.write(fields.size and 0xFF); o.write((fields.size shr 8) and 0xFF)
        for (f in fields) { o.write(f.toByteArray(Charsets.ISO_8859_1)); o.write(0); o.write(0) }
        for (h in hosts) {
            val f = h.fields
            var flags = 0x20 // HAS_KEYS
            val fb = ByteArrayOutputStream()
            if (f.containsKey("natneg")) flags = flags or 0x10           // CONNECT_NEGOTIATE
            fb.write(Bin.dsIpBytes(f["publicip"] ?: "0"))
            flags = flags or 0x08                                          // NONSTANDARD_PORT
            val pub = f["publicport"]?.takeIf { it != "0" } ?: f["localport"] ?: "0"
            Bin.putBe16(fb, pub.toInt())
            f["localip0"]?.let { flags = flags or 0x02; fb.write(Bin.ipBytes(it)) }   // PRIVATE_IP
            f["localport"]?.let { flags = flags or 0x04; Bin.putBe16(fb, it.toInt()) } // NONSTANDARD_PRIVATE_PORT
            flags = flags or 0x40; fb.write(byteArrayOf(0, 0, 0, 0))                    // ICMP_IP
            o.write(flags); o.write(fb.toByteArray())
            for (field in fields) { o.write(0xFF); o.write((f[field] ?: "").toByteArray(Charsets.ISO_8859_1)); o.write(0) }
        }
        o.write(0); Bin.putBe32(o, 0xFFFFFFFFL)
        log("SB: ${hosts.size} partida(s) encontrada(s)")
        sendEnc(o.toByteArray())
    }

    private fun forward(data: ByteArray, destIp: String, destPort: Int) {
        val host = reg.byPublic(Bin.dsIpInt(destIp), destPort) ?: run { log("SB: anfitriao $destIp:$destPort nao encontrado"); return }
        // pedido de NATNEG: guarda o anfitriao pelo "cookie" da sessao
        if (data.size == 10 && data.copyOf(6).contentEquals(NatNegServer.MAGIC)) {
            val cookie = Bin.le32(data, 6).toInt().toLong()
            reg.natnegServers.getOrPut(cookie) { mutableListOf() }.add(host)
        }
        log("SB: mensagem repassada para ${host.fields["ingamesn"] ?: destIp}")
        qr.forward(host, data)
    }
}

/** NATNEG (UDP 27901). */
class NatNegServer(
    private val port: Int, private val reg: MatchRegistry,
    private val log: (String) -> Unit, private val publicIpFor: (String) -> String,
) {
    private class Client(var addr: InetSocketAddress, var localIp: String = "", var localPort: Int = 0, var gameId: String = "", var connected: Boolean = false)

    private val sessions = ConcurrentHashMap<Long, ConcurrentHashMap<Int, Client>>()
    private val preinit = ConcurrentHashMap<Long, InetSocketAddress>()
    @Volatile private var running = false
    private var sock: DatagramSocket? = null

    fun start() {
        val s = DatagramSocket(null).apply { reuseAddress = true; bind(InetSocketAddress(this@NatNegServer.port)) }
        sock = s
        running = true
        thread(name = "wfc-natneg", isDaemon = true) {
            val buf = ByteArray(2048)
            while (running) {
                try {
                    val p = DatagramPacket(buf, buf.size)
                    s.receive(p)
                    handle(p.data.copyOf(p.length), InetSocketAddress(p.address, p.port))
                } catch (e: SocketException) { if (!running) return@thread } catch (e: Exception) { log("NATNEG: ${e.message}") }
            }
        }
        log("NATNEG (conexao direta) ouvindo na porta $port")
    }

    fun stop() { running = false; sock?.close() }

    private fun send(d: ByteArray, to: InetSocketAddress) {
        thread(isDaemon = true) { Thread.sleep(50); runCatching { sock?.send(DatagramPacket(d, d.size, to)) } }
    }

    private fun seenIp(a: InetSocketAddress) = publicIpFor(a.address.hostAddress ?: "0.0.0.0")

    private fun handle(d: ByteArray, from: InetSocketAddress) {
        if (d.size < 8 || !d.copyOf(6).contentEquals(MAGIC)) return
        when (d[7].toInt()) {
            0x00 -> init(d, from)
            0x06 -> { // connect ack
                val sid = Bin.le32(d, 8)
                sessions[sid]?.get(d[13].toInt())?.connected = true
                log("NATNEG: sessao $sid conectada (cliente ${d[13]})")
            }
            0x08 -> send(d.copyOf().also { it[7] = 0x09 }, from)
            0x0A -> { // checagem de endereco
                val o = ByteArrayOutputStream()
                o.write(d, 0, 15); o.write(Bin.ipBytes(seenIp(from))); Bin.putBe16(o, from.port)
                val head = o.toByteArray()
                val out = if (d.size > head.size) head + d.copyOfRange(head.size, d.size) else head
                out[7] = 0x0B
                send(out, from)
            }
            0x0C -> send(d.copyOf().also { it[7] = 0x02 }, from)
            0x0D -> send(d.copyOf(minOf(21, d.size)).also { it[7] = 0x0E; if (it.size > 14) it[14] = 0 }, from)
            0x0F -> preInit(d, from)
            else -> {}
        }
    }

    private fun init(d: ByteArray, from: InetSocketAddress) {
        if (d.size < 0x16) return
        val sid = Bin.le32(d, 8)
        send(d.copyOf(14).also { it[7] = 0x01 } + byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0x6D, 0x16, 0xB5.toByte(), 0x7D, 0xEA.toByte()), from)
        val idx = d[13].toInt()
        val me = sessions.getOrPut(sid) { ConcurrentHashMap() }.getOrPut(idx) { Client(from) }
        me.addr = from
        me.localIp = Bin.ipStr(d, 15)
        me.localPort = Bin.be16(d, 19)
        me.gameId = Bin.cstr(d, 0x15)
        log("NATNEG: sessao $sid cliente $idx de ${seenIp(from)}:${from.port}")
        for ((other, c) in sessions[sid] ?: return) {
            if (other == idx || c.connected) continue
            // avisa cada um sobre o endereco do outro
            send(connectPacket(d, c), me.addr)
            send(connectPacket(d, me), c.addr)
            log("NATNEG: sessao $sid - apresentando ${seenIp(me.addr)} <-> ${seenIp(c.addr)}")
        }
    }

    private fun publicPortOf(sid: Long, c: Client): Int {
        val ipInt = Bin.dsIpInt(seenIp(c.addr))
        val host = reg.natnegServers[sid]?.firstOrNull { it.fields["publicip"] == ipInt }
            ?: reg.byLocal(ipInt, c.localIp, c.localPort, c.gameId)
        return host?.fields?.get("publicport")?.toIntOrNull() ?: c.localPort.takeIf { it != 0 } ?: c.addr.port
    }

    private fun connectPacket(req: ByteArray, target: Client): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(req, 0, 12)
        o.write(Bin.ipBytes(seenIp(target.addr)))
        Bin.putBe16(o, publicPortOf(Bin.le32(req, 8), target))
        o.write(0x42); o.write(0)
        return o.toByteArray().also { it[7] = 0x05 }
    }

    private fun preInit(d: ByteArray, from: InetSocketAddress) {
        if (d.size < 18) return
        val session = Bin.le32(d, d.size - 4)
        val out = d.copyOf(d.size - 4) + byteArrayOf(0, 0, 0, 0)
        out[7] = 0x10
        when {
            session == 0L -> out[13] = 2
            preinit.containsKey(session) -> {
                out[13] = 2
                send(out.copyOf(), preinit.remove(session)!!)
                out[12] = if (out[12].toInt() == 0) 1 else 0
            }
            else -> { out[13] = 0; preinit[session] = from }
        }
        send(out, from)
    }

    companion object {
        val MAGIC = byteArrayOf(0xFD.toByte(), 0xFC.toByte(), 0x1E, 0x66, 0x6A, 0xB2.toByte())
    }
}
