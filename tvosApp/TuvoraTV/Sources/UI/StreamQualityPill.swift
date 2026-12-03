import SwiftUI

/// F61 / S3a (StreamQualityBadge.kt): a live channel's learned quality (`FHD 50`) as a small outlined pill — outlined so it
/// never competes with the filled LIVE / REC badges. The text comes from tvosCore (TvLiveGuide.qualityLabels /
/// qualityLabel): learned when the channel last played on this Apple TV, or by Recheck. Nothing when unknown.
struct StreamQualityPill: View {
    let label: String?
    @Environment(\.nuvio) private var colors

    var body: some View {
        if let label {
            Text(label)
                .font(NuvioType.inter(10, .bold))
                .foregroundStyle(colors.textSecondary)
                .lineLimit(1)
                .fixedSize()
                .padding(.horizontal, dp(4))
                .overlay(RoundedRectangle(cornerRadius: dp(3)).stroke(colors.textSecondary.opacity(0.7), lineWidth: 1))
                .accessibilityLabel("Stream quality \(label), measured when last played")
        }
    }
}
