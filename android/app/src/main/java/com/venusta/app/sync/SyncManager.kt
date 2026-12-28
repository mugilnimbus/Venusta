package com.venusta.app.sync

import android.content.Context
import androidx.work.WorkManager
import com.venusta.app.data.AccountDeletionResponse
import com.venusta.app.data.FinanceRepository
import com.venusta.app.data.HeldOperation
import com.venusta.app.data.InviteResponse
import com.venusta.app.data.PendingOperation
import com.venusta.app.data.SyncChange
import com.venusta.app.data.SyncOperation
import com.venusta.app.data.SyncPhase
import com.venusta.app.data.SyncPushResponse
import com.venusta.app.data.SyncUiState
import com.venusta.app.data.UserResponse
import com.venusta.app.data.UsernameAvailabilityResponse
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

class SyncManager private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val repository = FinanceRepository.get(appContext)
    private val sessions = SessionStore(appContext)
    private val groupServers = GroupServerStore(appContext)
    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()
    private val refreshMutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _uiState = MutableStateFlow(initialUiState())
    val uiState: StateFlow<SyncUiState> = _uiState.asStateFlow()

    init {
        scope.launch {
            repository.syncState.collect { local ->
                // In one step: a sync that ends at the same moment must not get its old "Syncing…" status back.
                _uiState.update { it.copy(pendingCount = local.pending.size) }
            }
        }
    }

    fun serverUrl(): String = sessions.serverUrl
    fun isSignedIn(): Boolean = sessions.load() != null
    /** True when there is anything to sync: the main account or a group server (ADR 0011). */
    fun hasConnection(): Boolean = isSignedIn() || groupServers.all().isNotEmpty()
    fun groupServers(): List<GroupServer> = groupServers.all()
    fun currentUser(): UserResponse? = sessions.load()?.user

    suspend fun register(serverUrl: String, invite: String, username: String, displayName: String, password: String): Result<Unit> = runCatching {
        sessions.serverUrl = serverUrl
        val response = SyncApi(sessions.serverUrl).register(invite.trim(), username.trim(), displayName.trim(), password)
        sessions.save(response)
        repository.adoptAuthenticatedUser(response.user)
        repository.queueInitialUploadIfNeeded()
        _uiState.value = SyncUiState(SyncPhase.OFFLINE, repository.syncState.value.pending.size, response.user.displayName, "Account created; waiting to sync", accountUsername = response.user.username, accountUserId = response.user.id)
        syncNow().getOrThrow()
    }

    suspend fun login(serverUrl: String, username: String, password: String): Result<Unit> = runCatching {
        sessions.serverUrl = serverUrl
        val response = SyncApi(sessions.serverUrl).login(username.trim(), password)
        sessions.save(response)
        bootstrapAll()
        repository.adoptAuthenticatedUser(response.user)
        repository.queueInitialUploadIfNeeded()
        _uiState.value = SyncUiState(SyncPhase.OFFLINE, repository.syncState.value.pending.size, response.user.displayName, "Signed in; waiting to sync", accountUsername = response.user.username, accountUserId = response.user.id)
        syncNow().getOrThrow()
    }

    /** Signs out after a running sync has ended: its last answer would otherwise sign the app in again. */
    suspend fun logout() = mutex.withLock { signOut() }

    /** Erases the ledger on this phone and signs out, also after a running sync, whose answer would bring records back. */
    suspend fun erase() = mutex.withLock {
        repository.reset()
        signOut()
    }

    private suspend fun signOut() {
        val session = sessions.load()
        if (session != null && sessions.serverUrl.isNotBlank()) runCatching { SyncApi(sessions.serverUrl).logout(session.accessToken) }
        sessions.clearSession()
        _uiState.value = SyncUiState(pendingCount = repository.syncState.value.pending.size)
    }

    /**
     * Pulls what other phones and group members changed, for the app in the foreground.
     * Skips when signed out or when a sync is already running, so calls never pile up.
     */
    suspend fun refreshIfIdle() {
        if (!hasConnection() || mutex.isLocked) return
        syncNow()
    }

    /** One sync at a time. One that waits can be cancelled; one that has started always finishes. */
    suspend fun syncNow(): Result<Unit> = mutex.withLock { withContext(NonCancellable) { syncOnce() } }

    private suspend fun syncOnce(): Result<Unit> =
        runCatching {
            val session = sessions.load()
            if (session == null) {
                if (groupServers.all().isEmpty()) error("Sign in first")
                // A ledger without its own server can still share groups hosted elsewhere.
                val problems = syncGroupServers()
                _uiState.value = SyncUiState(
                    pendingCount = repository.syncState.value.pending.size,
                    message = problems ?: "Shared groups up to date", lastSyncMillis = System.currentTimeMillis()
                )
                return@runCatching
            }
            require(sessions.serverUrl.isNotBlank()) { "Enter the server address" }
            _uiState.update { it.copy(phase = SyncPhase.SYNCING, accountName = session.user.displayName, message = "Syncing…") }
            repository.queueInitialUploadIfNeeded()

            val hostedElsewhere = groupServers.hostedGroupIds()
            pushPending(pendingForMain(repository.syncState.value.pending, hostedElsewhere), select = { pendingForMain(it, hostedElsewhere) })

            var more: Boolean
            do {
                val response = withAccess { api, token -> api.pull(token, repository.syncState.value.cursor) }
                repository.applyRemote(response.changes, response.nextCursor)
                more = response.hasMore
            } while (more)
            // Issue #18: the server owner hears about a missed backup. A failure here never fails the sync.
            runCatching { withAccess { api, token -> api.serverAlerts(token) } }.getOrNull()?.alerts?.let { ServerAlertNotifier.show(appContext, it) }
            val groupProblems = syncGroupServers()

            repository.forgetDeletedGroups()
            val held = repository.syncState.value.held
            _uiState.value = SyncUiState(
                if (held.isEmpty()) SyncPhase.UP_TO_DATE else SyncPhase.ATTENTION,
                repository.syncState.value.pending.size, sessions.load()?.user?.displayName,
                if (held.isNotEmpty()) heldMessage(held) else groupProblems ?: "Up to date",
                System.currentTimeMillis(), sessions.load()?.user?.username, sessions.load()?.user?.id
            )
        }.onFailure { error ->
            val authenticationFailed = error is ApiException && error.statusCode == 401
            if (authenticationFailed) sessions.clearSession()
            val signedIn = sessions.load() != null
            val needsAttention = (error is ApiException && error.statusCode in 400..499) ||
                error.message in setOf("NOT_GROUP_MEMBER", "NOT_GROUP_ADMIN", "STALE_VERSION", "ENTITY_MISSING")
            _uiState.update { it.copy(
                phase = when {
                    !signedIn -> SyncPhase.SIGNED_OUT
                    needsAttention -> SyncPhase.ATTENTION
                    else -> SyncPhase.OFFLINE
                },
                pendingCount = repository.syncState.value.pending.size,
                message = when {
                    authenticationFailed -> "Session expired — please sign in again"
                    needsAttention -> "A queued change needs attention: ${error.message}"
                    signedIn -> "Offline — changes are safely queued"
                    else -> error.message ?: "Sign in to sync"
                }
            ) }
        }

    // ------------------------------------------------------------ group servers (ADR 0011)

    /** Pushes and pulls every group server. Returns a short message for the first one that failed, or null. */
    private suspend fun syncGroupServers(): String? {
        var problem: String? = null
        groupServers.all().forEach { server ->
            runCatching { syncGroupServer(server) }.onFailure { error ->
                if (problem == null) problem = "Group server ${server.serverUrl.removePrefix("https://")}: ${error.message ?: "offline"}"
            }
        }
        return problem
    }

    private suspend fun syncGroupServer(initial: GroupServer) {
        var server = initial
        val mainCursor = repository.syncState.value.cursor
        pushPending(pendingForServer(repository.syncState.value.pending, server.groupIds), { pendingForServer(it, server.groupIds) }) { request ->
            withGroupServer(server) { api, token -> api.push(token, request) }.also { server = groupServers.find(server.serverUrl) ?: server }
        }
        // A refused group change asks for a full pull (Issue #16): that is this server's pull, not the main one.
        var cursor = server.cursor
        if (repository.syncState.value.cursor != mainCursor) {
            repository.restoreCursor(mainCursor)
            cursor = 0
        }
        val seen = server.groupIds.toMutableSet()
        do {
            val page = withGroupServer(server) { api, token -> api.pull(token, cursor) }
            // A group server answers only for its own groups; anything else is ignored.
            val groupChanges = page.changes.filter { it.scopeType.equals("GROUP", true) }
            repository.applyRemote(groupChanges, page.nextCursor, advanceCursor = false)
            groupChanges.mapTo(seen) { it.scopeId }
            cursor = maxOf(cursor, page.nextCursor)
        } while (page.hasMore)
        val latest = groupServers.find(server.serverUrl) ?: server
        groupServers.upsert(latest.copy(cursor = cursor, groupIds = seen))
    }

    private suspend fun <T> withGroupServer(server: GroupServer, block: suspend (SyncApi, String) -> T): T {
        val api = SyncApi(server.serverUrl)
        val current = groupServers.find(server.serverUrl) ?: server
        return try {
            block(api, current.session.accessToken)
        } catch (error: ApiException) {
            if (error.statusCode != 401) throw error
            val refreshed = refreshMutex.withLock {
                val again = groupServers.find(server.serverUrl) ?: current
                if (again.session.accessToken != current.session.accessToken) again
                else again.copy(session = api.refresh(again.session.refreshToken).let { StoredSession(it.accessToken, it.refreshToken, it.user) })
                    .also(groupServers::upsert)
            }
            block(api, refreshed.session.accessToken)
        }
    }

    /**
     * Joins a group hosted on another server (ADR 0011): the first time with a new group guest account there, then
     * with that account. The display name is this ledger's owner name, so the group shows the same person.
     */
    suspend fun joinGroupOnServer(serverUrl: String, code: String, username: String, password: String): Result<Unit> = mutex.withLock {
        runCatching {
            val url = normalizeServerUrl(serverUrl)
            require(url.startsWith("https://") || url.startsWith("http://")) { "The invitation has no valid server address" }
            val api = SyncApi(url)
            val existing = groupServers.find(url)
            val server = if (existing != null) {
                withGroupServer(existing) { a, token -> a.acceptGroupInvite(token, code.trim()) }
                groupServers.find(url) ?: existing
            } else {
                val response = api.registerGuest(code.trim(), username.trim(), repository.state.value.ownerName.trim().ifBlank { username.trim() }, password)
                GroupServer(url, StoredSession(response.accessToken, response.refreshToken, response.user)).also(groupServers::upsert)
            }
            syncGroupServer(server.copy(cursor = 0))
            _uiState.update { it.copy(message = "Shared group joined") }
        }
    }

    /** Leaves a group server: signs out there and removes its groups from this phone. */
    suspend fun leaveGroupServer(serverUrl: String): Result<Unit> = mutex.withLock {
        runCatching {
            val server = groupServers.find(serverUrl) ?: return@runCatching
            runCatching { SyncApi(server.serverUrl).logout(server.session.accessToken) }
            groupServers.remove(server.serverUrl)
            repository.forgetGroups(server.groupIds)
        }
    }

    suspend fun joinGroup(code: String): Result<String> = runCatching {
        val accepted = withAccess { api, token -> api.acceptGroupInvite(token, code.trim()) }
        bootstrapAll()
        _uiState.update { it.copy(phase = SyncPhase.UP_TO_DATE, message = "Shared group joined") }
        accepted.groupId
    }

    suspend fun createGroupInvite(groupId: String): Result<String> = runCatching {
        syncGroup(groupId)
        withAccess { api, token -> api.createGroupInvite(token, groupId) }.code
    }

    suspend fun createAccountInvite(): Result<InviteResponse> = runCatching {
        withAccess { api, token -> api.createRegistrationInvite(token) }
    }

    suspend fun deleteAccount(username: String, password: String, permanent: Boolean): Result<AccountDeletionResponse> = mutex.withLock {
        runCatching {
            val result = withAccess { api, token -> api.deleteAccount(token, username.trim(), password, if (permanent) "PERMANENT" else "TRASH") }
            sessions.clearSession()
            repository.reset()
            _uiState.value = SyncUiState(message = if (permanent) "Account permanently deleted" else "Account moved to Trash for 90 days")
            result
        }
    }

    suspend fun usernameAvailability(serverUrl: String, username: String): Result<UsernameAvailabilityResponse> = runCatching {
        SyncApi(serverUrl.trim().trimEnd('/')).usernameAvailability(username)
    }

    suspend fun updateDisplayName(displayName: String): Result<Unit> = runCatching {
        val updated = withAccess { api, token -> api.updateProfile(token, displayName.trim()) }
        val session = sessions.load() ?: error("Sign in first")
        sessions.save(session.copy(user = updated))
        repository.adoptAuthenticatedUser(updated)
        _uiState.update { it.copy(accountName = updated.displayName, accountUsername = updated.username, accountUserId = updated.id) }
        syncNow().getOrThrow()
    }

    private suspend fun syncGroup(groupId: String) {
        sessions.load() ?: error("Sign in first")
        pushPending(pendingForGroup(repository.syncState.value.pending, groupId), select = { pending -> pendingForGroup(pending, groupId) })
        repository.syncState.value.held.firstOrNull { it.operation.scopeId == groupId }?.let { error(it.errorCode) }
    }

    /**
     * Pushes queued changes in batches. Conflicts are rebased and sent again; refused changes are held aside.
     * Stops when the queue is empty or a round makes no progress, so one bad change never blocks the pull.
     */
    private suspend fun pushPending(
        initial: List<PendingOperation>,
        select: (List<PendingOperation>) -> List<PendingOperation> = { it },
        send: suspend (List<SyncOperation>) -> SyncPushResponse = { request -> withAccess { api, token -> api.push(token, request) } }
    ) {
        var candidates = initial
        repeat(MAX_PUSH_ROUNDS) {
            val batch = pendingBatch(candidates)
            if (batch.isEmpty()) return
            val request = batch.map { pending ->
                SyncOperation(
                    pending.operationId, pending.entityType, pending.entityId, pending.action,
                    pending.scopeType, pending.scopeId,
                    baseVersion = pending.baseVersion,
                    payload = pending.payloadJson?.let(json::parseToJsonElement)
                )
            }
            val response = send(request)
            val outcome = repository.completePush(response.results)
            if (!outcome.progressed && outcome.newlyHeld.isEmpty()) return
            candidates = select(outcome.sync.pending)
        }
    }

    fun schedule() {
        if (!hasConnection()) return
        requestSync(WorkManager.getInstance(appContext))
    }

    private suspend fun <T> withAccess(block: suspend (SyncApi, String) -> T): T {
        val api = SyncApi(sessions.serverUrl)
        val session = sessions.load() ?: error("Sign in first")
        return try {
            block(api, session.accessToken)
        } catch (error: ApiException) {
            if (error.statusCode != 401) throw error
            block(api, refreshedToken(api, session.accessToken))
        }
    }

    /** A new access token after the server rejected [rejectedAccessToken]. The assistant uses this too. */
    suspend fun refreshAccessToken(rejectedAccessToken: String): String =
        refreshedToken(SyncApi(sessions.serverUrl), rejectedAccessToken)

    /** One refresh at a time: the server rotates the refresh token, so a second parallel refresh would sign the user out. */
    private suspend fun refreshedToken(api: SyncApi, rejectedAccessToken: String): String = refreshMutex.withLock {
        val current = sessions.load() ?: error("Sign in first")
        if (current.accessToken != rejectedAccessToken) return@withLock current.accessToken
        sessions.save(api.refresh(current.refreshToken))
        sessions.load()?.accessToken ?: error("Session could not be refreshed")
    }

    private suspend fun bootstrapAll() {
        var after = 0L
        val records = mutableListOf<SyncChange>()
        do {
            val page = withAccess { api, token -> api.bootstrap(token, after) }
            records += page.records
            after = page.cursor
        } while (page.hasMore)
        repository.applySnapshot(records, after)
    }

    private fun initialUiState(): SyncUiState {
        val session = sessions.load()
        return if (session == null) SyncUiState(pendingCount = repository.syncState.value.pending.size)
        else SyncUiState(SyncPhase.OFFLINE, repository.syncState.value.pending.size, session.user.displayName, "Ready to sync", accountUsername = session.user.username, accountUserId = session.user.id)
    }

    companion object {
        private const val MAX_PUSH_ROUNDS = 20
        @Volatile private var instance: SyncManager? = null
        fun get(context: Context): SyncManager = instance ?: synchronized(this) {
            instance ?: SyncManager(context).also { instance = it }
        }
    }
}

