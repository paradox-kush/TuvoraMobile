import SwiftUI
import UIKit
import TuvoraCore

/// A dialog-shaped panel screen: the intro, the plan notice, a connect failure, "ChatGPT signed you out", and the two
/// plain confirms (DR-48). Buttons and their focus come from `TvAskSheet`.
struct AskSheetView: View {
    let sheet: TvAskSheet
    let perform: (TvAskAction) -> Void
    @Environment(\.nuvio) private var colors

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: dp(14)) {
                Text(ui: sheet.title).font(NuvioType.titleLarge).foregroundStyle(colors.textPrimary)
                if let body = sheet.body {
                    Text(ui: body).font(NuvioType.bodyMedium).foregroundStyle(colors.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                ForEach(Array(sheet.points.enumerated()), id: \.offset) { _, point in
                    HStack(alignment: .top, spacing: dp(8)) {
                        Text("•").foregroundStyle(colors.textSecondary)
                        Text(ui: point).font(NuvioType.bodyMedium).foregroundStyle(colors.textSecondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                AskButtonRow(buttons: sheet.buttons, perform: perform).padding(.top, dp(8))
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .scrollClipDisabled()
    }
}

/// "Connect your ChatGPT plan" (kit K3 "Connect on a TV", PAIRING_CONTRACT §4/§5): QR, the 4-character code, this
/// TV's name and the countdown. The pairing runs in `.task(id:)`, so it lives exactly while this screen is up;
/// leaving cancels it (and the relay row). New code / Retry start a fresh one. Close is focused while waiting.
struct AskPairingView: View {
    @State private var frame: TvPairingUi?
    @State private var attempt = 0
    @State private var now = Date()
    @Environment(\.nuvio) private var colors
    private let copy = TvAskCopy.shared

    var body: some View {
        VStack(alignment: .leading, spacing: dp(14)) {
            Text(ui: copy.PAIRING_TITLE).font(NuvioType.titleLarge).foregroundStyle(colors.textPrimary)
            content
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .task(id: attempt) {
            frame = nil
            try? await TvAsk.shared.pair(tvLabel: UIDevice.current.name) { next in
                // The session reports from Kotlin's threads; the frame belongs to the main actor.
                DispatchQueue.main.async { frame = next }
            }
        }
        // The countdown's own clock (display only; the stop decision is the session's, on the monotonic clock).
        .task(id: frame?.step == .waiting) {
            guard frame?.step == .waiting else { return }
            while !Task.isCancelled {
                now = Date()
                try? await Task.sleep(nanoseconds: 1_000_000_000)
            }
        }
    }

    @ViewBuilder
    private var content: some View {
        switch frame?.step {
        case .waiting?:
            waiting
        case .expired?:
            notice(title: nil, body: copy.PAIRING_EXPIRED, retry: copy.PAIRING_NEW_CODE)
        case .lostTouch?:
            notice(title: copy.PAIRING_LOST_TITLE, body: copy.PAIRING_LOST_BODY, retry: copy.RETRY)
        case .createFailed?:
            notice(
                title: copy.PAIRING_CREATE_FAILED_TITLE,
                body: frame?.createRefusal.map { copy.pairingCreateFailed(reason: $0) } ?? copy.PAIRING_LOST_BODY,
                retry: copy.RETRY
            )
        case .connecting?, .finished?:
            busy(copy.PAIRING_CONNECTING, detail: copy.PAIRING_CONNECTING_BODY)
        default:
            busy(copy.PAIRING_PREPARING, detail: nil)
        }
    }

    private var waiting: some View {
        VStack(alignment: .leading, spacing: dp(14)) {
            HStack(alignment: .top, spacing: dp(20)) {
                if let link = frame?.link, let image = QrHandOffDialog.qrImage(link) {
                    Image(uiImage: image).interpolation(.none).resizable()
                        .frame(width: dp(180), height: dp(180))
                        .padding(dp(10))
                        .background(RoundedRectangle(cornerRadius: dp(8)).fill(Color.white))
                        .accessibilityLabel(copy.PAIRING_TITLE)
                }
                VStack(alignment: .leading, spacing: dp(8)) {
                    ForEach(Array(copy.PAIRING_STEPS.enumerated()), id: \.offset) { i, step in
                        Text(ui: "\(i + 1). \(step)").font(NuvioType.bodyMedium).foregroundStyle(colors.textSecondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
            }
            if let code = frame?.code {
                Text(ui: copy.pairingCode(code: code)).font(NuvioType.inter(28, .bold)).tracking(dp(3)).foregroundStyle(colors.textPrimary)
            }
            if let name = frame?.tvName, !name.isEmpty {
                Text(ui: name).font(NuvioType.labelMedium).foregroundStyle(colors.textTertiary)
            }
            if let expires = frame?.expiresAtMs?.int64Value {
                HStack(spacing: dp(8)) {
                    ProgressView().scaleEffect(0.6)
                    Text(ui: copy.goodFor(secondsLeft: (expires - Int64(now.timeIntervalSince1970 * 1000)) / 1000))
                        .font(NuvioType.bodySmall).foregroundStyle(colors.textSecondary)
                }
            }
            SettingsDialogButton(title: copy.CLOSE, initialFocus: true) { TvAsk.shared.leavePairing() }
                .accessibilityIdentifier("ask.pairing.close")
        }
    }

    /// A screen-local ending: what happened, Retry / New code (focused) and Close. Never drawn as waiting.
    private func notice(title: String?, body: String, retry: String) -> some View {
        VStack(alignment: .leading, spacing: dp(12)) {
            if let title { Text(ui: title).font(NuvioType.titleMedium).foregroundStyle(colors.textPrimary) }
            Text(ui: body).font(NuvioType.bodyMedium).foregroundStyle(colors.textSecondary).fixedSize(horizontal: false, vertical: true)
            HStack(spacing: dp(8)) {
                SettingsDialogButton(title: retry, primary: true, initialFocus: true) { attempt += 1 }
                SettingsDialogButton(title: copy.CLOSE) { TvAsk.shared.leavePairing() }
            }
        }
    }

    private func busy(_ line: String, detail: String?) -> some View {
        VStack(alignment: .leading, spacing: dp(8)) {
            HStack(spacing: dp(10)) {
                ProgressView().scaleEffect(0.7)
                Text(ui: line).font(NuvioType.bodyLarge).foregroundStyle(colors.textPrimary)
            }
            if let detail { Text(ui: detail).font(NuvioType.bodySmall).foregroundStyle(colors.textSecondary) }
            // Leaving is always possible, even mid-check (the session's own deadlines end it otherwise).
            SettingsDialogButton(title: copy.CLOSE, initialFocus: true) { TvAsk.shared.leavePairing() }
        }
    }
}
