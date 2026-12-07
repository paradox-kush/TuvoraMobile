import XCTest
@testable import Nuvio

/// The golden vector of PAIRING_CONTRACT §3 (the numbers in `PairingGoldenVectors.kt`, made with the JDK's JCA) checked
/// against the REAL CryptoKit bridge. This is the iOS equivalent of `PairingCryptoConformance.checkAll`: the bare
/// Kotlin/Native test binary cannot load Swift, so the primitives are pinned here instead, and shared Kotlin pins the
/// envelope built on them with `PairingEnvelopeTest`.
final class ApplePairingCryptoTests: XCTestCase {
    private let crypto = ApplePairingCryptoImpl()

    private let tvPrivate = "0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20"
    private let signerPrivate = "2122232425262728292a2b2c2d2e2f303132333435363738393a3b3c3d3e3f40"
    private let tvPublic = "BFFcPW6545a5BNP-yn9U_c0MwemXvzddylFa0KbDtANfRTa-OlDzGPv5pUdZAqIhUCvvDVfgjFOyzApW8X2fk1Q"
    private let signerPublic = "BB8UAUa_sbJR-E9N2-DUzc_Xev2YSpUg41eUAh-DErue7JlaCLH6dwTfPcwLUKlmUmP7dxH5X5-KRJxQluR8iSs"
    private let sharedHex = "4fe243908f378aa1c2a69538822e6ed908c3225d8692575507c649901245150a"
    private let keyHex = "80a4a51b36de52010f7ccbe0d1a493fb1570e8b6497eed12e9a19bb07237b0f3"
    private let nonceHex = "a0a1a2a3a4a5a6a7a8a9aaab"
    private let aad = "tuvora-tv-pairing.v1|00112233-4455-6677-8899-aabbccddeeff"
    private let plaintext = "{\"hello\":\"tv\",\"n\":1}"
    private let ciphertextAndTag = "VSIAGqYrH5H4MdW7fsOMKmKz73f6tuGnygqWd-1PGkDg4P0_"

    func testPublicPointsFromTheFixedScalarsMatchTheVector() {
        XCTAssertEqual(crypto.publicPoint(privateScalar: hex(tvPrivate))?.base64URL, tvPublic)
        XCTAssertEqual(crypto.publicPoint(privateScalar: hex(signerPrivate))?.base64URL, signerPublic)
    }

    func testEcdhIsTheRawXCoordinateInBothDirections() {
        let tvPoint = crypto.publicPoint(privateScalar: hex(tvPrivate))!
        let signerPoint = crypto.publicPoint(privateScalar: hex(signerPrivate))!
        XCTAssertEqual(crypto.agree(privateScalar: hex(signerPrivate), peerPublicPoint: tvPoint), hex(sharedHex))
        XCTAssertEqual(crypto.agree(privateScalar: hex(tvPrivate), peerPublicPoint: signerPoint), hex(sharedHex))
    }

    func testAnOffCurvePointIsRefusedWithoutThrowing() {
        var point = Data([0x04])
        point.append(hex(sharedHex))
        point.append(hex(sharedHex))
        XCTAssertNil(crypto.agree(privateScalar: hex(tvPrivate), peerPublicPoint: point))
        XCTAssertNil(crypto.agree(privateScalar: hex(tvPrivate), peerPublicPoint: Data([0x04, 0x01])))
    }

    func testHmacMatchesRfc4231TestCase1() {
        let key = Data(repeating: 0x0b, count: 20)
        let mac = crypto.hmacSha256(key: key, data: Data("Hi There".utf8))
        XCTAssertEqual(mac, hex("b0344c61d8db38535ca8afceaf0bf12b881dc200c9833da726e9376c2e32cff7"))
    }

    func testAesGcmReproducesTheGoldenCiphertextAndOpensIt() {
        let sealed = crypto.aesGcmSeal(key: hex(keyHex), nonce: hex(nonceHex), aad: Data(aad.utf8), plaintext: Data(plaintext.utf8))
        XCTAssertEqual(sealed?.base64URL, ciphertextAndTag)
        let opened = crypto.aesGcmOpen(key: hex(keyHex), nonce: hex(nonceHex), aad: Data(aad.utf8), sealed: sealed!)
        XCTAssertEqual(opened.flatMap { String(data: $0, encoding: .utf8) }, plaintext)
    }

    func testWrongAadWrongKeyAndTamperedTagAreRefused() {
        let sealed = crypto.aesGcmSeal(key: hex(keyHex), nonce: hex(nonceHex), aad: Data(aad.utf8), plaintext: Data(plaintext.utf8))!
        XCTAssertNil(crypto.aesGcmOpen(key: hex(keyHex), nonce: hex(nonceHex), aad: Data("other".utf8), sealed: sealed))
        XCTAssertNil(crypto.aesGcmOpen(key: Data(repeating: 1, count: 32), nonce: hex(nonceHex), aad: Data(aad.utf8), sealed: sealed))
        var tampered = sealed
        tampered[tampered.count - 1] ^= 1
        XCTAssertNil(crypto.aesGcmOpen(key: hex(keyHex), nonce: hex(nonceHex), aad: Data(aad.utf8), sealed: tampered))
        XCTAssertNil(crypto.aesGcmOpen(key: hex(keyHex), nonce: hex(nonceHex), aad: Data(aad.utf8), sealed: Data([1, 2, 3])))
    }

    func testAFreshKeyPairIsAnUncompressedPointAndAgreesWithAnotherFreshOne() {
        let a = crypto.generatePrivateScalar()
        let b = crypto.generatePrivateScalar()
        let pa = crypto.publicPoint(privateScalar: a)!
        let pb = crypto.publicPoint(privateScalar: b)!
        XCTAssertEqual(pa.count, 65)
        XCTAssertEqual(pa.first, 0x04)
        XCTAssertEqual(crypto.agree(privateScalar: a, peerPublicPoint: pb), crypto.agree(privateScalar: b, peerPublicPoint: pa))
    }

    private func hex(_ text: String) -> Data {
        var data = Data()
        var index = text.startIndex
        while index < text.endIndex {
            let next = text.index(index, offsetBy: 2)
            data.append(UInt8(text[index..<next], radix: 16)!)
            index = next
        }
        return data
    }
}

private extension Data {
    var base64URL: String {
        base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }
}
