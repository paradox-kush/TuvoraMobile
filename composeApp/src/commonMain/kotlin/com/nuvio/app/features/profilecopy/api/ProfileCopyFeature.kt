package com.nuvio.app.features.profilecopy.api

import com.nuvio.app.features.profilecopy.internal.SupabaseProfileSettingsCopier

/** Entry for the composition root: registers the account-backed copier as the [ProfileSettingsCopier] port. */
object ProfileCopyFeature {
    fun install() {
        ProfileSettingsCopyAccess.register(SupabaseProfileSettingsCopier())
    }
}
