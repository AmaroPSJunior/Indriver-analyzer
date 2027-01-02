package com.uberanalyzer.service

import com.uberanalyzer.model.InDriverRide
import com.uberanalyzer.parser.RideAddressParser
import com.uberanalyzer.parser.RideCardLayout
import kotlin.math.abs

/** Manual map selection uses original address text and the current price label,
 * not a route color, map coordinates, or a previous list position. */
internal object RideOpenEvidence {
    data class Window(val left: Int, val top: Int, val right: Int, val bottom: Int)
    data class Tap(val x: Float, val y: Float)
    data class Pane(val id: Int, val bounds: Window)

    /** The Activity proves that it is in split-screen, independently of whether
     * Samsung exposes its accessibility root. Permit narrow decor/divider overlap;
     * never select a full-screen/mostly overlapping window or an ambiguous target. */
    fun selectPane(analyzer: Window, candidates: List<Pane>): Pane? {
        val target = candidates.singleOrNull() ?: return null
        val b = target.bounds
        fun valid(w: Window) = w.left < w.right && w.top < w.bottom
        if (!valid(analyzer) || !valid(b)) return null
        val xOverlap = (minOf(analyzer.right, b.right) - maxOf(analyzer.left, b.left)).coerceAtLeast(0)
        val yOverlap = (minOf(analyzer.bottom, b.bottom) - maxOf(analyzer.top, b.top)).coerceAtLeast(0)
        val width = minOf(analyzer.right-analyzer.left, b.right-b.left)
        val height = minOf(analyzer.bottom-analyzer.top, b.bottom-b.top)
        return target.takeIf { (xOverlap <= width/8 && yOverlap >= height/2) ||
            (yOverlap <= height/8 && xOverlap >= width/2) }
    }

    fun tapOutsideAnalyzer(tap: Tap, analyzer: Window): Boolean =
        tap.x < analyzer.left || tap.x >= analyzer.right || tap.y < analyzer.top || tap.y >= analyzer.bottom

    private fun validLabel(value: String): Boolean =
        (RideAddressParser.isAddress(value) || RideAddressParser.isArea(value)) &&
            RideSelection.normalize(value).length >= 5

    fun validIdentity(identity: RideSelection.Identity): Boolean =
        validLabel(identity.pickup) && validLabel(identity.dropoff) &&
            identity.price.isFinite() && identity.price > 0.0

    private val listHeaders = setOf("minhas corridas", "corridas disponiveis", "corridas", "solicitacoes",
        "solicitacoes de viagem", "solicitacoes de corrida", "solicitacoes de corridas",
        "pedidos de viagem", "pedidos de corrida", "lista de espera")
    private val detailLabels = setOf("detalhes da corrida", "detalhes da viagem", "detalhes da solicitacao",
        "confirmar oferta", "enviar oferta", "faca sua oferta", "digite sua oferta",
        "proposta enviada", "aguardando resposta do passageiro", "corrida em andamento", "cancelar corrida")

