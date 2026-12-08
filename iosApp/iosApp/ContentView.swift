import AVKit
import Combine
import SwiftUI
import UIKit
import ComposeApp

private let nuvioBackgroundColor = UIColor(
    red: 0.051,
    green: 0.051,
    blue: 0.051,
    alpha: 1.0
)

private enum NuvioComposeHost {
    static let registerPlayerBridge: Void = {
        NuvioPlayerRegistration.register()
        AudioSyncNativeRegistration.register()
    }()

    static func wrap(
        _ contentController: UIViewController,
        backgroundColor: UIColor = nuvioBackgroundColor,
        disablesInteractiveContentPopGesture: Bool = false,
        verticalBar: VerticalBar? = nil,
        hinge: Hinge? = nil,
        onTabBarControllerAvailable: ((UITabBarController) -> Void)? = nil
    ) -> RootComposeViewController {
        _ = registerPlayerBridge
        contentController.view.backgroundColor = backgroundColor
        return RootComposeViewController(
            contentController: contentController,
            backgroundColor: backgroundColor,
            disablesInteractiveContentPopGesture: disablesInteractiveContentPopGesture,
            verticalBar: verticalBar,
            hinge: hinge,
            onTabBarControllerAvailable: onTabBarControllerAvailable
        )
    }
}

/// A navigation-neutral container for Compose. The MPV player is nested below the
/// Compose controller, so UIKit's immersive-system-UI queries need to be forwarded
/// to the deepest child that requests them.
final class RootComposeViewController: UIViewController {
    private let contentController: UIViewController
    private let backgroundColor: UIColor
    private let disablesInteractiveContentPopGesture: Bool
    private let verticalBar: VerticalBar?
    private let hinge: Hinge?
    private let onTabBarControllerAvailable: ((UITabBarController) -> Void)?
    private var leadingConstraint: NSLayoutConstraint?
    private var trailingConstraint: NSLayoutConstraint?
    private var isHalfOpen = false
    private var foldBoundsSize = CGSize.zero

    init(
        contentController: UIViewController,
        backgroundColor: UIColor,
        disablesInteractiveContentPopGesture: Bool,
        verticalBar: VerticalBar?,
        hinge: Hinge?,
        onTabBarControllerAvailable: ((UITabBarController) -> Void)?
    ) {
        self.contentController = contentController
        self.backgroundColor = backgroundColor
        self.disablesInteractiveContentPopGesture = disablesInteractiveContentPopGesture
        self.verticalBar = verticalBar
        self.hinge = hinge
        self.onTabBarControllerAvailable = onTabBarControllerAvailable
        super.init(nibName: nil, bundle: nil)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override func viewDidLoad() {
        super.viewDidLoad()

        view.backgroundColor = backgroundColor
        view.isOpaque = backgroundColor != .clear
        contentController.view.backgroundColor = backgroundColor

        addChild(contentController)
        view.addSubview(contentController.view)
        contentController.view.translatesAutoresizingMaskIntoConstraints = false
        let leadingConstraint = contentController.view.leadingAnchor.constraint(equalTo: view.leadingAnchor)
        let trailingConstraint = contentController.view.trailingAnchor.constraint(equalTo: view.trailingAnchor)
        NSLayoutConstraint.activate([
            contentController.view.topAnchor.constraint(equalTo: view.topAnchor),
            contentController.view.bottomAnchor.constraint(equalTo: view.bottomAnchor),
            leadingConstraint,
            trailingConstraint,
        ])
        self.leadingConstraint = leadingConstraint
        self.trailingConstraint = trailingConstraint
        #if TUVORA_HAS_IOS_VERTICAL_BAR
        if #available(iOS 27.1, *) {
            registerForTraitChanges(UITraitCollection.systemTraitsAffectingVerticalBarEdge) {
                (controller: RootComposeViewController, _: UITraitCollection) in
                controller.updateVerticalBar()
            }
            if hinge != nil {
                view.addInteraction(UIHingeInteraction { [weak self] _, update in
                    self?.isHalfOpen = update.hinge?.status == .partiallyOpen
                    self?.updateFold()
                })
            }
        }
        #endif
        contentController.didMove(toParent: self)
    }

    override func viewSafeAreaInsetsDidChange() {
        super.viewSafeAreaInsetsDidChange()
        updateVerticalBar()
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        guard view.bounds.size != foldBoundsSize else { return }
        foldBoundsSize = view.bounds.size
        updateFold()
    }

    private func updateFold() {
        guard let hinge else { return }
        #if TUVORA_HAS_IOS_VERTICAL_BAR
        guard #available(iOS 27.1, *), isHalfOpen,
              let fold = view.reservedRegions(kind: .division).first(where: { $0.frame.width > $0.frame.height })
        else {
            hinge.clear()
            return
        }
        hinge.update(top: Double(fold.frame.minY), bottom: Double(fold.frame.maxY))
        #else
        hinge.clear()
        #endif
    }

    private func updateVerticalBar() {
        let insets = verticalBarInsets
        if let verticalBar {
            verticalBar.update(start: Double(insets.leading), end: Double(insets.trailing))
        } else {
            leadingConstraint?.constant = insets.leading
            trailingConstraint?.constant = -insets.trailing
        }
    }

    private var verticalBarInsets: NSDirectionalEdgeInsets {
        #if TUVORA_HAS_IOS_VERTICAL_BAR
        guard #available(iOS 27.1, *) else { return .zero }
        let insets = view.safeAreaInsets
        let isRightToLeft = view.effectiveUserInterfaceLayoutDirection == .rightToLeft
        switch traitCollection.verticalBarEdge {
        case .leading:
            return NSDirectionalEdgeInsets(top: 0, leading: isRightToLeft ? insets.right : insets.left, bottom: 0, trailing: 0)
        case .trailing:
            return NSDirectionalEdgeInsets(top: 0, leading: 0, bottom: 0, trailing: isRightToLeft ? insets.left : insets.right)
        default:
            return .zero
        }
        #else
        return .zero
        #endif
    }

    override var childForHomeIndicatorAutoHidden: UIViewController? {
        nil
    }

    override var childForScreenEdgesDeferringSystemGestures: UIViewController? {
        nil
    }

    override var childForStatusBarHidden: UIViewController? {
        nil
    }

    override var prefersHomeIndicatorAutoHidden: Bool {
        SystemUI.shared.activePlayer?.prefersHomeIndicatorAutoHidden
            ?? immersiveController(in: contentController)?.prefersHomeIndicatorAutoHidden
            ?? false
    }

    override var preferredScreenEdgesDeferringSystemGestures: UIRectEdge {
        SystemUI.shared.activePlayer?.preferredScreenEdgesDeferringSystemGestures
            ?? immersiveController(in: contentController)?.preferredScreenEdgesDeferringSystemGestures
            ?? []
    }

    override var prefersStatusBarHidden: Bool {
        SystemUI.shared.activePlayer?.prefersStatusBarHidden
            ?? immersiveController(in: contentController)?.prefersStatusBarHidden
            ?? false
    }

    override var preferredStatusBarUpdateAnimation: UIStatusBarAnimation {
        .fade
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        configureBackGestures(isVisible: true)
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        configureBackGestures(isVisible: true)
        if let tabBarController {
            onTabBarControllerAvailable?(tabBarController)
        }
    }

    override func viewWillDisappear(_ animated: Bool) {
        configureBackGestures(isVisible: false)
        super.viewWillDisappear(animated)
    }

    func refreshImmersiveSystemUI() {
        setNeedsUpdateOfHomeIndicatorAutoHidden()
        setNeedsUpdateOfScreenEdgesDeferringSystemGestures()
        setNeedsStatusBarAppearanceUpdate()
    }

    private func configureBackGestures(isVisible: Bool) {
        if #available(iOS 26.0, *) {
            navigationController?.interactiveContentPopGestureRecognizer?.isEnabled = false
        }
        navigationController?.interactivePopGestureRecognizer?.isEnabled =
            isVisible ? !disablesInteractiveContentPopGesture : true
    }

    private func immersiveController(in controller: UIViewController?) -> UIViewController? {
        guard let controller else { return nil }

        if controller.prefersHomeIndicatorAutoHidden ||
            !controller.preferredScreenEdgesDeferringSystemGestures.isEmpty ||
            controller.prefersStatusBarHidden {
            return controller
        }

        if let presented = immersiveController(in: controller.presentedViewController) {
            return presented
        }

        for child in controller.children.reversed() {
            if let immersiveChild = immersiveController(in: child) {
                return immersiveChild
            }
        }

        return nil
    }
}

