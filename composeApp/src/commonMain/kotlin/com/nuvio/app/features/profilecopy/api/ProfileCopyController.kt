package com.nuvio.app.features.profilecopy.api

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What the Copy Settings dialog shows. Null [target] = closed. */
data class ProfileCopyUiState(
    val target: ProfileCopyCandidate? = null,
    val sources: List<ProfileCopyCandidate> = emptyList(),
    val selectedSourceId: Int? = null,
    val copyApiKeys: Boolean = false,
    val isCopying: Boolean = false,
    val failure: ProfileCopyFailure? = null,
    /** Set once after a copy landed (source name, target name); the screen shows it and calls [ProfileCopyController.consumeSuccess]. */
    val copied: Pair<String, String>? = null,
) {
    val isOpen: Boolean get() = target != null
    val canCopy: Boolean get() = target != null && selectedSourceId != null && !isCopying
}

/**
 * State holder for the Copy Settings dialog (no I/O of its own: the copy goes through [copier]).
 * The wait is bounded: a copy that has not answered within [deadlineMs] ends as [ProfileCopyFailure.TimedOut]
 * with Retry, so "Copying…" can never spin forever. A failure is re-asked only by the user (Retry).
 */
class ProfileCopyController(
    private val scope: CoroutineScope,
    private val copier: ProfileSettingsCopier,
    private val deadlineMs: Long = COPY_DEADLINE_MS,
) {
    private val _state = MutableStateFlow(ProfileCopyUiState())
    val state: StateFlow<ProfileCopyUiState> = _state.asStateFlow()
    private var job: Job? = null

    /** Opens the dialog for [target]; sources are every other profile, the primary preselected (NuvioTV). */
    fun open(target: ProfileCopyCandidate, profiles: List<ProfileCopyCandidate>) {
        if (_state.value.isCopying) return
        val sources = ProfileCopyChoices.sources(target.profileId, profiles)
        _state.value = ProfileCopyUiState(
            target = target,
            sources = sources,
            selectedSourceId = ProfileCopyChoices.defaultSource(sources),
        )
    }

    fun selectSource(profileId: Int) {
        _state.update { s ->
            if (s.isCopying || s.sources.none { it.profileId == profileId }) s
            else s.copy(selectedSourceId = profileId, failure = null)
        }
    }

    fun toggleApiKeys() {
        _state.update { s -> if (s.isCopying) s else s.copy(copyApiKeys = !s.copyApiKeys) }
    }

    /** Copy (first press) or Retry (after a failure): same action. */
    fun confirm() {
        val s = _state.value
        if (!s.canCopy) return
        val target = s.target ?: return
        val sourceId = s.selectedSourceId ?: return
        val sourceName = s.sources.firstOrNull { it.profileId == sourceId }?.name.orEmpty()
        _state.value = s.copy(isCopying = true, failure = null)
        job = scope.launch {
            val result = withTimeoutOrNull(deadlineMs) {
                copier.copy(ProfileCopyRequest(sourceId, target.profileId, s.copyApiKeys))
            } ?: ProfileCopyResult.Failed(ProfileCopyFailure.TimedOut)
            _state.update { current ->
                when (result) {
                    ProfileCopyResult.Copied -> ProfileCopyUiState(copied = sourceName to target.name)
                    is ProfileCopyResult.Failed -> current.copy(isCopying = false, failure = result.reason)
                }
            }
        }
    }

    /** Cancel / back: ignored while a copy is running (NuvioTV disables Cancel then too). */
    fun dismiss() {
        if (_state.value.isCopying) return
        _state.update { it.copy(target = null, sources = emptyList(), selectedSourceId = null, failure = null) }
    }

    fun consumeSuccess() {
        _state.update { it.copy(copied = null) }
    }

    companion object {
        const val COPY_DEADLINE_MS = 45_000L
    }
}

/** Pure choices for the dialog. */
object ProfileCopyChoices {
    /** Every profile except the target, primary first, then by id. */
    fun sources(targetProfileId: Int, profiles: List<ProfileCopyCandidate>): List<ProfileCopyCandidate> =
        profiles.filter { it.profileId != targetProfileId }
            .distinctBy { it.profileId }
            .sortedWith(compareByDescending<ProfileCopyCandidate> { it.isPrimary }.thenBy { it.profileId })

    /** NuvioTV: the primary profile, else the first other profile; null when there is none. */
    fun defaultSource(sources: List<ProfileCopyCandidate>): Int? =
        (sources.firstOrNull { it.isPrimary } ?: sources.firstOrNull())?.profileId

    /** The entry point appears only when there is another profile to copy from. */
    fun canOffer(targetProfileId: Int, profiles: List<ProfileCopyCandidate>): Boolean =
        profiles.any { it.profileId != targetProfileId }
}
