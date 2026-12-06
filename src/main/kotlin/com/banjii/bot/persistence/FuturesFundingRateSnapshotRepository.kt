package com.banjii.bot.persistence

import com.banjii.bot.model.FuturesFundingRateSnapshotRecord

interface FuturesFundingRateSnapshotRepository {
    fun save(record: FuturesFundingRateSnapshotRecord)
}

object NoOpFuturesFundingRateSnapshotRepository : FuturesFundingRateSnapshotRepository {
    override fun save(record: FuturesFundingRateSnapshotRecord) = Unit
}

class LocalFuturesFundingRateSnapshotRepository : FuturesFundingRateSnapshotRepository {
    private val records = mutableListOf<FuturesFundingRateSnapshotRecord>()

    override fun save(record: FuturesFundingRateSnapshotRecord) {
        records += record
    }

    fun all(): List<FuturesFundingRateSnapshotRecord> = records.toList()
}