// MARK: - UIKit fallback

struct ComposeView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        NuvioComposeHost.wrap(MainViewControllerKt.MainViewController())
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

// MARK: - Native iOS navigation

@available(iOS 16.0, *)
struct RouteWrapper: Hashable, Identifiable {
    let id = UUID()
    let route: AppRoute

    static func == (lhs: RouteWrapper, rhs: RouteWrapper) -> Bool {
        lhs.id == rhs.id
    }

    func hash(into hasher: inout Hasher) {
        hasher.combine(id)
    }
}

@available(iOS 16.0, *)
@MainActor
final class TabNavigationCoordinator: ObservableObject {
    @Published var path: [RouteWrapper] = []

    func push(_ route: AppRoute, launchSingleTop: Bool) {
        if launchSingleTop,
           path.last?.route.navigationIdentity == route.navigationIdentity {
            AppKt.disposeRoute(route: route)
            return
        }
        path.append(RouteWrapper(route: route))
    }

    func pop() {
        guard !path.isEmpty else { return }
        var updatedPath = path
        updatedPath.removeLast()
        setPath(updatedPath)
    }

    func replace(_ route: AppRoute) {
        var updatedPath = path
        if updatedPath.isEmpty {
            updatedPath.append(RouteWrapper(route: route))
        } else {
            updatedPath[updatedPath.index(before: updatedPath.endIndex)] = RouteWrapper(route: route)
        }
        setPath(updatedPath)
    }

    func popToRoot() {
        setPath([])
    }

    /// Used by NavigationStack's path binding so interactive swipe-back and
    /// programmatic mutations share the same Kotlin route-disposal behavior.
    func setPath(_ newPath: [RouteWrapper]) {
        let retainedIDs = Set(newPath.map(\.id))
        let removedRoutes = path
            .filter { !retainedIDs.contains($0.id) }
            .map(\.route)

        path = newPath
        removedRoutes.forEach { AppKt.disposeRoute(route: $0) }
    }
}

@available(iOS 16.0, *)
/// Where a tab activation leaves the tab state. Pure, so it tests without the UI (DR-40, DR-55).
/// `cover` is the off-bar tab shown as a full-screen cover (Settings, or Library while Ask holds its slot);
/// `tabBeforeCover` is the tab restored when that cover is dismissed.
struct TabActivationState: Equatable {
    var selectedTab: NuvioAppTab
    var tabBeforeCover: NuvioAppTab
    var cover: NuvioAppTab?
}

enum TabActivationPolicy {
    /// A tab in the bar is selected, closing any cover over it (DR-40); a tab with no bar item (`offBar`: Settings
    /// always, Library while Ask holds slot 3) is presented as a cover over the selected tab instead, since a
    /// `TabView` cannot select a tab it does not show.
    static func activate(
        _ tab: NuvioAppTab,
        isAppReady: Bool,
        offBar: Set<NuvioAppTab>,
        state: TabActivationState
    ) -> TabActivationState {
        guard tab == .home || isAppReady else { return state }
        var next = state
        if offBar.contains(tab) {
            if state.cover == nil { next.tabBeforeCover = state.selectedTab }
            next.cover = tab
            return next
        }
        next.selectedTab = tab
        if state.cover != nil {
            next.tabBeforeCover = tab
            next.cover = nil
        }
        return next
    }

    /// The bar changed (Ask came or went, DR-55 §3.4): a cover whose tab is back in the bar closes onto that tab,
    /// and a tab that left the bar is never left selected or waiting to be restored (`Tab.hidden` asks for that).
    static func reconcile(_ state: TabActivationState, offBar: Set<NuvioAppTab>) -> TabActivationState {
        var next = state
        if let cover = state.cover, !offBar.contains(cover) {
            next.cover = nil
            next.selectedTab = cover
            next.tabBeforeCover = cover
        }
        if offBar.contains(next.selectedTab) { next.selectedTab = .home }
        if offBar.contains(next.tabBeforeCover) { next.tabBeforeCover = .home }
        return next
    }
}

/// DR-55: one item of the iPhone system bar. Ask is an action, not a tab: it owns no navigation stack, is never
/// selected, and a tap opens the Ask sheet over the current tab through Kotlin (`nativeAskOpen`).
enum NuvioBarItem: Hashable {
    case tab(NuvioAppTab)
    case ask
}

/// The iPhone system bar as Kotlin's `PhoneNavPolicy` published it (`NuvioNativeTabBarItems`,
/// `NuvioNativeCornerLibrary`). Swift never decides the layout; before anything is published it is today's bar.
struct NativeBarLayout: Equatable {
    var items: [NuvioBarItem]
    var cornerLibrary: Bool

    static let fallback = NativeBarLayout(items: NuvioAppTab.tabBarCases.map { .tab($0) }, cornerLibrary: false)

    static func parse(items: String?, cornerLibrary: Bool) -> NativeBarLayout {
        guard let items, !items.isEmpty else { return .fallback }
        let parsed: [NuvioBarItem] = items.split(separator: ",").compactMap { raw in
            let name = raw.trimmingCharacters(in: .whitespaces)
            if name.caseInsensitiveCompare("Ask") == .orderedSame { return .ask }
            guard let tab = NuvioAppTab.from(kotlinName: name), tab != .settings else { return nil }
            return .tab(tab)
        }
        guard !parsed.isEmpty else { return .fallback }
        // Library must stay reachable one way: with no bar item, the corner button is drawn whatever was stored.
        return NativeBarLayout(items: parsed, cornerLibrary: cornerLibrary || !parsed.contains(.tab(.library)))
    }

    func contains(_ tab: NuvioAppTab) -> Bool { items.contains(.tab(tab)) }

    var showsAsk: Bool { items.contains(.ask) }

    /// Tabs with no bar item, presented as full-screen covers: Settings (the avatar) and, while Ask holds slot 3, Library.
    var offBarTabs: Set<NuvioAppTab> { Set(NuvioAppTab.allCases.filter { !contains($0) }) }
}

/// What a tap on a bar item does. Pure, extracted from the `TabView` selection binding (DR-55 §4).
enum BarSelectionOutcome: Equatable {
    /// Ask: open the sheet; the selected tab does not change, on screen or in state.
    case openAsk
    /// The selected tab again: scroll it to the top (Kotlin's re-tap handling).
    case reselect(NuvioAppTab)
    case select(NuvioAppTab)
    case ignore
}

enum BarSelectionPolicy {
    static func outcome(
        _ item: NuvioBarItem,
        selectedTab: NuvioAppTab,
        isAppReady: Bool,
        suppressesProfileSelection: Bool
    ) -> BarSelectionOutcome {
        switch item {
        case .ask:
            return isAppReady ? .openAsk : .ignore
        case .tab(let tab):
            if tab == .settings && suppressesProfileSelection { return .ignore }
            if tab == selectedTab { return .reselect(tab) }
            return (isAppReady || tab == .home) ? .select(tab) : .ignore
        }
    }
}

/// Whether this device draws the iPhone system tab bar (iOS 26+ on a phone). Only there does Swift apply the
/// published bar layout; every other layout draws its bar in Compose, which reads `PhoneNavPolicy` itself.
enum NuvioBarEnvironment {
    static var usesNativeTabBar: Bool {
        guard UIDevice.current.userInterfaceIdiom == .phone else { return false }
        if #available(iOS 26.0, *) { return true }
        return false
    }
}

enum NuvioAppTab: String, CaseIterable, Hashable, Identifiable {
    case home = "Home"
    case search = "Search"
    case library = "Library"
    case iptv = "Iptv"
    case sports = "Sports"
    case settings = "Settings"

    var id: String { rawValue }

    var fallbackTitle: String {
        String(localized: String.LocalizationValue(rawValue))
    }

