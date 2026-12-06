import TuvoraCore

/// DR-40: where a saved playlist leaves the user. Adding (by hand or with a setup code) lands on that
/// playlist's Live TV tab so the next step is picking a channel; editing returns to where it started.
enum AfterSaveDestination: Equatable {
    case liveTv(accountId: String)
    case back

    /// A by-hand save. The new playlist is the id present after the save and absent before it.
    static func forSave(editing: Bool, idsBefore: [String], idsAfter: [String]) -> AfterSaveDestination {
        guard !editing else { return .back }
        let known = Set(idsBefore)
        if let added = idsAfter.first(where: { !known.contains($0) }) { return .liveTv(accountId: added) }
        return .back
    }

    /// The setup-code finish: the finished key names the playlist (nil: nothing to open).
    static func forSetupCode(openKey: String?) -> AfterSaveDestination {
        guard let key = openKey, !key.isEmpty else { return .back }
        return .liveTv(accountId: key)
    }

    /// Opens the destination's Live TV: the IPTV tab, that playlist selected, the Live TV section.
    @MainActor func openLiveTvIfNeeded() {
        guard case .liveTv(let id) = self else { return }
        TvIptvBrowse.shared.selectPlaylist(accountId: id)
        TvIptvBrowse.shared.open(section: .live)
        DeepLinkCenter.shared.openIptvTab = true
    }
}
