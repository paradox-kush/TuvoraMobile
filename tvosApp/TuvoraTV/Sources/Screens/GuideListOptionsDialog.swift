import SwiftUI
import TuvoraCore

/// F32 + F3: the guide's "Sort & filter" dialog: channel sort, category sort, then the quick filters this
/// playlist can offer. Every choice goes through TvLiveListOptions into the synced overlay row the phone,
/// desktop and Android TV read, so a choice made here sorts the guide on every device. The dialog stays
/// open while the viewer picks (each press re-reads the options); Done or Menu closes it.
struct GuideListOptionsDialog: View {
    let lineup: [LiveGuideChannel]
    let guideCovered: TvGuideCoverage?
    let onClose: () -> Void
    @Environment(\.nuvio) private var colors
    /// Bumped after each choice: the options are read fresh from the shared state on the next render.
    @State private var tick = 0

    var body: some View {
        let _ = tick
        let options = TvLiveListOptions.shared
        let filters = options.filterOptions(lineup: lineup, guideCovered: guideCovered)
        ZStack {
            Color.black.opacity(0.6).ignoresSafeArea()
            NuvioDialog(title: "Sort & filter",
                        subtitle: "Applies to this profile on all your devices.",
                        width: dp(520)) {
                sectionLabel("Sort channels")
                ForEach(options.channelSortOptions(), id: \.id) { option in
                    choice(option, id: "guide.listOptions.channels.\(option.id)") { options.setChannelSort(id: option.id) }
                }
                sectionLabel("Sort categories")
                ForEach(options.categorySortOptions(), id: \.id) { option in
                    choice(option, id: "guide.listOptions.categories.\(option.id)") { options.setCategorySort(id: option.id) }
                }
                if !filters.isEmpty {
                    sectionLabel("Show only")
                    ForEach(filters, id: \.id) { option in
                        choice(option, id: "guide.listOptions.filter.\(option.id)") { options.toggleFilter(id: option.id) }
                    }
                }
                SettingsDialogButton(title: "Done", primary: true, fullWidth: true, initialFocus: true, action: onClose)
                    .accessibilityIdentifier("guide.listOptions.done")
            }
            .focusSection()
        }
        .onExitCommand(perform: onClose)
    }

    private func sectionLabel(_ title: String) -> some View {
        Text(ui: title).font(NuvioType.labelMedium).foregroundStyle(colors.textSecondary)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.top, dp(4))
    }

    /// A choice row: a check mark names the current sort / an active filter (state never rides on colour alone).
    private func choice(_ option: TvListOption, id: String, action: @escaping () -> Void) -> some View {
        SettingsDialogButton(title: option.selected ? "\u{2713}  \(option.label)" : option.label, fullWidth: true) {
            action()
            tick += 1
        }
        .accessibilityIdentifier(id)
        .accessibilityAddTraits(option.selected ? .isSelected : [])
    }
}
