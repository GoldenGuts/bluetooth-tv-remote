import Foundation
import Testing
@testable import TVRemote

/// The remembered TV and box: the move from the keys of earlier builds, and the records themselves.
@MainActor
struct PairedTests {

    /// A fresh defaults store per test.
    private func store() -> UserDefaults {
        let name = "PairedTests." + UUID().uuidString
        let d = UserDefaults(suiteName: name)!
        d.removePersistentDomain(forName: name)
        return d
    }

    @Test func oldTVKeysMoveIntoTheRecord() {
        let d = store()
        d.set("192.168.1.20", forKey: "tvHost")
        d.set("abc123", forKey: "tv.key")
        d.set(["aa:bb:cc:dd:ee:ff", "11:22:33:44:55:66"], forKey: "tv.mac")
        d.set(true, forKey: "tv.secure")
        Paired.migrate(d)
        let t = Paired.tv(in: d)
        #expect(t == PairedTV(name: "", host: "192.168.1.20", macs: ["aa:bb:cc:dd:ee:ff", "11:22:33:44:55:66"],
                              clientKey: "abc123", secure: true))
        #expect(t?.paired == true)
        #expect(t?.displayName == "LG TV")
        for key in ["tvHost", "tv.key", "tv.mac", "tv.secure"] { #expect(d.object(forKey: key) == nil, "\(key) removed") }
    }

    @Test func oldBoxKeysMoveIntoTheRecord() {
        let d = store()
        d.set("192.168.1.30", forKey: "boxHost")
        d.set("pinhash", forKey: "box.pin")
        Paired.migrate(d)
        #expect(Paired.box(in: d) == PairedBox(name: "", host: "192.168.1.30", kind: .androidTV))
        #expect(d.object(forKey: "boxHost") == nil)
        #expect(d.string(forKey: "box.pin") == "pinhash", "the pin stays where the link reads it")

        let kodi = store()
        kodi.set("192.168.1.31", forKey: "boxHost")
        Paired.migrate(kodi)
        #expect(Paired.box(in: kodi)?.kind == .kodi, "no pin: the box ran Kodi")
        #expect(Paired.box(in: kodi)?.displayName == "Kodi box")
    }

    @Test func aTVNotAcceptedYetIsKeptAsNotPaired() {
        let d = store()
        d.set("10.0.0.5", forKey: "tvHost")
        Paired.migrate(d)
        #expect(Paired.tv(in: d)?.paired == false)
        #expect(Paired.tv(in: d)?.host == "10.0.0.5")
    }

    @Test func anExistingRecordWinsAndForgetSticks() {
        let d = store()
        Paired.migrate(d)
        #expect(Paired.tv(in: d) == nil && Paired.box(in: d) == nil, "nothing to move")
        // A record and stale old keys: the record stays, the old keys go
        let record = PairedTV(name: "LG OLED65G5PUA", host: "192.168.1.20", macs: [], clientKey: "new", secure: false)
        d.set(try? JSONEncoder().encode(record), forKey: Paired.tvKey)
        d.set("192.168.1.99", forKey: "tvHost")
        Paired.migrate(d)
        #expect(Paired.tv(in: d) == record)
        #expect(d.object(forKey: "tvHost") == nil)
        // Forget: the record goes, and nothing brings it back
        d.removeObject(forKey: Paired.tvKey)
        Paired.migrate(d)
        #expect(Paired.tv(in: d) == nil)
    }

    @Test func recordsRoundTripAndUpdateOnlyTheirOwnAddress() {
        let oldTV = Paired.tv, oldBox = Paired.box
        defer {
            Paired.tv = oldTV
            Paired.box = oldBox
        }
        Paired.tv = PairedTV(name: "", host: "192.168.1.20")
        Paired.updateTV("192.168.1.20") { $0.clientKey = "k" }
        Paired.updateTV("192.168.1.21") { $0.clientKey = "other" }   // another TV: no change
        #expect(Paired.tv?.clientKey == "k")
        #expect(Paired.tv?.host == "192.168.1.20")
        Paired.tv = nil
        Paired.updateTV("192.168.1.22") { $0.secure = true }   // no record: the link's TV gets one
        #expect(Paired.tv == PairedTV(name: "", host: "192.168.1.22", macs: [], clientKey: nil, secure: true))

        Paired.box = PairedBox(name: "", host: "192.168.1.30", kind: .androidTV)
        Paired.updateBox("192.168.1.30") { $0.kind = .kodi }
        Paired.updateBox("192.168.1.31") { $0.name = "other" }
        #expect(Paired.box == PairedBox(name: "", host: "192.168.1.30", kind: .kodi))
        Paired.box = nil
        Paired.updateBox("192.168.1.30") { $0.name = "x" }   // no record: none is made for a box
        #expect(Paired.box == nil)
    }

    @Test func menuSlotsHaveIcons() {
        for action in Tuning.menuChoices where action != 0 {
            let name = Tuning.actionIcon(action)
            #expect(name != nil, "icon for \(Tuning.actionName(action))")
            if let name { #expect(symbolExists(name), "SF Symbol \(name)") }
        }
        #expect(Tuning.actionIcon(0) == nil)
    }

    private func symbolExists(_ name: String) -> Bool {
        FeedbackView.icon(name, 16) != nil
    }
}
