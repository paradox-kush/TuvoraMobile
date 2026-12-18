package com.nuvio.app.core.foreground

/** ServiceInfo keeps its type in a private field (getForegroundServiceType() only); tests set it reflectively. */
internal fun android.content.pm.ServiceInfo.setForegroundTypeForTest(type: Int) {
    val field = android.content.pm.ServiceInfo::class.java.declaredFields
        .first { it.name == "mForegroundServiceType" || it.name == "foregroundServiceType" }
    field.isAccessible = true
    field.setInt(this, type)
}