    /// Tabs shown in the bottom bar. iOS only fits 5 before an overflow "More", so Profile/Settings
    /// lives in the top-right avatar instead (see NativeNavContentView).
    static var tabBarCases: [NuvioAppTab] { [.home, .search, .library, .iptv, .sports] }

    static func from(kotlinName: String?) -> NuvioAppTab? {
        switch kotlinName?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
        case "home": return .home
        case "search": return .search
        case "library": return .library
        case "iptv": return .iptv
        case "sports": return .sports
        case "settings", "profile": return .settings
        default: return nil
        }
    }

    var iconAssetName: String {
        switch self {
        case .home: return "NuvioTabHome"
        case .search: return "NuvioTabSearch"
        case .library: return "NuvioTabLibrary"
        case .iptv: return "NuvioTabIptv"
        case .sports: return "NuvioTabSports"
        case .settings: return "NuvioTabProfile"
        }
    }

    var fallbackSystemImage: String {
        switch self {
        case .home: return "house.fill"
        case .search: return "magnifyingglass"
        case .library: return "rectangle.stack.fill"
        case .iptv: return "tv.fill"
        case .sports: return "sportscourt.fill"
        case .settings: return "person.crop.circle.fill"
        }
    }
}

private enum NuvioNativeTabIcon {
    private static let legacyStaticIconSize = CGSize(width: 25, height: 25)

    static func image(for tab: NuvioAppTab) -> UIImage {
        if let asset = UIImage(named: tab.iconAssetName) {
            return UIGraphicsImageRenderer(size: legacyStaticIconSize).image { _ in
                asset
                    .withRenderingMode(.alwaysOriginal)
                    .draw(in: CGRect(origin: .zero, size: legacyStaticIconSize))
            }.withRenderingMode(.alwaysTemplate)
        }

        return (UIImage(systemName: tab.fallbackSystemImage) ?? UIImage())
            .withRenderingMode(.alwaysTemplate)
    }

    static func profileAvatar(
        name: String?,
        avatarColor: UIColor?,
        backgroundColor: UIColor?,
        avatarImage: UIImage?,
        selected: Bool,
        accent: UIColor
    ) -> UIImage {
        guard name != nil || avatarColor != nil || avatarImage != nil else {
            return image(for: .settings)
        }

        let size = CGSize(width: 28, height: 28)
        let baseColor = avatarColor
            ?? UIColor(red: 30 / 255, green: 136 / 255, blue: 229 / 255, alpha: 1)
        let fillColor = backgroundColor ?? baseColor.withAlphaComponent(0.15)
        let borderColor = selected ? accent : baseColor.withAlphaComponent(0.5)
        let initial = name?
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .prefix(1)
            .uppercased() ?? ""

        return UIGraphicsImageRenderer(size: size).image { _ in
            let rect = CGRect(origin: .zero, size: size).insetBy(dx: 1, dy: 1)
            fillColor.setFill()
            UIBezierPath(ovalIn: rect).fill()

            if let avatarImage {
                UIBezierPath(ovalIn: rect).addClip()
                drawAspectFill(image: avatarImage, in: rect)
            } else if !initial.isEmpty {
                let font = UIFont.systemFont(ofSize: size.height * 0.45, weight: .bold)
                let attributes: [NSAttributedString.Key: Any] = [
                    .font: font,
                    .foregroundColor: baseColor,
                ]
                let textSize = initial.size(withAttributes: attributes)
                initial.draw(
                    at: CGPoint(
                        x: rect.midX - textSize.width / 2,
                        y: rect.midY - textSize.height / 2
                    ),
                    withAttributes: attributes
                )
            } else {
                image(for: .settings)
                    .withTintColor(baseColor, renderingMode: .alwaysOriginal)
                    .draw(in: rect.insetBy(dx: 5.5, dy: 5.5))
            }

            borderColor.setStroke()
            let borderPath = UIBezierPath(ovalIn: rect.insetBy(dx: 0.75, dy: 0.75))
            borderPath.lineWidth = 1.5
            borderPath.stroke()
        }.withRenderingMode(.alwaysOriginal)
    }

    private static func drawAspectFill(image: UIImage, in rect: CGRect) {
        guard image.size.width > 0, image.size.height > 0 else { return }
        let scale = max(rect.width / image.size.width, rect.height / image.size.height)
        let drawSize = CGSize(width: image.size.width * scale, height: image.size.height * scale)
        image.draw(
            in: CGRect(
                x: rect.midX - drawSize.width / 2,
                y: rect.midY - drawSize.height / 2,
                width: drawSize.width,
                height: drawSize.height
            )
        )
    }
}

@available(iOS 16.0, *)
final class NativeTabIconStore: ObservableObject {
    private static let chromeDidChange = Notification.Name("NuvioNativeTabChromeDidChange")
    private static let accentKey = "NuvioNativeTabAccentColor"
    private static let profileNameKey = "NuvioNativeProfileName"
    private static let profileColorKey = "NuvioNativeProfileAvatarColor"
    private static let profileURLKey = "NuvioNativeProfileAvatarURL"
    private static let profileBackgroundKey = "NuvioNativeProfileAvatarBackgroundColor"

    @Published private(set) var revision = 0
    @Published private(set) var accentColor = UIColor(
        red: 0.96,
        green: 0.96,
        blue: 0.96,
        alpha: 1
    )

    private var observer: NSObjectProtocol?
    private var profileAvatarURL: String?
    private var profileAvatarImage: UIImage?
    private var profileAvatarTask: URLSessionDataTask?

    init() {
        UITabBar.appearance().unselectedItemTintColor = UIColor(
            red: 150 / 255,
            green: 156 / 255,
            blue: 163 / 255,
            alpha: 1
        )
        observer = NotificationCenter.default.addObserver(
            forName: Self.chromeDidChange,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            self?.reload()
        }
        reload()
    }

    deinit {
        if let observer {
            NotificationCenter.default.removeObserver(observer)
        }
        profileAvatarTask?.cancel()
    }

    func image(for tab: NuvioAppTab, selected: Bool) -> UIImage {
        guard tab == .settings else {
            return NuvioNativeTabIcon.image(for: tab)
        }

        let defaults = UserDefaults.standard
        return NuvioNativeTabIcon.profileAvatar(
            name: defaults.string(forKey: Self.profileNameKey),
            avatarColor: UIColor(hexString: defaults.string(forKey: Self.profileColorKey)),
            backgroundColor: UIColor(hexString: defaults.string(forKey: Self.profileBackgroundKey)),
            avatarImage: profileAvatarImage,
            selected: selected,
            accent: accentColor
        )
    }

    private func reload() {
        let defaults = UserDefaults.standard
        accentColor = UIColor(hexString: defaults.string(forKey: Self.accentKey))
            ?? UIColor(red: 0.96, green: 0.96, blue: 0.96, alpha: 1)

        let nextURL = defaults.string(forKey: Self.profileURLKey)
        guard nextURL != profileAvatarURL else {
            revision &+= 1
            return
        }

        profileAvatarTask?.cancel()
        profileAvatarTask = nil
        profileAvatarURL = nextURL
        profileAvatarImage = nil
        revision &+= 1

        guard let nextURL, let url = URL(string: nextURL) else { return }
        profileAvatarTask = URLSession.shared.dataTask(with: url) { [weak self] data, _, _ in
            guard let data, let image = UIImage(data: data) else { return }
            DispatchQueue.main.async {
                guard let self, self.profileAvatarURL == nextURL else { return }
                self.profileAvatarImage = image
                self.revision &+= 1
            }
        }
        profileAvatarTask?.resume()
    }
}

@available(iOS 16.0, *)
@MainActor
final class NativeProfileTabInteractionCoordinator: NSObject, UIGestureRecognizerDelegate {
    var onLongPress: (() -> Void)?
    private(set) var isHandlingLongPress = false
    private(set) var suppressesProfileSelection = false
    private weak var tabBarController: UITabBarController?
    private var selectedIndexBeforeLongPress: Int?
    private let competingRecognizers = NSHashTable<UIGestureRecognizer>.weakObjects()
    private lazy var recognizer: UILongPressGestureRecognizer = {
        let recognizer = UILongPressGestureRecognizer(
            target: self,
            action: #selector(handleLongPress(_:))
        )
        recognizer.minimumPressDuration = 0.45
        recognizer.cancelsTouchesInView = true
        recognizer.delegate = self
        return recognizer
    }()