    /** This classifier gates the roster, not just tap authorization. Empty
     * text on another screen or a loading UI never becomes an empty list.
     * A known bottom navigation needs corroborating labels, not a lone word. */
    fun isListTabLabel(text:String):Boolean = RideSelection.normalize(text) in
        setOf("pedidos de viagem","pedidos de corrida","minhas corridas","solicitacoes de viagem")
    private fun loading(labels:List<String>)=labels.any{it=="carregando" || it=="aguarde" ||
        it.startsWith("buscando corridas") || it.startsWith("buscando viagens") || it.startsWith("buscando solicitacoes")}
    fun emptyMarker(lines:List<RideCardLayout.Line>,rides:List<InDriverRide>):Boolean=
        !loading(lines.map{RideSelection.normalize(it.text)}) &&
            CaptureEmptyPolicy.confirmed(lines.joinToString("\n"){it.text},rides.size)
    fun screenContext(lines:List<RideCardLayout.Line>,rides:List<InDriverRide>,
        listTabSelected:Boolean=false):LogicalListSession.Context {
        val labels=lines.map{RideSelection.normalize(it.text)}
        if(labels.any{label->detailLabels.any{" $label ".contains(" $it ")} })
            return LogicalListSession.Context.DETAIL_OR_MODAL
        fun header(label:String)=listHeaders.any{h->label==h || label.startsWith("$h ") &&
            label.substringAfter("$h ").all(Char::isDigit)}
        val navigation=labels.any(::isListTabLabel) &&
            labels.count{it in setOf("demanda","desempenho","ganhos","perfil")}>=1
        val loading=loading(labels)
        val explicitEmpty=CaptureEmptyPolicy.confirmed(lines.joinToString("\n"){it.text},rides.size)
        val emptyTop=lines.filter{CaptureEmptyPolicy.confirmed(it.text,0)}.minOfOrNull{it.top}
        val headerBeforeEmpty=emptyTop!=null && lines.any{header(RideSelection.normalize(it.text)) && it.bottom<=emptyTop}
        val selectedNavigation=listTabSelected && navigation
        if(explicitEmpty && (headerBeforeEmpty || selectedNavigation) && !loading) return LogicalListSession.Context.EMPTY_LIST
        if(loading) return LogicalListSession.Context.UNKNOWN
        val cardFooter=selectedNavigation && RideCardLayout.group(lines).any{indices->
            RideCardLayout.offerAgeFooter(indices.map(lines::get))!=null}
        if(listContext(lines,rides) || cardFooter && rides.any{RideVisualQueue.key(it)!=null && RideVisualQueue.hasPosition(it)})
            return LogicalListSession.Context.LIST
        return LogicalListSession.Context.UNKNOWN
    }

    fun combinedContext(first:LogicalListSession.Context,second:LogicalListSession.Context,
        firstAvailable:Boolean=true,secondAvailable:Boolean=true,
        firstEmptyMarker:Boolean=false,secondEmptyMarker:Boolean=false):LogicalListSession.Context {
        val modes=listOf(first,second)
        return when {
            LogicalListSession.Context.DETAIL_OR_MODAL in modes -> LogicalListSession.Context.DETAIL_OR_MODAL
            LogicalListSession.Context.EMPTY_LIST in modes && LogicalListSession.Context.LIST in modes -> LogicalListSession.Context.UNKNOWN
            LogicalListSession.Context.LIST in modes -> LogicalListSession.Context.LIST
            first==LogicalListSession.Context.EMPTY_LIST && (second==LogicalListSession.Context.EMPTY_LIST || !secondAvailable || secondEmptyMarker) ->
                LogicalListSession.Context.EMPTY_LIST
            second==LogicalListSession.Context.EMPTY_LIST && (!firstAvailable || firstEmptyMarker) -> LogicalListSession.Context.EMPTY_LIST
            else -> LogicalListSession.Context.UNKNOWN
        }
    }

    /** A price on a detail/proposal screen is not a list-card gesture target.
     * Require a recognized list header before the first fare, or two separate
     * complete textual offers in a consistent list layout. */
    fun listContext(lines: List<RideCardLayout.Line>, rides: List<InDriverRide>): Boolean {
        val firstPriceTop = rides.mapNotNull { it.screenPriceTop }.minOrNull() ?: return false
        val labels = lines.map { it to RideSelection.normalize(it.text) }
        if (labels.any { (_, label) -> detailLabels.any { " $label ".contains(" $it ") } }) return false
        if (labels.any { (line, label) ->
                listHeaders.any { header ->
                    label == header || (label.startsWith("$header ") && label.substringAfter("$header ").all(Char::isDigit))
                } && line.bottom <= firstPriceTop
            }) return true
        val rows = rides.filter { row -> row.regionIdentityUnique && row.farePositionVerified &&
            row.selectionPriceLabelVerified && row.screenPriceTop != null && row.screenPriceBottom != null &&
            row.screenRowY != null && validIdentity(RideSelection.Identity(row.pickupAddress, row.dropoffAddress, row.price))
        }
        return rows.size >= 2 && rows.zipWithNext().all { (a, b) -> a.screenPriceBottom!! < b.screenPriceTop!! } &&
            rows.map { Triple(RideSelection.normalize(it.pickupAddress), RideSelection.normalize(it.dropoffAddress), it.price) }.distinct().size == rows.size
    }

