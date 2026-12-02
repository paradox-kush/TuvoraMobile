package com.nuvio.app.core.db

/**
 * True when the calling thread is the platform's UI/main thread. Used ONLY to label a slow database
 * operation ([DbGate]) with whether the user's UI thread was the one waiting on it; never for control flow.
 */
internal expect fun isMainThread(): Boolean
