package com.nuvio.app.features.assistant.api

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import com.nuvio.app.features.assistant.connection.api.createAndroidAssistantPrefs
import com.nuvio.app.features.assistant.connection.api.createAndroidChatGptConnection
import com.nuvio.app.features.assistant.connection.api.createAndroidChatHistoryStore
import com.nuvio.app.features.assistant.connection.api.createAndroidSignerAuthorization
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Android's half of the phone Ask: the sign-in (Custom Tab + loopback in a short foreground service, Keystore), the
 * on-device stores and the TV signer, built once at process start and handed to `registerFeatureContributions`.
 * Nothing here runs until Ask is opened (every factory is lazy in use).
 */
fun createAndroidPhoneAskPlatform(app: Application): PhoneAskPlatform {
    val activity = ResumedActivity.install(app)
    return PhoneAskPlatform(
        connection = createAndroidChatGptConnection(app, activity::current),
        // No client-wide read/call limit: OkHttp's 10 s read default would cut a slow tools call; each call sets its own.
        toolsHttp = HttpClient(OkHttp) {
            engine { config { readTimeout(0, TimeUnit.MILLISECONDS); callTimeout(0, TimeUnit.MILLISECONDS) } }
            install(HttpTimeout) { connectTimeoutMillis = 30_000 }
            expectSuccess = false
        },
        history = createAndroidChatHistoryStore(app),
        prefs = { profileId -> createAndroidAssistantPrefs(app, profileId) },
        signer = { relay -> createAndroidSignerAuthorization(app, activity::current, relay) },
        openInBrowser = { url -> openInBrowser(app, activity.current(), url) },
        regionCode = { Locale.getDefault().country.takeIf { it.isNotBlank() } },
    )
}

private fun openInBrowser(app: Application, activity: Activity?, url: String) {
    if (!url.startsWith("https://")) return
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
    runCatching {
        if (activity != null) activity.startActivity(intent) else app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** The Activity in front, if any (weakly held): the Custom Tab and the foreground-service start want a visible one. */
private class ResumedActivity private constructor() : Application.ActivityLifecycleCallbacks {
    @Volatile private var ref: WeakReference<Activity>? = null

    fun current(): Activity? = ref?.get()

    override fun onActivityResumed(activity: Activity) { ref = WeakReference(activity) }
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityStarted(activity: Activity) {}
    override fun onActivityStopped(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) { if (ref?.get() === activity) ref = null }

    companion object {
        fun install(app: Application): ResumedActivity = ResumedActivity().also(app::registerActivityLifecycleCallbacks)
    }
}
