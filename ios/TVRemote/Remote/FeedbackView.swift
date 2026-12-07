import UIKit

/// Raw touches from the surface. The owner turns them into engine events.
protocol SurfaceInput: AnyObject {
    /// first: no other finger was down (Android's ACTION_DOWN).
    func surfaceBegan(_ touches: [UITouch], in view: FeedbackView, first: Bool)
    func surfaceMoved(_ touches: [UITouch], in view: FeedbackView)
    /// last: no finger is down any more (Android's ACTION_UP).
    func surfaceEnded(_ touches: [UITouch], in view: FeedbackView, last: Bool)
    func surfaceCancelled(in view: FeedbackView)
}

/**
 The gesture surface. It draws quiet feedback: thin gray lines, one dim accent, short fades.
 Nothing blinks, so it stays out of the way while the eyes are on the TV.
 */
final class FeedbackView: UIView {

    static let UP = 0, RIGHT = 1, DOWN = 2, LEFT = 3

    static let accent = UIColor(red: 138 / 255, green: 180 / 255, blue: 248 / 255, alpha: 1)
    private static let errorColor = UIColor(red: 200 / 255, green: 90 / 255, blue: 80 / 255, alpha: 1)

    weak var input: SurfaceInput?
    /// The size changed: the engine needs the width for the edge strips.
    var onResize: ((CGSize) -> Void)?

    private var menuLabels = ["Home", "Settings", "Input list", "Mute"]   // by direction UP..LEFT
    private var menuIcons: [String?] = ["house.fill", "gearshape.fill", "cable.connector.horizontal",
                                        "speaker.slash.fill"]
    private var centerLabel = "Play/Pause"
    private var centerIcon: String? = "playpause.fill"
    private var quiet = false

    /// Short-lived marks: a step arrow, a tap ripple, an error ring.
    private struct Mark {
        let kind: Int   // 0 arrow, 1 ripple, 2 error, 3 back
        let x: CGFloat, y: CGFloat
        let dir: Int
        let start: Double
        let life: Double
    }

    private var marks: [Mark] = []

    // the current touch
    private var down = false
    private var startX: CGFloat = 0, startY: CGFloat = 0, x: CGFloat = 0, y: CGFloat = 0
    private var downAt: Double = 0
    private var holdPossible = false
    private var holdMs: Double = 400
    private var slopPx: CGFloat = 0

    // thumb menu
    private var menuOpen = false
    private var menuX: CGFloat = 0, menuY: CGFloat = 0
    private var menuPick = -1   // -1 none, 0..3 direction, 4 center
    private var menuOpenedAt: Double = 0
    private var menuClosedAt: Double = 0
    private var knobSteps = 0
    private var knobUsed = false

    private var quarterTurns = 0
    private var link: CADisplayLink?
    private var active = Set<ObjectIdentifier>()