    func attach(to tabBarController: UITabBarController) {
        guard self.tabBarController !== tabBarController else { return }
        self.tabBarController?.tabBar.removeGestureRecognizer(recognizer)
        tabBarController.tabBar.addGestureRecognizer(recognizer)
        self.tabBarController = tabBarController
    }

    func gestureRecognizer(
        _ gestureRecognizer: UIGestureRecognizer,
        shouldReceive touch: UITouch
    ) -> Bool {
        guard gestureRecognizer === recognizer,
              let tabBar = tabBarController?.tabBar,
              let profileItem = tabBar.items?.last else {
            return false
        }
        competingRecognizers.removeAllObjects()
        guard #available(iOS 17.0, *),
              let profileFrame = profileItem.frame(in: tabBar) else { return false }
        return profileFrame.contains(touch.location(in: tabBar))
    }

    func gestureRecognizer(
        _ gestureRecognizer: UIGestureRecognizer,
        shouldRecognizeSimultaneouslyWith otherGestureRecognizer: UIGestureRecognizer
    ) -> Bool {
        guard gestureRecognizer === recognizer || otherGestureRecognizer === recognizer else {
            return false
        }
        competingRecognizers.add(
            gestureRecognizer === recognizer ? otherGestureRecognizer : gestureRecognizer
        )
        return true
    }

    @objc private func handleLongPress(_ recognizer: UILongPressGestureRecognizer) {
        switch recognizer.state {
        case .began:
            selectedIndexBeforeLongPress = tabBarController?.selectedIndex
            isHandlingLongPress = true
            suppressesProfileSelection = true
            UIImpactFeedbackGenerator(style: .medium).impactOccurred()
            onLongPress?()
            competingRecognizers.allObjects.forEach { competingRecognizer in
                competingRecognizer.isEnabled = false
                competingRecognizer.isEnabled = true
            }
            if let selectedIndexBeforeLongPress {
                tabBarController?.selectedIndex = selectedIndexBeforeLongPress
            }
        case .ended, .cancelled, .failed:
            let selectedIndex = selectedIndexBeforeLongPress
            isHandlingLongPress = false
            DispatchQueue.main.async { [weak self] in
                guard let self else { return }
                if let selectedIndex {
                    self.tabBarController?.selectedIndex = selectedIndex
                }
                self.selectedIndexBeforeLongPress = nil
                self.suppressesProfileSelection = false
            }
        default:
            break
        }
    }
}

@available(iOS 16.0, *)
@MainActor
final class AppNavigationCoordinator: ObservableObject {
    @Published var selectedTab: NuvioAppTab = .home
    @Published private(set) var isAppReady = false
    @Published private var localizedTabTitles: [NuvioAppTab: String] = [:]
    @Published private(set) var localizedSwitchProfileTitle = ""
    @Published private(set) var localizedAddProfileTitle = ""
    @Published var isProfileSwitcherPresented = false
    /// A tab with no bar item (Profile/Settings always; Library while Ask holds slot 3, DR-55) cannot go
    /// through `selectedTab` — it presents as a full-screen cover instead. Nil when no cover is up.
    @Published var presentedCover: NuvioAppTab?
    private var tabBeforeCover: NuvioAppTab = .home
    /// The iPhone system bar Kotlin published (DR-55). Stays today's bar on every other layout.
    @Published private(set) var barLayout: NativeBarLayout = .fallback

    var isSettingsPresented: Bool { presentedCover == .settings }

    let homeCoordinator = TabNavigationCoordinator()
    let searchCoordinator = TabNavigationCoordinator()
    let libraryCoordinator = TabNavigationCoordinator()
    let iptvCoordinator = TabNavigationCoordinator()
    let sportsCoordinator = TabNavigationCoordinator()
    let settingsCoordinator = TabNavigationCoordinator()
    let profileSwitcherController = NativeProfileSwitcherController()
    let profileTabInteraction = NativeProfileTabInteractionCoordinator()

    private var childCoordinatorObservers: [AnyCancellable] = []
    private var chromeObserver: AnyCancellable?
    private var frontHostObserver: AnyCancellable?
    private var publishedFrontStack: String?
    private weak var publishedFrontRoute: AnyObject?
    private static let barItemsKey = "NuvioNativeTabBarItems"
    private static let cornerLibraryKey = "NuvioNativeCornerLibrary"

    /// True when the active tab is at its root (no pushed full-screen route). Drives the top-right
    /// profile avatar, which hides on pushed screens (player, live TV, detail) like the tab bar does.
    var activeTabIsAtRoot: Bool {
        coordinator(for: selectedTab).path.isEmpty
    }

    init() {
        profileTabInteraction.onLongPress = { [weak self] in
            guard let self, self.isAppReady else { return }
            self.isProfileSwitcherPresented = true
        }
        // Republish when any child coordinator's nav stack changes, so `activeTabIsAtRoot` stays live.
        childCoordinatorObservers = allCoordinators.map { child in
            child.objectWillChange.sink { [weak self] in self?.objectWillChange.send() }
        }
        // DR-55: Kotlin publishes the bar layout with the existing chrome-changed notification.
        chromeObserver = NotificationCenter.default
            .publisher(for: Notification.Name("NuvioNativeTabChromeDidChange"))
            .sink { [weak self] _ in
                guard let self else { return }
                DispatchQueue.main.async { [weak self] in self?.reloadBarLayout() }
            }
        // DR-55 §5: tell Kotlin which Compose host is in front, so exactly that one presents the Ask sheet.
        // objectWillChange fires before the change; the hop reads the state after it.
        frontHostObserver = objectWillChange
            .sink { [weak self] _ in
                guard let self else { return }
                DispatchQueue.main.async { [weak self] in self?.publishFrontHost() }
            }
        reloadBarLayout()
        publishFrontHost()
    }

    private func reloadBarLayout() {
        guard NuvioBarEnvironment.usesNativeTabBar else { return }
        let defaults = UserDefaults.standard
        let next = NativeBarLayout.parse(
            items: defaults.string(forKey: Self.barItemsKey),
            cornerLibrary: defaults.bool(forKey: Self.cornerLibraryKey)
        )
        guard next != barLayout else { return }
        barLayout = next
        apply(TabActivationPolicy.reconcile(activationState, offBar: next.offBarTabs))
    }

    private func publishFrontHost() {
        let stack = presentedCover ?? selectedTab
        let route = coordinator(for: stack).path.last?.route
        let routeObject = route.map { $0 as AnyObject }
        if publishedFrontStack == stack.rawValue && publishedFrontRoute === routeObject { return }
        publishedFrontStack = stack.rawValue
        publishedFrontRoute = routeObject
        NativeTabBridgeKt.nativeFrontHostChanged(name: stack.rawValue, route: route)
    }

    private var activationState: TabActivationState {
        TabActivationState(selectedTab: selectedTab, tabBeforeCover: tabBeforeCover, cover: presentedCover)
    }

    private func apply(_ next: TabActivationState) {
        tabBeforeCover = next.tabBeforeCover
        if selectedTab != next.selectedTab { selectedTab = next.selectedTab }
        if presentedCover != next.cover { presentedCover = next.cover }
    }

    /// Library has no bar item while Ask holds slot 3: its corner button and every "open Library" land on its cover.
    var libraryInBar: Bool { barLayout.contains(.library) }

    private var allCoordinators: [TabNavigationCoordinator] {
        [homeCoordinator, searchCoordinator, libraryCoordinator, iptvCoordinator, sportsCoordinator, settingsCoordinator]
    }

    func coordinator(for tab: NuvioAppTab) -> TabNavigationCoordinator {
        switch tab {
        case .home: return homeCoordinator
        case .search: return searchCoordinator
        case .library: return libraryCoordinator
        case .iptv: return iptvCoordinator
        case .sports: return sportsCoordinator
        case .settings: return settingsCoordinator
        }
    }

