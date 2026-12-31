package sewachat.codec

import kotlin.math.PI
import kotlin.math.sin

/** Une voix de synthèse : un son grave et ses harmoniques, découpé en syllabes. */
fun voixDEssai(secondes: Int) = ShortArray(secondes * 16_000) { i ->
    val t = i / 16_000.0
    val syllabe = maxOf(0.0, sin(2 * PI * 1.7 * t)) * (0.55 + 0.45 * sin(2 * PI * 0.23 * t))
    var s = 0.0
    for (h in 1..20) s += sin(2 * PI * h * 130 * t) / h
    (6000 * syllabe * s).toInt().toShort()
}
