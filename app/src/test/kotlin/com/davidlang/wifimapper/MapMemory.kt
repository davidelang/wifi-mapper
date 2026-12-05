package com.davidlang.wifimapper

/** In-memory [ModuleMemory] for unit tests. Production uses [PrefsMemory]. */
internal class MapMemory : ModuleMemory {
    private val profiles = HashMap<String, RestoreProfile>()
    private val needs = HashMap<String, Boolean>()
    private val baseAt = HashMap<String, Long>()
    var saves = 0
        private set

    override fun profile(serial: String): RestoreProfile? = profiles[serial]

    override fun saveProfile(serial: String, profile: RestoreProfile): Boolean {
        profiles[serial] = profile
        saves += 1
        return profile(serial) == profile
    }

    override fun needsRestore(serial: String): Boolean = needs[serial] == true

    override fun setNeedsRestore(serial: String, needs: Boolean) {
        this.needs[serial] = needs
        if (!needs) baseAt.remove(serial)
    }

    override fun anyNeedsRestore(): Boolean = needs.values.any { it }

    override fun baseAtMs(serial: String): Long? = baseAt[serial]

    override fun noteBecameBase(serial: String, atMs: Long) {
        needs[serial] = true
        baseAt[serial] = atMs
    }

    override fun clearRecord(serial: String) {
        profiles.remove(serial)
        needs.remove(serial)
        baseAt.remove(serial)
    }

    override fun recordSerials(): List<String> {
        val out = LinkedHashSet<String>()
        out.addAll(profiles.keys)
        out.addAll(needs.keys)
        out.addAll(baseAt.keys)
        return out.toList()
    }
}
