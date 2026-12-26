package com.beykus.beygram.kmp.folders

/**
 * Snapshot produced by [ChatListProjection]. Any list untouched by a delta keeps its exact
 * list instance so `StateFlow` does not re-emit and Compose skips recomposition.
 */
internal class ChatListSnapshot(
    val main: List<FolderChatItem>,
    val folders: Map<Int, List<FolderChatItem>>,
    val archive: List<FolderChatItem>,
)

/**
 * KMP port of BeyGram Android's `ChatListProjection`: incrementally maintains the Main and
 * per-folder chat lists without re-sorting every list on every TDLib update.
 *
 * Only lists containing a changed chat (before or after) are spliced in `O(N + k log k)`.
 * Untouched lists keep their previous instance. Not thread-safe: guarded by the publisher lock.
 */
internal class ChatListProjection {
    private class Change(val id: Long, val before: FolderChatItem?)

    private val known = HashMap<Long, FolderChatItem>()
    private var knownFolderIds: List<Int> = emptyList()
    private var main: List<FolderChatItem> = emptyList()
    private var archive: List<FolderChatItem> = emptyList()
    private var folders: Map<Int, List<FolderChatItem>> = emptyMap()

    fun update(
        chats: Map<Long, FolderChatItem>,
        folderIds: List<Int>,
        changedChatIds: Set<Long>? = null,
    ): ChatListSnapshot {
        val activeFolderIds = folderIds.distinct()
        val changes = if (changedChatIds != null && canApplyDelta(chats, activeFolderIds, changedChatIds)) {
            recordDelta(chats, changedChatIds)
        } else {
            recordChanges(chats)
        }
        if (changes.isEmpty() && activeFolderIds == knownFolderIds) return snapshot()

        val changedIds = LongArray(changes.size) { changes[it].id }
        changedIds.sort()

        if (changes.any { (it.before?.order ?: 0L) > 0L || (known[it.id]?.order ?: 0L) > 0L }) {
            val added = changes.mapNotNull { known[it.id] }.filter { it.order > 0L }
            main = spliceRows(main, changedIds, added, telegramChatListOrder)
        }

        if (changes.any { it.before?.isArchived() == true || known[it.id]?.isArchived() == true }) {
            val added = changes.mapNotNull { change -> known[change.id]?.let(::archiveRowFor) }
            archive = spliceRows(archive, changedIds, added, telegramChatListOrder)
        }

        val nextFolders = LinkedHashMap<Int, List<FolderChatItem>>()
        var foldersChanged = activeFolderIds != knownFolderIds
        for (folderId in activeFolderIds) {
            val previous = folders[folderId]
            val rows: List<FolderChatItem> = if (previous == null) {
                known.values.mapNotNull { folderRowFor(it, folderId) }.sortedWith(telegramChatListOrder)
            } else if (changes.any { it.before?.isInFolder(folderId) == true || known[it.id]?.isInFolder(folderId) == true }) {
                val added = changes.mapNotNull { change -> known[change.id]?.let { folderRowFor(it, folderId) } }
                spliceRows(previous, changedIds, added, telegramChatListOrder)
            } else {
                previous
            }
            nextFolders[folderId] = rows
            if (rows !== previous) foldersChanged = true
        }
        if (foldersChanged) folders = nextFolders
        knownFolderIds = activeFolderIds
        return snapshot()
    }

    fun clear() {
        known.clear()
        knownFolderIds = emptyList()
        main = emptyList()
        archive = emptyList()
        folders = emptyMap()
    }

    private fun snapshot(): ChatListSnapshot = ChatListSnapshot(main, folders, archive)

    private fun canApplyDelta(
        chats: Map<Long, FolderChatItem>,
        activeFolderIds: List<Int>,
        changedChatIds: Set<Long>,
    ): Boolean {
        if (changedChatIds.isEmpty() || activeFolderIds != knownFolderIds) return false
        if (chats.size != known.size) return false
        return changedChatIds.all { chats.containsKey(it) && known.containsKey(it) }
    }

    private fun recordChanges(chats: Map<Long, FolderChatItem>): List<Change> {
        val changes = ArrayList<Change>()
        for ((id, item) in chats) {
            val previous = known[id]
            if (previous === item || previous == item) {
                if (previous != null && previous !== item) known[id] = previous
                continue
            }
            known[id] = item
            changes += Change(id, previous)
        }
        val removed = known.keys.filter { !chats.containsKey(it) }
        for (id in removed) {
            val previous = known.remove(id) ?: continue
            changes += Change(id, previous)
        }
        return changes
    }

    private fun recordDelta(
        chats: Map<Long, FolderChatItem>,
        changedChatIds: Set<Long>,
    ): List<Change> {
        val changes = ArrayList<Change>(changedChatIds.size)
        for (id in changedChatIds) {
            val item = chats[id] ?: continue
            val previous = known[id] ?: continue
            if (previous === item || previous == item) continue
            known[id] = item
            changes += Change(id, previous)
        }
        return changes
    }

    /** Primitive binary search with common Kotlin operations (Native has no JVM array overload). */
    private fun LongArray.containsSortedId(id: Long): Boolean {
        var low = 0
        var high = lastIndex
        while (low <= high) {
            val mid = low + (high - low) / 2
            val candidate = this[mid]
            when {
                candidate < id -> low = mid + 1
                candidate > id -> high = mid - 1
                else -> return true
            }
        }
        return false
    }

    private fun spliceRows(
        previous: List<FolderChatItem>,
        changedIds: LongArray,
        added: List<FolderChatItem>,
        order: Comparator<FolderChatItem>,
    ): List<FolderChatItem> {
        val incoming = added.sortedWith(order)
        val merged = ArrayList<FolderChatItem>(previous.size + incoming.size)
        var next = 0
        for (row in previous) {
            if (changedIds.containsSortedId(row.id)) continue
            while (next < incoming.size && order.compare(incoming[next], row) < 0) merged.add(incoming[next++])
            merged.add(row)
        }
        while (next < incoming.size) merged.add(incoming[next++])
        return merged
    }
}
