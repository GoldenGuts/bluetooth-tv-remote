import SwiftUI

/// The black gesture surface with a quiet bar on top: power, where keys go (and the link line), and the extras.
struct RemoteScreen: View {
    @Bindable var model: RemoteModel
    @Environment(\.scenePhase) private var phase
    @State private var afterPanel: (() -> Void)?

    var body: some View {
        ZStack {
            Surface(model: model).ignoresSafeArea()
            VStack(spacing: 0) {
                VStack(spacing: 2) {
                    HStack(alignment: .center, spacing: 0) {
                        PowerButton(model: model)
                        Spacer(minLength: 8)
                        TargetChip(model: model)
                        Spacer(minLength: 8)
                        Button { model.panelOpen = true } label: {
                            Image(systemName: "ellipsis")
                                .font(.system(size: 18, weight: .semibold))
                                .foregroundStyle(.gray)
                                .frame(width: 48, height: 48)
                                .contentShape(Rectangle())
                        }
                        .accessibilityLabel("More")
                    }
                    .padding(.horizontal, 6)
                    if model.statusVisible {
                        Text(model.statusLine)
                            .font(.system(size: 12))
                            .foregroundStyle(.gray)
                            .opacity(0.7)
                            .multilineTextAlignment(.center)
                            .allowsHitTesting(false)
                    }
                }
                .padding(.top, 4)
                Spacer()
                if !model.hasBox && !model.hasTV {
                    Button("Set up your TV or box") { model.showSetup = true }
                        .font(.system(size: 15))
                        .foregroundStyle(Theme.accent)
                        .padding(.horizontal, 20)
                        .padding(.vertical, 12)
                        .background(Theme.pill, in: Capsule())
                }
                Spacer()
                Text(model.labelText)
                    .font(.system(size: model.labelBig ? 40 : 18))
                    .foregroundStyle(.white)
                    .opacity(model.labelBig ? 0.9 : 0.35)
                    .multilineTextAlignment(.center)
                    .padding(.bottom, 20)
                    .allowsHitTesting(false)
                if model.touchpad {
                    Button("exit touchpad") { model.setTouchpad(false) }
                        .font(.system(size: 14))
                        .foregroundStyle(.gray)
                        .padding(.vertical, 10)
                        .padding(.horizontal, 18)
                }
                if model.hintVisible {
                    Text(model.hint)
                        .font(.system(size: 12))
                        .foregroundStyle(.gray)
                        .multilineTextAlignment(.center)
                        .opacity(model.hintFaded ? 0 : 0.6)
                        .animation(.easeOut(duration: 0.6), value: model.hintFaded)
                        .padding(.bottom, 12)
                        .allowsHitTesting(false)
                }
            }
        }
        .background(Color.black)
        .statusBarHidden()
        .persistentSystemOverlays(.hidden)
        .defersSystemGestures(on: .all)
        .sheet(isPresented: $model.panelOpen, onDismiss: {
            model.panelClosed()
            afterPanel?()
            afterPanel = nil
        }) {
            PanelView(model: model) { next in
                afterPanel = next
                model.panelOpen = false
            }
        }
        .sheet(isPresented: $model.showHelp) {
            NavigationStack { HelpView(model: model, tutorial: { model.showHelp = false; model.showTutorial = true }) }
                .preferredColorScheme(.dark)
        }
        .sheet(isPresented: $model.showSetup, onDismiss: model.applySettings) {
            NavigationStack { SetupView(model: model) }
                .preferredColorScheme(.dark)
        }
        .fullScreenCover(isPresented: $model.showTutorial, onDismiss: model.applySettings) {
            TutorialView(haptics: model.haptics)
        }
        .onChange(of: phase, initial: true) { _, now in
            if now == .active { model.resume() } else if now == .background { model.pause() }
        }
    }

}

/// Animations follow Settings → Screen → Animations.
private func animated(_ body: () -> Void) {
    if Tuning.app(Tuning.animations) == 1 { withAnimation(.snappy(duration: 0.28), body) } else { body() }
}

/**
 Power, gray in a small circle. The TV on: a tap says to hold, and a hold of 0.6 s fills a ring and turns it off (a tap
 alone never turns a TV off). The TV off or away: a tap turns it on (LG: Wake-on-LAN), and the ring turns while it wakes.
 */
struct PowerButton: View {
    let model: RemoteModel
    @State private var pressing = false
    @State private var cancelled = false
    @State private var fired = false
    @State private var progress: CGFloat = 0
    @State private var hold: Task<Void, Never>?
    @State private var spin = false

    static let holdSeconds = 0.6

    var body: some View {
        ZStack {
            Circle()
                .stroke(Color.gray.opacity(pressing ? 0.6 : 0.35), lineWidth: 1.2)
                .frame(width: 34, height: 34)
            Image(systemName: "power")
                .font(.system(size: 15, weight: .semibold))
                .foregroundStyle(Color.gray.opacity(model.powerOn ? 0.95 : 0.55))
            Circle()
                .trim(from: 0, to: progress)
                .stroke(Theme.danger, style: StrokeStyle(lineWidth: 2.5, lineCap: .round))
                .rotationEffect(.degrees(-90))
                .frame(width: 34, height: 34)
            if model.poweringOn {
                Circle()
                    .trim(from: 0, to: 0.25)
                    .stroke(Theme.accent, style: StrokeStyle(lineWidth: 2.5, lineCap: .round))
                    .rotationEffect(.degrees(spin ? 270 : -90))
                    .frame(width: 34, height: 34)
                    .onAppear {
                        guard Tuning.app(Tuning.animations) == 1 else { return }
                        withAnimation(.linear(duration: 1).repeatForever(autoreverses: false)) { spin = true }
                    }
                    .onDisappear { spin = false }
            }
        }
        .frame(width: 48, height: 48)
        .contentShape(Rectangle())
        .gesture(press)
        .accessibilityElement()
        .accessibilityLabel("Power")
        .accessibilityValue(model.powerOn ? "on" : "off")
        .accessibilityHint(model.powerOn ? "Touch and hold to turn \(model.powerTarget) off" : "Turns \(model.powerTarget) on")
        .accessibilityAddTraits(.isButton)
        .accessibilityAction { model.powerTapped() }
        .accessibilityAction(named: "Turn off") { model.powerHeld() }
    }

