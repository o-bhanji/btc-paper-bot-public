package com.banjii.bot.persistence

import com.banjii.bot.model.EntryConfidenceShadowEvent

interface EntryConfidenceShadowEventRepository {
    fun save(event: EntryConfidenceShadowEvent)
}
