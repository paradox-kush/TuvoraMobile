package com.nuvio.app.features.mdblist

import kotlin.test.Test
import kotlin.test.assertEquals

class MdbListRatingsHintTest {
    @Test
    fun `key saved but ratings off shows the hint`() {
        assertEquals(true, MdbListRatingsHint.showsRatingsOffHint(MdbListSettings(apiKey = "k")))
    }

    @Test
    fun `no credentials or ratings on shows no hint`() {
        assertEquals(false, MdbListRatingsHint.showsRatingsOffHint(MdbListSettings()), "no key: the credentials row already explains")
        assertEquals(false, MdbListRatingsHint.showsRatingsOffHint(MdbListSettings(apiKey = "k", enabled = true)))
    }
}
