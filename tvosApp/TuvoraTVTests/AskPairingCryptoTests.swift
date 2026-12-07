import XCTest
import TuvoraCore
@testable import TuvoraTV

/// PAIRING_CONTRACT §6 on the real CryptoKit bridge: the Apple TV's pairing crypto must reproduce the shared golden
/// vector (`TvPairingCryptoCheck`, pinned to `PairingGoldenVectors` by tvosCore's own drift test). Kotlin's fake
/// crypto cannot prove this; only this test, run on a tvOS simulator, does.
final class AskPairingCryptoTests: XCTestCase {
    func testCryptoKitBridgeMatchesTheGoldenVector() {
        XCTAssertEqual(TvAsk.shared.pairingCryptoFailures(bridge: ApplePairingCryptoImpl()), [])
    }

    /// The bridges the app registers at launch: the TV never pretends to have a browser or a sign-in listener.
    func testTvHasNoBrowserOrLoopback() {
        XCTAssertFalse(AskNoBrowserOnTv().open(url: "https://example.com"))
        XCTAssertFalse(AskNoLoopbackOnTv().start(port: 1455) { _ in "" })
    }
}
