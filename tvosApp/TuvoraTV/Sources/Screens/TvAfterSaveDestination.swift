import TuvoraCore

/// DR-40: where a saved playlist leaves the user. Adding (by hand or with a setup code) lands on that
/// playlist's Live TV tab so the next step is picking a channel; editing returns to where it started.
enum TvAfterSaveDestination: Equatable {
    case liveTv(accountId: String)
    case back

    /// A by-hand save. The new playlist is the id present after the save and absent before it.
    static func forSave(editing: Bool, idsBefore: [String], idsAfter: [String]) -> TvAfterSaveDestination {
        guard !editing else { return .back }
        let known = Set(idsBefore)
        if let added = idsAfter.first(where: { !known.contains($0) }) { return .liveTv(accountId: added) }
        return .back
    }

    /// The setup-code finish: the finished key names the playlist (nil: nothing to open).
    static func forSetupCode(openKey: String?) -> TvAfterSaveDestination {
        guard let key = openKey, !key.isEmpty else { return .back }
        return .liveTv(accountId: key)
    }

    /// Opens the destination's Live TV: waits (bounded) until the playlist is in the hub, then selects it,
    /// picks the Live TV section and switches to the IPTV tab.
    @MainActor func openLiveTvIfNeeded() {
        guard case .liveTv(let id) = self else { return }
        Task { @MainActor in
            var waited = 0
            while true {
                let ids = TvIptvBrowse.shared.state.value.accounts.map(\.id)
                switch HubSelectionWait.decide(hubAccountIds: ids, target: id, waitedMs: waited) {
                case .select:
                    TvIptvBrowse.shared.selectPlaylist(accountId: id)
                    TvIptvBrowse.shared.open(section: .live)
                    DeepLinkCenter.shared.openIptvTab = true
                    return
                case .giveUp:
                    // Not in the hub in time: still land on IPTV (Live TV), on whichever playlist it holds.
                    TvIptvBrowse.shared.open(section: .live)
                    DeepLinkCenter.shared.openIptvTab = true
                    return
                case .wait:
                    try? await Task.sleep(nanoseconds: UInt64(HubSelectionWait.pollMs) * 1_000_000)
                    waited += HubSelectionWait.pollMs
                }
            }
        }
    }
}

/// Whether the hub knows the new playlist yet (a setup-code key can arrive before the hub's accounts do).
enum HubSelectionWait {
    enum Decision: Equatable { case select, wait, giveUp }
    static let pollMs = 250
    static let limitMs = 8_000

    static func decide(hubAccountIds: [String], target: String, waitedMs: Int) -> Decision {
        if hubAccountIds.contains(target) { return .select }
        return waitedMs >= limitMs ? .giveUp : .wait
    }
}
