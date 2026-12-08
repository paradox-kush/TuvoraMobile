#if os(tvOS)
import TuvoraCore
#else
import ComposeApp
#endif
import CryptoKit
import Foundation

/// The CryptoKit half of "Connect a TV" (PAIRING_CONTRACT §3), behind the Kotlin `ApplePairingCryptoBridge`.
/// Every primitive is Apple's: `P256.KeyAgreement`, `HMAC<SHA256>`, `AES.GCM` (iOS and tvOS 13+). The envelope format,
/// the HKDF and every decision live in shared Kotlin; nothing here is hand-rolled. A bad input is `nil`, never a throw.
final class ApplePairingCryptoImpl: NSObject, ApplePairingCryptoBridge {
    private static let tagBytes = 16

    func generatePrivateScalar() -> Data {
        P256.KeyAgreement.PrivateKey().rawRepresentation
    }

    func publicPoint(privateScalar: Data) -> Data? {
        guard let key = try? P256.KeyAgreement.PrivateKey(rawRepresentation: privateScalar) else { return nil }
        return key.publicKey.x963Representation
    }

    func agree(privateScalar: Data, peerPublicPoint: Data) -> Data? {
        guard
            let key = try? P256.KeyAgreement.PrivateKey(rawRepresentation: privateScalar),
            let peer = try? P256.KeyAgreement.PublicKey(x963Representation: peerPublicPoint),
            let secret = try? key.sharedSecretFromKeyAgreement(with: peer)
        else { return nil }
        // The raw x coordinate (32 bytes): HKDF runs in shared Kotlin, so no CryptoKit key derivation is used here.
        return secret.withUnsafeBytes { Data($0) }
    }

    func hmacSha256(key: Data, data: Data) -> Data {
        Data(HMAC<SHA256>.authenticationCode(for: data, using: SymmetricKey(data: key)))
    }

    func aesGcmSeal(key: Data, nonce: Data, aad: Data, plaintext: Data) -> Data? {
        guard
            let nonce = try? AES.GCM.Nonce(data: nonce),
            let box = try? AES.GCM.seal(plaintext, using: SymmetricKey(data: key), nonce: nonce, authenticating: aad)
        else { return nil }
        return box.ciphertext + box.tag
    }

    func aesGcmOpen(key: Data, nonce: Data, aad: Data, sealed: Data) -> Data? {
        guard sealed.count >= Self.tagBytes else { return nil }
        let ciphertext = sealed.prefix(sealed.count - Self.tagBytes)
        let tag = sealed.suffix(Self.tagBytes)
        guard
            let nonce = try? AES.GCM.Nonce(data: nonce),
            let box = try? AES.GCM.SealedBox(nonce: nonce, ciphertext: ciphertext, tag: tag),
            let plain = try? AES.GCM.open(box, using: SymmetricKey(data: key), authenticating: aad)
        else { return nil }
        return plain
    }
}
