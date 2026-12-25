package com.uberanalyzer.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RideFareRateLayoutTest {
    private data class Card(val fare: String, val rate: String, val pickup: String, val dropoff: String)
    private val cards = listOf(
        Card("R$ 24", "R$ 3/km", "Rua Ipê Azul, 55", "Rua das Nuvens, 84"),
        Card("R$ 76", "R$ 2,1/km", "Rua dos Planetas, 32", "Alameda Cometa, 71"),
        Card("R$ 33", "R$ 2/km", "Rua Aurora Clara, 21", "Rua das Estrelas, 42")
    )
    private fun lines(card: Card, y: Int) = listOf(
        RideCardLayout.Line(card.fare, 20, y, 92, y + 36),
        RideCardLayout.Line(card.rate, 104, y + 11, 188, y + 34),
        RideCardLayout.Line(card.pickup, 47, y + 48, 375, y + 67),
        RideCardLayout.Line("2,3 km", 580, y + 49, 637, y + 68),
        RideCardLayout.Line(card.dropoff, 47, y + 78, 412, y + 98),
        RideCardLayout.Line("8,2 km", 580, y + 79, 637, y + 99)
    )

    @Test fun threeCardsKeepAProfitabilityBadgeWhoseTopIsBelowTheFare() {
        val lines = cards.flatMapIndexed { index, card -> lines(card, 160 + index * 180) }.reversed()
        val groups = RideCardLayout.group(lines).map { group -> group.map { lines[it].text } }
        assertEquals(3, groups.size)
        assertEquals(cards.map { it.dropoff }, groups.flatMap {
            RideParser.parseInDriverList(it.joinToString(" | "))
        }.map { it.dropoffAddress })
        assertTrue(groups.zip(cards).all { (group, card) -> card.rate in group })
    }

    @Test fun textFallbackKeepsRateImmediatelyAfterFare() {
        val screen = cards.flatMap { listOf(it.fare, it.rate, it.pickup, "2,3 km", it.dropoff, "8,2 km") }
            .joinToString(" | ")
        val rides = RideParser.parseInDriverList(screen)
        assertEquals(listOf(24.0, 76.0, 33.0), rides.map { it.price })
        assertEquals(cards.map { it.pickup to it.dropoff }, rides.map { it.pickupAddress to it.dropoffAddress })
    }

    @Test fun combinedFareAndRateLineIsOneAnchor() {
        val card = cards.first()
        val normal = lines(card, 160)
        val joined = listOf(normal[0].copy(text = "${card.fare} ${card.rate}")) + normal.drop(2)
        assertEquals(listOf(joined.indices.toList()), RideCardLayout.group(joined))
    }

    @Test fun nextCardWithUnreadableFareCannotLendAddressesToPriorCard() {
        val partial = lines(cards[0], 160).dropLast(2)
        val next = lines(cards[1], 340).drop(1)
        val all = partial + next
        val firstGroup = RideCardLayout.group(all).first().map { all[it].text }
        assertTrue(firstGroup.none { it == cards[1].pickup || it == cards[1].dropoff })
        assertTrue(RideParser.parseInDriverList(all.joinToString(" | ") { it.text }).isEmpty())
    }
    @Test fun fourVisibleCardsKeepTheirIndependentFareAndAddressIdentity() {
        val fourth = Card("R$ 18", "R$ 1,8/km", "Rua do Quarto Teste, 19", "Rua do Lago, 82")
        val allCards = cards + fourth
        val source = allCards.flatMapIndexed { i, card -> lines(card, 160 + i * 180) }.reversed()
        val groups = RideCardLayout.group(source)
        val parsed = groups.flatMap { group -> RideParser.parseInDriverList(group.joinToString(" | ") { source[it].text }) }
        assertEquals(4, parsed.size)
        assertEquals(allCards.map { it.pickup to it.dropoff }, parsed.map { it.pickupAddress to it.dropoffAddress })
    }
}
