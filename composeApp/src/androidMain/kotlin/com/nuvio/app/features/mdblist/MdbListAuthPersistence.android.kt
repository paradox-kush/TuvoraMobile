package com.nuvio.app.features.mdblist

import android.content.Context
import com.nuvio.app.core.storage.ProtectedPreferenceStore

internal actual object PlatformMdbListAuthPersistence : MdbListAuthPersistence {
    private const val keyAlias = "com.nuvio.media.mdblist.credentials.v1"
    private var store: ProtectedPreferenceStore? = null

    fun initialize(context: Context) {
        val app = context.applicationContext
        store = ProtectedPreferenceStore(
            preferences = app.getSharedPreferences("nuvio_mdblist_auth", Context.MODE_PRIVATE),
            health = app.getSharedPreferences("keystore_health", Context.MODE_PRIVATE),
            storeName = "mdblist",
            keyAlias = keyAlias,
        )
    }

    actual override fun read(profileId: Int): String? = store?.read("profile.$profileId")

    actual override fun write(profileId: Int, value: String?) {
        store?.write("profile.$profileId", value)
    }

    actual override fun clear() {
        store?.clear()
    }
}
