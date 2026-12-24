package com.bobsdevattic.ipcamera

/** The most addresses one search will try: all of 192.168.x.x. */
const val MAX_RANGE = 65_536

/** A run of IPv4 addresses held as numbers. */
data class AddressRange(val first: Long, val last: Long) {
    val size: Int get() = (last - first + 1).toInt()

    fun addresses(): Sequence<String> = (first..last).asSequence().map(::formatAddress)

    override fun toString() = "${formatAddress(first)} to ${formatAddress(last)}"
}

fun formatAddress(value: Long): String =
    listOf(24, 16, 8, 0).joinToString(".") { ((value shr it) and 255).toString() }

fun parseAddress(text: String): Long? {
    val parts = text.trim().split('.')
    if (parts.size != 4) return null
    return parts.fold(0L) { total, part ->
        val number = part.toIntOrNull()?.takeIf { it in 0..255 } ?: return null
        total * 256 + number
    }
}

/** 10.x.x.x, 172.16-31.x.x and 192.168.x.x: the blocks reserved for private networks. */
private val PRIVATE = listOf("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16").map { cidr(it)!! }

private fun cidr(text: String): AddressRange? {
    val address = parseAddress(text.substringBefore('/')) ?: return null
    val prefix = text.substringAfter('/').trim().toIntOrNull()?.takeIf { it in 8..32 } ?: return null
    val size = 1L shl (32 - prefix)
    val first = address / size * size
    return AddressRange(first, first + size - 1)
}

private fun wildcard(text: String): AddressRange? {
    val parts = text.split('.')
    val fixed = parts.takeWhile { it != "x" && it != "*" }
    // Wildcards can only stand at the end.
    if (parts.size != 4 || parts.drop(fixed.size).any { it != "x" && it != "*" }) return null
    fun filled(value: String) = parseAddress((fixed + List(4 - fixed.size) { value }).joinToString("."))
    return AddressRange(filled("0") ?: return null, filled("255") ?: return null)
}

private fun span(text: String): AddressRange? {
    val start = text.substringBefore('-').trim()
    var end = text.substringAfter('-').trim()
    // "192.168.1.10-50" means up to 192.168.1.50.
    if ('.' !in end) end = start.substringBeforeLast('.') + "." + end
    val first = parseAddress(start) ?: return null
    val last = parseAddress(end) ?: return null
    return if (first <= last) AddressRange(first, last) else null
}

/**
 * Reads `192.168.x.x`, `192.168.1.10-50`, `192.168.0.0/22` or a single address.
 * Returns null if it is not one of those, is too large, or leaves the private networks.
 */
fun parseRange(text: String): AddressRange? {
    val input = text.trim().lowercase()
    val range = when {
        '/' in input -> cidr(input)
        '-' in input -> span(input)
        'x' in input || '*' in input -> wildcard(input)
        else -> parseAddress(input)?.let { AddressRange(it, it) }
    } ?: return null
    val private = PRIVATE.any { range.first >= it.first && range.last <= it.last }
    return range.takeIf { private && it.size <= MAX_RANGE }
}
