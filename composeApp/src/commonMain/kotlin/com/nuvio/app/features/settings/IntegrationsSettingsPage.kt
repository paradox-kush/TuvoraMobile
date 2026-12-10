package com.nuvio.app.features.settings

import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.lazy.LazyListScope
import com.nuvio.app.core.build.AppFeaturePolicy
import nuvio.composeapp.generated.resources.compose_settings_page_debrid
import nuvio.composeapp.generated.resources.compose_settings_page_iptv
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.compose_settings_page_mdblist_ratings
import nuvio.composeapp.generated.resources.compose_settings_page_tmdb_enrichment
import nuvio.composeapp.generated.resources.ms_settings_integrations_description
import nuvio.composeapp.generated.resources.ms_settings_page_servers
import nuvio.composeapp.generated.resources.settings_integrations_mdblist_description
import nuvio.composeapp.generated.resources.settings_integrations_debrid_description
import nuvio.composeapp.generated.resources.settings_integrations_section_title
import nuvio.composeapp.generated.resources.settings_integrations_tmdb_description
import nuvio.composeapp.generated.resources.compose_settings_page_usenet
import nuvio.composeapp.generated.resources.settings_integrations_usenet_description
import com.nuvio.app.features.usenet.UsenetRepository
import org.jetbrains.compose.resources.stringResource

internal fun LazyListScope.integrationsContent(
    isTablet: Boolean,
    onTmdbClick: () -> Unit,
    onMdbListClick: () -> Unit,
    onDebridClick: () -> Unit,
    onIptvClick: () -> Unit,
    onUsenetClick: () -> Unit,
    /** Null when no media-server feature is registered: the row is simply absent. */
    onMediaServersClick: (() -> Unit)? = null,
) {
    item {
        SettingsSection(
            title = stringResource(Res.string.settings_integrations_section_title),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                SettingsNavigationRow(
                    title = stringResource(Res.string.compose_settings_page_tmdb_enrichment),
                    description = stringResource(Res.string.settings_integrations_tmdb_description),
                    iconPainter = integrationLogoPainter(IntegrationLogo.Tmdb),
                    isTablet = isTablet,
                    onClick = onTmdbClick,
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsNavigationRow(
                    title = stringResource(Res.string.compose_settings_page_mdblist_ratings),
                    description = stringResource(Res.string.settings_integrations_mdblist_description),
                    iconPainter = integrationLogoPainter(IntegrationLogo.MdbList),
                    isTablet = isTablet,
                    onClick = onMdbListClick,
                )
                // Store builds ship without debrid (AppFeaturePolicy.debridEnabled) — skip the row.
                if (AppFeaturePolicy.debridEnabled) {
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsNavigationRow(
                        title = stringResource(Res.string.compose_settings_page_debrid),
                        description = stringResource(Res.string.settings_integrations_debrid_description),
                        isTablet = isTablet,
                        onClick = onDebridClick,
                    )
                }
                // Directly after Debrid, where NuvioTV lists it (store builds: usenetEnabled=false hides it).
                if (UsenetRepository.isSupported) {
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsNavigationRow(
                        title = stringResource(Res.string.compose_settings_page_usenet),
                        description = stringResource(Res.string.settings_integrations_usenet_description),
                        isTablet = isTablet,
                        onClick = onUsenetClick,
                    )
                }
                SettingsGroupDivider(isTablet = isTablet)
                SettingsNavigationRow(
                    title = stringResource(Res.string.compose_settings_page_iptv),
                    description = "Live TV, movies & series from your Xtream, M3U or Stalker playlists",
                    isTablet = isTablet,
                    onClick = onIptvClick,
                )
                if (onMediaServersClick != null) {
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsNavigationRow(
                        title = stringResource(Res.string.ms_settings_page_servers),
                        description = stringResource(Res.string.ms_settings_integrations_description),
                        isTablet = isTablet,
                        onClick = onMediaServersClick,
                    )
                }
            }
        }
    }
    // Fork: Settings › Assistant. Opens Ask on its settings page (ChatGPT connection, chats, watch-history sharing).
    // Absent where Ask is unavailable (kids profile, self-hosted backend, or no surface registered).
    item {
        val ask = androidx.compose.runtime.remember { com.nuvio.app.core.contracts.AskSurfaceAccess.current() }
        if (ask != null) {
            val available by ask.available.collectAsStateWithLifecycle()
            if (available) {
                SettingsGroup(isTablet = isTablet) {
                    SettingsNavigationRow(
                        title = "Assistant",
                        description = "Ask: ChatGPT connection, chats and what it uses",
                        isTablet = isTablet,
                        onClick = ask::openSettings,
                    )
                }
            }
        }
    }
}
