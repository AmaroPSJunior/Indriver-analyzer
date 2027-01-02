package com.uberanalyzer.parser

import com.uberanalyzer.model.InDriverRide
import com.uberanalyzer.model.RideCategory
import com.uberanalyzer.model.RideData
import com.uberanalyzer.service.RideSelection
import com.uberanalyzer.service.CapturePreviewPolicy
import java.util.Locale

object RideParser {
    private val priceRegex = Regex(
        "R\\$\\s*((?:[0-9]{1,3}(?:\\.[0-9]{3})+,[0-9]{2}|[0-9]+,[0-9]{1,2}|[0-9]+\\.[0-9]{1,2}|[0-9]+))(?![0-9.,])",
        RegexOption.IGNORE_CASE
    )
    private val perKmPriceRegex = Regex("R\\$\\s*([0-9]+(?:[,.][0-9]+)?)\\s*/\\s*km", RegexOption.IGNORE_CASE)
    private val perKmSuffixRegex = Regex("^\\s*/\\s*km\\b", RegexOption.IGNORE_CASE)
    private val distanceRegex = Regex("~?\\s*([0-9]+[,.][0-9]+|[0-9]+)\\s*(km|m)\\b", RegexOption.IGNORE_CASE)
    private val timeRegex = Regex("([0-9]+)\\s*(min|minutos)", RegexOption.IGNORE_CASE)
    private val ratingRegex = Regex("([3-5][.,][0-9]{1,2})")

    // Forbidden UI buttons, badges, status labels, or system text
    private val NOISE_KEYWORDS = setOf(
        "reclamar", "preço justo", "preco justo", "agora", "mesmo", "agora mesmo", "bônus", "bonus", "+1 bônus", "+2 bônus", "+3 bônus",
        "escolher no mapa", "definir no mapa", "ar-condicionado", "ar condicionado", "bagagem", "pet",
        "viagem", "corrida", "oferecer", "aceitar", "recusar", "sugerir", "negociar", "sugerir seu preço",
        "dinheiro", "pix", "cartão", "cartao", "troco", "desconto", "oferta", "promocao", "promoção",
        "opções", "opcoes", "detalhes", "cancelar", "voltar", "fechar", "indriver", "indrive", "uber", "99",
        "solicitação", "solicitacao", "embarque", "desembarque", "origem", "destino", "passageiro",
        "motorista", "avaliação", "avaliar", "classificação", "pontuação", "topo", "fila", "leitor ativo",
        "ver detalhes", "toque para ver", "chamar", "suporte", "ajuda", "preço", "preco", "justo",
        "solicitações", "solicitacoes", "aguardando", "lado a lado", "analisador", "analyzer",
        "todos os aplicativos", "todos os", "aplicativos", "recentes", "atalho de acessibilidade", "atalho",
        "acessibilidade", "hierarquia de nós", "hierarquia de nos", "hierarquia", "elementos detectados",
        "copiar hierarquia", "flutuar na tela", "atualizar fila", "ocultar", "ocultar viagem", "auto-ocultar",
        "configurações", "configuracoes", "viewgroup", "cardview", "item de lista", "textview", "button",
        "ação de resposta", "acao de resposta", "lado a lado com indrive", "score da corrida", "valor da corrida",
        "distância total", "distancia total", "pedidos de viagem", "demanda", "desempenho", "offline", "conquista",
        "waze", "notificação", "notificacao", "notificações", "notificacoes", "painéis edge", "paineis edge",
        "edge", "painéis", "paineis", "início", "inicio", "são paulo", "sao paulo", "vitoria", "vitória",
        "spotify", "wi-fi", "wifi", "sinal wi-fi", "sinal wifi", "sinal", "bluetooth", "bateria", "relógio", "relogio",
        "mídia", "midia", "player", "tocador", "volume", "cheio", "sinal wi-fi cheio", "modo avião", "modo aviao",
        "sáb.", "sab.", "dom.", "seg.", "ter.", "qua.", "qui.", "sex.", "sábado", "sabado", "domingo",
        "de ago", "de set", "de out", "de nov", "de dez", "de jan", "de fev", "de mar", "de abr", "de mai", "de jun", "de jul"
    )

