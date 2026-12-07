import Observation
import SwiftUI
import UIKit

/**
 Pairing: search the Wi-Fi (or type an address), then the steps of that device: an LG TV asks on its screen, Android TV
 shows a code, Kodi needs nothing. What was paired is remembered (Paired) and connects again on each start.
 */
@Observable
final class Setup {

    enum Phase: Equatable {
        case idle
        /// Looking at a found device or a typed address: what answers there.
        case checking(String)
        /// An LG TV: the TV link runs; the page follows its state (prompt, then paired).
        case tv(String)
        /// Android TV: the pairing connects; then the box shows a code.
        case connecting(String)
        case code(Int, String)
        case checkingCode(String)
        case done(ok: Bool, title: String, message: String)
    }

    /// What the page does first: Settings → Pair again opens it with the TV or the box.
    enum Start { case search, pairTV, pairBox }

    var phase = Phase.idle
    var address = ""
    var code = ""
    var codeProblem = ""
    let discovery = Discovery()

    @ObservationIgnored private var pairing: BoxPairing?
    @ObservationIgnored private let model: RemoteModel
    /// The TV record before this pairing: Cancel puts it back (.some(nil): there was none).
    @ObservationIgnored private var tvBefore: PairedTV??
    @ObservationIgnored private var pairingName = ""

    init(model: RemoteModel) {
        self.model = model
    }

    // MARK: - find

    /// A found device: its address, then the same steps as a typed one.
    func use(_ found: Discovery.Found) {
        phase = .checking(found.displayName)
        Task {
            guard let host = await Discovery.resolve(found) else {
                phase = .done(ok: false, title: "No answer",
                              message: "\(found.displayName) did not answer. Check that it is on, or type its address.")
                return
            }
            address = host
            if found.isTV { useTV(host, name: found.displayName) } else { useBox(host, name: found.displayName) }
        }
    }

    /// A typed address: an LG TV answers on its remote-app ports, else it is a box.
    func connect() {
        let host = address.trimmingCharacters(in: .whitespaces)
        guard !host.isEmpty else { return }
        phase = .checking(host)
        Task {
            if await TVLink.at(host) { useTV(host, name: "") } else { useBox(host, name: "") }
        }
    }

    // MARK: - LG TV

    /// The TV shows a prompt the first time; the TV link waits for Accept there. A TV paired before connects at once.
    private func useTV(_ host: String, name: String) {
        let old = Paired.tv
        tvBefore = .some(old)
        if old?.host != host {
            Paired.tv = PairedTV(name: name, host: host)   // another TV: the key and MAC addresses of the old one do not fit
        } else if !name.isEmpty && old?.name.isEmpty == true {
            Paired.updateTV(host) { $0.name = name }
        }
        model.boxChanged()
        phase = .tv(Paired.tv?.displayName ?? "LG TV")
    }

    /// The prompt again: the TV forgets nothing, but this iPhone shows its key no more.
    func pairTVAgain() {
        guard let t = Paired.tv else { return }
        tvBefore = .some(t)
        TVLink.forget()
        model.boxChanged()
        phase = .tv(t.displayName)
    }

    /// After a refusal or no answer: connect (and prompt) again.
    func retryTV() {
        model.boxChanged()
    }

    /// The TV link changed: connected means paired (the TV gave its key), and the old record is not needed any more.
    func tvChanged(_ state: TVLink.State) {
        guard case .tv = phase, state == .connected, tvBefore != nil else { return }
        tvBefore = nil
        model.haptics.play(.ready)
    }

    func forgetTV() {
        tvBefore = nil
        model.forgetTV()
        phase = .idle
    }

    // MARK: - box

    /// Kodi (CoreELEC) needs no pairing; Android TV does. A dual-boot box may run either.
    private func useBox(_ host: String, name: String) {
        phase = .checking(name.ifEmpty(host))
        Task {
            if await BoxLink.kodiAt(host) {
                Paired.box = PairedBox(name: name, host: host, kind: .kodi)
                model.haptics.play(.ready)
                model.boxChanged()
                phase = .done(ok: true, title: "Kodi found",
                              message: "No pairing needed: keys now go to Kodi. When the box runs Android TV, the remote "
                                  + "follows it by itself; pair that once from here while Android runs.")
            } else {
                pairBox(host, name)
            }
        }
    }

    func pairBoxAgain() {
        guard let b = Paired.box else { return }
        useBox(b.host, name: b.name)
    }

