import Foundation

/// Keeps one computed value for one key, so a view can read an expensive derived list many times
/// in a redraw and pay for it once (TUVORA-TVOS-4). A reference type on purpose: held in `@State`,
/// filling it during `body` never triggers another update. The view calls `invalidate()` at the top of
/// `body`, so every redraw starts fresh; the key also covers reads made after a state change inside
/// an action, before the next redraw.
final class RenderMemo<Key: Hashable, Value> {
    private var key: Key?
    private var cached: Value?

    func invalidate() {
        key = nil
        cached = nil
    }

    func value(for key: Key, compute: () -> Value) -> Value {
        if let cached, self.key == key { return cached }
        let fresh = compute()
        self.key = key
        cached = fresh
        return fresh
    }
}