    func activateTab(named tabName: String) {
        guard let tab = NuvioAppTab.from(kotlinName: tabName) else { return }
        // DR-40: landing on a tab from under a cover closes the cover; dismissing it then restores
        // `tabBeforeCover`, which is the tab just landed on, not the one the cover was opened from.
        // DR-55: an off-bar tab (Settings, Library while Ask holds its slot) opens as a cover instead.
        apply(TabActivationPolicy.activate(tab, isAppReady: isAppReady, offBar: barLayout.offBarTabs, state: activationState))
    }

    func presentSettings() {
        guard isAppReady else { return }
        activateTab(named: NuvioAppTab.settings.rawValue)
    }

    func coverDismissed() {
        // Closing a cover should end at its root next time, not back inside whichever page was open — the cover
        // keeps its stack otherwise. Only off-bar stacks: Library's stack is the tab's own when it is in the bar.
        for tab in barLayout.offBarTabs where tab != presentedCover {
            coordinator(for: tab).popToRoot()
        }
        // Swapping one cover for another dismisses the first while the second is already set: keep the tab.
        if presentedCover == nil {
            selectedTab = tabBeforeCover
        }
    }

    func closeCover() {
        presentedCover = nil
    }

    func title(for tab: NuvioAppTab) -> String {
        localizedTabTitles[tab] ?? tab.fallbackTitle
    }

    func updateTabTitles(
        home: String,
        search: String,
        library: String,
        iptv: String,
        sports: String,
        profile: String,
        switchProfile: String,
        addProfile: String
    ) {
        localizedTabTitles = [
            .home: home,
            .search: search,
            .library: library,
            .iptv: iptv,
            .sports: sports,
            .settings: profile,
        ]
        localizedSwitchProfileTitle = switchProfile
        localizedAddProfileTitle = addProfile
    }

    func updateAppReady(_ ready: Bool) {
        isAppReady = ready
        if !ready {
            isProfileSwitcherPresented = false
            // The gate (login / profile picker) renders behind this cover, so leaving the main
            // app while Settings is open would strand the user on a screen whose Sign In and
            // Sign Out buttons appear to do nothing. Same for the Library cover (DR-55).
            presentedCover = nil
            selectedTab = .home
            allCoordinators.forEach { $0.popToRoot() }
        }
    }

    func openProfileManagement() {
        isProfileSwitcherPresented = false
        updateAppReady(false)
        profileSwitcherController.requestManageProfiles()
    }

    func tab(for target: TabNavigationCoordinator) -> NuvioAppTab? {
        NuvioAppTab.allCases.first { coordinator(for: $0) === target }
    }

    func push(
        _ route: AppRoute,
        from origin: TabNavigationCoordinator,
        launchSingleTop: Bool
    ) {
        guard isAppReady else {
            AppKt.disposeRoute(route: route)
            return
        }
        let targetTab = NuvioAppTab.from(kotlinName: route.preferredTabName)
            ?? tab(for: origin)
            ?? selectedTab
        // An off-bar tab (Settings; Library while Ask holds its slot, DR-55) has no tab to select, so its
        // destinations push onto the cover's stack — assigning it here would leave the TabView on an
        // unselectable or hidden tag and fall back to Home, stranding the route on an invisible stack.
        if barLayout.offBarTabs.contains(targetTab) {
            activateTab(named: targetTab.rawValue)
            coordinator(for: targetTab).push(route, launchSingleTop: launchSingleTop)
            return
        }
        let target = coordinator(for: targetTab)
        selectedTab = targetTab
        target.push(route, launchSingleTop: launchSingleTop)
    }

    func replace(_ route: AppRoute, in target: TabNavigationCoordinator) {
        guard isAppReady else {
            AppKt.disposeRoute(route: route)
            return
        }
        if let targetTab = tab(for: target), !barLayout.offBarTabs.contains(targetTab) {
            selectedTab = targetTab
        }
        target.replace(route)
    }
}

@available(iOS 16.0, *)
struct NativeNavComposeView: UIViewControllerRepresentable {
    let tab: NuvioAppTab
    let usesNativeTabBar: Bool
    let usesTabletFloatingTabBar: Bool
    let coordinator: TabNavigationCoordinator
    let appCoordinator: AppNavigationCoordinator