    // Indicators for street names, avenues, logradouros, neighborhoods, or landmarks
    private val STREET_KEYWORDS = listOf(
        "rua", "r.", "avenida", "av.", "av", "alameda", "al.", "praça", "praca", "pç.",
        "estrada", "est.", "rodovia", "rod.", "servidão", "servidao", "serv.",
        "viaduto", "vd.", "travessa", "tv.", "largo", "lg.", "ponte", "passagem", "beco",
        "quadra", "qd", "trecho", "acesso", "marginal", "bairro", "jardim", "jd.", "vila", "vl.",
        "parque", "pq.", "condomínio", "condominio", "residencial", "res.", "loteamento",
        "centro", "estação", "estacao", "terminal", "aeroporto", "shopping", "hospital", "universidade", "ponto", "praia",
        "são", "santo", "santa", "norte", "sul", "leste", "oeste"
    )

    // Logradouro prefixes that explicitly mark the beginning or presence of a street name
    private val LOGRADOURO_PREFIXES = listOf(
        "rua", "r.", "r ", "avenida", "av.", "av ", "alameda", "al.", "al ", "praça", "praca", "pça", "pça.", "pç.",
        "estrada", "est.", "rodovia", "rod.", "servidão", "servidao", "serv.", "viaduto", "vd.", "largo", "lg.",
        "ponte", "passagem", "beco", "viela", "quadra", "qd", "qd.", "trecho", "acesso", "marginal",
        "vila", "vl.", "jardim", "jd.", "parque", "pq.", "condomínio", "condominio", "residencial", "res.",
        "bairro", "chácara", "chacara", "sítio", "sitio", "loteamento"
    )

    internal data class DirectFareLabel(val price: Double?, val rate: Double?)

    /** Reject text aggregated from a card/container; only a fare, a badge or
     * both together may identify compact original swipe geometry. */
    internal fun directFareLabel(text: String): DirectFareLabel? {
        val badges = perKmPriceRegex.findAll(text).toList()
        if (badges.size > 1) return null
        val remainder = perKmPriceRegex.replace(text, "").trim()
        if (remainder.isNotEmpty() && !priceRegex.matches(remainder)) return null
        val price = extractRidePrices(remainder).singleOrNull()
        val rate = badges.singleOrNull()?.groupValues?.get(1)?.replace(",", ".")?.toDoubleOrNull()
            ?.takeIf { it.isFinite() && it > 0.0 }
        if (price == null && rate == null) return null
        return DirectFareLabel(price, rate)
    }

    fun hasVisibleRateBadge(lines: List<com.uberanalyzer.ocr.MlKitScreenOcrEngine.OcrLine>): Boolean =
        lines.any { perKmPriceRegex.containsMatchIn(it.text) }

    /** Cheap hint: if no visible R$/km badge could fail, do not launch a second parser pass.
     * This is not gesture evidence; spatial verification and uniqueness still decide. */
    fun hasPotentialRejectedBadge(lines: List<com.uberanalyzer.ocr.MlKitScreenOcrEngine.OcrLine>, floor: Double): Boolean =
        lines.any { line -> perKmPriceRegex.findAll(line.text).any { match ->
            val rate = match.groupValues[1].replace(",", ".").toDoubleOrNull()
            rate != null && com.uberanalyzer.service.AutoHidePolicy.isBelowThreshold(rate, floor)
        } }

    /**
     * Parse multiple rides visible on the inDriver list screen using spatial bounding boxes
     * extracted from Google ML Kit OCR and regional color bounds.
     */
    fun parseInDriverSpatialLines(
        lines: List<com.uberanalyzer.ocr.MlKitScreenOcrEngine.OcrLine>,
        fullBitmap: android.graphics.Bitmap? = null,
        includeAddresslessCards: Boolean = false,
        includePassengerPhotos: Boolean = true,
        photoRateFloor: Double? = null,
        onCoreReady: ((List<InDriverRide>) -> Unit)? = null
    ): List<InDriverRide> = parseSpatial(lines.map { line ->
        SpatialLine(line.text, line.boundingBox?.let { SpatialRect(it.left,it.top,it.right,it.bottom) })
    }, fullBitmap, includeAddresslessCards, includePassengerPhotos, photoRateFloor, onCoreReady)

    /** Same spatial parser used by Android, with platform-independent geometry
     * so the positioned-node recognition path can be replayed on the JVM. */
    internal fun parsePositionedNodeLines(lines: List<RideCardLayout.Line>): List<InDriverRide> =
        parseSpatial(lines.map { SpatialLine(it.text,SpatialRect(it.left,it.top,it.right,it.bottom)) },
            null, true, false, null, null)

    private data class SpatialRect(val left:Int,val top:Int,val right:Int,val bottom:Int) {
        fun width()=right-left
        fun height()=bottom-top
        fun centerX()=(left+right) shr 1
        fun centerY()=(top+bottom) shr 1
    }
    private data class SpatialLine(val text:String,val boundingBox:SpatialRect?)

