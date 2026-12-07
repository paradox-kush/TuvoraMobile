package com.nuvio.app.features.assistant.connection.internal

import com.nuvio.app.features.assistant.connection.api.ChatGptHandoverRecord
import com.nuvio.app.features.assistant.connection.api.ConnectionError
import com.nuvio.app.features.assistant.connection.api.JwsSignatureVerifier
import io.ktor.client.HttpClient

/**
 * The receiving device's check of a credential record another device signed in for it (TV pairing,
 * PAIRING_CONTRACT §1 step 5 and §3): "the TV re-validates the id token exactly as a normal sign-in does, and refuses
 * the record if validation fails". Runs the same steps as `DefaultChatGptConnection.signIn` after the code exchange —
 * OpenAI's discovery and JWKS, the ID token (signature, issuer, audience = the record's client id, expiry), the access
 * token's audience, and the plan scope — minus the nonce, which only the signer's authorize attempt knew.
 *
 * Only a record that passes may go to `ChatGptConnection.acceptHandover`. Holds no tokens; logs nothing.
 */
internal class HandoverAcceptance(
    http: HttpClient,
    jws: JwsSignatureVerifier,
    private val nowEpochSeconds: () -> Long,
) {
    private val endpoint = SiwcTokenEndpoint(http)
    private val idTokens = IdTokenValidator(jws)

    sealed interface Verdict {
        /** [email] is the verified ID token's, for the plan notice's "Signed in as". */
        data class Accepted(val email: String?) : Verdict
        data class Refused(val error: ConnectionError) : Verdict
    }

    suspend fun check(record: ChatGptHandoverRecord): Verdict {
        if (record.version != 1 || record.clientId.isBlank() || record.clientId == Siwc.DYNAMIC_CLIENT || record.refreshToken.isNullOrBlank()) {
            return Verdict.Refused(ConnectionError.NotSignedIn)
        }
        val oidc = endpoint.discovery() ?: return Verdict.Refused(ConnectionError.SignIn.SignatureInvalid("discovery"))
        val keys = endpoint.jwks(oidc.jwksUri)?.takeIf { it.isNotEmpty() }
            ?: return Verdict.Refused(ConnectionError.SignIn.SignatureInvalid("jwks"))
        val (facts, error) = idTokens.validateHandedOver(record.idToken, record.clientId, oidc.issuer, keys, nowEpochSeconds())
        if (error != null || facts == null) return Verdict.Refused(error ?: ConnectionError.SignIn.MissingIdToken)
        if (!idTokens.accessTokenAudienceOk(record.accessToken, record.clientId)) {
            return Verdict.Refused(ConnectionError.SignIn.AudienceMismatch)
        }
        if (Siwc.PLAN_SCOPE !in record.scopes) return Verdict.Refused(ConnectionError.SignIn.PlanScopeMissing)
        return Verdict.Accepted(facts.email)
    }
}
