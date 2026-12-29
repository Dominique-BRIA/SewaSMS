package sewachat.protocole

/** Code à effacement sur GF(2^8), matrice de Cauchy : K fragments quelconques suffisent. */
object ReedSolomon {
    const val INDICES = 255
    private val exp = IntArray(510)
    private val log = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            exp[i] = x
            exp[i + 255] = x
            log[x] = i
            x = x shl 1
            if (x and 0x100 != 0) x = x xor 0x11D
        }
    }

    private fun mul(a: Int, b: Int) = if (a == 0 || b == 0) 0 else exp[log[a] + log[b]]
    private fun inv(a: Int) = exp[255 - log[a]]

    /** cible += c * source */
    private fun ajouter(cible: ByteArray, source: ByteArray, c: Int) {
        if (c == 0) return
        val l = log[c]
        for (i in cible.indices) {
            val s = source[i].toInt() and 0xFF
            if (s != 0) cible[i] = (cible[i].toInt() xor exp[l + log[s]]).toByte()
        }
    }

    /** Fragment d'indice [j] d'un bloc découpé en [k] morceaux de même taille. */
    fun fragment(bloc: ByteArray, k: Int, j: Int): ByteArray {
        require(k in 1..INDICES && j in 0 until INDICES && bloc.size % k == 0)
        val l = bloc.size / k
        if (j < k) return bloc.copyOfRange(j * l, (j + 1) * l)
        val r = ByteArray(l)
        for (i in 0 until k) ajouter(r, bloc.copyOfRange(i * l, (i + 1) * l), inv(j xor i))
        return r
    }

    /** Reconstruit le bloc à partir d'au moins [k] fragments. */
    fun reconstruire(recus: Map<Int, ByteArray>, k: Int): ByteArray? {
        if (recus.size < k) return null
        val l = recus.values.first().size
        if (recus.values.any { it.size != l }) return null
        val bloc = ByteArray(k * l)
        for ((i, d) in recus) if (i < k) d.copyInto(bloc, i * l)
        val absents = (0 until k).filter { it !in recus }
        if (absents.isEmpty()) return bloc
        val parites = recus.keys.filter { it >= k }.sorted().take(absents.size)
        if (parites.size < absents.size) return null
        val n = absents.size
        val m = Array(n) { a -> IntArray(n) { b -> inv(parites[a] xor absents[b]) } }
        val v = Array(n) { a ->
            val s = recus.getValue(parites[a]).copyOf()
            for (i in 0 until k) recus[i]?.let { ajouter(s, it, inv(parites[a] xor i)) }
            s
        }
        for (c in 0 until n) {
            val pivot = (c until n).firstOrNull { m[it][c] != 0 } ?: return null
            m[c] = m[pivot].also { m[pivot] = m[c] }
            v[c] = v[pivot].also { v[pivot] = v[c] }
            val f = inv(m[c][c])
            for (x in c until n) m[c][x] = mul(m[c][x], f)
            v[c] = ByteArray(l).also { ajouter(it, v[c], f) }
            for (y in 0 until n) if (y != c && m[y][c] != 0) {
                val g = m[y][c]
                for (x in c until n) m[y][x] = m[y][x] xor mul(g, m[c][x])
                ajouter(v[y], v[c], g)
            }
        }
        for (a in 0 until n) v[a].copyInto(bloc, absents[a] * l)
        return bloc
    }
}

/** Nombre de SMS de parité qui minimise à la fois l'attente et le coût (tableau 6 du dossier). */
object Parite {
    fun optimale(k: Int, p: Double): Int {
        val c = when {
            p <= 0.02 -> 0
            p <= 0.04 -> 1
            p <= 0.075 -> 2
            else -> 3
        }
        return when {
            k >= 64 -> intArrayOf(1, 3, 4, 8)
            k >= 32 -> intArrayOf(1, 2, 2, 4)
            k >= 16 -> intArrayOf(0, 1, 1, 2)
            k >= 8 -> intArrayOf(0, 0, 1, 1)
            k >= 4 -> intArrayOf(0, 0, 0, 1)
            else -> intArrayOf(0, 0, 0, 0)
        }[c]
    }
}
