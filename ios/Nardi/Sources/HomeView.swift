import SwiftUI

/// Home hero (mockup 1a): wordmark + record on the left, three action cards on the
/// right, and a quiet "take the tutorial" ribbon (Tutorial is a future feature — the
/// ribbon just shows a brief "coming soon" toast; nothing is built yet).
struct HomeView: View {
    @ObservedObject var store: MatchStore
    // Measured so the left block can be lifted clear of the bottom ribbon on short
    // screens (e.g. Display Zoom), where the two would otherwise overlap.
    @State private var leftH: CGFloat = 0
    @State private var ribbonH: CGFloat = 0
    let onPlay: () -> Void
    let onAnalyze: () -> Void
    let onHistory: () -> Void
    let onTutorial: () -> Void
    let onSettings: () -> Void

    var body: some View {
        ZStack {
            RadialBackground(surface: .home)

            // Device-adaptive: side margins + the gap scale with the screen, and the
            // two blocks are capped and CENTRED as a pair — so they pull inward off
            // the edges on a phone (iPhone 14) yet spread cleanly on an iPad.
            GeometryReader { geo in
                let w = geo.size.width
                let sidePad = max(28, w * 0.055)
                let gap = max(22, w * 0.038)
                let avail = max(0, w - sidePad * 2 - gap)
                let leftW = min(330, avail * 0.44)
                let rightW = min(420, avail * 0.56)
                let h = geo.size.height
                let ribbonBottom: CGFloat = 18
                // Centred left block's bottom vs. the ribbon's top (+10pt breathing room).
                let overlap = (h + leftH) / 2 - (h - ribbonBottom - ribbonH - 10)
                let lift = min(max(0, overlap), max(0, (h - leftH) / 2))

                ZStack(alignment: .bottomLeading) {
                    Color.clear
                    HStack(alignment: .center, spacing: gap) {
                        leftBlock(wordmarkSize: min(64, max(44, h * 0.17)))
                            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { leftH = $0 }
                            .offset(y: -lift)
                            .frame(width: leftW, alignment: .leading)
                        rightCards.frame(width: rightW)
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)   // centres the pair
                    .padding(.horizontal, sidePad)

                    ribbonRow
                        .frame(maxWidth: leftW, alignment: .leading)   // never under the cards
                        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { ribbonH = $0 }
                        .padding(.leading, sidePad).padding(.bottom, ribbonBottom)
                }
            }
        }
    }

