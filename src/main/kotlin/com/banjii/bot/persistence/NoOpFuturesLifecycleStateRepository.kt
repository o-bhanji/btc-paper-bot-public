package com.banjii.bot.persistence

class NoOpFuturesLifecycleStateRepository : FuturesLifecycleStateRepository {
    override fun load(
        trackId: String,
        symbol: String,
    ): FuturesLifecycleState? = null

    override fun save(state: FuturesLifecycleState) = Unit

    override fun delete(
        trackId: String,
        symbol: String,
    ) = Unit
}
