package com.venusta.server.accounts

import kotlinx.serialization.Serializable

@Serializable data class AdminInviteRequest(val expiresInHours: Int = 24, val maxUses: Int = 1)

@Serializable data class UserInviteRequest(val expiresInHours: Int = 24)

@Serializable data class RegisterRequest(val inviteCode: String, val username: String, val displayName: String, val password: String, val deviceName: String = "Android phone")

/** Creates a group guest account with a group invitation from this server (cross-server groups, ADR 0011). */
@Serializable data class GuestRegisterRequest(val groupInviteCode: String, val username: String, val displayName: String, val password: String, val deviceName: String = "Android phone")

@Serializable data class LoginRequest(val username: String, val password: String, val deviceName: String = "Android phone")

@Serializable data class RefreshRequest(val refreshToken: String)

@Serializable data class UsernameAvailabilityResponse(val username: String, val available: Boolean, val valid: Boolean, val message: String)

@Serializable data class UpdateProfileRequest(val displayName: String)

@Serializable data class DeleteOwnAccountRequest(val username: String, val password: String, val mode: String = "TRASH")

@Serializable data class AccountDeletionResponse(val status: String, val purgeAfter: String? = null)

/** The numbers and the newest accounts on the owner dashboard. */
@Serializable internal data class AccountsOverview(val users: Int, val disabledUsers: Int, val trashedUsers: Int, val activeSessions: Int, val availableInvites: Int, val accounts: List<AccountOverview>)
@Serializable internal data class AccountOverview(val username: String, val displayName: String, val status: String, val createdAt: String, val activeSessions: Int, val purgeAfter: String? = null)
