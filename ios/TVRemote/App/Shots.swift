#if DEBUG
import Network
import UIKit

/**
 Store screenshots: `-shot rest|menu|drag|panel|settings|tutorial|setup|pair` on the launch line sets up a fixed screen
 (`-shotPick 0..4`: a thumb-menu slot shown picked). Debug builds only. ios/scripts/screenshots.sh uses it.
 */
enum Shots {

    private static var done = false
    private static var prepared = false

    static var name: String? {
        UserDefaults.standard.string(forKey: "shot")   // -shot <name> on the launch line
    }

    /// The tutorial lesson to show (-shotLesson <index>).
    static var lesson: Int? {
        UserDefaults.standard.object(forKey: "shotLesson") != nil ? UserDefaults.standard.integer(forKey: "shotLesson") : nil
    }

    /// The thumb-menu slot to show picked (-shotPick 0..3 = up, right, down, left; 4 = lift).
    static var pick: Int? {
        UserDefaults.standard.object(forKey: "shotPick") != nil ? UserDefaults.standard.integer(forKey: "shotPick") : nil
    }

    /// Names like a pairing from the Wi-Fi search gives them, so the setup page marks the paired devices.
    static func prepare() {
        guard name != nil, !prepared else { return }
        prepared = true
        if let t = Paired.tv { Paired.updateTV(t.host) { $0.name = "webOS TV OLED65G5" } }
        if let b = Paired.box { Paired.updateBox(b.host) { $0.name = "CoreELEC" } }
    }

    /// The Wi-Fi search shows these and does not search the real network.
    static var found: [Discovery.Found]? {
        guard name != nil else { return nil }
        let local = { (port: UInt16) in NWEndpoint.hostPort(host: "127.0.0.1", port: NWEndpoint.Port(rawValue: port) ?? .any) }
        return [
            Discovery.Found(name: "[LG] webOS TV OLED65G5", kind: Discovery.lgTV, endpoint: local(3001)),
            Discovery.Found(name: "Bedroom Google TV", kind: "Android TV", endpoint: local(6466)),
            Discovery.Found(name: "CoreELEC", kind: "Kodi", endpoint: local(9090)),
        ]
    }

    /// The setup page opened: the pairing shot asks the (mock) TV again, which then shows its prompt.
    static func setup(_ s: Setup) {
        if name == "pair" { s.pairTVAgain() }
    }

    static func apply(_ model: RemoteModel) {
        guard let name, !done else { return }
        done = true
        UserDefaults.standard.set(true, forKey: "tutorialSeen")
        model.showTutorial = name == "tutorial"
        model.showSetup = name == "setup" || name == "pair"
        model.practice = name == "menu" || name == "drag"
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.6) {
            guard let v = model.feedback else { return }
            let c = CGPoint(x: v.bounds.midX, y: v.bounds.midY + 40)
            switch name {
            case "menu":
                v.touchDown(c)
                v.frozenAt = CACurrentMediaTime() * 1000 + 10_000
                v.menuOpened()
                if let pick { v.menuPicked(pick) }
            case "drag":
                v.touchDown(CGPoint(x: c.x - 90, y: c.y))
                v.touchMove(CGPoint(x: c.x + 30, y: c.y))
                v.frozenAt = CACurrentMediaTime() * 1000 + 90
                v.step(FeedbackView.RIGHT)
                v.touchMove(CGPoint(x: c.x + 60, y: c.y))
                v.step(FeedbackView.RIGHT)
                v.setNeedsDisplay()
                model.label("right")
            case "panel":
                model.panelOpen = true
            case "settings":
                model.panelOpen = true
            default:
                break
            }
        }
    }
}
#endif
