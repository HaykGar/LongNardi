import SwiftUI

@main
struct NardiApp: App {
    @StateObject private var game = NardiGame()
    @StateObject private var analyze = AnalyzeGame()
    @StateObject private var store = MatchStore()

    init() {
        #if DEBUG
        // dev: bring back the one-time sharing notice.
        if ProcessInfo.processInfo.arguments.contains("--reset-consent-notice") {
            UserDefaults.standard.removeObject(forKey: SharingConsent.noticeAcknowledgedKey)
        }
        #endif
    }

    var body: some Scene {
        WindowGroup {
            ContentView()
                .environmentObject(game)
                .environmentObject(analyze)
                .environmentObject(store)
                .preferredColorScheme(.dark)   // v2 is a fixed warm-dark theme
                .tint(Palette.accentSoft)
                .modifier(DevLayoutSize())
        }
    }
}

/// dev: `--layout-size 812x375` renders the app in a smaller centred frame, to check
/// layouts at Display Zoom ("Larger Text") sizes, which the simulator can't switch to.
/// Zoomed landscape sizes: 6.9" Pro Max 896x414 · 6.3" Pro 812x375 · 6.1" 693x320.
private struct DevLayoutSize: ViewModifier {
    func body(content: Content) -> some View {
        #if DEBUG
        let args = ProcessInfo.processInfo.arguments
        if let i = args.firstIndex(of: "--layout-size"), i + 1 < args.count {
            let p = args[i + 1].split(separator: "x").compactMap { Double($0) }
            if p.count == 2 {
                // The device's own safe area is replaced by a zoomed iPhone's landscape
                // insets (notch/island side + home indicator).
                return AnyView(ZStack {
                    Color.black.ignoresSafeArea()
                    content
                        .safeAreaPadding(EdgeInsets(top: 0, leading: 44, bottom: 21, trailing: 44))
                        .frame(width: p[0], height: p[1]).clipped()
                        .ignoresSafeArea()
                })
            }
        }
        #endif
        return AnyView(content)
    }
}
