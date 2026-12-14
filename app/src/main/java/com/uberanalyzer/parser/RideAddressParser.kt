package com.uberanalyzer.parser

/** Address text stays verbatim and in screen order, including city and house number. */
object RideAddressParser {
    private val street = Regex("(?i)(?<![\\p{L}])(?:rua|r\\.|avenida|av\\.|alameda|praça|praca|estrada|rodovia|travessa|largo|viela|beco|quadra|via)\\s+")
    private val landmark = Regex("(?i)\\b(?:metrô|metro|estação|estacao|terminal|aeroporto|shopping|hospital|universidade|academia|restaurante|parque|praça|praca)\\b")
    private val numbered = Regex("[\\p{L}].*[, -]\\s*\\d{1,5}\\b")
    private val placeholder = Regex("(?i)^(?:definir|escolher|não identificado|nao identificado|não capturado|nao capturado|não especificado|nao especificado|sem destino|destino informado|origem não|destino não|a definir|endereço de|endereco de)")

    private enum class Role { PICKUP, DESTINATION }
    private data class AddressSlot(val role: Role?, val address: String)
    private val rolePrefix = Regex("""(?i)^(embarque|origem|desembarque|destino)(?:\s*[:–—-]\s*|$)""")

    internal fun hasExplicitRole(line: String): Boolean = rolePrefix.containsMatchIn(line.trim())

    fun isAddress(text: String?): Boolean {
        if (text.isNullOrBlank() || placeholder.containsMatchIn(text.trim())) return false
        if (text.contains("R$", true) || text.contains("/km", true) || text.contains('★')) return false
        if (text.count { it == '(' } != text.count { it == ')' }) return false
        return street.containsMatchIn(text) || landmark.containsMatchIn(text) || numbered.containsMatchIn(text)
    }

    fun extract(lines: List<String>): Pair<String, String> {
        val addresses = mutableListOf<AddressSlot>()
        var pending = ""
        var role: Role? = null
        fun flush() {
            if (pending.isEmpty() && role == null) return
            val address = pending.takeIf { isAddress(it) && !it.endsWith(",") && !it.endsWith("-") }.orEmpty()
            val slot = AddressSlot(role, address)
            if (slot != addresses.lastOrNull()) addresses.add(slot)
            pending = ""
            role = null
        }
        for (raw in lines) {
            var line = raw.trim().replace(Regex("\\s+"), " ")
            if (line.isBlank() || line.contains("R$", true) || line.equals("PIX", true)) continue
            val label = rolePrefix.find(line)
            if (label != null) {
                flush()
                role = when (label.groupValues[1].lowercase(java.util.Locale.ROOT)) {
                    "embarque", "origem" -> Role.PICKUP
                    else -> Role.DESTINATION
                }
                line = line.substring(label.range.last + 1).trim()
                if (line.isBlank()) continue
            }
            val startsAddress = street.containsMatchIn(line) || landmark.containsMatchIn(line) || numbered.containsMatchIn(line)
            val newStreet = street.find(line)?.range?.first == 0 || landmark.find(line)?.range?.first == 0
            if (pending.isNotEmpty() && !newStreet) {
                pending += " $line"
            } else if (startsAddress) {
                if (pending.isNotEmpty()) flush()
                pending = line
            } else continue
            if (isAddress(pending) && !pending.endsWith(",") && !pending.endsWith("-")) flush()
        }
        flush()
        val first = addresses.firstOrNull()
        val last = addresses.lastOrNull()
        val pickup = addresses.firstOrNull { it.role == Role.PICKUP }?.address
            ?: first?.takeIf { addresses.size > 1 && it.role == null }?.address.orEmpty()
        val destination = if (addresses.size == 1 && last?.role != Role.DESTINATION) "" else
            last?.takeIf { it.role != Role.PICKUP }?.address.orEmpty()
        return pickup to destination
    }
}
