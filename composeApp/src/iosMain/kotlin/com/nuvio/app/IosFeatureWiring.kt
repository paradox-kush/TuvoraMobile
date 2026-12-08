package com.nuvio.app

/**
 * The iOS half of the composition root, twin of AndroidFeatureWiring: it names the phone Ask platform so
 * MainViewController (an upstream file) never references the fork feature (ArchitectureTest R2b).
 * Excluded from Apple TV (tvosCore), which wires its own Ask.
 */
fun registerIosFeatureContributions() =
    registerFeatureContributions(com.nuvio.app.features.assistant.api.createIosPhoneAskPlatform())
