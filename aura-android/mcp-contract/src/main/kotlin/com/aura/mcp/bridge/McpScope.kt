package com.aura.mcp.bridge

/**
 * Capability scopes a principal can carry. Kept small intentionally —
 * each new scope is a permission boundary the user has to reason about.
 *
 * * [READ]  — passive inspection only (screenshots, UI tree, web search, status)
 * * [WRITE] — active device control (taps, swipes, app launch, key events)
 */
enum class McpScope {
    READ,
    WRITE,
}
