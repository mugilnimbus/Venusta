package com.venusta.server.accounts

private val USERNAME_PATTERN = Regex("[A-Za-z0-9._-]{3,64}")

internal fun isValidUsername(username: String): Boolean = username.trim().matches(USERNAME_PATTERN)

internal fun validateCredentials(username: String, password: String, displayName: String) {
    require(isValidUsername(username)) { "Username must be 3-64 letters, numbers, dots, underscores, or hyphens" }
    require(password.length in 12..128) { "Password must be 12-128 characters" }
    validateDisplayName(displayName)
}

internal fun validateDisplayName(displayName: String) = require(displayName.trim().length in 1..80) { "Name must be 1-80 characters" }
