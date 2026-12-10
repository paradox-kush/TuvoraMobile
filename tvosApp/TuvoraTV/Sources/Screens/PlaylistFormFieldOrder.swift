import Foundation

/// The Add / Edit Playlist form's text fields in on-screen order, and what the keyboard's return key does
/// on each. Next moves to the following field; only the last field (or the Add Playlist button) adds the
/// playlist. Before this, every field submitted, so Next on Password added the playlist before the
/// optional Name, User-Agent and EPG fields were reached (filming pass, 2026-12-07).
enum PlaylistFormField: String, CaseIterable {
    case playlistUrl, server, username, password, m3uUrl, userAgent, name
    case portalUrl, macAddress, stalkerUsername, stalkerPassword, serialNumber
    case deviceId, deviceId2, signature, stbModel, hwVersion
    case epgUrl

    /// The accessibility identifier UITests find the field by.
    var accessibilityId: String { "playlist.field.\(rawValue)" }
}

enum PlaylistFormFieldOrder {
    enum ReturnAction: Equatable {
        case focus(PlaylistFormField)
        case submit
    }

    /// The text fields shown for this source, top to bottom. Rows between them (Randomize MAC, Advanced,
    /// backup servers, chips) are not text fields and are stepped over.
    static func fields(sourceType: String, pasteLink: Bool, identityOpen: Bool, showsDeviceIdFields: Bool) -> [PlaylistFormField] {
        var source: [PlaylistFormField]
        switch sourceType {
        case "m3u_url": source = [.m3uUrl, .userAgent, .name]
        case "m3u_file": source = []
        case "stalker":
            source = [.portalUrl, .macAddress]
            if identityOpen {
                source += [.stalkerUsername, .stalkerPassword, .serialNumber]
                if showsDeviceIdFields { source += [.deviceId, .deviceId2] }
                source += [.signature, .stbModel, .hwVersion]
            }
        default: source = pasteLink ? [.playlistUrl] : [.server, .username, .password, .name, .userAgent]
        }
        return source + [.epgUrl]
    }

    /// Return on [field]: the next field in [fields], or submit on the last one.
    static func afterReturn(on field: PlaylistFormField, in fields: [PlaylistFormField]) -> ReturnAction {
        guard let i = fields.firstIndex(of: field), i + 1 < fields.count else { return .submit }
        return .focus(fields[i + 1])
    }
}