    /// Screenshots: a fixed clock, so nothing fades. Only debug builds set it.
    var frozenAt: Double?

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .black
        isOpaque = true
        isMultipleTouchEnabled = true
        contentMode = .redraw
    }

    required init?(coder: NSCoder) {
        fatalError("not used")
    }

    func setHold(menuArmMs: Int64, slopMm: Float, pointsPerMm: CGFloat) {
        holdMs = Double(menuArmMs)
        slopPx = CGFloat(slopMm) * pointsPerMm
    }

    /// The thumb-menu slots by direction UP..LEFT, and lift. Icons: SF Symbol names (nil: none).
    func setMenuLabels(_ byDir: [String], center: String, icons: [String?] = [], centerIcon: String? = nil) {
        menuLabels = byDir
        centerLabel = center
        menuIcons = icons.count == 4 ? icons : [nil, nil, nil, nil]
        self.centerIcon = centerIcon
    }

    /// Animations off: only the touch point and the menu labels, no arrows or ripples.
    func setQuiet(_ quiet: Bool) {
        self.quiet = quiet
    }

    /// Gravity turn, so arrows point where the step went on the screen.
    func setQuarterTurns(_ turns: Int) {
        quarterTurns = turns
    }

    private var lastSize = CGSize.zero

    override func layoutSubviews() {
        super.layoutSubviews()
        if bounds.size != lastSize {
            lastSize = bounds.size
            onResize?(bounds.size)
        }
    }

    // MARK: - touches

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        let first = active.isEmpty
        for t in touches { active.insert(ObjectIdentifier(t)) }
        input?.surfaceBegan(touches.sorted { $0.timestamp < $1.timestamp }, in: self, first: first)
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        input?.surfaceMoved(Array(touches), in: self)
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        for t in touches { active.remove(ObjectIdentifier(t)) }
        input?.surfaceEnded(Array(touches), in: self, last: active.isEmpty)
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
        active.removeAll()
        input?.surfaceCancelled(in: self)
    }

    // MARK: - input from the owner

    func touchDown(_ p: CGPoint) {
        down = true
        startX = p.x
        x = p.x
        startY = p.y
        y = p.y
        downAt = now()
        holdPossible = true
        menuOpen = false
        menuPick = -1
        knobSteps = 0
        knobUsed = false
        animate()
    }

    func touchMove(_ p: CGPoint) {
        x = p.x
        y = p.y
        if hypot(p.x - startX, p.y - startY) > slopPx { holdPossible = false }
    }

    func touchUp() {
        down = false
        holdPossible = false
        if menuOpen {
            menuClosedAt = now()
            menuOpen = false
        }
        animate()
    }

    /// A D-pad or seek step in a logical direction.
    func step(_ dir: Int) {
        holdPossible = false
        marks.append(Mark(kind: 0, x: x, y: y, dir: screenDir(dir), start: now(), life: 380))
        animate()
    }

    func tap() {
        marks.append(Mark(kind: 1, x: x, y: y, dir: 0, start: now(), life: 260))
        animate()
    }

    func back(fromRight: Bool) {
        let mx = fromRight ? bounds.width - 24 : 24
        marks.append(Mark(kind: 3, x: mx, y: bounds.height / 2, dir: fromRight ? Self.LEFT : Self.RIGHT, start: now(), life: 420))
        animate()
    }

    func error() {
        marks.append(Mark(kind: 2, x: x, y: y, dir: 0, start: now(), life: 600))
        animate()
    }

    func menuOpened() {
        menuOpen = true
        holdPossible = false
        menuX = x
        menuY = y
        menuOpenedAt = now()
        animate()
    }

    /// dir 0..3 = UP..LEFT (logical), 4 = center (Play/Pause).
    func menuPicked(_ dir: Int) {
        menuPick = dir == 4 ? 4 : screenDir(dir)
        if !down { menuClosedAt = now() }
        animate()
    }

    func knob(_ delta: Int) {
        knobUsed = true
        knobSteps += delta
        animate()
    }

    private func screenDir(_ dir: Int) -> Int {
        (dir + quarterTurns) % 4
    }

    // MARK: - drawing

    private func now() -> Double {
        frozenAt ?? CACurrentMediaTime() * 1000
    }

    private func animate() {
        setNeedsDisplay()
        guard link == nil, frozenAt == nil else { return }
        let l = CADisplayLink(target: self, selector: #selector(frame(_:)))
        l.add(to: .main, forMode: .common)
        link = l
    }

    @objc private func frame(_ l: CADisplayLink) {
        setNeedsDisplay()
    }

    override func removeFromSuperview() {
        link?.invalidate()
        link = nil
        super.removeFromSuperview()
    }

    override func draw(_ rect: CGRect) {
        guard let c = UIGraphicsGetCurrentContext() else { return }
        c.setFillColor(UIColor.black.cgColor)
        c.fill(bounds)
        c.setLineCap(.round)
        c.setLineJoin(.round)
        let now = now()
        var busy = down

        // thumb menu: open, or a short fade after a pick (animations off: it stays, then goes)
        let sinceClose = menuClosedAt > 0 ? now - menuClosedAt : 0
        let menuVisible = menuOpen || (menuPick >= 0 && sinceClose < 450)
        let menuFade = CGFloat(menuOpen || quiet ? 1 : 1 - sinceClose / 450)
            * CGFloat(quiet || frozenAt != nil ? 1 : min(1, (now - menuOpenedAt) / 120))   // and a quick fade in
        if menuVisible { drawScrim(c, menuX, menuY, menuFade) }

        if down {
            // the finger and the start point
            stroke(c, Self.gray(70), 1.5) { $0.addEllipse(in: circle(startX, startY, 16)) }
            c.setFillColor(Self.gray(90).cgColor)
            c.fillEllipse(in: circle(x, y, 5))
            if hypot(x - startX, y - startY) > 16 {
                stroke(c, Self.gray(40), 1.5) {
                    $0.move(to: CGPoint(x: startX, y: startY))
                    $0.addLine(to: CGPoint(x: x, y: y))
                }
            }
            // hold timer: the ring fills until the menu opens, on a faint track
            if holdPossible && !menuOpen {
                let p = min(1, (now - downAt) / holdMs)
                if p > 0.1 {
                    let shown = CGFloat(quiet ? 1 : min(1, (p - 0.1) / 0.15))
                    let center = CGPoint(x: startX, y: startY)
                    stroke(c, Self.gray(55 * shown), 3) { $0.addEllipse(in: circle(startX, startY, 24)) }
                    stroke(c, Self.accent.withAlphaComponent(0.95 * shown), 3.5) {
                        $0.addArc(center: center, radius: 24, startAngle: -.pi / 2,
                                  endAngle: -.pi / 2 + 2 * .pi * p, clockwise: false)
                    }
                }
            }
        }

        if menuVisible {
            drawMenu(c, menuFade)
            busy = true
        }

        if quiet { marks.removeAll { $0.kind != 2 } }   // keep "not sent"
        marks.removeAll { frozenAt == nil && (now - $0.start) / $0.life >= 1 }
        for m in marks {
            busy = true
            drawMark(c, m, CGFloat(min(0.999, max(0, (now - m.start) / m.life))))
        }

        if !busy && frozenAt == nil {
            link?.invalidate()
            link = nil
        }
    }

    /// A soft dark disc under the menu: it lifts the pills off the black and mutes the trail under them.
    private func drawScrim(_ c: CGContext, _ x: CGFloat, _ y: CGFloat, _ fade: CGFloat) {
        let tone = { (a: CGFloat) in UIColor(red: 20 / 255, green: 21 / 255, blue: 26 / 255, alpha: a * fade).cgColor }
        guard let g = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: [tone(0.96), tone(0.8), tone(0)] as CFArray,
                                 locations: [0, 0.55, 1]) else { return }
        let p = CGPoint(x: x, y: y)
        c.drawRadialGradient(g, startCenter: p, startRadius: 0, endCenter: p, endRadius: Self.scrimRadius, options: [])
    }

    private func drawMenu(_ c: CGContext, _ fade: CGFloat) {
        let center = CGPoint(x: menuX, y: menuY)
        // the lift zone
        stroke(c, Self.gray(70 * fade), 1.5) { $0.addEllipse(in: circle(menuX, menuY, Self.liftRadius)) }
        for d in 0..<4 where menuLabels[d] != Tuning.menuChoiceNames[0] {   // "Nothing": no pill
            let sd = screenDir(d)
            let picked = menuPick == sd
            let dim = menuPick >= 0 && !picked
            Self.drawPill(c, menuLabels[d], menuIcons[d], dir: sd, from: center, picked: picked,
                          alpha: fade * (dim ? 0.35 : 1), in: bounds)
        }
        // center: lift = Play/Pause, or the seek dial after a twist
        let captionY = menuY + Self.liftRadius + 18
        if knobUsed {
            for k in -3...3 {   // notches of 15°, the one at the top is where the twist started
                let r = (-90 + CGFloat(k) * 15) * .pi / 180
                stroke(c, Self.gray(90 * fade), 2) {
                    $0.move(to: CGPoint(x: menuX + cos(r) * (Self.liftRadius + 4), y: menuY + sin(r) * (Self.liftRadius + 4)))
                    $0.addLine(to: CGPoint(x: menuX + cos(r) * (Self.liftRadius + 10), y: menuY + sin(r) * (Self.liftRadius + 10)))
                }
            }
            let start = (-90 + CGFloat(knobSteps) * 15 - 20) * .pi / 180
            stroke(c, Self.accent.withAlphaComponent(0.95 * fade), 4) {
                $0.addArc(center: center, radius: Self.liftRadius, startAngle: start,
                          endAngle: start + 40 * .pi / 180, clockwise: false)
            }
            Self.caption("seek \(knobSteps > 0 ? "+" : "")\(knobSteps)", nil, clamp(menuX, 70, bounds.width - 70), captionY,
                         Self.accent.withAlphaComponent(fade))
        } else {
            let picked = menuPick == 4
            let color = picked ? Self.accent.withAlphaComponent(fade)
                : Self.nearWhite.withAlphaComponent((menuPick >= 0 ? 0.35 : 0.9) * fade)
            Self.caption("lift: " + centerLabel, centerIcon, clamp(menuX, 90, bounds.width - 90), captionY, color)
        }
    }

    // MARK: - the thumb-menu look (also used by the tutorial demo)

    static let nearWhite = UIColor(red: 244 / 255, green: 244 / 255, blue: 248 / 255, alpha: 1)
    private static let onAccent = UIColor(red: 10 / 255, green: 14 / 255, blue: 26 / 255, alpha: 1)
    private static let pillFont = UIFont.systemFont(ofSize: 17, weight: .semibold)
    private static let captionFont = UIFont.systemFont(ofSize: 15, weight: .medium)
    private static let pillHeight: CGFloat = 46
    static let liftRadius: CGFloat = 30
    private static let scrimRadius: CGFloat = 210
    /// From the hold point to the near edge of a pill: up and down, and left and right.
    private static let gapV: CGFloat = 76, gapH: CGFloat = 46
    private static var icons: [String: UIImage] = [:]

    static func icon(_ name: String, _ size: CGFloat) -> UIImage? {
        let key = "\(name)@\(size)"
        if let i = icons[key] { return i }
        let i = UIImage(systemName: name, withConfiguration: UIImage.SymbolConfiguration(pointSize: size, weight: .semibold))
        icons[key] = i
        return i
    }

    /**
     One slot: a rounded pill with an icon and a label, in screen direction `dir` from the hold point. The picked one
     fills with the accent and grows a little. It stays on the screen near an edge.
     */
    static func drawPill(_ c: CGContext, _ label: String, _ iconName: String?, dir: Int, from p: CGPoint, picked: Bool,
                         alpha: CGFloat, in bounds: CGRect) {
        guard alpha > 0.005 else { return }
        // Place by the normal size, so the picked pill grows where it stands
        let w0 = (label as NSString).size(withAttributes: [.font: pillFont]).width
            + (iconName.flatMap { icon($0, 16) }.map { $0.size.width + 8 } ?? 0) + 36
        let v = vector(dir)
        var cx = p.x + v.x * (gapH + w0 / 2)
        var cy = p.y + v.y * (gapV + pillHeight / 2)
        let s: CGFloat = picked ? 1.1 : 1
        let font = pillFont.withSize(17 * s)
        let img = iconName.flatMap { icon($0, 16 * s) }
        let iw = img.map { $0.size.width + 8 * s } ?? 0
        let w = w0 * s, h = pillHeight * s
        let inset = bounds.insetBy(dx: 10, dy: 10)
        cx = clamp(cx, inset.minX + w / 2, inset.maxX - w / 2)
        cy = clamp(cy, inset.minY + h / 2, inset.maxY - h / 2)
        let rect = CGRect(x: cx - w / 2, y: cy - h / 2, width: w, height: h)
        let shape = UIBezierPath(roundedRect: rect, cornerRadius: h / 2).cgPath
        c.beginPath()
        c.addPath(shape)
        if picked {
            c.setFillColor(accent.withAlphaComponent(alpha).cgColor)
            c.fillPath()
        } else {
            c.setFillColor(UIColor(white: 1, alpha: 0.12 * alpha).cgColor)
            c.fillPath()
            c.beginPath()
            c.addPath(shape)
            c.setStrokeColor(UIColor(white: 1, alpha: 0.18 * alpha).cgColor)
            c.setLineWidth(1)
            c.strokePath()
        }
        let fg = (picked ? onAccent : nearWhite).withAlphaComponent(alpha)
        var x = rect.minX + 18 * s
        if let img {
            img.withTintColor(fg, renderingMode: .alwaysOriginal)
                .draw(in: CGRect(x: x, y: cy - img.size.height / 2, width: img.size.width, height: img.size.height))
            x += iw
        }
        (label as NSString).draw(at: CGPoint(x: x, y: cy - font.lineHeight / 2),
                                 withAttributes: [.font: font, .foregroundColor: fg])
    }

    /// The line under the lift zone: "lift: Play/Pause" with its icon, or the seek steps.
    private static func caption(_ s: String, _ iconName: String?, _ x: CGFloat, _ y: CGFloat, _ color: UIColor) {
        let attrs: [NSAttributedString.Key: Any] = [.font: captionFont, .foregroundColor: color]
        let tw = (s as NSString).size(withAttributes: attrs).width
        let img = iconName.flatMap { icon($0, 13) }
        let iw = img.map { $0.size.width + 6 } ?? 0
        var left = x - (tw + iw) / 2
        if let img {
            img.withTintColor(color, renderingMode: .alwaysOriginal)
                .draw(in: CGRect(x: left, y: y - img.size.height / 2, width: img.size.width, height: img.size.height))
            left += iw
        }
        (s as NSString).draw(at: CGPoint(x: left, y: y - captionFont.lineHeight / 2), withAttributes: attrs)
    }

    private func drawMark(_ c: CGContext, _ m: Mark, _ t: CGFloat) {
        let a = 255 * (1 - t)
        switch m.kind {
        case 0:   // step arrow: a chevron that drifts out and fades
            let v = Self.vector(m.dir)
            let dist = 34 + 14 * t
            chevron(c, m.x + v.x * dist, m.y + v.y * dist, v, 9, Self.accent.withAlphaComponent(a * 0.7 / 255))
        case 1:   // tap ripple
            stroke(c, Self.accent.withAlphaComponent(a * 0.6 / 255), 2) { $0.addEllipse(in: circle(m.x, m.y, 10 + 30 * t)) }
        case 2:   // not sent
            let red = Self.errorColor
            stroke(c, red.withAlphaComponent(a * 0.8 / 255), 2.5) { $0.addEllipse(in: circle(m.x, m.y, 22)) }
            text("not sent", m.x, m.y - 32, 13, red.withAlphaComponent(a / 255))
        default:  // back: a chevron at the edge, pointing back toward it
            let v = Self.vector(m.dir == Self.LEFT ? Self.RIGHT : Self.LEFT)
            chevron(c, m.x, m.y, v, 14, Self.accent.withAlphaComponent(a * 0.7 / 255))
        }
    }

    private func chevron(_ c: CGContext, _ cx: CGFloat, _ cy: CGFloat, _ v: CGPoint, _ size: CGFloat, _ color: UIColor) {
        // tip in direction v, two arms back
        let px = -v.y, py = v.x
        stroke(c, color, 2.5) {
            $0.move(to: CGPoint(x: cx - v.x * size + px * size, y: cy - v.y * size + py * size))
            $0.addLine(to: CGPoint(x: cx, y: cy))
            $0.addLine(to: CGPoint(x: cx - v.x * size - px * size, y: cy - v.y * size - py * size))
        }
    }

    // MARK: - shared drawing helpers (also used by DemoView)

    static func vector(_ dir: Int) -> CGPoint {
        switch dir {
        case UP: return CGPoint(x: 0, y: -1)
        case RIGHT: return CGPoint(x: 1, y: 0)
        case DOWN: return CGPoint(x: 0, y: 1)
        default: return CGPoint(x: -1, y: 0)
        }
    }

    static func gray(_ a: CGFloat) -> UIColor {
        UIColor(red: 220 / 255, green: 220 / 255, blue: 225 / 255, alpha: max(0, min(255, a)) / 255)
    }
}

func circle(_ x: CGFloat, _ y: CGFloat, _ r: CGFloat) -> CGRect {
    CGRect(x: x - r, y: y - r, width: 2 * r, height: 2 * r)
}

func clamp(_ v: CGFloat, _ lo: CGFloat, _ hi: CGFloat) -> CGFloat {
    max(lo, min(hi, v))
}

/// Strokes the path that `build` adds, in one color and width.
func stroke(_ c: CGContext, _ color: UIColor, _ width: CGFloat, _ build: (CGContext) -> Void) {
    c.beginPath()
    build(c)
    c.setStrokeColor(color.cgColor)
    c.setLineWidth(width)
    c.strokePath()
}

/// Text centered on x, with its baseline at y (like Android's drawText with center alignment).
func text(_ s: String, _ x: CGFloat, _ y: CGFloat, _ size: CGFloat, _ color: UIColor) {
    let font = UIFont.systemFont(ofSize: size)
    let attrs: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: color]
    let w = (s as NSString).size(withAttributes: attrs).width
    (s as NSString).draw(at: CGPoint(x: x - w / 2, y: y - font.ascender), withAttributes: attrs)
}
