package com.banjii.bot

import tools.jackson.databind.JsonNode
import java.time.Instant
import kotlin.math.abs

/** Historical account-specific details omitted from the public source. */
data class Fill(
    val at: Instant,
    val isBuy: Boolean,
    val size: Double,
    val price: Double,
    val fee: Double,
    val orderType: String = "",
) {
    /** A triggered protective order, as opposed to a close the strategy chose to submit. */
    val isProtective: Boolean
        get() = orderType.contains("trigger", ignoreCase = true) || orderType.contains("stop", ignoreCase = true)
}

data class ClosedPosition(
    val side: String,
    val quantity: Double,
    val entryPrice: Double,
    val exitPrice: Double,
    val gross: Double,
    val fees: Double,
    val closedAt: Instant,
    val openedAt: Instant,
    val closedByStop: Boolean = false,
) {
    val net: Double get() = gross - fees

    val holdMinutes: Double get() = java.time.Duration.between(openedAt, closedAt).toMillis() / MILLIS_PER_MINUTE
}

fun parseFills(orders: JsonNode?): List<Fill> {
    if (orders == null || orders.isEmpty) return emptyList()
    return orders.mapNotNull { order ->
        val size = order["filled_size"].asDoubleOrNull() ?: return@mapNotNull null
        val price = order["average_filled_price"].asDoubleOrNull() ?: return@mapNotNull null
        if (size <= 0.0 || price <= 0.0) return@mapNotNull null
        // Fill time, not creation time: a stop order is created with its parent and fills far later,
        // so ordering by creation would net the legs in the wrong sequence.
        val at =
            (order["last_fill_time"].asTextOrNull() ?: order["created_time"].asTextOrNull())
                ?.let { runCatching { Instant.parse(it) }.getOrNull() }
                ?: return@mapNotNull null
        Fill(
            at = at,
            isBuy = order["side"].asTextOrNull().equals("BUY", ignoreCase = true),
            size = size,
            price = price,
            fee = order["total_fees"].asDoubleOrNull() ?: 0.0,
            orderType = order["order_configuration"]?.propertyNames()?.firstOrNull().orEmpty(),
        )
    }.sortedBy { it.at }
}

/**
 * Walks fills in time order, netting them into round trips.
 *
 * A fill that moves exposure away from zero opens or adds (weight-averaging the entry); one that
 * moves it toward zero closes that much of the position and realises the difference. Fees follow the
 * position they belong to, entry and exit alike, with an adding fill's cost carried until it closes.
 */
fun reconstructPositions(fills: List<Fill>): List<ClosedPosition> {
    val book = OpenBook()
    val closed = mutableListOf<ClosedPosition>()
    fills.forEach { fill -> closed += book.apply(fill) }
    return closed
}

/**
 * The running position, as one object rather than five loose variables.
 *
 * Holding it together is what makes the flip case expressible: a fill bigger than the open position
 * closes it *and* opens the opposite side, and the earlier version simply dropped the remainder.
 */
private class OpenBook {
    private var quantity = 0.0
    private var entryPrice = 0.0
    private var carriedFees = 0.0
    private var isLong = true
    private var openedAt: Instant = Instant.EPOCH

    /** Applies one fill and returns whatever round trips it completed — none, or exactly one. */
    fun apply(fill: Fill): List<ClosedPosition> =
        when {
            quantity <= QUANTITY_EPSILON -> {
                open(fill, fill.size, fill.fee)
                emptyList()
            }
            addsToPosition(fill) -> {
                addTo(fill)
                emptyList()
            }
            else -> listOf(close(fill))
        }

    private fun addsToPosition(fill: Fill): Boolean = isLong == fill.isBuy

    private fun open(
        fill: Fill,
        size: Double,
        fee: Double,
    ) {
        quantity = size
        entryPrice = fill.price
        carriedFees = fee
        isLong = fill.isBuy
        openedAt = fill.at
    }

    private fun addTo(fill: Fill) {
        val total = quantity + fill.size
        entryPrice = (entryPrice * quantity + fill.price * fill.size) / total
        quantity = total
        carriedFees += fill.fee
    }

    private fun close(fill: Fill): ClosedPosition {
        val closing = minOf(quantity, fill.size)
        val entryFeeShare = carriedFees * (closing / quantity)
        // The fill's own fee is split by how much of it closed versus how much opened the other
        // side. Charging all of it to the close overstated the cost of every flip.
        val closingFeeShare = fill.fee * (closing / fill.size)
        val position =
            ClosedPosition(
                side = if (isLong) "LONG" else "SHORT",
                quantity = closing,
                entryPrice = entryPrice,
                exitPrice = fill.price,
                gross = if (isLong) (fill.price - entryPrice) * closing else (entryPrice - fill.price) * closing,
                fees = entryFeeShare + closingFeeShare,
                closedAt = fill.at,
                openedAt = openedAt,
                closedByStop = fill.isProtective,
            )
        carriedFees -= entryFeeShare
        quantity -= closing

        // A fill larger than the open position closes it and opens the opposite side with what is
        // Historical account-specific details omitted.
        // above its own cashflow, which is exact arithmetic on the same fills.
        val remainder = fill.size - closing
        if (quantity <= QUANTITY_EPSILON) {
            if (remainder > QUANTITY_EPSILON) {
                open(fill, remainder, fill.fee - closingFeeShare)
            } else {
                quantity = 0.0
                carriedFees = 0.0
            }
        }
        return position
    }
}

private fun JsonNode?.asDoubleOrNull(): Double? =
    this?.asTextOrNull()?.toDoubleOrNull()?.takeIf { !it.isNaN() && abs(it) < Double.MAX_VALUE }

private fun JsonNode?.asTextOrNull(): String? = this?.takeIf { !it.isNull }?.asString()?.takeIf { it.isNotBlank() }

private const val MILLIS_PER_MINUTE = 60_000.0

internal const val QUANTITY_EPSILON = 1e-9
