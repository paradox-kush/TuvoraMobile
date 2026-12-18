package com.nuvio.app.core.sources

/**
 * B331 (Apple TV pass 2026-12-11): which device-source engine serves the current sign-in state.
 *
 * The engine was cached under its STORAGE key alone (`device-sources:<backend>:<user|guest>`). A guest who is
 * local-only and a guest whose sign-in state was still loading share that key, so an engine built during start-up
 * (localOnly = false) kept serving a local-only session. When the saved choices could not be read, the screen
 * offered "Start local setup again" (the session IS local-only) and the cached engine refused it every time
 * (`check(localOnly)`): a setup screen with no way past it. The cache key now includes the mode; the storage key is
 * unchanged, so saved choices stay where they were.
 */
internal object DeviceSourceEngineKey {
    /** Where this sign-in's device choices are stored. Unchanged from before B331. */
    fun storage(backend: String, userId: String?): String = "device-sources:$backend:${userId ?: "guest"}"

    /** Which cached engine serves this state: a change of local-only mode builds a fresh engine. */
    fun cache(storageKey: String, localOnly: Boolean): String = "$storageKey|local=$localOnly"
}