    func makeUIViewController(context: Context) -> UIViewController {
        let verticalBar = VerticalBar()
        let controller = MainViewControllerKt.MainViewController(
            initialTabName: tab.rawValue,
            useNativeTabBar: usesNativeTabBar,
            useTabletFloatingTabBar: usesTabletFloatingTabBar,
            onNavigate: { route, launchSingleTop in
                appCoordinator.push(
                    route,
                    from: coordinator,
                    launchSingleTop: launchSingleTop.boolValue
                )
            },
            onGoBack: {
                coordinator.pop()
            },
            onReplace: { route in
                appCoordinator.replace(route, in: coordinator)
            },
            onActivate: { tabName in
                appCoordinator.activateTab(named: tabName)
            },
            onAppReady: { ready in
                appCoordinator.updateAppReady(ready.boolValue)
            },
            onTabTitles: { home, search, library, iptv, sports, profile, switchProfile, addProfile in
                appCoordinator.updateTabTitles(
                    home: home,
                    search: search,
                    library: library,
                    iptv: iptv,
                    sports: sports,
                    profile: profile,
                    switchProfile: switchProfile,
                    addProfile: addProfile
                )
            },
            nativeProfileSwitcherController: appCoordinator.profileSwitcherController,
            verticalBar: verticalBar
        )
        return NuvioComposeHost.wrap(
            controller,
            verticalBar: verticalBar,
            onTabBarControllerAvailable: { tabBarController in
                appCoordinator.profileTabInteraction.attach(to: tabBarController)
            }
        )
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

@available(iOS 16.0, *)
struct DetailComposeView: UIViewControllerRepresentable {
    let route: AppRoute
    let coordinator: TabNavigationCoordinator
    let appCoordinator: AppNavigationCoordinator

    func makeUIViewController(context: Context) -> UIViewController {
        let verticalBar = VerticalBar()
        let hinge = Hinge()
        let controller = MainViewControllerKt.ScreenViewController(
            route: route,
            onNavigate: { newRoute, launchSingleTop in
                appCoordinator.push(
                    newRoute,
                    from: coordinator,
                    launchSingleTop: launchSingleTop.boolValue
                )
            },
            onGoBack: {
                coordinator.pop()
            },
            onReplace: { newRoute in
                appCoordinator.replace(newRoute, in: coordinator)
            },
            onActivate: { tabName in
                appCoordinator.activateTab(named: tabName)
            },
            verticalBar: verticalBar,
            hinge: hinge
        )
        return NuvioComposeHost.wrap(
            controller,
            disablesInteractiveContentPopGesture: route is PlayerRoute,
            verticalBar: verticalBar,
            hinge: route is PlayerRoute ? hinge : nil
        )
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

@available(iOS 16.0, *)
struct TabContentView: View {
    let tab: NuvioAppTab
    let usesNativeTabBar: Bool
    let usesTabletFloatingTabBar: Bool
    @ObservedObject var coordinator: TabNavigationCoordinator
    @ObservedObject var appCoordinator: AppNavigationCoordinator

    var body: some View {
        NavigationStack(
            path: Binding(
                get: { coordinator.path },
                set: { coordinator.setPath($0) }
            )
        ) {
            NativeNavComposeView(
                tab: tab,
                usesNativeTabBar: usesNativeTabBar,
                usesTabletFloatingTabBar: usesTabletFloatingTabBar,
                coordinator: coordinator,
                appCoordinator: appCoordinator
            )
            .ignoresSafeArea(.all)
            .navigationTitle(appCoordinator.title(for: tab))
            .navigationBarHidden(true)
            .navigationDestination(for: RouteWrapper.self) { wrapper in
                // Settings (and Library while Ask holds its slot) is a cover rather than a tab, so
                // `selectedTab` stays on whichever tab is behind it — gating on it alone would blank
                // every pushed page on the cover.
                if appCoordinator.selectedTab == tab
                    || appCoordinator.presentedCover == tab {
                    DetailDestinationView(
                        wrapper: wrapper,
                        coordinator: coordinator,
                        appCoordinator: appCoordinator
                    )
                    // A native replace keeps the same NavigationStack depth.
                    // Keying by the wrapper forces SwiftUI to replace the
                    // embedded Compose controller instead of reusing the old
                    // screen with the new route's toolbar preferences.
                    .id(wrapper.id)
                } else {
                    Color.clear
                }
            }
        }
        // Tab-bar visibility is a preference emitted by the active navigation
        // stack. Applying it here keeps the authentication/profile gate truly
        // full-screen on iOS 26, where a modifier on TabView itself is ignored.
        .toolbar(
            usesNativeTabBar && appCoordinator.isAppReady && coordinator.path.isEmpty
                ? Visibility.visible
                : Visibility.hidden,
            for: .tabBar
        )
    }
}

@available(iOS 16.0, *)
private struct NativeToolbarReadabilityFade: View {
    var body: some View {
        Rectangle()
            .fill(
                LinearGradient(
                    stops: [
                        .init(color: Color(uiColor: nuvioBackgroundColor), location: 0),
                        .init(color: Color(uiColor: nuvioBackgroundColor).opacity(0.78), location: 0.55),
                        .init(color: Color(uiColor: nuvioBackgroundColor).opacity(0), location: 1),
                    ],
                    startPoint: .top,
                    endPoint: .bottom
                )
            )
            .frame(height: 120)
            .ignoresSafeArea(edges: .top)
            .allowsHitTesting(false)
            .accessibilityHidden(true)
    }
}

@available(iOS 16.0, *)
private struct DetailDestinationView: View {
    let wrapper: RouteWrapper
    @ObservedObject var coordinator: TabNavigationCoordinator
    @ObservedObject var appCoordinator: AppNavigationCoordinator

    private var usesComposeNavigationHeader: Bool {
        wrapper.route is DetailRoute || wrapper.route is StreamRoute
    }

    private var respectsNativeNavigationSafeArea: Bool {
        wrapper.route is FolderDetailRoute
    }

    private var hidesNativeNavigationBar: Bool {
        wrapper.route.hidesNavigationBar
    }

    private var showsReadabilityFade: Bool {
        !hidesNativeNavigationBar && !usesComposeNavigationHeader
    }

    private var content: some View {
        ZStack(alignment: .top) {
            if respectsNativeNavigationSafeArea {
                DetailComposeView(
                    route: wrapper.route,
                    coordinator: coordinator,
                    appCoordinator: appCoordinator
                )
                .ignoresSafeArea(.all, edges: [.horizontal, .bottom])
            } else {
                DetailComposeView(
                    route: wrapper.route,
                    coordinator: coordinator,
                    appCoordinator: appCoordinator
                )
                .ignoresSafeArea(.all)
            }

            if showsReadabilityFade {
                NativeToolbarReadabilityFade()
            }
        }
        .navigationTitle(wrapper.route.title ?? "")
        .navigationBarTitleDisplayMode(.inline)
        .toolbarRole(usesComposeNavigationHeader ? .editor : .automatic)
        .toolbar {
            if usesComposeNavigationHeader {
                ToolbarItem(placement: .principal) {
                    Color.clear.frame(width: 1, height: 1)
                }
            }
        }
        .toolbar(.hidden, for: .tabBar)
        .toolbar(
            hidesNativeNavigationBar ? Visibility.hidden : Visibility.visible,
            for: .navigationBar
        )
        .verticalBarDisabled(wrapper.route is PlayerRoute)
    }

    @ViewBuilder
    var body: some View {
        if #available(iOS 26.0, *), !usesComposeNavigationHeader {
            content.navigationSubtitle(wrapper.route.subtitle ?? "")
        } else {
            content
        }
    }
}

private extension View {
    @ViewBuilder
    func verticalBarDisabled(_ disabled: Bool) -> some View {
        #if TUVORA_HAS_IOS_VERTICAL_BAR
        if #available(iOS 27.1, *), disabled {
            toolbarVerticalBehavior(.disabled)
        } else {
            self
        }
        #else
        self
        #endif
    }
}

@available(iOS 26.0, *)
private struct NativeProfileItem: Identifiable, Equatable {
    let id: Int32
    let name: String
    let avatarColor: UIColor
    let avatarBackgroundColor: UIColor
    let avatarURL: URL?
    let pinEnabled: Bool
    let active: Bool
    let kidsTag: String
    let accessibilityLabel: String

    init(_ option: NativeProfileOption) {
        id = option.profileIndex
        name = option.name
        avatarColor = UIColor(hexString: option.avatarColorHex)
            ?? UIColor(red: 30 / 255, green: 136 / 255, blue: 229 / 255, alpha: 1)
        avatarBackgroundColor = UIColor(hexString: option.avatarBackgroundColorHex)
            ?? avatarColor.withAlphaComponent(0.16)
        avatarURL = option.avatarImageUrl.flatMap(URL.init(string:))
        pinEnabled = option.pinEnabled
        active = option.active
        kidsTag = option.isKids ? option.kidsTag : ""
        accessibilityLabel = option.accessibilityLabel
    }
}

@available(iOS 26.0, *)
@MainActor
private final class NativeProfileSwitcherViewModel: ObservableObject {
    @Published private(set) var profiles: [NativeProfileItem] = []
    @Published private(set) var isLoaded = false
    @Published private(set) var canAddProfile = false
    @Published var lockedProfile: NativeProfileItem?
    @Published var pin = ""
    @Published var errorMessage: String?
    @Published private(set) var isSubmitting = false

    private let controller: NativeProfileSwitcherController

    init(controller: NativeProfileSwitcherController) {
        self.controller = controller
        apply(controller.currentState())
    }

    func startObserving() {
        controller.observeState { [weak self] state in
            self?.apply(state)
        }
    }

    func stopObserving() {
        controller.stopObserving()
    }

    func choose(_ profile: NativeProfileItem, onComplete: @escaping () -> Void) {
        if profile.pinEnabled && !profile.active {
            lockedProfile = profile
            pin = ""
            errorMessage = nil
        } else {
            submit(profile, pin: nil, onComplete: onComplete)
        }
    }

    func updatePin(_ value: String) {
        pin = String(value.filter(\.isNumber).prefix(4))
        errorMessage = nil
    }

    func unlock(onComplete: @escaping () -> Void) {
        guard let lockedProfile, pin.count == 4 else { return }
        submit(lockedProfile, pin: pin, onComplete: onComplete)
    }

    func cancelUnlock() {
        lockedProfile = nil
        pin = ""
        errorMessage = nil
    }

    private func apply(_ state: NativeProfileSwitcherState) {
        profiles = state.profiles.map(NativeProfileItem.init)
        isLoaded = state.isLoaded
        canAddProfile = state.canAddProfile
    }

    private func submit(
        _ profile: NativeProfileItem,
        pin: String?,
        onComplete: @escaping () -> Void
    ) {
        guard !isSubmitting else { return }
        isSubmitting = true
        errorMessage = nil
        controller.chooseProfile(profileIndex: profile.id, pin: pin) { [weak self] result in
            Task { @MainActor [weak self] in
                guard let self else { return }
                self.isSubmitting = false
                if result.unlocked {
                    onComplete()
                } else if let message = result.message, !message.isEmpty {
                    self.errorMessage = message
                } else if result.retryAfterSeconds > 0 {
                    self.errorMessage = "Try again in \(result.retryAfterSeconds) seconds."
                } else {
                    self.errorMessage = "Incorrect PIN."
                }
            }
        }
    }
}

@available(iOS 26.0, *)
private struct NativeProfileAvatarView: View {
    let profile: NativeProfileItem

    var body: some View {
        ZStack {
            Circle().fill(Color(uiColor: profile.avatarBackgroundColor))
            if let avatarURL = profile.avatarURL {
                AsyncImage(url: avatarURL) { phase in
                    if let image = phase.image {
                        image
                            .resizable()
                            .scaledToFill()
                    } else {
                        initial
                    }
                }
            } else {
                initial
            }
        }
        .clipShape(Circle())
        .overlay {
            Circle().strokeBorder(
                Color(uiColor: profile.avatarColor).opacity(profile.active ? 1 : 0.45),
                lineWidth: profile.active ? 2.5 : 1.5
            )
        }
    }

    private var initial: some View {
        Text(profile.name.trimmingCharacters(in: .whitespacesAndNewlines).prefix(1).uppercased())
            .font(.system(size: 20, weight: .bold, design: .rounded))
            .foregroundStyle(Color(uiColor: profile.avatarColor))
    }
}

@available(iOS 26.0, *)
private struct NativeProfileSwitcherView: View {
    @Environment(\.dismiss) private var dismiss
    @StateObject private var model: NativeProfileSwitcherViewModel
    let title: String
    let addProfileTitle: String
    let onManageProfiles: () -> Void

    init(
        controller: NativeProfileSwitcherController,
        title: String,
        addProfileTitle: String,
        onManageProfiles: @escaping () -> Void
    ) {
        _model = StateObject(
            wrappedValue: NativeProfileSwitcherViewModel(controller: controller)
        )
        self.title = title
        self.addProfileTitle = addProfileTitle
        self.onManageProfiles = onManageProfiles
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text(title)
                .font(.headline)

            if model.isLoaded {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(alignment: .top, spacing: 14) {
                        ForEach(model.profiles) { profile in
                            Button {
                                model.choose(profile, onComplete: dismiss.callAsFunction)
                            } label: {
                                VStack(spacing: 6) {
                                    NativeProfileAvatarView(profile: profile)
                                        .frame(width: 52, height: 52)
                                        .overlay(alignment: .bottomTrailing) {
                                            if profile.pinEnabled {
                                                Image(systemName: "lock.fill")
                                                    .font(.system(size: 9, weight: .bold))
                                                    .foregroundStyle(.white)
                                                    .frame(width: 18, height: 18)
                                                    .background(.black.opacity(0.72), in: Circle())
                                            }
                                        }

                                    Text(profile.name)
                                        .font(.caption)
                                        .lineLimit(1)
                                        .frame(width: 64)
                                    if !profile.kidsTag.isEmpty {
                                        Text(profile.kidsTag)
                                            .font(.caption2)
                                            .foregroundStyle(.secondary)
                                            .lineLimit(1)
                                    }
                                }
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel(profile.accessibilityLabel.isEmpty ? profile.name : profile.accessibilityLabel)
                            .disabled(model.isSubmitting)
                        }

                        if model.canAddProfile {
                            Button {
                                onManageProfiles()
                            } label: {
                                VStack(spacing: 6) {
                                    Image(systemName: "plus")
                                        .font(.system(size: 19, weight: .semibold))
                                        .frame(width: 52, height: 52)
                                        .background(.secondary.opacity(0.12), in: Circle())
                                    Text(addProfileTitle)
                                        .font(.caption)
                                        .multilineTextAlignment(.center)
                                        .frame(width: 64)
                                }
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
            } else {
                ProgressView()
                    .frame(maxWidth: .infinity)
            }

            if let lockedProfile = model.lockedProfile {
                Divider()
                Text("Enter PIN for \(lockedProfile.name)")
                    .font(.subheadline.weight(.semibold))

                SecureField("4-digit PIN", text: Binding(
                    get: { model.pin },
                    set: model.updatePin
                ))
                .keyboardType(.numberPad)
                .textContentType(.password)
                .multilineTextAlignment(.center)
                .font(.title3.monospacedDigit())
                .padding(.horizontal, 12)
                .frame(height: 42)
                .background(.secondary.opacity(0.1), in: RoundedRectangle(cornerRadius: 12))

                if let errorMessage = model.errorMessage {
                    Text(errorMessage)
                        .font(.caption)
                        .foregroundStyle(.red)
                        .fixedSize(horizontal: false, vertical: true)
                }

                HStack {
                    Button("Cancel", action: model.cancelUnlock)
                    Spacer()
                    Button("Unlock") {
                        model.unlock(onComplete: dismiss.callAsFunction)
                    }
                    .disabled(model.pin.count != 4 || model.isSubmitting)
                }
            }
        }
        .padding(18)
        .frame(minWidth: 250, idealWidth: 330, maxWidth: 360)
        .presentationCompactAdaptation(.popover)
        .presentationSizing(.fitted)
        .onAppear(perform: model.startObserving)
        .onDisappear(perform: model.stopObserving)
    }
}

@available(iOS 16.0, *)
struct NativeNavContentView: View {
    @StateObject private var appCoordinator = AppNavigationCoordinator()
    @StateObject private var iconStore = NativeTabIconStore()
    /// DR-55 §4: true for the one run-loop turn in which the system bar shows Ask selected (see `barSelection`).
    @State private var askSelectionEcho = false

    private var usesNativeTabBar: Bool {
        NuvioBarEnvironment.usesNativeTabBar
    }

    private var usesTabletFloatingTabBar: Bool {
        UIDevice.current.userInterfaceIdiom == .pad
    }

    private var tabSelection: Binding<NuvioAppTab> {
        Binding(
            get: { appCoordinator.selectedTab },
            set: { newTab in applyBarSelection(.tab(newTab)) }
        )
    }

    /// DR-55 §4: the system bar's selection. Ask is never selected: the setter refuses it, opens the sheet through
    /// Kotlin, and re-asserts the unchanged tab. Intercepted here, never in the UIKit delegate (gone on iOS 27).
    private var barSelection: Binding<NuvioBarItem> {
        Binding(
            get: { askSelectionEcho ? .ask : .tab(appCoordinator.selectedTab) },
            set: { item in applyBarSelection(item) }
        )
    }

    private func applyBarSelection(_ item: NuvioBarItem) {
        switch BarSelectionPolicy.outcome(
            item,
            selectedTab: appCoordinator.selectedTab,
            isAppReady: appCoordinator.isAppReady,
            suppressesProfileSelection: appCoordinator.profileTabInteraction.suppressesProfileSelection
        ) {
        case .openAsk:
            // UIKit has already switched the bar to the (empty) Ask tab when this setter runs. Refusing the value
            // alone left SwiftUI and UIKit disagreeing: the bar drew the old tab, but UIKit never re-selected it, so
            // that tab's Compose host stayed paused (frozen screen) and could not present the sheet (2026-12-08,
            // iPhone 17 Pro sim). So the bar briefly agrees Ask is selected, then really returns to the tab the user
            // was on, and Ask opens one turn later, from a host that is on screen again.
            askSelectionEcho = true
            DispatchQueue.main.async {
                askSelectionEcho = false
                DispatchQueue.main.async { NativeTabBridgeKt.nativeAskOpen() }
            }
        case .reselect(let tab):
            NativeTabBridgeKt.nativeTabSelect(tabName: tab.rawValue)
        case .select(let tab):
            appCoordinator.selectedTab = tab
        case .ignore:
            break
        }
    }

    private var legacyTabs: some View {
        TabView(selection: tabSelection) {
            ForEach(NuvioAppTab.tabBarCases, id: \.self) { tab in
                TabContentView(
                    tab: tab,
                    usesNativeTabBar: usesNativeTabBar,
                    usesTabletFloatingTabBar: usesTabletFloatingTabBar,
                    coordinator: appCoordinator.coordinator(for: tab),
                    appCoordinator: appCoordinator
                )
                .tabItem {
                    Label {
                        Text(appCoordinator.title(for: tab))
                    } icon: {
                        Image(
                            uiImage: iconStore.image(
                                for: tab,
                                selected: appCoordinator.selectedTab == tab
                            )
                        )
                        .id(
                            "\(tab.rawValue)-\(iconStore.revision)-" +
                                "\(appCoordinator.selectedTab == tab)"
                        )
                    }
                }
                .tag(tab)
            }
        }
        .tint(Color(uiColor: iconStore.accentColor))
    }

    @available(iOS 26.0, *)
    private var nativeTabs: some View {
        // DR-55: Ask and Library are both always declared and `.hidden(_:)` shows one of them, as Kotlin's
        // PhoneNavPolicy published (slot 3: Ask when offered, else Library). Keeping the tab list fixed avoids
        // dismissing a cover when the bar changes. A hidden Library draws nothing: its stack lives in the cover then.
        TabView(selection: barSelection) {
            nativeTab(.home)
            nativeTab(.search)
            Tab(value: NuvioBarItem.ask) {
                Color.clear
            } label: {
                Label {
                    Text(verbatim: "Ask")
                } icon: {
                    Image(systemName: "sparkles")
                }
            }
            .hidden(!appCoordinator.barLayout.showsAsk)
            nativeTab(.library, drawsContent: appCoordinator.libraryInBar)
                .hidden(!appCoordinator.libraryInBar)
            nativeTab(.iptv)
            nativeTab(.sports)
        }
        .tint(Color(uiColor: iconStore.accentColor))
        .tabBarMinimizeBehavior(.automatic)
    }

    @available(iOS 26.0, *)
    private func nativeTab(_ tab: NuvioAppTab, drawsContent: Bool = true) -> some TabContent<NuvioBarItem> {
        Tab(value: NuvioBarItem.tab(tab)) {
            if drawsContent {
                TabContentView(
                    tab: tab,
                    usesNativeTabBar: usesNativeTabBar,
                    usesTabletFloatingTabBar: usesTabletFloatingTabBar,
                    coordinator: appCoordinator.coordinator(for: tab),
                    appCoordinator: appCoordinator
                )
            } else {
                Color.clear
            }
        } label: {
            Label {
                Text(appCoordinator.title(for: tab))
            } icon: {
                Image(
                    uiImage: iconStore.image(
                        for: tab,
                        selected: appCoordinator.selectedTab == tab
                    )
                )
                .id(
                    "\(tab.rawValue)-\(iconStore.revision)-" +
                        "\(appCoordinator.selectedTab == tab)"
                )
            }
        }
    }

    @ViewBuilder
    private var tabsContainer: some View {
        if #available(iOS 26.0, *), usesNativeTabBar {
            nativeTabs
        } else {
            legacyTabs
        }
    }

    // Profile/Settings left the bottom bar (iPhone fits only 5 tabs), so it lives as a top-right
    // avatar. Tap opens Settings; long-press opens the quick profile switcher. iPad has room for a
    // Profile entry in its floating bar, so this corner avatar is omitted there (see `body`).
    private var profileAvatarButton: some View {
        Button {
            appCoordinator.presentSettings()
        } label: {
            Image(uiImage: iconStore.image(for: .settings, selected: false))
                .frame(width: 30, height: 30)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(appCoordinator.title(for: .settings))
        .modifier(ProfileSwitcherPopoverModifier(appCoordinator: appCoordinator))
    }

    // DR-55 §3.5: Library's home while Ask holds slot 3. Same visibility rule as the avatar, left of it.
    private var libraryCornerButton: some View {
        Button {
            appCoordinator.activateTab(named: NuvioAppTab.library.rawValue)
        } label: {
            Image(uiImage: iconStore.image(for: .library, selected: false))
                .renderingMode(.template)
                .resizable()
                .scaledToFit()
                .frame(width: 18, height: 18)
                .foregroundStyle(.white)
                .frame(width: 30, height: 30)
                .background(.black.opacity(0.35), in: Circle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(appCoordinator.title(for: .library))
    }

    /// A tab with no bar item, shown full screen (Settings; Library while Ask holds its slot), closed with an X.
    @ViewBuilder
    private func coverContent(for tab: NuvioAppTab) -> some View {
        ZStack(alignment: .topLeading) {
            // usesNativeTabBar: true tells the embedded Compose app to hide its own bottom nav bar,
            // so the cover shows only its screen (no redundant tab bar).
            TabContentView(
                tab: tab,
                usesNativeTabBar: true,
                usesTabletFloatingTabBar: usesTabletFloatingTabBar,
                coordinator: appCoordinator.coordinator(for: tab),
                appCoordinator: appCoordinator
            )
            .ignoresSafeArea()

            // Only at the root: a pushed page draws its own back button in this exact
            // spot, and two stacked controls doing different things is worse than one.
            if appCoordinator.coordinator(for: tab).path.isEmpty {
                Button {
                    appCoordinator.closeCover()
                } label: {
                    Image(systemName: "xmark")
                        .font(.body.weight(.semibold))
                        .foregroundStyle(.white)
                        .padding(10)
                        .background(.black.opacity(0.45), in: Circle())
                }
                .padding(.leading, 16)
                .padding(.top, 6)
            }
        }
    }

    var body: some View {
        ZStack(alignment: .topTrailing) {
            tabsContainer

            // Only the native 5-tab bar lacks room for Profile. Every other layout (iPad's floating
            // top bar, the Compose bottom bars) carries its own Profile entry, so showing the corner
            // avatar there would duplicate it.
            if appCoordinator.isAppReady && appCoordinator.activeTabIsAtRoot && usesNativeTabBar {
                HStack(spacing: 10) {
                    if appCoordinator.barLayout.cornerLibrary {
                        libraryCornerButton
                    }
                    profileAvatarButton
                }
                .padding(.trailing, 16)
                .padding(.top, 4)
            }
        }
        .fullScreenCover(item: $appCoordinator.presentedCover, onDismiss: {
            appCoordinator.coverDismissed()
        }) { tab in
            coverContent(for: tab)
        }
    }
}

// The quick profile switcher is an iOS 26 native affordance; on older iOS the avatar just opens
// Settings (where profiles can also be switched), so the long-press popover is gated here.
@available(iOS 16.0, *)
private struct ProfileSwitcherPopoverModifier: ViewModifier {
    @ObservedObject var appCoordinator: AppNavigationCoordinator

    func body(content: Content) -> some View {
        if #available(iOS 26.0, *) {
            content
                .simultaneousGesture(
                    LongPressGesture(minimumDuration: 0.4).onEnded { _ in
                        appCoordinator.isProfileSwitcherPresented = true
                    }
                )
                .popover(
                    isPresented: $appCoordinator.isProfileSwitcherPresented,
                    arrowEdge: .top
                ) {
                    NativeProfileSwitcherView(
                        controller: appCoordinator.profileSwitcherController,
                        title: appCoordinator.localizedSwitchProfileTitle,
                        addProfileTitle: appCoordinator.localizedAddProfileTitle,
                        onManageProfiles: appCoordinator.openProfileManagement
                    )
                }
        } else {
            content
        }
    }
}

struct ContentView: View {
    @ObservedObject private var systemUI = SystemUI.shared

    var body: some View {
        Group {
            if #available(iOS 16.0, *) {
                NativeNavContentView()
                    .accessibilityHidden(systemUI.pictureInPictureMessage != nil)
                    .allowsHitTesting(systemUI.pictureInPictureMessage == nil)
            } else {
                ComposeView()
                    .ignoresSafeArea(.all)
                    .accessibilityHidden(systemUI.pictureInPictureMessage != nil)
                    .allowsHitTesting(systemUI.pictureInPictureMessage == nil)
            }
        }
        .persistentSystemOverlays(systemUI.isPlayerImmersive ? .hidden : .automatic)
        .statusBarHidden(systemUI.isPlayerImmersive)
        .overlay {
            if let message = systemUI.pictureInPictureMessage {
                Color.black
                    .ignoresSafeArea()
                    .overlay {
                        VStack(spacing: 16) {
                            Image(uiImage: AVPictureInPictureController.pictureInPictureButtonStartImage)
                                .renderingMode(.template)
                                .resizable()
                                .scaledToFit()
                                .frame(width: 96, height: 72)
                                .accessibilityHidden(true)
                            Text(message)
                                .font(.body)
                                .multilineTextAlignment(.center)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        .foregroundStyle(.gray)
                        .padding(24)
                        .accessibilityElement(children: .combine)
                    }
            }
        }

    }
}

private extension UIColor {
    convenience init?(hexString: String?) {
        guard var value = hexString?.trimmingCharacters(in: .whitespacesAndNewlines),
              !value.isEmpty else {
            return nil
        }
        if value.hasPrefix("#") {
            value.removeFirst()
        }
        guard value.count == 6, let rgb = UInt64(value, radix: 16) else {
            return nil
        }
        self.init(
            red: CGFloat((rgb >> 16) & 0xFF) / 255,
            green: CGFloat((rgb >> 8) & 0xFF) / 255,
            blue: CGFloat(rgb & 0xFF) / 255,
            alpha: 1
        )
    }
}
