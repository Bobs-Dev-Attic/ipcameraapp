package com.bobsdevattic.ipcamera

fun formatAddress(value: Long): String =
    listOf(24, 16, 8, 0).joinToString(".") { ((value shr it) and 255).toString() }

/** The other addresses on the subnet. Larger networks are cut down to the 1022 nearest. */
fun subnetHosts(address: String, prefix: Int): List<String> {
    val own = address.split('.').fold(0L) { total, part -> total * 256 + part.toInt() }
    val bits = 32 - prefix.coerceIn(22, 30)
    val base = own shr bits shl bits
    return (1L until (1L shl bits) - 1)
        .map { base + it }
        .filter { it != own }
        .map(::formatAddress)
}
