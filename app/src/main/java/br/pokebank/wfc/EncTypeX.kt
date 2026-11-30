package br.pokebank.wfc

/**
 * Criptografia "enctypex" da GameSpy, usada nas respostas do Server Browser.
 * Porte linha a linha da classe EncTypeX do AltWFC (gs_utility.py).
 */
object EncTypeX {
    /** Criptografa [data] com a chave do jogo e o desafio de 8 bytes enviado pelo cliente. */
    fun encrypt(key: ByteArray, validate: ByteArray, data: ByteArray, seed: Int = (System.currentTimeMillis() / 1000).toInt().inv()): ByteArray {
        val tmpLen = 20
        val buf = ByteArray(tmpLen) + data
        var rnd = seed
        for (i in 0 until tmpLen) {
            rnd = rnd * 0x343FD + 0x269EC3
            buf[i] = ((rnd xor u(key[i % key.size]) xor u(validate[i % validate.size])) and 0xFF).toByte()
        }
        val headerLen = 7
        buf[0] = ((headerLen - 2) xor 0xEC).toByte()
        buf[1] = 0
        buf[2] = 0
        buf[headerLen - 1] = ((tmpLen - headerLen) xor 0xEA).toByte()
        val header = buf.copyOf(tmpLen)
        val encxkey = IntArray(261)
        val body = init(encxkey, key, validate, buf) ?: return header
        for (i in body.indices) body[i] = func7e(encxkey, u(body[i])).toByte()
        return header + body
    }

    fun decrypt(key: ByteArray, validate: ByteArray, data: ByteArray): ByteArray? {
        val encxkey = IntArray(261)
        val body = init(encxkey, key, validate, data) ?: return null
        for (i in body.indices) body[i] = func7(encxkey, u(body[i])).toByte()
        return body
    }

    private fun u(b: Byte) = b.toInt() and 0xFF

    private fun init(encxkey: IntArray, key: ByteArray, validate: ByteArray, data: ByteArray): ByteArray? {
        if (data.isEmpty()) return null
        val headerLen = (u(data[0]) xor 0xEC) + 2
        if (data.size < headerLen) return null
        val dataStart = u(data[headerLen - 1]) xor 0xEA
        if (data.size < headerLen + dataStart) return null
        val d = data.copyOfRange(headerLen, data.size)
        val v = IntArray(validate.size) { u(validate[it]) }
        for (i in 0 until dataStart) {
            val idx = (u(key[i % key.size]) * i) and 7
            v[idx] = v[idx] xor v[i and 7] xor u(d[i])
        }
        func4(encxkey, v, 8)
        return d.copyOfRange(dataStart, d.size)
    }

    private fun func4(encxkey: IntArray, id: IntArray, idlen: Int) {
        for (i in 0 until 256) encxkey[i] = i
        val st = intArrayOf(0, 0) // n1, n2
        for (i in 255 downTo 0) {
            val t1 = func5(encxkey, i, id, idlen, st)
            val t2 = encxkey[i]
            encxkey[i] = encxkey[t1]
            encxkey[t1] = t2
        }
        encxkey[256] = encxkey[1]
        encxkey[257] = encxkey[3]
        encxkey[258] = encxkey[5]
        encxkey[259] = encxkey[7]
        encxkey[260] = encxkey[st[0] and 0xFF]
    }

    private fun func5(encxkey: IntArray, cnt: Int, id: IntArray, idlen: Int, st: IntArray): Int {
        if (cnt == 0) return 0
        var mask = 1
        if (cnt > 1) {
            do { mask = (mask shl 1) + 1 } while (mask < cnt)
        }
        var i = 0
        var tmp: Int
        do {
            st[0] = encxkey[st[0] and 0xFF] + id[st[1]]
            st[1]++
            if (st[1] >= idlen) { st[1] = 0; st[0] += idlen }
            tmp = st[0] and mask
            i++
            if (i > 11) tmp %= cnt
        } while (tmp > cnt)
        return tmp
    }

    /** Parte comum de func7/func7e; retorna (c antes do xor final). */
    private fun step(k: IntArray): Pair<Int, Int> {
        var a = k[256]
        var b = k[257]
        var c = k[a]
        k[256] = (a + 1) and 0xFF
        k[257] = (b + c) and 0xFF
        a = k[260]
        b = k[257]
        b = k[b]
        c = k[a]
        k[a] = b
        a = k[259]
        b = k[257]
        a = k[a]
        k[b] = a
        a = k[256]
        b = k[259]
        a = k[a]
        k[b] = a
        a = k[256]
        k[a] = c
        b = k[258]
        a = k[c]
        c = k[259]
        b = (a + b) and 0xFF
        k[258] = b
        a = b
        c = k[c]
        b = k[257]
        b = k[b]
        a = k[a]
        c = (b + c) and 0xFF
        b = k[260]
        b = k[b]
        c = (b + c) and 0xFF
        b = k[c]
        c = k[256]
        c = k[c]
        a = (a + c) and 0xFF
        c = k[b]
        b = k[a]
        return c to b
    }

    private fun func7(k: IntArray, d: Int): Int {
        val (c0, b) = step(k)
        k[260] = d
        val c = c0 xor b xor d
        k[259] = c
        return c
    }

    private fun func7e(k: IntArray, d: Int): Int {
        val (c0, b) = step(k)
        val c = c0 xor b xor d
        k[260] = c
        k[259] = d
        return c
    }
}