    private fun parseSpatial(lines:List<SpatialLine>, fullBitmap:android.graphics.Bitmap?,
        includeAddresslessCards:Boolean,includePassengerPhotos:Boolean,photoRateFloor:Double?,
        onCoreReady:((List<InDriverRide>)->Unit)?): List<InDriverRide> {
        if (lines.isEmpty()) return emptyList()

        val screenWidth = fullBitmap?.width ?: 1080

        // The caller scopes OCR to the ride-app window. Keep the left avatar/name column.
        val validLines = lines.filter { line ->
            val text = line.text.trim()
            val lower = text.lowercase(Locale.getDefault())
            val box = line.boundingBox

            // Filter out right-side overlay windows or system debug titles
            val isRightSideOverlay = box != null && box.left > (screenWidth * 0.52) &&
                    (lower.contains("hierarquia") || lower.contains("elementos") || 
                     lower.contains("copiar") || lower.contains("flutuar") || 
                     lower.contains("recentes") || lower.contains("atalho") || 
                     lower.contains("aplicativos") || lower.contains("viewgroup") ||
                     lower.contains("cardview") || lower.contains("item de lista"))

            val isNoise = !RideAddressParser.hasExplicitRole(text) && !RideCardLayout.isCardEnd(text) &&
                lower in NOISE_KEYWORDS

            text.isNotBlank() && !isRightSideOverlay && !isNoise
        }

        if (validLines.isEmpty()) return emptyList()

        val positioned = validLines.filter { it.boundingBox != null }
        val geometry = positioned.map { line ->
            val box = line.boundingBox!!
            RideCardLayout.Line(line.text, box.left, box.top, box.right, box.bottom)
        }
        val cardClusters = RideCardLayout.group(geometry).map { indices -> indices.map { positioned[it] } }
        val rides = mutableListOf<InDriverRide>()
        val photoLoaders = mutableMapOf<Int, () -> String>()
        var index = 1

        for ((originalRow, cluster) in cardClusters.withIndex()) {
            val clusterTexts = cluster.map { it.text.trim() }.filter { it.isNotBlank() }
            val fullBlockText = clusterTexts.joinToString(" | ")

            // Calculate card boundary box for regional cropping
            val lefts = cluster.mapNotNull { it.boundingBox?.left }
            val tops = cluster.mapNotNull { it.boundingBox?.top }
            val rights = cluster.mapNotNull { it.boundingBox?.right }
            val bottoms = cluster.mapNotNull { it.boundingBox?.bottom }

            val cardLeft = if (lefts.isNotEmpty()) lefts.minOrNull()!! else 0
            val cardTop = if (tops.isNotEmpty()) tops.minOrNull()!! else 0
            val cardRight = if (rights.isNotEmpty()) rights.maxOrNull()!! else screenWidth
            val cardBottom = if (bottoms.isNotEmpty()) bottoms.maxOrNull()!! else (cardTop + 200)

            val cardBox = SpatialRect(cardLeft, cardTop, cardRight, cardBottom)

            // BLUE REGION: Main price (R$ XX)
            val farePrices = extractRidePrices(fullBlockText)
            val price = farePrices.firstOrNull() ?: continue

            // GREEN REGION: Rate per Km badge (R$ X,X/km)
            val perKmMatches = perKmPriceRegex.findAll(fullBlockText).toList()
            val explicitPerKm = perKmMatches.firstOrNull()?.groupValues?.get(1)?.replace(",", ".")?.toDoubleOrNull()
            val uniqueExplicitPerKm = explicitPerKm?.takeIf { perKmMatches.size == 1 && it.isFinite() && it > 0.0 }

            // PURPLE REGION: Payment Method
            val paymentMethod = when {
                fullBlockText.contains("maquininha", ignoreCase = true) -> "Maquininha de cartão"
                fullBlockText.contains("cartão", ignoreCase = true) || fullBlockText.contains("cartao", ignoreCase = true) -> "Cartão de crédito/débito"
                fullBlockText.contains("pix", ignoreCase = true) -> "Pix"
                fullBlockText.contains("dinheiro", ignoreCase = true) -> "Dinheiro"
                else -> ""
            }

            // PINK REGION: Distances (displacement to passenger pickup vs trip)
            val distanceMatches = distanceRegex.findAll(fullBlockText).toList()
            val parsedDistances = distanceMatches.mapNotNull { m ->
                val valStr = m.groupValues[1].replace(",", ".")
                val num = valStr.toDoubleOrNull() ?: return@mapNotNull null
                val unit = m.groupValues[2].lowercase(Locale.getDefault())
                if (unit == "m") num / 1000.0 else num
            }

            val pickupKm = if (parsedDistances.isNotEmpty()) parsedDistances[0] else 0.0
            val tripKm = if (parsedDistances.size >= 2) parsedDistances[1] else (if (parsedDistances.size == 1) parsedDistances[0] else 0.0)
            val totalKm = if (parsedDistances.size >= 2) pickupKm + tripKm else (if (parsedDistances.isNotEmpty()) parsedDistances[0] else 0.0)

            // Only a geometrically proved right-hand offer-age footer is
            // excluded from ETA; an ordinary duration in the card still counts.
            val ageFooter = RideCardLayout.offerAgeFooter(cluster.mapNotNull { line->line.boundingBox?.let {
                RideCardLayout.Line(line.text,it.left,it.top,it.right,it.bottom)
            } })
            val durationText = if(ageFooter==null) fullBlockText else cluster.filterNot { line->
                line.text==ageFooter.text && line.boundingBox==SpatialRect(ageFooter.left,ageFooter.top,ageFooter.right,ageFooter.bottom)
            }.joinToString(" | "){it.text}
            val mins = timeRegex.findAll(durationText).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()
            val timeMin = if (mins.isNotEmpty()) mins[0] else (totalKm * 2.5).toInt().coerceAtLeast(3)

            // Rating
            val ratingMatch = ratingRegex.find(fullBlockText)
            val rating = ratingMatch?.groupValues?.get(1)?.replace(",", ".") ?: "4.9"

            // YELLOW REGION: Passenger Name (canto superior esquerdo do card)
            val recognizedPassenger = extractPassengerNameFromCluster(cluster)
            val passengerName = recognizedPassenger ?: "Passageiro inDrive"

            // ORANGE REGION: Addresses (Origem e Destino)
            val priceLine = cluster.firstOrNull { extractRidePrices(it.text).isNotEmpty() }
            val priceBox = priceLine?.boundingBox
            val addressLines = cluster.filter { line ->
                val box = line.boundingBox
                priceBox == null || box == null || box.left >= priceBox.left - priceBox.height() / 2
            }.map { it.text.trim() }.filter { line ->
                val lower = line.lowercase(Locale.getDefault())
                line != passengerName &&
                !lower.contains("r$") &&
                !lower.contains("/km") &&
                (lower !in NOISE_KEYWORDS || RideAddressParser.hasExplicitRole(line))
            }

            val baseAddresses = RideAddressParser.extract(addressLines)
            val (pickupAddr, dropoffAddr) = RideAddressParser.recoverWithPositionedRows(
                baseAddresses,
                cluster.mapNotNull { line -> line.boundingBox?.let { bounds ->
                    RideCardLayout.Line(line.text, bounds.left, bounds.top, bounds.right, bounds.bottom)
                } }
            )
            val hasRecognizedAddress = RideAddressParser.isArea(pickupAddr) || RideAddressParser.isArea(dropoffAddr) ||
                isRealAddress(pickupAddr) || isRealAddress(dropoffAddr)
            val hasTripDistance = parsedDistances.any { it > 0.0 }
            val hasRideAction = Regex("(?i)\\b(oferecer|aceitar|recusar|sugerir)\\b").containsMatchIn(fullBlockText)
            val hasPassengerCardEvidence = recognizedPassenger != null && (ratingMatch != null || hasRideAction)
            val isTemporaryUiBlock = Regex(
                "(?i)\\b(carregando|buscando\\s+(?:corridas|viagens|solicitações)|aguarde|sem\\s+(?:corridas|solicitações)|nenhuma\\s+(?:corrida|viagem|solicitação))\\b"
            ).containsMatchIn(fullBlockText)
            val looksLikeRide = hasRecognizedAddress && (hasTripDistance || recognizedPassenger != null || ratingMatch != null || hasRideAction) ||
                !hasRecognizedAddress && hasTripDistance && hasPassengerCardEvidence

            // A fare alone can come from transient inDrive UI. Only treat a block as a
            // queue item when it also has route or passenger/card evidence.
            if (isTemporaryUiBlock || !looksLikeRide) continue
            if (!includeAddresslessCards && pickupAddr.isBlank() && dropoffAddr.isBlank()) continue

            val corroboratingRate = (price / totalKm).takeIf {
                parsedDistances.size == 2 && parsedDistances.all { km -> km.isFinite() && km > 0.0 } &&
                    it.isFinite() && it > 0.0
            }
            val perKm = explicitPerKm ?: (if (totalKm > 0) price / totalKm else 0.0)
            val perHour = if (timeMin > 0) price / (timeMin / 60.0) else 0.0
            val score = calculateScore(price, totalKm, timeMin)

            // Only an explicit original badge can authorize the R$/km filter;
            // estimated rates remain available to the display and other filters.
            val knownFareRate = uniqueExplicitPerKm
            // Only skip enrichment for proven rejected fares; uncertain rates remain visible.
            val wantsPhoto = includePassengerPhotos && !(originalRow in 0..2 && photoRateFloor != null &&
                knownFareRate != null && com.uberanalyzer.service.AutoHidePolicy.isBelowThreshold(knownFareRate, photoRateFloor))
            // Defer JPEG/base64 work until all text/identity evidence is available
            // and the caller has offered the lightweight map projection.
            if (wantsPhoto) photoLoaders[originalRow] = {
                val nameLine = cluster.firstOrNull { extractPassengerNameClean(listOf(it.text)) != null }
                val nameBox = nameLine?.boundingBox
                val croppedAvatarBase64 = if (nameBox != null && nameBox.right < cardLeft + cardBox.width() * 0.25) {
                    val size = (nameBox.height() * 4).coerceAtMost((cardBox.width() * 0.12).toInt())
                    val left = nameBox.centerX() - size / 2
                    val top = nameBox.top - size
                    if (size > 10 && top >= cardTop && left >= 0)
                        cropAvatarBase64(fullBitmap, android.graphics.Rect(left, top, left + size, top + size))
                    else ""
                } else ""
                croppedAvatarBase64.ifBlank { extractPassengerPhotoUrl(clusterTexts) }
            }

            rides.add(
                InDriverRide(
                    id = "IND-${System.currentTimeMillis() % 100000}-$index",
                    passenger = passengerName,
                    passengerPhoto = "",
                    rating = rating,
                    price = price,
                    pickupAddress = pickupAddr,
                    dropoffAddress = dropoffAddr,
                    distancePickupKm = pickupKm,
                    distanceTripKm = tripKm,
                    totalDistanceKm = totalKm,
                    estimatedTimeMin = timeMin,
                    earningsPerKm = perKm,
                    earningsPerHour = perHour,
                    score = score,
                    paymentMethod = paymentMethod,
                    screenRowY = priceBox?.centerY(),
                    screenListIndex = rides.size,
                    screenPriceLeft = priceBox?.left,
                    screenPriceTop = priceBox?.top,
                    screenPriceRight = priceBox?.right,
                    screenPriceBottom = priceBox?.bottom,
                    rawText = fullBlockText,
                    regionOriginalRowIndex = originalRow,
                    explicitRatePerKm = uniqueExplicitPerKm,
                    corroboratingRatePerKm = corroboratingRate,
                    farePositionVerified = farePrices.size == 1 && priceBox != null,
                    fareDismissRateKnown = knownFareRate != null,
                    selectionPriceLabelVerified = priceLine?.let { directFareLabel(it.text)?.price == price } == true,
                    screenCardTop = cardTop,
                    screenCardBottom = cardBottom
                )
            )
            index++
        }

        // Region dismissal retains evidence before display deduplication/reindexing.
        fun regionIdentity(ride: InDriverRide) = Triple(
            RideSelection.normalize(ride.pickupAddress),
            RideSelection.normalize(ride.dropoffAddress),
            kotlin.math.round(ride.price * 100).toLong()
        )
        val identityCounts = rides.groupingBy(::regionIdentity).eachCount()
        val uniqueRides = rides.distinctBy(::rideFingerprint)
        val complete = rides.size == cardClusters.size && uniqueRides.size == rides.size && rides.size <= 10

        val core = uniqueRides.take(10).mapIndexed { i, ride ->
            val num = i + 1
            ride.copy(id = "IND-${System.currentTimeMillis() % 100000}-$num", screenListIndex = i,
                regionIdentityUnique = identityCounts[regionIdentity(ride)] == 1,
                regionCaptureComplete = complete)
        }
        return CapturePreviewPolicy.publishBeforeEnrichment(core, onCoreReady) { ride ->
            val photo = ride.regionOriginalRowIndex?.let(photoLoaders::get)?.let { runCatching(it).getOrDefault("") }.orEmpty()
            if (photo.isEmpty()) ride else ride.copy(passengerPhoto = photo)
        }
    }