    data class Obstruction(val aboveTarget: Boolean, val containsTap: Boolean, val ownNonTouchableBorder: Boolean)
    fun clearWindow(obstructions: List<Obstruction>): Boolean =
        obstructions.none { it.aboveTarget && it.containsTap && !it.ownNonTouchableBorder }

    private fun sameFare(price: Double, target: Double): Boolean =
        price.isFinite() && price > 0.0 && abs(price - target) < 0.005

    fun fresh(requestedAt: Long, observedAt: Long, invalidatedAt: Long, now: Long,
        observedEpoch: Long, currentEpoch: Long, observedRevision: Long, currentRevision: Long): Boolean =
        requestedAt > 0L && observedAt >= requestedAt && now >= observedAt &&
            now - requestedAt < 8000L && now - observedAt <= 5000L &&
            invalidatedAt <= observedAt && observedEpoch == currentEpoch && observedRevision == currentRevision

    fun plan(identity: RideSelection.Identity, rides: List<InDriverRide>, window: Window): Tap? {
        if (!validIdentity(identity) || window.right <= window.left || window.bottom <= window.top) return null
        val pickup = RideSelection.normalize(identity.pickup)
        val dropoff = RideSelection.normalize(identity.dropoff)
        val matching = rides.indices.filter { index ->
            val row = rides[index]
            sameFare(row.price, identity.price) && RideSelection.normalize(row.pickupAddress) == pickup &&
                RideSelection.normalize(row.dropoffAddress) == dropoff
        }
        val index = matching.singleOrNull() ?: return null
        val target = rides[index]
        if (!target.regionIdentityUnique || !validIdentity(RideSelection.Identity(target.pickupAddress, target.dropoffAddress, target.price))) return null

        // An unread same-fare card may still be the same offer. Do not guess.
        if (rides.withIndex().any { (otherIndex, other) ->
                otherIndex != index && sameFare(other.price, identity.price) &&
                    (!validLabel(other.pickupAddress) || RideSelection.normalize(other.pickupAddress) == pickup) &&
                    (!validLabel(other.dropoffAddress) || RideSelection.normalize(other.dropoffAddress) == dropoff)
            }) return null

        // Require a geometrically consistent prefix up to the selected card;
        // a clipped later card must not block a proven earlier target.
        var previousBottom = window.top
        for (i in 0..index) {
            val row = rides[i]
            val left = row.screenPriceLeft ?: return null
            val right = row.screenPriceRight ?: return null
            val top = row.screenPriceTop ?: return null
            val bottom = row.screenPriceBottom ?: return null
            val y = row.screenRowY ?: return null
            if (row.screenListIndex != i || row.regionOriginalRowIndex != i || !row.farePositionVerified ||
                !row.selectionPriceLabelVerified || row.price <= 0.0 || !row.price.isFinite() ||
                left < window.left || right > window.right || right <= left ||
                top < previousBottom || bottom > window.bottom ||
                bottom - top !in 1..((window.bottom - window.top) / 12).coerceAtLeast(1) ||
                y !in top until bottom) return null
            previousBottom = bottom
        }
        val x = (target.screenPriceLeft!!.toFloat() + target.screenPriceRight!!) / 2f
        val y = (target.screenPriceTop!!.toFloat() + target.screenPriceBottom!!) / 2f
        // Tap inside the price label rather than the horizontal center or an
        // accept/offer button. No swipe, fallback coordinate, or acceptance.
        return Tap(x, y)
    }
}