    // Left: wordmark, tagline, stats.
    private func leftBlock(wordmarkSize: CGFloat) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Text("Long Nardi")
                .font(ThemeFont.serif(wordmarkSize, .bold)).foregroundStyle(Palette.cream)
                .minimumScaleFactor(0.6).lineLimit(1)
                .padding(.vertical, 6)
            Text("Play the classic tables game against a trained engine — or set up any position and explore the lines.")
                .font(ThemeFont.bodyText).foregroundStyle(Palette.creamDim)
                .fixedSize(horizontal: false, vertical: true)
            HStack(spacing: 26) {
                StatBlock(value: "\(store.wins)", label: "WINS")
                StatBlock(value: "\(store.winRatePercent)%", label: "WIN RATE")
                StatBlock(value: "\(store.currentStreak)", label: "STREAK")
            }
            .padding(.top, wordmarkSize < 64 ? 16 : 24)
        }
    }

    // Right: the three action cards.
    private var rightCards: some View {
        VStack(spacing: 14) {
            ActionCard(title: "Play", subtitle: "Against the engine, or pass & play",
                       systemImage: "play.fill", kind: .primary, action: onPlay)
            ActionCard(title: "Analyze", subtitle: "Set up a position & run the engine",
                       systemImage: "scope", kind: .secondary, action: onAnalyze)
            ActionCard(title: "History", subtitle: "Review any past game",
                       systemImage: "list.bullet", kind: .secondary, action: onHistory)
        }
    }

    // The original "New to Nardi? Take the tutorial ›" ribbon's footprint, split in
    // two: Settings on the left, Tutorial on the right. The invisible original sizes
    // the row so both buttons sit exactly inside where it used to be.
    private var ribbonRow: some View {
        Button {} label: {
            HStack(spacing: 8) {
                Image(systemName: "sparkles")
                Text("New to Nardi?").font(ThemeFont.caption)
                Text("Take the tutorial ›").font(.system(size: 12, weight: .heavy))
            }
            .lineLimit(1)
        }
        .buttonStyle(RibbonButtonStyle())
        .hidden()
        .overlay {
            HStack(spacing: 8) {
                settingsRibbon
                tutorialRibbon
            }
        }
    }

    // Quiet tutorial ribbon → the tutorial chooser.
    private var tutorialRibbon: some View {
        Button(action: onTutorial) {
            HStack(spacing: 8) {
                Image(systemName: "sparkles")
                Text("Take the tutorial ›").font(.system(size: 12, weight: .heavy))
                    .foregroundStyle(Palette.accentSoft)
                    .lineLimit(1).minimumScaleFactor(0.75)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .buttonStyle(RibbonButtonStyle())
    }

    // Global Settings (sharing opt-out + animation speed), same ribbon family.
    private var settingsRibbon: some View {
        Button(action: onSettings) {
            Image(systemName: "gearshape")
                .frame(maxHeight: .infinity)
                .fixedSize(horizontal: true, vertical: false)
        }
        .buttonStyle(RibbonButtonStyle())
        .accessibilityLabel("Settings")
    }
}

/// Global Settings, reached from Home. Binds to the SAME UserDefaults keys as the
/// in-game Settings popover, so both stay in sync.
struct SettingsView: View {
    let onBack: () -> Void

    var body: some View {
        ZStack {
            RadialBackground(surface: .home)
            GeometryReader { geo in
                let w = geo.size.width
                let sidePad = max(28, w * 0.05)
                let gap = max(20, w * 0.03)
                let avail = max(0, w - sidePad * 2 - gap)
                let leftW = min(340, avail * 0.44)
                let rightW = min(420, avail * 0.56)

                HStack(alignment: .center, spacing: gap) {
                    VStack(alignment: .leading, spacing: 14) {
                        Text("Settings").font(ThemeFont.serif(40, .bold)).foregroundStyle(Palette.cream)
                            .minimumScaleFactor(0.7).lineLimit(1)
                        Text("These apply everywhere. You can also change them from Settings during a game.")
                            .font(ThemeFont.bodyText).foregroundStyle(Palette.creamDim)
                            .fixedSize(horizontal: false, vertical: true)
                        Button(action: onBack) { Label("Back to Home", systemImage: "chevron.left") }
                            .font(ThemeFont.caption).foregroundStyle(Palette.muted).buttonStyle(.plain)
                            .padding(.top, 4)
                    }
                    .frame(width: leftW, alignment: .leading)

                    VStack(alignment: .leading, spacing: 18) {
                        VStack(alignment: .leading, spacing: 10) {
                            AnimationSpeedSetting(context: .onDark)
                        }
                        Divider().background(Palette.strokeWarm.opacity(0.2))
                        ShareGameDataSetting(context: .onDark)
                    }
                    .padding(22)
                    .frame(width: rightW, alignment: .leading)
                    .background(RoundedRectangle(cornerRadius: 18).fill(Grad.homeNavCard)
                        .overlay(RoundedRectangle(cornerRadius: 18).stroke(Palette.strokeWarm.opacity(0.18), lineWidth: 1)))
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .padding(.horizontal, sidePad)
            }
        }
    }
}

/// A Home nav card. `.primary` = the cognac gradient Play card; `.secondary` = the
/// tan-bordered translucent Analyze / History cards.
private struct ActionCard: View {
    enum Kind { case primary, secondary }
    let title: String
    let subtitle: String
    let systemImage: String
    let kind: Kind
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 16) {
                Image(systemName: systemImage)
                    .font(.system(size: 22, weight: .semibold))
                    .foregroundStyle(kind == .primary ? .white : Palette.accentSoft)
                    .frame(width: 28)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(ThemeFont.cardTitle)
                        .foregroundStyle(kind == .primary ? .white : Palette.cream)
                    Text(subtitle).font(ThemeFont.caption)
                        .foregroundStyle(kind == .primary ? Color.white.opacity(0.82) : Palette.creamDim)
                }
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 22).padding(.vertical, kind == .primary ? 20 : 18)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(background)
        }
        .buttonStyle(.plain)
    }

    @ViewBuilder private var background: some View {
        switch kind {
        case .primary:
            RoundedRectangle(cornerRadius: 18).fill(Grad.cta)
                .shadow(color: .black.opacity(0.45), radius: 8, y: 8)
        case .secondary:
            RoundedRectangle(cornerRadius: 18).fill(Grad.homeNavCard)
                .overlay(RoundedRectangle(cornerRadius: 18).stroke(Palette.strokeWarm.opacity(0.18), lineWidth: 1))
        }
    }
}

/// First-launch page, shown before the Quick Tour until the player acknowledges
/// it once: finished games are shared anonymously; Settings turns it off.
struct ConsentNoticeView: View {
    let onAcknowledge: () -> Void

    var body: some View {
        ZStack {
            RadialBackground(surface: .home)
            VStack(spacing: 22) {
                Image(systemName: "chart.bar.doc.horizontal")
                    .font(.system(size: 34, weight: .semibold))
                    .foregroundStyle(Palette.accentSoft)
                Text(SharingConsent.noticeCopy)
                    .font(ThemeFont.bodyText).foregroundStyle(Palette.cream)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
                Button("Got it", action: onAcknowledge)
                    .buttonStyle(PrimaryCTAButtonStyle())
            }
            .frame(maxWidth: 420)
            .padding(24)
            .offset(x: -20)   // optical nudge left, per the developer
        }
    }
}

// MARK: - Settings shared by the Home Settings page and the in-game popover

/// Animation speed chips, bound to the one stored setting.
struct AnimationSpeedSetting: View {
    let context: ChipContext
    @AppStorage(AnimationSpeed.storageKey) private var speed: AnimationSpeed = .high

    var body: some View {
        SectionLabel(text: "Animation speed",
                     color: context == .parchment ? Palette.parchmentInk.opacity(0.6) : Palette.creamDim)
        SegmentedChips(options: AnimationSpeed.allCases, selection: $speed, context: context) { $0.rawValue }
    }
}

/// "Share anonymous game data" toggle (default on), bound to the one stored setting.
struct ShareGameDataSetting: View {
    let context: ChipContext
    @AppStorage(SharingConsent.sharingKey) private var shareGameData = true

    var body: some View {
        Toggle(isOn: $shareGameData) {
            VStack(alignment: .leading, spacing: 2) {
                Text("Share anonymous game data").font(ThemeFont.bodyStrong)
                    .foregroundStyle(context == .parchment ? Palette.parchmentInk : Palette.cream)
                Text("Finished games help improve Nardi.")
                    .font(ThemeFont.caption)
                    .foregroundStyle(context == .parchment ? Palette.parchmentInk.opacity(0.7) : Palette.creamDim)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .toggleStyle(.flip)
    }
}

