import Foundation

/// The Tuvora launch splash on Apple TV (DR-63, research/design-system/splash/README.md "Apple TV"):
/// the play tile settles into the wordmark (intro, 1.0 s, once), then the accent runs through the
/// name (loop, 1.6 s a cycle) until content is ready. Every value is a pure function of the time
/// since the first frame, the same rule as the Kotlin `LaunchIntroPolicy.progressAt`, so it unit-tests
/// against the README's tables. No SwiftUI here.
///
/// Exit needs no timing: RootView replaces the splash the moment the gate screen changes, on
/// whatever frame it is on ("content wins").
enum TuvoraSplashTimeline {
    static let introSeconds = 1.0
    static let loopSeconds = 1.6

    /// Cold launch only, and never under Reduce Motion (then the static wordmark + ProgressView).
    static func plays(coldLaunch: Bool, reduceMotion: Bool) -> Bool { coldLaunch && !reduceMotion }

    /// Lockup-unit geometry (TuvoraSplashShapes: the lockup is 1085 x 344).
    static let lockupCenterX = 542.5
    static let tileCenter = (x: 158.0, y: 172.0)
    static let triangleCentroid = (x: 157.0, y: 172.0)
    static let introTileScale = 3.743
    static let letterCount = 6

    struct Frame: Equatable {
        var tileScale: Double
        var tileCenterX: Double
        var triangleScale: Double
        /// Per letter t, u, v, o, r, a.
        var letterOpacity: [Double]
        var letterOffsetX: [Double]
        /// 0 = Cloud, 1 = the accent; mixed linearly in sRGB per channel, as Lottie does.
        var letterAccent: [Double]
    }

    static func frame(at seconds: Double) -> Frame {
        let t = max(0, seconds)
        return t < introSeconds ? introFrame(t) : loopFrame((t - introSeconds).truncatingRemainder(dividingBy: loopSeconds))
    }

    private static func introFrame(_ t: Double) -> Frame {
        let tileScale = ease(.settle, t, 0.133, 0.633, introTileScale, 1)
        let tileX = ease(.settle, t, 0.133, 0.633, lockupCenterX, tileCenter.x)
        let triangle = t < 0.133 ? ease(.soft, t, 0.050, 0.133, 1, 0.84) : ease(.soft, t, 0.133, 0.267, 0.84, 1)
        var opacity = [Double](), offset = [Double](), accent = [Double]()
        for n in 0..<letterCount {
            let s = 0.400 + 0.050 * Double(n)
            opacity.append(ease(.arrive, t, s, s + 0.233, 0, 1))
            offset.append(ease(.arrive, t, s, s + 0.233, -36, 0))
            accent.append(ease(.soft, t, s, s + 0.300, 1, 0))
        }
        return Frame(tileScale: tileScale, tileCenterX: tileX, triangleScale: triangle,
                     letterOpacity: opacity, letterOffsetX: offset, letterAccent: accent)
    }

    private static func loopFrame(_ c: Double) -> Frame {
        let triangle = c < 0.100 ? ease(.soft, c, 0, 0.100, 1, 0.86) : ease(.soft, c, 0.100, 0.267, 0.86, 1)
        var accent = [Double]()
        for n in 0..<letterCount {
            let w = 0.167 + 0.0833 * Double(n)
            accent.append(c < w + 0.133 ? ease(.soft, c, w, w + 0.133, 0, 1) : ease(.soft, c, w + 0.133, w + 0.500, 1, 0))
        }
        return Frame(tileScale: 1, tileCenterX: tileCenter.x, triangleScale: triangle,
                     letterOpacity: Array(repeating: 1, count: letterCount),
                     letterOffsetX: Array(repeating: 0, count: letterCount), letterAccent: accent)
    }

    /// `from` until `start`, `to` after `end`, the curve in between.
    static func ease(_ curve: CubicBezier, _ t: Double, _ start: Double, _ end: Double, _ from: Double, _ to: Double) -> Double {
        let p = min(1, max(0, (t - start) / (end - start)))
        return from + (to - from) * curve.value(at: p)
    }
}

/// CSS-style cubic-bezier easing (control points (x1, y1), (x2, y2); ends fixed at 0 and 1).
struct CubicBezier {
    let x1: Double, y1: Double, x2: Double, y2: Double

    static let settle = CubicBezier(x1: 0.6, y1: 0, x2: 0.2, y2: 1)
    static let arrive = CubicBezier(x1: 0.2, y1: 0, x2: 0.2, y2: 1)
    static let soft = CubicBezier(x1: 0.4, y1: 0, x2: 0.6, y2: 1)

    func value(at x: Double) -> Double {
        if x <= 0 { return 0 }
        if x >= 1 { return 1 }
        // Bisection on the x curve (monotonic for 0 <= x1, x2 <= 1): plenty for 60 fps.
        var lo = 0.0, hi = 1.0, s = x
        for _ in 0..<30 {
            s = (lo + hi) / 2
            if Self.point(s, x1, x2) < x { lo = s } else { hi = s }
        }
        return Self.point(s, y1, y2)
    }

    private static func point(_ s: Double, _ a: Double, _ b: Double) -> Double {
        let u = 1 - s
        return 3 * u * u * s * a + 3 * u * s * s * b + s * s * s
    }
}
