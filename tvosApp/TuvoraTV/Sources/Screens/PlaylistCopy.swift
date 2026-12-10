/// DR-41: IPTV is the section, Live TV is the tab, and what a user adds is a playlist. Never "provider",
/// "account" or "source" for a playlist in fork copy. (A sentence about the company that sells the service
/// may still say "provider"; those are not here.)
enum PlaylistCopy {
    static let settingsSubtitle = "Paste your IPTV portal or M3U URL to add a playlist."
    static let addRowTitle = "Add playlist"
    static let formSubtitleEdit = "Update this playlist and its options"
    static let formSubtitleAdd = "Add a playlist and choose its options"
    static let integrationsSubtitle = "Add a playlist by URL"
    static let showIptvFirst = "Show IPTV playlists first"
    static let typeLabel = "Playlist Type"
    static let noSeries = "This playlist has no series"
    static let noMovies = "This playlist has no movies"
    static let noLive = "This playlist has no live channels"
    static let emptyCategory = "This category is empty in your playlist."
    static let sportsLoadFailed = "Couldn't load channels from your playlists. Please try again."

    static var all: [String] {
        [settingsSubtitle, addRowTitle, formSubtitleEdit, formSubtitleAdd, integrationsSubtitle, showIptvFirst, typeLabel,
         noSeries, noMovies, noLive, emptyCategory, sportsLoadFailed]
    }
}
