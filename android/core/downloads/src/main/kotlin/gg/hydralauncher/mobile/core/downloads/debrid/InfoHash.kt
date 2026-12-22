package gg.hydralauncher.mobile.core.downloads.debrid

import java.math.BigInteger

/** The hash in a magnet link the way the services write it: 40 hex digits. Null when there's none. */
internal fun infoHash(magnet: String): String? {
    val hash = Hash.find(magnet)?.groupValues?.get(1)?.lowercase() ?: return null
    if (hash.length == 40) return hash
    // the older way to write it: 32 digits of base 32
    return hash.fold(BigInteger.ZERO) { number, digit -> number.shiftLeft(5) + BASE32.indexOf(digit).toBigInteger() }.toString(16).padStart(40, '0')
}

private val Hash = Regex("""xt=urn:btih:([0-9a-f]{40}|[a-z2-7]{32})(?![0-9a-z])""", RegexOption.IGNORE_CASE)
private const val BASE32 = "abcdefghijklmnopqrstuvwxyz234567"
