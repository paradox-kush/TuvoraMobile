package com.nuvio.app.core.contracts

/**
 * A playlist could not answer a title lookup because its catalog has not landed on this device yet
 * (still downloading, or the panel cut it off). Shown as "still loading", never as "no streams":
 * a failure is never "empty" (bounded-load rule).
 */
class IptvCatalogPendingException(val playlistName: String) :
    IllegalStateException("$playlistName is still loading its catalog")

/**
 * A playlist could not answer a title lookup because its catalog download FAILED and is held off by the
 * failure backoff: it will not land on its own. Shown as a failed playlist with Retry, never as "still
 * loading" (support report 12-16) and never as "no streams".
 */
class IptvCatalogFailedException(val playlistName: String) :
    IllegalStateException("$playlistName couldn't load its catalog")
