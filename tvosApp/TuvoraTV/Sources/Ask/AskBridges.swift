import Foundation
import TuvoraCore

/// Ask's Swift doors on Apple TV. The CryptoKit pairing primitives are the iPhone's own file
/// (`iosApp/ApplePairingCryptoImpl.swift`, compiled into this target by project.yml). A TV signs in by pairing with a
/// phone, so the phone's browser and loopback doors answer honestly "not on this device" — they are never called
/// (`TvPairingSignIn` replaces the browser sign-in), and nothing pretends to be a browser.
func registerAskBridges() {
    AppleAssistantBridge.shared.register(
        browser: AskNoBrowserOnTv(),
        loopback: AskNoLoopbackOnTv(),
        crypto: ApplePairingCryptoImpl()
    )
}

/// tvOS has no web browser (no SFSafariViewController): links become QR hand-offs instead (`TvAsk.qrLink`).
final class AskNoBrowserOnTv: NSObject, AppleBrowserSession {
    func open(url: String) -> Bool { false }
    func close() {}
}

/// No browser means no sign-in redirect to listen for.
final class AskNoLoopbackOnTv: NSObject, AppleLoopbackServer {
    func start(port: Int32, onRequest: @escaping (String) -> String) -> Bool { false }
    func stop() {}
}
