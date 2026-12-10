package com.nuvio.app.features.calendar

/**
 * Fork: the iOS native-toolbar month/agenda toggle for upstream's episode calendar page (`EpisodeScheduleRoute`).
 *
 * Swift cannot name upstream's `CalendarRepository` / `CalendarViewMode` reliably here: the fork Calendar has public
 * types with the same simple names (features/calendar/internal), so the Objective-C export mangles one of each pair.
 * This facade has a unique name and only forwards to upstream's repository.
 */
object EpisodeScheduleToolbar {
    /** Whether the page is showing the agenda (the button then offers the month). */
    fun showsAgenda(): Boolean = CalendarRepository.viewMode() == CalendarViewMode.AGENDA

    /** Flips month and agenda; returns whether the agenda is now shown. */
    fun toggle(): Boolean = CalendarRepository.toggleViewMode() == CalendarViewMode.AGENDA
}
