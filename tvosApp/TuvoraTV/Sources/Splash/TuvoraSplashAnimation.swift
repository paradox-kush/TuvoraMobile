import SwiftUI

/// Draws TuvoraSplashTimeline with the TuvoraSplashShapes lockup (DR-63). Sized like today's splash
/// wordmark (60 dp tall); the intro's large tile overflows that box, so the canvas is drawn larger and
/// centred on the lockup. Draw order: letters, tile, triangle (the tile hides the letters until it
/// has passed them; nothing is clipped).
struct TuvoraSplashAnimation: View {
    @State private var start = Date()

    private static let tile = RGB(0xF5B301), triangle = RGB(0x0E0E10), cloud = RGB(0xFAF8F2), accent = RGB(0xF5B301)
    /// Canvas side in lockup units: covers the intro tile (300 x 3.743 = 1123) around the lockup centre.
    private static let canvasUnits: CGFloat = 1240

    var body: some View {
        let k = dp(60) / TuvoraSplashShapes.lockupSize.height
        TimelineView(.animation) { context in
            let frame = TuvoraSplashTimeline.frame(at: context.date.timeIntervalSince(start))
            Canvas { ctx, _ in
                ctx.scaleBy(x: k, y: k)
                ctx.translateBy(x: Self.canvasUnits / 2 - TuvoraSplashShapes.lockupSize.width / 2,
                                y: Self.canvasUnits / 2 - TuvoraSplashShapes.lockupSize.height / 2)
                for (n, letter) in TuvoraSplashShapes.letters.enumerated() {
                    let color = Self.cloud.mixed(with: Self.accent, amount: frame.letterAccent[n])
                    var layer = ctx
                    layer.opacity = frame.letterOpacity[n]
                    layer.translateBy(x: frame.letterOffsetX[n], y: 0)
                    layer.fill(letter, with: .color(color))
                }
                let tileTransform = Self.tileTransform(frame)
                let tilePath = Path(roundedRect: TuvoraSplashShapes.tileRect,
                                    cornerRadius: TuvoraSplashShapes.tileCornerRadius, style: .continuous)
                ctx.fill(tilePath.applying(tileTransform), with: .color(Self.tile.color))
                let c = TuvoraSplashTimeline.triangleCentroid
                let s = frame.triangleScale
                let triangleLocal = CGAffineTransform(translationX: -c.x, y: -c.y)
                    .concatenating(CGAffineTransform(scaleX: s, y: s))
                    .concatenating(CGAffineTransform(translationX: c.x, y: c.y))
                var tri = Path()
                tri.addLines(TuvoraSplashShapes.triangle)
                tri.closeSubpath()
                ctx.fill(tri.applying(triangleLocal.concatenating(tileTransform)), with: .color(Self.triangle.color))
            }
            .frame(width: Self.canvasUnits * k, height: Self.canvasUnits * k)
        }
        .frame(width: TuvoraSplashShapes.lockupSize.width * k, height: TuvoraSplashShapes.lockupSize.height * k)
        .accessibilityLabel("Tuvora")
        .onAppear { start = Date() }
    }

    /// The tile (and the triangle riding on it): scale about the tile centre, then move that centre.
    private static func tileTransform(_ frame: TuvoraSplashTimeline.Frame) -> CGAffineTransform {
        let c = TuvoraSplashTimeline.tileCenter
        return CGAffineTransform(translationX: -c.x, y: -c.y)
            .concatenating(CGAffineTransform(scaleX: frame.tileScale, y: frame.tileScale))
            .concatenating(CGAffineTransform(translationX: frame.tileCenterX, y: c.y))
    }

    private struct RGB {
        let r: Double, g: Double, b: Double
        init(_ hex: UInt32) {
            r = Double((hex >> 16) & 0xFF) / 255; g = Double((hex >> 8) & 0xFF) / 255; b = Double(hex & 0xFF) / 255
        }
        init(r: Double, g: Double, b: Double) { self.r = r; self.g = g; self.b = b }
        var color: Color { Color(.sRGB, red: r, green: g, blue: b, opacity: 1) }
        /// Linear per channel in sRGB, as Lottie mixes fill colours.
        func mixed(with other: RGB, amount: Double) -> Color {
            let a = min(1, max(0, amount))
            return RGB(r: r + (other.r - r) * a, g: g + (other.g - g) * a, b: b + (other.b - b) * a).color
        }
    }
}
