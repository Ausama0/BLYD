package com.andrerinas.openheadunit.connection

/** Device-wide P2P broadcasts describe the radio, not the app that created its group. */
internal class P2pSessionOwnership(recordedName: String? = null) {
    var requested = false
        private set
    var enabled = true
        private set
    @Volatile var generation = 0
        private set
    var created = false
        private set
    var networkName: String? = recordedName
        private set

    /** The group name an earlier run recorded; a group it left behind is still ours to remove. */
    private val recordedName: String? = recordedName?.takeIf { it.isNotBlank() }

    /**
     * Names of the groups this process asked for or adopted, oldest first, at most [MAX_KNOWN_NAMES].
     *
     * Only the newest is [networkName], but removeGroup returns before the old group is gone, and
     * while it goes the radio still reports it. Matching the newest name alone made our own group,
     * seen mid-removal, look like another app's, which stopped the whole session.
     */
    private val knownNames = LinkedHashSet<String>()

    /** Groups this app did not make and took over because nobody was on them; see [adopt]. */
    private val takenOver = HashSet<String>()

    fun start() { requested = true }
    fun stop() { requested = false; generation++; created = false }
    fun setEnabled(value: Boolean) {
        if (enabled && !value) { generation++; created = false }
        enabled = value
    }
    fun current(token: Int) = requested && enabled && token == generation
    fun expect(name: String) { networkName = name; remember(name) }
    fun created(token: Int): Boolean {
        if (!current(token)) return false
        created = true
        return true
    }

    /** True for any group this process created or adopted, and for the one an earlier run recorded. */
    fun owns(isOwner: Boolean, name: String?): Boolean =
        isOwner && !name.isNullOrBlank() &&
            (name == networkName || name == recordedName || name in knownNames)

    /** True only for the group the session is building or running now, not an older one of ours. */
    fun isCurrent(name: String?): Boolean = !name.isNullOrBlank() && name == networkName

    // Legacy createGroup cannot choose a name. Adopt it only after our create succeeded.
    fun observeCreatedGroup(isOwner: Boolean, name: String?) {
        if (created && networkName == null && isOwner && !name.isNullOrBlank()) {
            networkName = name
            remember(name)
        }
    }
    fun expectSystemName() { networkName = null; created = false }

    /**
     * Counts a group this app did not make as one of ours, so the normal removal takes it down and
     * waits it out. Only for a group nobody is connected to (P2pIdleGroupTakeover). It is never the
     * current group: it is there to be removed, not handed to a phone.
     */
    fun adopt(name: String?) {
        if (name.isNullOrBlank()) return
        remember(name)
        takenOver.add(name)
    }

    /** True for a group [adopt] took over, which must not be given to a phone as ours. */
    fun wasTakenOver(name: String?): Boolean = name != null && name in takenOver && name != networkName

    private fun remember(name: String) {
        if (name.isBlank()) return
        knownNames.remove(name)
        knownNames.add(name)
        while (knownNames.size > MAX_KNOWN_NAMES) knownNames.remove(knownNames.first())
    }

    companion object {
        const val MAX_KNOWN_NAMES = 8
    }
}
