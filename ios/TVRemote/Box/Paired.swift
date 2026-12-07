import Foundation

/// The LG TV this iPhone paired with. The remote connects to it on launch.
struct PairedTV: Codable, Equatable {
    /// The name at pairing (from the Wi-Fi search), or the TV's model name, e.g. "LG OLED65G5PUA".
    var name = ""
    var host: String
    /// Wired and Wi-Fi MAC addresses, for Wake-on-LAN. The TV tells them on the first connection.
    var macs: [String] = []
    /// The key the TV gave when the person accepted the prompt. Nil: not accepted yet.
    var clientKey: String?
    /// The TV wants TLS (wss on port 3001, newer firmware).
    var secure = false

    var paired: Bool { clientKey != nil }
    var displayName: String { name.isEmpty ? "LG TV" : name }
}

/// The Android TV or Kodi box this iPhone uses. The Android TV pin stays in BoxIdentity (Keychain identity + pin).
struct PairedBox: Codable, Equatable {
    enum Kind: String, Codable {
        case androidTV, kodi

        var title: String { self == .kodi ? "Kodi" : "Android TV" }
    }

    var name = ""
    var host: String
    /// What ran on the box the last time it answered. A dual-boot box can switch; the link follows.
    var kind: Kind

    var displayName: String { name.isEmpty ? kind.title + " box" : name }
}

/**
 The remembered TV and box, one JSON record each in UserDefaults. Earlier builds kept the TV address, key, MAC
 addresses and TLS flag (and the box address) in separate keys: the first read moves them into the records.
 */
enum Paired {

    static let tvKey = "paired.tv"
    static let boxKey = "paired.box"
    /// The keys of earlier builds, moved into the records once.
    static let legacyTVHost = "tvHost", legacyTVKey = "tv.key", legacyTVMac = "tv.mac", legacyTVSecure = "tv.secure",
               legacyBoxHost = "boxHost"

    static var defaults: UserDefaults { .standard }

    static var tv: PairedTV? {
        get {
            migrate()
            return load(tvKey)
        }
        set { save(newValue, tvKey) }
    }

    static var box: PairedBox? {
        get {
            migrate()
            return load(boxKey)
        }
        set { save(newValue, boxKey) }
    }

    /// Changes the TV record of this address. Made when there is none; a record of another TV stays as it is.
    static func updateTV(_ host: String, _ change: (inout PairedTV) -> Void) {
        let old = tv
        var t = old ?? PairedTV(host: host)
        guard t.host == host else { return }
        change(&t)
        if t != old { tv = t }
    }

    /// Changes the box record of this address, if there is one.
    static func updateBox(_ host: String, _ change: (inout PairedBox) -> Void) {
        guard let old = box, old.host == host else { return }
        var b = old
        change(&b)
        if b != old { box = b }
    }

    /// The legacy keys into the records, once: a record that exists wins. The legacy keys go away, so Forget sticks.
    static func migrate(_ d: UserDefaults = defaults) {
        if d.object(forKey: tvKey) == nil, let host = d.string(forKey: legacyTVHost), !host.isEmpty {
            let t = PairedTV(host: host, macs: d.stringArray(forKey: legacyTVMac) ?? [],
                             clientKey: d.string(forKey: legacyTVKey), secure: d.bool(forKey: legacyTVSecure))
            save(t, tvKey, d)
        }
        if d.object(forKey: boxKey) == nil, let host = d.string(forKey: legacyBoxHost), !host.isEmpty {
            // A pin means Android TV was paired; without one the box ran Kodi (no pairing)
            let kind: PairedBox.Kind = d.string(forKey: "box.pin") != nil ? .androidTV : .kodi
            save(PairedBox(host: host, kind: kind), boxKey, d)
        }
        for key in [legacyTVHost, legacyTVKey, legacyTVMac, legacyTVSecure, legacyBoxHost] where d.object(forKey: key) != nil {
            d.removeObject(forKey: key)
        }
    }

    private static func load<T: Decodable>(_ key: String, _ d: UserDefaults = defaults) -> T? {
        guard let data = d.data(forKey: key) else { return nil }
        return try? JSONDecoder().decode(T.self, from: data)
    }

    private static func save<T: Encodable>(_ value: T?, _ key: String, _ d: UserDefaults = defaults) {
        if let value, let data = try? JSONEncoder().encode(value) {
            d.set(data, forKey: key)
        } else {
            d.removeObject(forKey: key)
        }
    }

    /// For tests: the records of another defaults store.
    static func tv(in d: UserDefaults) -> PairedTV? { load(tvKey, d) }
    static func box(in d: UserDefaults) -> PairedBox? { load(boxKey, d) }
}