    /**
     * Parse multiple rides visible on the inDriver waiting list screen
     */
    fun parseInDriverList(screenText: String): List<InDriverRide> {
        val rides = mutableListOf<InDriverRide>()
        val blocks = splitInDriverBlocks(screenText)

        var index = 1
        for (block in blocks) {
            val trimmed = block.trim()
            if (trimmed.length < 8) continue

            // Main ride price (ignoring rate badge R$ X/km)
            val price = extractRidePrices(trimmed).firstOrNull() ?: continue

            // Distances (pickup vs trip)
            val distanceMatches = distanceRegex.findAll(trimmed).toList()
            val parsedDistances = distanceMatches.mapNotNull { m ->
                val valStr = m.groupValues[1].replace(",", ".")
                val num = valStr.toDoubleOrNull() ?: return@mapNotNull null
                val unit = m.groupValues[2].lowercase(Locale.getDefault())
                if (unit == "m") num / 1000.0 else num
            }

            val pickupKm = if (parsedDistances.isNotEmpty()) parsedDistances[0] else 0.0
            val tripKm = if (parsedDistances.size >= 2) parsedDistances[1] else (if (parsedDistances.size == 1) parsedDistances[0] else 0.0)
            val totalKm = if (parsedDistances.size >= 2) pickupKm + tripKm else (if (parsedDistances.isNotEmpty()) parsedDistances[0] else 0.0)

            // Duration
            val mins = timeRegex.findAll(trimmed).mapNotNull {
                it.groupValues[1].toIntOrNull()
            }.toList()
            val timeMin = if (mins.isNotEmpty()) mins[0] else (totalKm * 2.5).toInt().coerceAtLeast(3)

            // Rating
            val ratingMatch = ratingRegex.find(trimmed)
            val rating = ratingMatch?.groupValues?.get(1)?.replace(",", ".") ?: "4.9"

            // Extract text lines, filtering out R$ prices and noise
            val rawLines = trimmed.split("|", "\n", "•").map { it.trim() }
                .filter { line ->
                    line.isNotBlank() && 
                    !distanceRegex.matches(line) &&
                    !timeRegex.matches(line)
                }

            // 1. Extract Passenger Name
            val passengerName = extractPassengerNameClean(rawLines) ?: "Passageiro inDrive"

            // 2. Extract Passenger Photo URL if present
            val passengerPhoto = extractPassengerPhotoUrl(rawLines)

            // 3. Filter remaining lines for address extraction
            val addressLines = rawLines.filter { line ->
                val lower = line.lowercase(Locale.getDefault())
                line != passengerName &&
                (lower !in NOISE_KEYWORDS || RideAddressParser.hasExplicitRole(line))
            }

            // 4. Extract Origin and Destination addresses
            val (pickupAddr, dropoffAddr) = RideAddressParser.recoverWithTextRows(
                RideAddressParser.extract(addressLines),
                trimmed.split("|", "\n", "•").map(String::trim)
            )
            if (pickupAddr.isBlank() && dropoffAddr.isBlank()) continue

            val perKm = if (totalKm > 0) price / totalKm else 0.0
            val perHour = if (timeMin > 0) price / (timeMin / 60.0) else 0.0
            val score = calculateScore(price, totalKm, timeMin)

            rides.add(
                InDriverRide(
                    id = "IND-${System.currentTimeMillis() % 100000}-$index",
                    passenger = passengerName,
                    passengerPhoto = passengerPhoto,
                    rating = rating,
                    price = price,
                    pickupAddress = pickupAddr,
                    dropoffAddress = dropoffAddr,
                    distancePickupKm = pickupKm,
                    distanceTripKm = tripKm,
                    totalDistanceKm = totalKm,
                    estimatedTimeMin = timeMin,
                    earningsPerKm = perKm,
                    earningsPerHour = perHour,
                    score = score,
                    rawText = trimmed
                )
            )
            index++
        }

        return rides.distinctBy(::rideFingerprint).take(10).mapIndexed { i, ride ->
            ride.copy(id = "IND-${System.currentTimeMillis() % 100000}-${i + 1}")
        }
    }

