package com.vigil.scanner

/** Finds the machine-readable zone (the 2-3 lines of A-Z, 0-9 and "<") in OCR text.
 *  The phone only finds and cleans the text. The Pi checks the check digits and decides. */
object Mrz {
    private val allowed = Regex("^[A-Z0-9<]+$")
    private fun clean(s: String) =
        s.uppercase().replace(" ", "").replace("«", "<").replace("‹", "<").replace("〈", "<")

    fun find(raw: List<String>): String? {
        val l = raw.map(::clean).filter { it.length in 30..44 && allowed.matches(it) }
        for (i in l.indices) {
            // ID card, 3 lines of 30 (this is the Zimbabwe plastic ID layout)
            if (i + 2 < l.size && l[i].length == 30 && l[i + 1].length == 30 && l[i + 2].length == 30
                && l[i][0] in "IAC") return "${l[i]}\n${l[i + 1]}\n${l[i + 2]}"
            // 2-line cards (36) and passports (44)
            if (i + 1 < l.size && l[i].length == l[i + 1].length && l[i].length in setOf(36, 44)
                && l[i][0] in "IACP") return "${l[i]}\n${l[i + 1]}"
        }
        return null
    }
}
