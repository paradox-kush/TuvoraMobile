package com.nuvio.app.core.ui

internal actual fun isLiquidGlassNativeTabBarSupported(): Boolean = false

internal actual fun publishLiquidGlassNativeTabBarEnabled(enabled: Boolean) = Unit

internal actual fun publishNativeTabBarVisible(visible: Boolean) = Unit

internal actual fun publishNativeSelectedTab(tabName: String) = Unit

internal actual fun publishNativeTabAccentColor(hexColor: String) = Unit

// No system tab bar on Android: the Compose bars read PhoneNavPolicy directly.
internal actual fun publishNativeTabBarLayout(items: String) = Unit

internal actual fun publishNativeAskTip(visible: Boolean) = Unit

internal actual fun publishNativeTabTitles(
    home: String,
    search: String,
    library: String,
    iptv: String,
    sports: String,
    profile: String,
) = Unit

internal actual fun publishNativeProfileTabIcon(
    name: String?,
    avatarColorHex: String?,
    avatarImageUrl: String?,
    avatarBackgroundColorHex: String?,
) = Unit