    private func pairBox(_ host: String, _ name: String) {
        pairing?.cancel()
        code = ""
        codeProblem = ""
        pairingName = name.ifEmpty(host)
        phase = .connecting(pairingName)
        let p = BoxPairing(host: host, clientName: UIDevice.current.model)
        p.codeShown = { [weak self] n in
            guard let self else { return }
            phase = .code(n, pairingName)
        }
        p.done = { [weak self] ok, message in
            guard let self else { return }
            if ok {
                Paired.box = PairedBox(name: name, host: host, kind: .androidTV)
                model.haptics.play(.ready)
                model.boxChanged()
            }
            phase = .done(ok: ok, title: ok ? "Paired" : "Pairing failed",
                          message: ok ? "Keys now go to the box, with the same gestures." : message)
        }
        pairing = p
        p.start()
    }

    func submit() {
        guard let pairing else { return }
        if pairing.submit(code) {
            codeProblem = ""
            phase = .checkingCode(pairingName)
        } else {
            codeProblem = "That code does not fit. Check it and type it again."
            model.haptics.play(.error)
        }
    }

    func forgetBox() {
        cancel()
        model.forgetBox()
    }

    // MARK: - leave

    /// Back to the list. A TV pairing in progress gives way to the TV paired before.
    func cancel() {
        pairing?.cancel()
        pairing = nil
        if case .tv = phase, let before = tvBefore {
            Paired.tv = before
            model.boxChanged()
        }
        tvBefore = nil
        phase = .idle
    }

    /// The page closes. A prompt on the TV may still be accepted, so the TV record stays as it is.
    func leave() {
        pairing?.cancel()
        pairing = nil
        tvBefore = nil
    }
}

/// The TV and box page: what is paired, the search, typing an address, and each pairing step.
struct SetupView: View {
    let model: RemoteModel
    var start = Setup.Start.search
    @State private var setup: Setup?
    @State private var confirmForget: ForgetWhat?
    @Environment(\.dismiss) private var dismiss

    enum ForgetWhat: Identifiable {
        case tv, box
        var id: Self { self }
    }

    var body: some View {
        Group {
            if let setup { content(setup) } else { Color.black }
        }
        .navigationTitle("TV and box")
        .background(Theme.background)
        .onAppear {
            if setup == nil {
                let s = Setup(model: model)
                setup = s
                switch start {
                case .pairTV: s.pairTVAgain()
                case .pairBox: s.pairBoxAgain()
                case .search: break
                }
                #if DEBUG
                Shots.setup(s)
                #endif
            }
            setup?.discovery.start()
        }
        .onDisappear {
            setup?.discovery.stop()
            setup?.leave()
        }
        .onChange(of: model.tvState) { _, state in setup?.tvChanged(state) }
        .confirmationDialog(confirmForget == .tv ? "Forget this TV?" : "Forget this box?",
                            isPresented: Binding(get: { confirmForget != nil }, set: { if !$0 { confirmForget = nil } }),
                            titleVisibility: .visible, presenting: confirmForget) { what in
            Button("Forget", role: .destructive) {
                if what == .tv { setup?.forgetTV() } else { setup?.forgetBox() }
            }
        } message: { what in
            Text(what == .tv ? "The remote stops using it. To use it again, pair again: the TV asks once more."
                 : "The remote stops using it. An Android TV box then needs its code again.")
        }
    }

    @ViewBuilder
    private func content(_ s: Setup) -> some View {
        List {
            switch s.phase {
            case .idle:
                pick(s)
            case .checking(let what):
                waiting(s, step: 1, middle: "Pair", title: "Looking at \(what)…", detail: "Finding out what answers there")
            case .tv(let name):
                tvSteps(s, name)
            case .connecting(let name):
                waiting(s, step: 2, middle: "Code", title: "Connecting to \(name)…", detail: "The box shows a code on the TV next")
            case .code(let n, let name):
                codeEntry(s, n, name)
            case .checkingCode(let name):
                waiting(s, step: 2, middle: "Code", title: "Checking the code…", detail: name)
            case .done(let ok, let title, let message):
                if ok {
                    paired(s, middle: title == "Kodi found" ? "Check" : "Code", title: title,
                           name: model.pairedBox?.displayName ?? "", address: model.pairedBox?.host ?? "", note: message)
                } else {
                    failure(s, title, message, retry: nil)
                }
            }
        }
        .cards()
    }

    // MARK: - steps

