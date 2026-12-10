package com.nuvio.app.arch

/**
 * Design-system ratchet baseline (DR-29, FORK-FIX-PLAN.md "The ratchet"): the fork's own uses of
 * raw Material components, frozen per file and category on 3db227f0b against upstream 322f59447.
 * Key: "<repo path>|<category>"; value: the fork's occurrences beyond upstream's own count.
 *
 * It ONLY SHRINKS. [DesignArchitectureTest] fails when a count goes up AND when a file is below its
 * line here, so the lane that fixes a file lowers or deletes its line in the same commit.
 * Never add or raise a line to silence the rule: use upstream's component instead.
 */
object DesignBaseline {
    val counts: Map<String, Int> = mapOf(
        // unassigned
        "composeApp/src/commonMain/kotlin/com/nuvio/app/features/auth/AuthTermsAcknowledgement.kt|Toggle" to 1,
    )
}
