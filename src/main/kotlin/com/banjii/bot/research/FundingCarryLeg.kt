package com.banjii.bot.research

/**
 * One leg of a funding-carry basket: what the position earned from funding, and what it earned or
 * lost from the price moving over the same window.
 *
 * Extracted from the research main and given its own tests because the two components carry
 * **opposite** signs for the same position, which is easy to get wrong and impossible to spot in the
 * output — an inverted carry term still produces a plausible-looking t-statistic, just for the
 * opposite strategy. The first draft of this calculation had exactly that defect.
 */
data class FundingCarryLeg(
    val instrument: String,
    val isShort: Boolean,
    /** Funding received over the hold, negative when the position paid. */
    val carry: Double,
    /** Price P&L over the hold, as a fraction of the position's notional. */
    val price: Double,
) {
    val total: Double get() = carry + price
}

/**
 * Builds a leg from the raw window.
 *
 * **The sign convention, once, explicitly.** A positive funding rate means longs pay shorts. So a
 * short *receives* `fundingSum` and a long *pays* it. Price works the other way: a short profits when
 * the mark falls. Carry and price therefore move in opposite directions off the same `isShort` flag,
 * and writing them with a shared sign silently scores the mirror-image strategy.
 */
fun fundingCarryLeg(
    instrument: String,
    isShort: Boolean,
    fundingSum: Double,
    entryMark: Double,
    exitMark: Double,
): FundingCarryLeg? {
    if (entryMark <= 0.0 || exitMark <= 0.0) return null
    val priceDirection = if (isShort) -1.0 else 1.0
    return FundingCarryLeg(
        instrument = instrument,
        isShort = isShort,
        carry = -priceDirection * fundingSum,
        price = priceDirection * (exitMark / entryMark - 1.0),
    )
}
