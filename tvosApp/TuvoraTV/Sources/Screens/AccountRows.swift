/// DR-44: Settings > Account shows a "Sign in" row, above "Sources on this device", for a local or
/// anonymous profile. Pure so the rule tests without SwiftUI.
enum AccountSignInStatus: Equatable {
    case loading
    case localOrAnonymous
    case signedIn
}

enum AccountRows {
    enum Row: Equatable { case signIn, deviceSources }

    static func rows(_ status: AccountSignInStatus) -> [Row] {
        status == .localOrAnonymous ? [.signIn, .deviceSources] : [.deviceSources]
    }
}
