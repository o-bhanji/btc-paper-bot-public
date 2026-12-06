package com.banjii.bot.execution.futures

import com.banjii.bot.persistence.PositionGuardianState
import java.time.Instant

interface PositionGuardianFlatCloseBackfillCapable {
    fun backfillFlatClose(
        state: PositionGuardianState,
        now: Instant,
    ): Boolean
}