    private fun splitInDriverBlocks(text: String): List<String> {
        val blocks = mutableListOf<String>()
        val current = mutableListOf<String>()
        var hasFare = false
        fun flush() {
            if (hasFare) blocks.add(current.joinToString(" | "))
            current.clear()
            hasFare = false
        }
        for (raw in text.split('|', '\n', '•')) {
            val line = raw.trim()
            if (line.isBlank()) continue
            // Ignore text from an unreadable next card after a known end marker.
            if (RideCardLayout.isCardEnd(line) && hasFare && current.any(::isValidAddressLine)) {
                flush()
                continue
            }
            val fare = extractRidePrices(line).isNotEmpty()
            val rate = perKmPriceRegex.containsMatchIn(line)
            val belongsToPreviousFare = !fare && rate && current.lastOrNull()?.let { previous ->
                extractRidePrices(previous).size == 1 && !perKmPriceRegex.containsMatchIn(previous)
            } == true
            if (hasFare && (fare || rate && !belongsToPreviousFare)) flush()
            current.add(line)
            if (fare) hasFare = true
        }
        flush()
        return blocks
    }

    private fun rideFingerprint(ride: InDriverRide): List<Any?> = listOf(
        ride.price,
        ride.pickupAddress.trim().lowercase(Locale.ROOT),
        ride.dropoffAddress.trim().lowercase(Locale.ROOT),
        ride.passenger.trim().lowercase(Locale.ROOT),
        ride.distancePickupKm,
        ride.distanceTripKm,
        ride.screenRowY
    )

