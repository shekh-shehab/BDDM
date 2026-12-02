package com.shekh.bddm.data

/** The phone name shown on the PC, e.g. "Google Pixel 8" or "Samsung SM-S911B". */
object PhoneName {
    fun of(manufacturer: String?, model: String?): String {
        val mk = (manufacturer ?: "").trim()
        val md = (model ?: "").trim()
        val name = when {
            md.isEmpty() -> mk
            mk.isEmpty() || md.startsWith(mk, ignoreCase = true) -> md
            else -> "${mk.replaceFirstChar { it.uppercase() }} $md"
        }
        return PairingQr.cleanName(name, "Android phone")
    }
}