internal fun heldMessage(held: List<HeldOperation>): String {
    val reason = when (held.last().errorCode) {
        "NOT_GROUP_MEMBER" -> "you are no longer in that group"
        "NOT_GROUP_ADMIN" -> "only a group admin can change that group"
        "INVALID_CHANGE" -> "the server found invalid data"
        else -> held.last().errorCode
    }
    val count = if (held.size == 1) "1 change" else "${held.size} changes"
    return "$count could not sync: $reason. Other changes synced."
}

internal fun pendingForGroup(pending: List<PendingOperation>, groupId: String): List<PendingOperation> =
    pending.filter { it.scopeType == "GROUP" && it.scopeId == groupId }

internal fun pendingBatch(pending: List<PendingOperation>, maxOperations: Int = 100, maxPayloadChars: Int = 22_000_000): List<PendingOperation> {
    val result = mutableListOf<PendingOperation>()
    var payloadChars = 0
    for (operation in orderedPendingOperations(pending)) {
        val size = operation.payloadJson?.length ?: 0
        if (result.isNotEmpty() && (result.size >= maxOperations || payloadChars + size > maxPayloadChars)) break
        result += operation
        payloadChars += size
        if (result.size >= maxOperations) break
    }
    return result
}

/** Parents are uploaded before referencing children; deletions are reversed. */
internal fun orderedPendingOperations(pending: List<PendingOperation>): List<PendingOperation> =
    pending.withIndex()
        .sortedWith(compareBy<IndexedValue<PendingOperation>>(
            { if (it.value.action.equals("DELETE", ignoreCase = true)) 1 else 0 },
            {
                val rank = syncEntityDependencyRank(it.value.entityType)
                if (it.value.action.equals("DELETE", ignoreCase = true)) -rank else rank
            },
            { it.index }
        ))
        .map { it.value }

private fun syncEntityDependencyRank(entityType: String): Int = when (entityType.uppercase()) {
    "PROFILE", "GROUP" -> 0
    "FINANCIAL_ACCOUNT", "CATEGORY", "INVESTMENT", "MONTH_LOCK" -> 10
    "EXPENSE_SET", "SCHEDULED_PAYMENT", "LOAN", "BUDGET" -> 20
    "TRANSFER", "INVESTMENT_ACCOUNT", "GROUP_EXPENSE", "SETTLEMENT", "BALANCE_CHECK" -> 30
    "TRANSACTION", "LOAN_PAYMENT", "INVESTMENT_ENTRY", "INVESTMENT_VALUATION" -> 40
    else -> 50
}