    private fun extractPassengerNameFromCluster(cluster: List<SpatialLine>): String? {
        val sorted = cluster.sortedWith(compareBy<SpatialLine> { it.boundingBox?.top ?: 0 }.thenBy { it.boundingBox?.left ?: 0 })
        for (line in sorted) {
            val text = line.text.trim()
            val cleaned = cleanNameCandidate(text) ?: continue
            val lower = cleaned.lowercase(Locale.getDefault())

            // Block explicit system labels, overlay titles, media apps, and debug strings
            if (lower.contains("todos os") || lower.contains("aplicativos") || 
                lower.contains("recentes") || lower.contains("atalho") || 
                lower.contains("acessibilidade") || lower.contains("hierarquia") ||
                lower.contains("elemento") || lower.contains("viewgroup") || lower.contains("cardview") ||
                lower.contains("spotify") || lower.contains("waze") || lower.contains("system") ||
                lower.contains("wi-fi") || lower.contains("wifi") || lower.contains("bateria") ||
                lower.contains("sinal") || lower.contains("notifica") || lower.contains("mídia") ||
                lower.contains("midia") || lower.contains("player") || lower.contains("music")) continue

            if (NOISE_KEYWORDS.any { noise -> lower == noise || lower.contains(noise) }) continue
            if (cleaned.any { it.isDigit() }) continue
            if (STREET_KEYWORDS.any { street -> lower.contains(street) }) continue
            if (cleaned.contains("★") || cleaned.contains("R$") || cleaned.contains("+") || 
                cleaned.contains("@") || cleaned.contains("/") || cleaned.contains("#") || 
                cleaned.contains("%") || cleaned.contains("=")) continue

            val words = cleaned.split("\\s+".toRegex()).filter { it.isNotBlank() }
            if (words.size in 1..4 && cleaned.length in 2..30) {
                val isAlpha = words.all { w -> w.all { c -> c.isLetter() || c == '-' || c == '\'' } }
                if (isAlpha) {
                    return cleaned
                }
            }
        }
        return null
    }

