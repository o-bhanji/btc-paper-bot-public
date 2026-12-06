package com.banjii.bot.model

enum class OrderIntentStatus {
    CREATED,
    SKIPPED,
    SUBMITTED,

    /**
     * Accepted by the venue and sitting on the book, not yet filled.
     *
     * Every entry before passive execution resolved inside a single submission, so [SUBMITTED] was
     * always terminal in practice. A resting order is the first state that outlives a cycle, and the
     * bot must be able to recognise its own unfinished business on the next invocation — or it will
     * raise a second entry for a signal it has already acted on.
     */
    RESTING,
    FILLED,
    PARTIALLY_FILLED,
    FAILED,
    CANCELLED,

    /**
     * The venue expired a resting order before the market reached it. Distinct from [CANCELLED],
     * which means someone acted: expiry is the ordinary, expected outcome of passive entry, and
     * counting the two together would destroy the fill rate the experiment is measuring.
     */
    EXPIRED,
}