    /// Down: with the TV on, the ring starts to fill. Up early: a tap. Slid away: nothing.
    private var press: some Gesture {
        DragGesture(minimumDistance: 0, coordinateSpace: .local)
            .onChanged { g in
                if !pressing {
                    pressing = true
                    cancelled = false
                    fired = false
                    if model.powerOn { startHold() }
                }
                if !cancelled && hypot(g.translation.width, g.translation.height) > 30 {
                    cancelled = true
                    stopHold()
                }
            }
            .onEnded { _ in
                let wasTap = !fired && !cancelled
                stopHold()
                pressing = false
                if wasTap { model.powerTapped() }
            }
    }

    private func startHold() {
        progress = 0
        withAnimation(.linear(duration: Self.holdSeconds)) { progress = 1 }
        hold = Task {
            try? await Task.sleep(for: .seconds(Self.holdSeconds))
            guard !Task.isCancelled, pressing, !cancelled else { return }
            fired = true
            model.powerHeld()
            withAnimation(.easeOut(duration: 0.3)) { progress = 0 }
        }
    }

    private func stopHold() {
        hold?.cancel()
        hold = nil
        if !fired { withAnimation(.easeOut(duration: 0.2)) { progress = 0 } }
    }
}

/**
 Where keys go now: the TV or the box, with the dot of its link. A tap switches between them; with only one set up, it
 opens the setup to add the other.
 */
struct TargetChip: View {
    let model: RemoteModel

    var body: some View {
        Button {
            animated { model.targetChipTapped() }
        } label: {
            HStack(spacing: 8) {
                Circle().fill(model.dotColor).frame(width: 7, height: 7)
                Text(model.targetTitle)
                    .font(.system(size: 15, weight: .medium))
                    .foregroundStyle(Theme.text.opacity(0.85))
                    .lineLimit(1)
                    .truncationMode(.middle)
                    .id(model.targetTitle)
                    .transition(.asymmetric(insertion: .move(edge: model.boxIsTarget ? .trailing : .leading).combined(with: .opacity),
                                            removal: .opacity))
                Image(systemName: model.hasTV && model.hasBox ? "arrow.left.arrow.right" : "plus")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(.gray)
                    .symbolEffect(.bounce, value: model.boxIsTarget)
            }
            .padding(.horizontal, 14)
            .frame(height: 36)
            .background(Capsule().fill(Color.white.opacity(0.07)))
            .overlay(Capsule().stroke(Color.white.opacity(0.08), lineWidth: 1))
            .clipShape(Capsule())
            .frame(minHeight: 48)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .frame(maxWidth: 230)
        .accessibilityLabel("Keys go to \(model.targetTitle)")
        .accessibilityHint(model.hasTV && model.hasBox ? "Switches between the TV and the box"
                           : model.hasTV || model.hasBox ? "Sets up the other device" : "Sets up your TV or box")
    }
}

/// The UIKit surface: it takes the raw touches and draws the feedback.
struct Surface: UIViewRepresentable {
    let model: RemoteModel

    func makeUIView(context: Context) -> FeedbackView {
        let v = FeedbackView(frame: .zero)
        model.attach(v)
        return v
    }

    func updateUIView(_ view: FeedbackView, context: Context) {
    }
}

/// The typing field: no suggestions or smart punctuation, so each key reaches the box as typed.
struct TypingField: UIViewRepresentable {
    let model: RemoteModel

    func makeCoordinator() -> Coordinator {
        Coordinator(model: model)
    }

    func makeUIView(context: Context) -> UITextField {
        let f = UITextField()
        f.autocorrectionType = .no
        f.spellCheckingType = .no
        f.autocapitalizationType = .none
        f.smartQuotesType = .no
        f.smartDashesType = .no
        f.smartInsertDeleteType = .no
        f.inlinePredictionType = .no
        f.returnKeyType = .send
        f.textColor = UIColor(Theme.text)
        f.font = .systemFont(ofSize: 17)
        f.attributedPlaceholder = NSAttributedString(string: "Tap here and type",
                                                     attributes: [.foregroundColor: UIColor(Theme.subtext)])
        f.delegate = context.coordinator
        f.addTarget(context.coordinator, action: #selector(Coordinator.changed(_:)), for: .editingChanged)
        f.setContentHuggingPriority(.defaultLow, for: .horizontal)
        return f
    }

    func updateUIView(_ f: UITextField, context: Context) {
        if f.text != model.fieldText { f.text = model.fieldText }
        if model.focusPending {
            DispatchQueue.main.async {
                model.focusPending = false
                f.becomeFirstResponder()
            }
        }
    }

    final class Coordinator: NSObject, UITextFieldDelegate {
        let model: RemoteModel

        init(model: RemoteModel) {
            self.model = model
        }

        @objc func changed(_ f: UITextField) {
            model.userTyped(f.text ?? "")
        }

        func textFieldShouldReturn(_ f: UITextField) -> Bool {
            model.sendEnter()
            return false
        }
    }
}