    private fun cropAvatarBase64(fullBitmap: android.graphics.Bitmap?, cardBox: android.graphics.Rect): String {
        if (fullBitmap == null || fullBitmap.isRecycled) return ""
        try {
            val left = cardBox.left.coerceIn(0, fullBitmap.width - 1)
            val top = cardBox.top.coerceIn(0, fullBitmap.height - 1)
            
            val size = minOf(cardBox.width(), cardBox.height(), fullBitmap.width - left, fullBitmap.height - top)
            if (size <= 10) return ""

            val avatarBitmap = android.graphics.Bitmap.createBitmap(fullBitmap, left, top, size, size)
            val outputStream = java.io.ByteArrayOutputStream()
            avatarBitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, outputStream)
            val bytes = outputStream.toByteArray()
            try { avatarBitmap.recycle() } catch (_: Exception) {}
            return "data:image/jpeg;base64," + android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
        } catch (e: Exception) {
            return ""
        }
    }

    /**
     * Clean Passenger Name extraction.
     */
    private fun extractPassengerNameClean(lines: List<String>): String? {
        for (line in lines) {
            val cleaned = cleanNameCandidate(line) ?: continue
            val lower = cleaned.lowercase(Locale.getDefault())

            // Must NOT match noise keywords
            if (NOISE_KEYWORDS.any { noise -> lower == noise || lower.contains(noise) }) continue

            // Must NOT contain digits
            if (cleaned.any { it.isDigit() }) continue

            // Must NOT contain street or location indicators
            if (STREET_KEYWORDS.any { street -> lower.contains(street) }) continue

            // Must NOT contain prohibited symbols
            if (cleaned.contains("★") || cleaned.contains("R$") || cleaned.contains("+") || 
                cleaned.contains("@") || cleaned.contains("/") || cleaned.contains("#") || 
                cleaned.contains("%") || cleaned.contains("=")) continue

            val words = cleaned.split("\\s+".toRegex()).filter { it.isNotBlank() }
            if (words.size in 1..4 && cleaned.length in 2..30) {
                val isAlpha = words.all { w -> w.all { c -> c.isLetter() || c == '-' || c == '\'' } }
                if (isAlpha) {
                    return cleaned
                }
            }
        }
        return null
    }

    private fun cleanNameCandidate(raw: String): String? {
        var text = raw.trim()
        if (text.isBlank()) return null

        // Remove rating numbers like ★ 4.96 or 4.96 ★
        text = text.replace(Regex("★\\s*[0-9]+[.,][0-9]+|[0-9]+[.,][0-9]+\\s*★?"), "")
        // Remove counts in parentheses like (186)
        text = text.replace(Regex("\\([0-9]+\\)"), "")
        // Remove time tag like 55 seg. or 1 min.
        text = text.replace(Regex("[0-9]+\\s*(?:seg|min|minutos)\\.?"), "")
        // Remove distance tag like ~654 m or ~1,1 km
        text = text.replace(Regex("~?\\s*[0-9]+(?:[,.][0-9]+)?\\s*(?:m|km)\\.?"), "")
        // Remove currency tag like R$ 29
        text = text.replace(Regex("R\\$\\s*[0-9]+(?:[,.][0-9]+)?(?:/km)?"), "")

        NOISE_KEYWORDS.forEach { noise ->
            text = text.replace(Regex("(?i)\\b${Regex.escape(noise)}\\b"), "")
        }

        text = text.replace(Regex("\\s+"), " ").trim()
        return if (text.isBlank()) null else text
    }

    private fun extractPassengerPhotoUrl(lines: List<String>): String {
        for (line in lines) {
            if (line.startsWith("http://") || line.startsWith("https://") || line.startsWith("data:image/")) {
                return line
            }
        }
        return ""
    }

    fun isRealAddress(address: String?): Boolean = RideAddressParser.isAddress(address)

    private fun isValidAddressLine(line: String): Boolean = isRealAddress(line)

    private fun calculateScore(price: Double, distanceKm: Double, timeMin: Int): Double {
        val kmRate = if (distanceKm > 0) price / distanceKm else price
        val hourRate = if (timeMin > 0) price / (timeMin / 60.0) else price
        
        var score = (kmRate * 2.5) + (hourRate / 10.0)
        return score.coerceIn(1.0, 10.0)
    }

    fun parse(text: String): RideData? {
        val lowerText = text.lowercase(Locale.getDefault())
        if (!lowerText.contains("r$")) return null

        val prices = extractRidePrices(text)
        
        val price = prices.maxOrNull() ?: return null

        val kms = distanceRegex.findAll(lowerText).mapNotNull { 
            it.groupValues[1].replace(",", ".").toDoubleOrNull() 
        }.toList()
        
        val dist = if (kms.size >= 2) kms.sum() else if (kms.isNotEmpty()) kms[0] else 0.0

        val mins = timeRegex.findAll(lowerText).mapNotNull { 
            it.groupValues[1].toIntOrNull()
        }.toList()
        
        val time = if (mins.size >= 2) mins.sum() else mins.firstOrNull() ?: 5

        return RideData(price, dist, time, RideCategory.fromString(text), text)
    }

    /** Returns only total ride prices, never the R$/km profitability badge. */
    internal fun extractRidePrices(text: String): List<Double> = priceRegex.findAll(text).mapNotNull { match ->
        val suffix = text.substring(match.range.last + 1)
        if (perKmSuffixRegex.containsMatchIn(suffix)) {
            return@mapNotNull null
        }

        parseBrazilianMoney(match.groupValues[1])?.takeIf { it.isFinite() && it > 0.0 }
    }.toList()

    private fun parseBrazilianMoney(raw: String): Double? {
        val value = raw.trim()
        val normalized = when {
            value.contains(',') -> value.replace(".", "").replace(',', '.')
            value.count { it == '.' } == 1 && value.substringAfter('.').length in 1..2 -> value
            else -> value.replace(".", "")
        }
        return normalized.toDoubleOrNull()
    }
}
