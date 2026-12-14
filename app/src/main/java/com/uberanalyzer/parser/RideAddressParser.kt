package com.uberanalyzer.parser

/** Address text stays verbatim and in screen order, including city and house number. */
object RideAddressParser {
    private val street = Regex("(?i)(?<![\\p{L}])(?:rua|r\\.|avenida|av\\.|alameda|praça|praca|estrada|rodovia|travessa|largo|viela|beco|quadra|via)\\s+")
    private val landmark = Regex("(?i)\\b(?:metrô|metro|estação|estacao|terminal|aeroporto|shopping|hospital|universidade|academia|restaurante|parque|praça|praca)\\b")
    private val numbered = Regex("[\\p{L}].*[, -]\\s*\\d{1,5}\\b")
    private val placeholder = Regex("(?i)^(?:definir|escolher|não identificado|nao identificado|não capturado|nao capturado|não especificado|nao especificado|sem destino|destino informado|origem não|destino não|a definir|endereço de|endereco de)")

    private val areaName = Regex("""(?i)^(?:centro|(?:vila|jardim|jd\.?|bairro|cidade|residencial|distrito|setor)\s+[\p{L}][\p{L}\p{M} .’'-]{1,55})(?:,\s*[\p{L}\p{M} .–-]{2,60})?$""")
    private val distanceAtEnd = Regex("""(?i)(?:^|\s+)~?\d+(?:[,.]\d+)?\s*(?:km|m)\s*$""")

    // Evidence of a locality is not evidence of a street or a specific house.
    fun isArea(text: String): Boolean = areaName.matches(withoutDistance(text))

    private fun withoutDistance(text: String): String = distanceAtEnd.replace(text.trim(), "").trim()

    private val beginsWithStreet = Regex("""(?i)^(?:rua|r\.|avenida|av\.|alameda|praça|praca|estrada|rodovia|travessa|largo|viela|beco|quadra|via)\s+""")
    private val trailingHouse = Regex("""(?i)(?:,\s*|\s+)(?:n[º°o.]\s*)?\d{1,5}[a-z]?$""")

    fun isStreetWithoutNumber(text: String): Boolean {
        val beforeLocation = withoutDistance(text).substringBefore('(').trim()
        val road = beginsWithStreet.find(beforeLocation) ?: return false
        val streetAndNumber = beforeLocation.substring(road.range.last + 1).trim()
        val firstPart = streetAndNumber.substringBefore(',').trim()
        // E.g. "Rua 7 de Setembro" and "Rua 7" are names, not building numbers.
        val numberFollowsComma = streetAndNumber.substringAfter(',', "").trim().let {
            it.matches(Regex("""(?i)^(?:n[º°o.]\s*)?\d{1,5}[a-z]?(?:,.*)?$"""))
        }
        val numberFollowsName = trailingHouse.find(firstPart)?.let {
            firstPart.substring(0, it.range.first).any(Char::isLetter)
        } == true
        return !numberFollowsComma && !numberFollowsName
    }

    fun isApproximate(text: String): Boolean = isArea(text) || isStreetWithoutNumber(text)


    private fun cleanRow(text: String): String = text.trim().trimStart('○', '◦', '◯', '●', '•', '·').trim()

    private fun placeRow(text: String): String? =
        cleanRow(text).takeIf { value -> (isArea(value) || isAddress(value)) &&
            !value.endsWith(",") && !value.endsWith("-") && !distanceAtEnd.containsMatchIn(value) }

    private fun choose(base: Pair<String, String>, other: List<String>): Pair<String, String> {
        if (other.size != 2 || other.none(::isArea)) return base
        if (base.first.isNotBlank() && base.first != other[0] ||
            base.second.isNotBlank() && base.second != other[1]) return base
        return other[0] to other[1]
    }

    internal fun recoverWithTextRows(base: Pair<String, String>, lines: List<String>): Pair<String, String> {
        var count = 0
        val candidates = mutableListOf<String>()
        val result = mutableListOf<String>()
        for (text in lines) {
            val distance = distanceAtEnd.find(text)?.takeUnless { text.contains("R$", true) || text.contains("/km", true) }
            val label = if (distance == null) text else text.substring(0, distance.range.first)
            placeRow(label)?.let(candidates::add)
            if (distance != null) {
                count++
                result.add(candidates.singleOrNull() ?: return base)
                candidates.clear()
            }
        }
        return if (count == 2 && candidates.isEmpty()) choose(base, result) else base
    }

    internal fun recoverWithPositionedRows(base: Pair<String, String>, lines: List<RideCardLayout.Line>): Pair<String, String> {
        val measured = lines.mapNotNull { line ->
            distanceAtEnd.find(line.text)?.takeUnless {
                line.text.contains("R$", true) || line.text.contains("/km", true)
            }?.let { line to line.text.substring(0, it.range.first).trim() }
        }.sortedBy { it.first.top }
        if (measured.size != 2 || measured[0].first.bottom > measured[1].first.top) return base
        val result = measured.map { (distance, inline) ->
            if (inline.isNotBlank()) placeRow(inline) ?: return base else {
                val candidates = lines.filter { line ->
                    line.right <= distance.left &&
                        (minOf(line.bottom, distance.bottom) - maxOf(line.top, distance.top)) * 2 >=
                        minOf(line.bottom - line.top, distance.bottom - distance.top).coerceAtLeast(1)
                }.mapNotNull { placeRow(it.text) }.distinct()
                candidates.singleOrNull() ?: return base
            }
        }
        return choose(base, result)
    }

    private enum class Role { PICKUP, DESTINATION }
    private data class AddressSlot(val role: Role?, val address: String)
    private val rolePrefix = Regex("""(?i)^(embarque|origem|desembarque|destino)(?:\s*[:–—-]\s*|$)""")

    internal fun hasExplicitRole(line: String): Boolean = rolePrefix.containsMatchIn(line.trim())

    fun isAddress(text: String?): Boolean {
        if (text.isNullOrBlank() || placeholder.containsMatchIn(text.trim())) return false
        if (text.contains("R$", true) || text.contains("/km", true) || text.contains('★')) return false
        if (distanceAtEnd.containsMatchIn(text.trim())) return false
        if (text.count { it == '(' } != text.count { it == ')' }) return false
        return street.containsMatchIn(text) || landmark.containsMatchIn(text) || numbered.containsMatchIn(text)
    }

    fun extract(lines: List<String>): Pair<String, String> {
        val addresses = mutableListOf<AddressSlot>()
        var pending = ""
        var role: Role? = null
        fun flush() {
            if (pending.isEmpty() && role == null) return
            val address = pending.takeIf { (isAddress(it) || (role != null && isArea(it))) && !it.endsWith(",") && !it.endsWith("-") }.orEmpty()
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
            line = withoutDistance(line)
            if (line.isBlank()) continue
            val startsAddress = (role != null && isArea(line)) || street.containsMatchIn(line) || landmark.containsMatchIn(line) || numbered.containsMatchIn(line)
            val newStreet = street.find(line)?.range?.first == 0 || landmark.find(line)?.range?.first == 0
            if (pending.isNotEmpty() && !newStreet) {
                pending += " $line"
            } else if (startsAddress) {
                if (pending.isNotEmpty()) flush()
                pending = line
            } else continue
            if ((isAddress(pending) || (role != null && isArea(pending))) && !pending.endsWith(",") && !pending.endsWith("-")) flush()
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
