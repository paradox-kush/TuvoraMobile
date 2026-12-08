package com.nuvio.app.features.assistant.api

import com.nuvio.app.core.contracts.AskSurfaceHost
import com.nuvio.app.features.assistant.internal.phone.AskSurfaceHostImpl

/** The phone and tablet Ask surface (sheet on phones, end panel on tablets), registered as the shell's [AskSurfaceHost]. */
object PhoneAskFeature {
    fun createSurface(dependencies: PhoneAskDependencies): AskSurfaceHost = AskSurfaceHostImpl(dependencies)
}