    /// The LG TV link while it connects: the prompt on the TV, then paired or why not.
    @ViewBuilder
    private func tvSteps(_ s: Setup, _ name: String) -> some View {
        switch model.tvState {
        case .connected:
            paired(s, middle: "Allow", title: "Paired", name: model.tvName.ifEmpty(name), address: model.pairedTV?.host ?? "",
                   note: model.hasBox ? "Keys go to the box; input and power go to the TV. Tap the name at the top of the "
                       + "remote to send keys to the TV." : "Keys now go to the TV. The power button at the top left turns it on and off.")
        case .waiting:
            failure(s, "No link to the TV", model.tvDetail.isEmpty ? "The TV did not answer." : model.tvDetail,
                    retry: s.retryTV)
        case .pairing:
            Section {
                VStack(spacing: 14) {
                    ZStack(alignment: .bottomTrailing) {
                        Image(systemName: "tv")
                            .font(.system(size: 52, weight: .light))
                            .foregroundStyle(Theme.text)
                        Image(systemName: "checkmark.bubble.fill")
                            .font(.system(size: 24))
                            .foregroundStyle(Theme.accent)
                            .symbolEffect(.pulse)
                            .offset(x: 10, y: 6)
                    }
                    .padding(.top, 6)
                    Text("Accept the prompt on the TV")
                        .font(.system(size: 20, weight: .semibold))
                        .foregroundStyle(Theme.text)
                    Text("\(name) asks to allow “TV Remote”. Choose Accept with the TV’s own remote.")
                        .font(.system(size: 15))
                        .foregroundStyle(Theme.subtext)
                        .multilineTextAlignment(.center)
                    HStack(spacing: 8) {
                        ProgressView().controlSize(.small)
                        Text("Waiting for the TV…").font(.system(size: 14)).foregroundStyle(Theme.subtext)
                    }
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 12)
                .cardRow()
                Button("Cancel", action: s.cancel).cardRow()
            } header: {
                StepsRow(step: 2, middle: "Allow")
            }
        default:
            waiting(s, step: 2, middle: "Allow", title: "Connecting to \(name)…", detail: model.pairedTV?.host ?? "")
        }
    }

    private func waiting(_ s: Setup, step: Int, middle: String, title: String, detail: String) -> some View {
        Section {
            HStack(spacing: 14) {
                ProgressView()
                VStack(alignment: .leading, spacing: 4) {
                    Text(title).font(.system(size: 17, weight: .semibold)).foregroundStyle(Theme.text)
                    if !detail.isEmpty {
                        Text(detail).font(.system(size: 13)).foregroundStyle(Theme.subtext)
                    }
                }
            }
            .padding(.vertical, 6)
            .cardRow()
            Button("Cancel", action: s.cancel).cardRow()
        } header: {
            StepsRow(step: step, middle: middle)
        }
    }

    @ViewBuilder
    private func codeEntry(_ s: Setup, _ n: Int, _ name: String) -> some View {
        @Bindable var s = s
        Section {
            VStack(spacing: 14) {
                Text("Type the \(n) characters that \(name) shows on the TV.")
                    .foregroundStyle(Theme.text)
                    .multilineTextAlignment(.center)
                TextField(n == 4 ? "4D35" : "4D35A1", text: $s.code)
                    .font(.system(size: 28, weight: .medium, design: .monospaced))
                    .multilineTextAlignment(.center)
                    .textInputAutocapitalization(.characters)
                    .autocorrectionDisabled()
                    .keyboardType(.asciiCapable)
                    .submitLabel(.go)
                    .onSubmit(s.submit)
                    .onChange(of: s.code) { _, new in
                        let clean = String(new.uppercased().filter(\.isHexDigit).prefix(n))
                        if clean != new { s.code = clean }
                    }
                    .padding(12)
                    .background(Theme.pill, in: RoundedRectangle(cornerRadius: 14))
                if !s.codeProblem.isEmpty {
                    Text(s.codeProblem).font(.system(size: 13)).foregroundStyle(Theme.danger)
                }
            }
            .padding(.vertical, 8)
            .cardRow()
            Button("Pair", action: s.submit).disabled(s.code.count != n).cardRow()
            Button("Cancel", action: s.cancel).cardRow()
        } header: {
            StepsRow(step: 2, middle: "Code")
        }
    }

