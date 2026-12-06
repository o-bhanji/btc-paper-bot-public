package com.banjii.bot.carry.persistence

/** Test double. Records deletes so a test can assert a position was cleared rather than merely absent. */
class InMemoryCarryPositionRepository(
    private val records: MutableMap<String, CarryPositionRecord> = mutableMapOf(),
) : CarryPositionRepository {
    val deleted = mutableListOf<String>()

    override fun loadAll(): Map<String, CarryPositionRecord> = records.toMap()

    override fun save(record: CarryPositionRecord) {
        records[record.asset] = record
    }

    override fun delete(asset: String) {
        records.remove(asset)
        deleted += asset
    }
}
