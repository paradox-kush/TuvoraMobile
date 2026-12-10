package com.nuvio.app.features.servers

import android.content.Context
import com.nuvio.app.core.storage.ProtectedPreferenceStore

internal actual object ServerStorage {
    private const val keyAlias = "com.nuvio.media.servers.credentials.v1"
    private var store: ProtectedPreferenceStore? = null

    fun initialize(context: Context) {
        val app = context.applicationContext
        store = ProtectedPreferenceStore(
            preferences = app.getSharedPreferences("nuvio_servers", Context.MODE_PRIVATE),
            health = app.getSharedPreferences("keystore_health", Context.MODE_PRIVATE),
            storeName = "servers",
            keyAlias = keyAlias,
        )
    }

    actual fun read(key: String): String? = store?.read(key)

    actual fun write(key: String, value: String?) {
        store?.write(key, value)
    }

    actual fun clear() {
        store?.clear()
    }
}
