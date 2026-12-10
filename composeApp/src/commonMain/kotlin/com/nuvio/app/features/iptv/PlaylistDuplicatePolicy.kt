package com.nuvio.app.features.iptv

/**
 * UX360 / DR-64: a playlist is one login, so adding one whose login is already saved must never replace the saved
 * playlist silently. This is the pure check the add path runs BEFORE saving; the UI then asks (Open it / Update it /
 * Cancel). Pure (no I/O) so it tests on both runners.
 *
 * "Same login" is the playlist key ([PlaylistKey]): Xtream = server origin + username, Stalker = portal origin + MAC,
 * M3U link = the normalised link. Origins are already case-folded with the default port dropped, MACs upper-cased,
 * so `HTTP://Portal.Example:80/c/` + `aa:bb:..` and `http://portal.example` + `AA:BB:..` are the same login.
 * An M3U FILE gets a new id on every add and never collides.
 */
object PlaylistDuplicatePolicy {

    /** The saved playlist the candidate would collide with, or null when the add is new. */
    fun find(candidateId: String?, accounts: List<XtreamAccount>): XtreamAccount? {
        val id = candidateId?.takeIf { it.isNotBlank() } ?: return null
        if (id.startsWith(M3U_FILE_PREFIX)) return null
        return accounts.firstOrNull { saved ->
            saved.sourceType != SOURCE_TYPE_M3U_FILE && (saved.id == id || keyOf(saved) == id)
        }
    }

    /** The key an account's own fields give, for legacy rows whose stored id was minted differently. */
    internal fun keyOf(account: XtreamAccount): String? = when (account.sourceType) {
        SOURCE_TYPE_STALKER -> PlaylistKey.stalker(account.baseUrl, account.macAddress)
        SOURCE_TYPE_M3U_URL -> PlaylistKey.m3uUrl(account.baseUrl)
        SOURCE_TYPE_M3U_FILE -> null
        else -> PlaylistKey.xtream(account.baseUrl, account.username)
    }

    /** The name the dialog shows: the playlist's own name, or "Playlist N" (its position) when it has none. */
    fun displayName(existing: XtreamAccount, accounts: List<XtreamAccount>): String =
        existing.name.trim().ifEmpty { "Playlist ${accounts.indexOfFirst { it.id == existing.id }.coerceAtLeast(0) + 1}" }

    /** Which body sentence applies (the dialog copy differs by playlist type). */
    enum class Kind { STALKER, XTREAM, M3U }

    fun kindOf(existing: XtreamAccount): Kind = when (existing.sourceType) {
        SOURCE_TYPE_STALKER -> Kind.STALKER
        SOURCE_TYPE_M3U_URL -> Kind.M3U
        else -> Kind.XTREAM
    }

    private const val M3U_FILE_PREFIX = "m3u_file|"
}