    /// Paired ✓: the name and the address, then Done (or add the other device).
    @ViewBuilder
    private func paired(_ s: Setup, middle: String, title: String, name: String, address: String, note: String) -> some View {
        Section {
            VStack(spacing: 8) {
                Image(systemName: "checkmark.circle.fill")
                    .font(.system(size: 48))
                    .foregroundStyle(Theme.accent)
                    .symbolEffect(.bounce, value: title)
                Text(title).font(.system(size: 22, weight: .semibold)).foregroundStyle(Theme.text)
                if !name.isEmpty {
                    Text(name).font(.system(size: 17)).foregroundStyle(Theme.text)
                }
                if !address.isEmpty {
                    Text(address).font(.system(size: 13, design: .monospaced)).foregroundStyle(Theme.subtext)
                }
                Text(note)
                    .font(.system(size: 14))
                    .foregroundStyle(Theme.subtext)
                    .multilineTextAlignment(.center)
                    .padding(.top, 4)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 12)
            .cardRow()
            Button("Done") { dismiss() }.cardRow()
            if !model.hasBox {
                ActionRow(title: "Add an Android TV or Kodi box", detail: "Keys go to the box, power and input to the TV") {
                    s.phase = .idle
                }
            } else if !model.hasTV {
                ActionRow(title: "Add an LG TV", detail: "Power and input go to the TV") { s.phase = .idle }
            }
        } header: {
            StepsRow(step: 3, middle: middle)
        }
    }

    private func failure(_ s: Setup, _ title: String, _ message: String, retry: (() -> Void)?) -> some View {
        Section {
            VStack(alignment: .leading, spacing: 8) {
                Label(title, systemImage: "exclamationmark.triangle.fill")
                    .font(.system(size: 20, weight: .semibold))
                    .foregroundStyle(Theme.danger)
                Text(message).foregroundStyle(Theme.text)
            }
            .padding(.vertical, 6)
            .cardRow()
            if let retry {
                Button("Try again", action: retry).cardRow()
                Button("Cancel", action: s.cancel).cardRow()
            } else {
                Button("Back") { s.phase = .idle }.cardRow()
            }
        }
    }

    // MARK: - the list

    @ViewBuilder
    private func pick(_ s: Setup) -> some View {
        @Bindable var s = s
        if let t = model.pairedTV {
            Section {
                PairedRow(icon: "tv", title: "Paired: " + model.tvName.ifEmpty(t.displayName), address: t.host,
                          status: tvStatusText, ok: model.tvState == .connected && t.paired)
                ActionRow(title: "Pair again", detail: "The TV asks to allow this iPhone") { s.pairTVAgain() }
                Button { confirmForget = .tv } label: { RowText(title: "Forget this TV", color: Theme.danger) }
                    .cardRow()
            } header: {
                Text("TV")
            } footer: {
                Text("To turn the TV on from the iPhone, turn on \"Turn on via Wi-Fi\" (or \"Mobile TV On\") in the TV's "
                     + "settings, under General → Devices.")
                    .foregroundStyle(Theme.subtext)
            }
        }

        if let b = model.pairedBox {
            Section {
                PairedRow(icon: b.kind == .kodi ? "play.rectangle" : "tv.and.mediabox", title: "Paired: " + model.boxName,
                          address: b.host, status: boxStatusText, ok: model.boxState == .connected)
                ActionRow(title: "Pair again", detail: b.kind == .kodi ? "Kodi needs no code; Android TV shows one"
                              : "The box shows a code on the TV") { s.pairBoxAgain() }
                Button { confirmForget = .box } label: { RowText(title: "Forget this box", color: Theme.danger) }
                    .cardRow()
            } header: {
                Text("Box")
            } footer: {
                Text(model.hasTV
                     ? "Input and power go to the TV. Volume and mute: Settings → Volume and mute go to."
                     : "Input and power go to the box. With HDMI-CEC the box passes them on to the TV.")
                    .foregroundStyle(Theme.subtext)
            }
        }

        Section {
            ForEach(s.discovery.found) { f in
                FoundRow(found: f, paired: isPaired(f)) { s.use(f) }
            }
            HStack(spacing: 12) {
                ProgressView()
                Text(s.discovery.found.isEmpty ? "Searching for TVs and boxes…" : "Still searching…")
                    .foregroundStyle(Theme.subtext)
            }
            .cardRow()
        } header: {
            Text("On your Wi-Fi")
        } footer: {
            Text("LG TVs, Android TV and Google TV boxes, and Kodi (when Settings → Services → Zeroconf is on).")
                .foregroundStyle(Theme.subtext)
        }

        Section {
            TextField("192.168.1.50", text: $s.address)
                .keyboardType(.numbersAndPunctuation)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .submitLabel(.go)
                .onSubmit(s.connect)
                .foregroundStyle(Theme.text)
                .cardRow()
            Button("Connect", action: s.connect)
                .disabled(s.address.trimmingCharacters(in: .whitespaces).isEmpty)
                .cardRow()
        } header: {
            Text("Or type an address")
        } footer: {
            Text("The app finds out what answers there. LG TV: Settings → General → Network → Wi-Fi. Box: "
                 + "Settings → Network (Kodi: Settings → System information → Network). Give the TV and the box "
                 + "fixed addresses in your router.")
                .foregroundStyle(Theme.subtext)
        }
    }

