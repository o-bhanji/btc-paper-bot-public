package com.banjii.bot.persistence

import com.banjii.bot.model.EntryConfidenceShadowEvent

class NoOpEntryConfidenceShadowEventRepository : EntryConfidenceShadowEventRepository {
    override fun save(event: EntryConfidenceShadowEvent) = Unit
}
