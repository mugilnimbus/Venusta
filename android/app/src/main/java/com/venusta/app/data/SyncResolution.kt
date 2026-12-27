package com.venusta.app.data

/** What one push round did to the local queue. */
data class PushOutcome(val sync: LocalSyncState, val progressed: Boolean, val newlyHeld: List<HeldOperation>)

private val COMPLETED = setOf("ACCEPTED", "DUPLICATE")

/**
 * Applies the server's answer to a push.
 * - Accepted: removed from the queue.
 * - Stale version: the server has a newer copy. The local change is rebased on it and sent again (last writer wins).
 *   This also recovers a push whose response was lost.
 * - Missing entity: an update is sent again as a create; a delete is dropped.
 * - Rolled back with another change in the batch: kept and sent again.
 * - A group change by a member who is not its admin: dropped, and the next pull starts from the beginning.
 * - Any other refusal: moved to [LocalSyncState.held], so it no longer blocks the queue.
 */
internal fun resolvePush(current: LocalSyncState, results: List<SyncOperationResult>): PushOutcome {
    val pendingById = current.pending.associateBy { it.operationId }
    val versions = current.entityVersions.toMutableMap()
    val removed = mutableSetOf<String>()
    val rebased = mutableMapOf<String, PendingOperation>()
    val held = mutableListOf<HeldOperation>()
    var progressed = false
    var reload = false
    results.forEach { result ->
        val operation = pendingById[result.operationId] ?: return@forEach
        val key = operation.entityKey()
        when {
            result.status in COMPLETED -> {
                removed += operation.operationId
                result.serverVersion?.let { versions[key] = it }
                progressed = true
            }
            result.status == "CONFLICT" && result.errorCode == "STALE_VERSION" && result.serverVersion != null -> {
                versions[key] = result.serverVersion
                rebased[operation.operationId] = operation.copy(baseVersion = result.serverVersion)
                progressed = true
            }
            result.status == "CONFLICT" && result.errorCode == "ENTITY_MISSING" -> {
                versions.remove(key)
                if (operation.action == "DELETE") removed += operation.operationId
                else rebased[operation.operationId] = operation.copy(baseVersion = null)
                progressed = true
            }
            result.errorCode == "BATCH_ROLLED_BACK" -> Unit
            // Only the admin changes a group (Issue #16). The local change is dropped, and a full pull brings the
            // group back as the server keeps it: pull is incremental, so otherwise it returns only when someone edits it.
            result.errorCode == "NOT_GROUP_ADMIN" && operation.entityType.equals("GROUP", true) -> {
                removed += operation.operationId
                versions.remove(key)
                reload = true
                progressed = true
            }
            else -> {
                removed += operation.operationId
                held += HeldOperation(operation, result.errorCode ?: result.status)
            }
        }
    }
    val pending = current.pending.filterNot { it.operationId in removed }.map { rebased[it.operationId] ?: it }
    val cursor = if (reload) 0L else current.cursor
    return PushOutcome(current.copy(pending = pending, entityVersions = versions, held = current.held + held, cursor = cursor), progressed, held)
}

/**
 * A group that was deleted on this phone and that the server does not know, or no longer shares with this account,
 * is gone on both sides. Its refused and unsent changes have nowhere to go, so they are dropped instead of being
 * reported after every sync. This happens when a group is made and deleted before its first sync.
 */
internal fun withoutDeletedGroups(sync: LocalSyncState): LocalSyncState {
    val gone = sync.held.filter { it.errorCode == "NOT_GROUP_MEMBER" && it.operation.entityType == "GROUP" && it.operation.action == "DELETE" }
        .map { it.operation.scopeId }.toSet()
    if (gone.isEmpty()) return sync
    fun PendingOperation.ofGoneGroup() = scopeType == "GROUP" && scopeId in gone
    return sync.copy(pending = sync.pending.filterNot { it.ofGoneGroup() }, held = sync.held.filterNot { it.operation.ofGoneGroup() })
}