    /// The found device is the one paired (the record keeps the name it had in the search).
    private func isPaired(_ f: Discovery.Found) -> Bool {
        f.isTV ? model.pairedTV?.name == f.displayName : model.pairedBox?.name == f.displayName
    }

    private var tvStatusText: String {
        guard model.pairedTV?.paired == true || model.tvState == .pairing else { return "not accepted on the TV yet" }
        switch model.tvState {
        case .connected: return model.powerOn ? "connected" : "connected · standby"
        case .pairing: return "waiting for Accept on the TV"
        case .connecting: return "connecting…"
        case .off: return "not connected"
        case .waiting: return model.tvDetail
        }
    }

    private var boxStatusText: String {
        let kind = model.pairedBox?.kind.title ?? ""
        switch model.boxState {
        case .connected: return "connected · " + kind
        case .connecting: return "connecting…"
        case .off: return "not connected"
        case .waiting: return model.box.detail.ifEmpty("not connected")
        }
    }
}

/// A remembered TV or box: "Paired: <name>", its address, and the state of its link.
struct PairedRow: View {
    let icon: String
    let title: String
    let address: String
    let status: String
    let ok: Bool

    var body: some View {
        HStack(spacing: 14) {
            Image(systemName: icon)
                .font(.system(size: 22))
                .foregroundStyle(ok ? Theme.accent : Theme.subtext)
                .frame(width: 32)
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(.system(size: 16, weight: .medium)).foregroundStyle(Theme.text)
                Text(address).font(.system(size: 13, design: .monospaced)).foregroundStyle(Theme.subtext)
                HStack(spacing: 6) {
                    Circle().fill(ok ? Color.green : Theme.subtext).frame(width: 6, height: 6)
                    Text(status).font(.system(size: 13)).foregroundStyle(Theme.subtext).lineLimit(2)
                }
            }
            Spacer(minLength: 0)
        }
        .padding(.vertical, 6)
        .cardRow()
        .accessibilityElement(children: .combine)
    }
}

/// A device the search found: its kind, its name, and a mark when it is the one paired.
struct FoundRow: View {
    let found: Discovery.Found
    let paired: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 14) {
                Image(systemName: found.isTV ? "tv" : found.kind == "Kodi" ? "play.rectangle" : "tv.and.mediabox")
                    .font(.system(size: 20))
                    .foregroundStyle(Theme.accent)
                    .frame(width: 32)
                RowText(title: found.displayName, detail: found.kind)
                Spacer()
                if paired {
                    Label("Paired", systemImage: "checkmark")
                        .font(.system(size: 13, weight: .medium))
                        .foregroundStyle(Theme.accent)
                } else {
                    Text("Pair").font(.system(size: 15)).foregroundStyle(Theme.subtext)
                    Text("›").font(.system(size: 20)).foregroundStyle(Theme.subtext)
                }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .cardRow()
    }
}

/// Find → Allow (or Code) → Paired, with the current step lit.
struct StepsRow: View {
    let step: Int
    let middle: String

    var body: some View {
        HStack(spacing: 6) {
            ForEach(Array(["Find", middle, "Paired"].enumerated()), id: \.offset) { i, name in
                let n = i + 1
                HStack(spacing: 6) {
                    ZStack {
                        Circle().fill(n <= step ? Theme.accent : Theme.pill).frame(width: 22, height: 22)
                        if n < step || (n == 3 && step == 3) {
                            Image(systemName: "checkmark").font(.system(size: 11, weight: .bold)).foregroundStyle(.black)
                        } else {
                            Text("\(n)").font(.system(size: 12, weight: .semibold)).foregroundStyle(n <= step ? .black : Theme.subtext)
                        }
                    }
                    Text(name)
                        .font(.system(size: 13, weight: n == step ? .semibold : .regular))
                        .foregroundStyle(n == step ? Theme.text : Theme.subtext)
                }
                if n < 3 {
                    Rectangle().fill(n < step ? Theme.accent : Theme.pill).frame(height: 2).frame(maxWidth: .infinity)
                }
            }
        }
        .padding(.bottom, 10)
        .textCase(nil)   // a section header: the step names stay as written
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Step \(step) of 3: " + ["Find", middle, "Paired"][max(0, min(2, step - 1))])
    }
}
