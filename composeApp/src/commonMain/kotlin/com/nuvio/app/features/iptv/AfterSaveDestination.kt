package com.nuvio.app.features.iptv

/** Where a finished Add/Edit playlist form sends the person (DR-40). */
sealed interface AfterSaveDestination {
    /** Back to the playlist list the form was opened from (today's behaviour, kept for an edit). */
    data object BackToList : AfterSaveDestination

    /** The saved playlist's Live TV tab, so the next step is picking a channel. */
    data class LiveTv(val accountId: String) : AfterSaveDestination

    companion object {
        /**
         * An ADD lands on the new playlist's Live TV; an EDIT, or an add whose new id cannot be told
         * (a re-save of an existing playlist), returns to the list.
         */
        fun forSave(editing: Boolean, addedAccountId: String?): AfterSaveDestination =
            if (editing || addedAccountId == null) BackToList else LiveTv(addedAccountId)

        /** The playlist an add created: the one id present after the save and not before it. */
        fun addedId(before: Set<String>, after: List<String>): String? = after.firstOrNull { it !in before }
    }
}
