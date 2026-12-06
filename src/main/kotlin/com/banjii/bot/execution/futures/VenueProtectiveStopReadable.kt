package com.banjii.bot.execution.futures

import com.banjii.bot.model.OrderSide

/**
 * Reports the protective stop actually resting at the venue.
 *
 * The position guardian must not call an exchange API itself — that boundary is why risk logic and
 * venue concerns stay separable — but it does need one fact the venue alone holds: whether the stop
 * about to be cancelled is better than the one about to replace it.
 *
 * Implemented by execution services that can answer; anything else simply does not, and the guardian
 * falls back to its previous behaviour.
 */
interface VenueProtectiveStopReadable {
    /**
     * The tightest protective stop resting for [side], or null when there is none — or when the
     * venue could not be read.
     *
     * **Null must mean "unknown", never "unprotected".** The caller submits as it always did on
     * null, so an unreadable venue can only ever leave today's behaviour in place rather than
     * suppress a stop improvement.
     */
    fun liveProtectiveStopPrice(side: OrderSide): Double?
}
