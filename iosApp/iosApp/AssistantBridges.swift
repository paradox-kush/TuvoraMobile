import ComposeApp
import Foundation
import Network
import SafariServices
import UIKit

/// The two OS doors of Ask's ChatGPT sign-in on iPhone and iPad, behind the Kotlin `AppleBrowserSession` and
/// `AppleLoopbackServer` (see `AppleAssistantBridge`). iOS only: `SFSafariViewController` does not exist on tvOS
/// (developer.apple.com/documentation/safariservices/sfsafariviewcontroller lists no tvOS), so the Apple TV app never
/// compiles this file and `tvosCore` needs no exclusion for it.
///
/// Why SFSafariViewController and not ASWebAuthenticationSession: the redirect is `http://127.0.0.1:1455/auth/callback`
/// (fixed by the OpenAI client registration, same on every platform), and Apple documents no callback form for a
/// loopback http URL, so an ASWebAuthenticationSession could never complete on it. SFSafariViewController is the
/// in-app, shared-cookie Safari sheet that shows any https page; our own NWListener receives the redirect and the
/// app dismisses the sheet.
final class AppleBrowserSessionImpl: NSObject, AppleBrowserSession {
    private weak var controller: SFSafariViewController?

    func open(url: String) -> Bool {
        guard let target = URL(string: url), target.scheme == "https" else { return false }
        var presented = false
        let work = {
            guard let top = AssistantSignInSheet.presenter(from: Self.keyWindowRoot()) else { return }
            let sheet = AssistantSignInSheet.make(url: target)
            top.present(sheet, animated: true)
            self.controller = sheet
            presented = true
        }
        if Thread.isMainThread { work() } else { DispatchQueue.main.sync(execute: work) }
        return presented
    }

    func close() {
        DispatchQueue.main.async {
            self.controller?.dismiss(animated: true)
            self.controller = nil
        }
    }

    private static func keyWindowRoot() -> UIViewController? {
        let scene = UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .first { $0.activationState == .foregroundActive }
        return scene?.windows.first(where: \.isKeyWindow)?.rootViewController
    }
}

/// How the ChatGPT sign-in sheet is built and where it is presented (F7, 2026-12-07). With the default (page-sheet)
/// presentation from the Compose host under the Ask sheet, focusing the email field on auth.openai.com zoomed the page
/// ~5x, cutting off the field; the same page in Safari did not zoom. A full-screen Safari view, presented from the
/// frontmost controller that is not on its way out, lays the page out at the screen's own width.
enum AssistantSignInSheet {
    static func make(url: URL) -> SFSafariViewController {
        let configuration = SFSafariViewController.Configuration()
        configuration.entersReaderIfAvailable = false
        configuration.barCollapsingEnabled = false
        let sheet = SFSafariViewController(url: url, configuration: configuration)
        sheet.dismissButtonStyle = .cancel
        sheet.modalPresentationStyle = .fullScreen
        return sheet
    }

    /// The frontmost controller above [root] that is not being dismissed (presenting on one that is leaving fails).
    static func presenter(from root: UIViewController?) -> UIViewController? {
        var top = root
        while let next = top?.presentedViewController, !next.isBeingDismissed { top = next }
        return top
    }
}

/// A loopback HTTP listener on `NWListener`, bound to 127.0.0.1 only. It reads the request head, hands it to Kotlin
/// (which decides the answer, `LoopbackHttp`), writes the answer back and closes. Nothing else is parsed here.
final class AppleLoopbackServerImpl: NSObject, AppleLoopbackServer {
    private let queue = DispatchQueue(label: "co.tuvora.assistant.loopback")
    private var listener: NWListener?

    func start(port: Int32, onRequest: @escaping (String) -> String) -> Bool {
        stop()
        guard let nwPort = NWEndpoint.Port(rawValue: UInt16(truncatingIfNeeded: port)) else { return false }
        let parameters = NWParameters.tcp
        parameters.requiredLocalEndpoint = NWEndpoint.hostPort(host: .ipv4(.loopback), port: nwPort)
        guard let candidate = try? NWListener(using: parameters) else { return false }

        let gate = DispatchSemaphore(value: 0)
        let state = ReadyBox()
        candidate.stateUpdateHandler = { newState in
            switch newState {
            case .ready:
                state.ready = true
                gate.signal()
            case .failed, .cancelled:
                gate.signal()
            default:
                break
            }
        }
        candidate.newConnectionHandler = { [weak self] connection in
            self?.serve(connection, onRequest)
        }
        candidate.start(queue: queue)
        _ = gate.wait(timeout: .now() + 3)
        guard state.ready else {
            candidate.cancel()
            return false
        }
        listener = candidate
        return true
    }

    func stop() {
        listener?.cancel()
        listener = nil
    }

    private func serve(_ connection: NWConnection, _ onRequest: @escaping (String) -> String) {
        connection.start(queue: queue)
        queue.asyncAfter(deadline: .now() + 5) { connection.cancel() }
        var received = Data()
        func readMore() {
            connection.receive(minimumIncompleteLength: 1, maximumLength: 8192) { data, _, isComplete, error in
                if let data { received.append(data) }
                let head = String(data: received, encoding: .utf8) ?? ""
                let complete = head.contains("\r\n\r\n") || received.count > 16_384 || isComplete || error != nil
                if !complete {
                    readMore()
                    return
                }
                let response = onRequest(head)
                connection.send(
                    content: response.data(using: .utf8),
                    completion: .contentProcessed { _ in connection.cancel() }
                )
            }
        }
        readMore()
    }

    private final class ReadyBox { var ready = false }
}

/// Registers the three Swift doors with the shared Kotlin code. Call once at launch, before any sign-in or pairing.
func registerAssistantBridges() {
    AppleAssistantBridge.shared.register(
        browser: AppleBrowserSessionImpl(),
        loopback: AppleLoopbackServerImpl(),
        crypto: ApplePairingCryptoImpl()
    )
}
