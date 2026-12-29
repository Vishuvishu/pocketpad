import Cocoa
import Network
import ApplicationServices
import Security
import SwiftUI

struct GamepadPacket: Decodable {
    let pin: String?
    let lx: Double
    let ly: Double
    let rx: Double
    let ry: Double
    let dx: Double?
    let dy: Double?
    let cur: Int?
    let lock: Int?
    let lt: Int
    let rt: Int
    let btn: Int
}

struct TrackpadPacket: Decodable {
    let pin: String?
    let tp: Int
    let fingers: Int
    let dx: Double
    let dy: Double
    let pinch: Double
    let tap: Int
    let drag: Int
}

enum SecurityHelpers {
    static let maxPacketBytes = 1024

    static func generatePairingPIN() -> String {
        var value: UInt32 = 0
        let status = SecRandomCopyBytes(kSecRandomDefault, MemoryLayout<UInt32>.size, &value)
        if status == errSecSuccess {
            return String(format: "%06u", value % 1_000_000)
        }
        return String(format: "%06u", UInt32.random(in: 0..<1_000_000))
    }

    static func constantTimeEquals(_ lhs: String, _ rhs: String) -> Bool {
        let a = Array(lhs.utf8)
        let b = Array(rhs.utf8)
        guard a.count == b.count, !a.isEmpty else { return false }
        var diff: UInt8 = 0
        for i in 0..<a.count {
            diff |= (a[i] ^ b[i])
        }
        return diff == 0
    }

    static func clampFinite(_ value: Double, min lower: Double, max upper: Double) -> Double {
        guard value.isFinite else { return 0 }
        return Swift.min(Swift.max(value, lower), upper)
    }

    static func isLocalNetworkEndpoint(_ endpoint: NWEndpoint) -> Bool {
        guard case let .hostPort(host, _) = endpoint else { return false }
        var raw: String
        switch host {
        case let .ipv4(addr):
            raw = "\(addr)"
        case let .ipv6(addr):
            raw = "\(addr)"
        case let .name(name, _):
            raw = name
        @unknown default:
            return false
        }

        // Strip interface scope suffix (e.g. %en0)
        if let pct = raw.firstIndex(of: "%") {
            raw = String(raw[..<pct])
        }
        if raw.hasPrefix("::ffff:") {
            raw = String(raw.dropFirst(7))
        }

        // Allow IPv6 loopback and link-local / ULA
        let lower = raw.lowercased()
        if lower == "::1" || lower.hasPrefix("fe80:") || lower.hasPrefix("fc") || lower.hasPrefix("fd") {
            return true
        }

        let parts = raw.split(separator: ".").compactMap { Int($0) }
        guard parts.count == 4, parts.allSatisfy({ (0...255).contains($0) }) else {
            return false
        }
        let a = parts[0], b = parts[1]
        if a == 127 { return true }                          // loopback
        if a == 10 { return true }                           // RFC1918 10.0.0.0/8
        if a == 172 && (16...31).contains(b) { return true } // RFC1918 172.16.0.0/12
        if a == 192 && b == 168 { return true }              // RFC1918 192.168.0.0/16
        if a == 169 && b == 254 { return true }              // link-local
        return false
    }
}

enum LookMode: Int {
    case auto = 0
    case game3D = 1
    case desktop = 2
}

final class InputInjector {
    var sensitivity: Double = 18.0
    var lookMode: LookMode = .auto {
        didSet {
            if lookMode == .desktop {
                lockedMode = false
                frozenCount = 0
                lastLoc = nil
            } else if lookMode == .game3D {
                lockedMode = true
            } else {
                lockedMode = false
                frozenCount = 0
                lastLoc = nil
            }
        }
    }
    private var prevKeys: Set<CGKeyCode> = []
    private var prevLeftDown = false
    private var prevRightDown = false
    private var prevBtnMask = 0
    private var timer: Timer?
    private var packetWantsCursor = false
    private var packetWantsLock = false

    private var currentRX: Double = 0
    private var currentRY: Double = 0
    private var remX: Double = 0
    private var remY: Double = 0
    private var lastLoc: CGPoint?
    private var frozenCount = 0
    private var lockedMode = false
    private var lastApplyTime = Date.distantPast
    private var tpSwipeX: Double = 0
    private var tpSwipeY: Double = 0
    private var tpSwipeFired = false
    private var tpPinchAcc: Double = 0
    private var lastThreeFingerAction = Date.distantPast

    // macOS virtual keycodes
    private let keyW: CGKeyCode = 13
    private let keyA: CGKeyCode = 0
    private let keyS: CGKeyCode = 1
    private let keyD: CGKeyCode = 2
    private let keySpace: CGKeyCode = 49
    private let keyQ: CGKeyCode = 12
    private let keyE: CGKeyCode = 14
    private let keyF: CGKeyCode = 3
    private let keyT: CGKeyCode = 17
    private let keyShift: CGKeyCode = 56
    private let keyCtrl: CGKeyCode = 59
    private let keyEsc: CGKeyCode = 53
    private let keyTab: CGKeyCode = 48
    private let keyF5: CGKeyCode = 96

    func startLoop() {
        timer = Timer.scheduledTimer(withTimeInterval: 1.0 / 60.0, repeats: true) { [weak self] _ in
            self?.tickMouse()
        }
    }

    func stopAll() {
        timer?.invalidate()
        timer = nil
        releaseAll()
        lastLoc = nil
        frozenCount = 0
        lockedMode = false
    }

    func releaseAll() {
        for key in prevKeys {
            postKey(key, down: false)
        }
        prevKeys.removeAll()
        if prevLeftDown {
            postMouseButton(.left, down: false)
            prevLeftDown = false
        }
        if prevRightDown {
            postMouseButton(.right, down: false)
            prevRightDown = false
        }
        prevBtnMask = 0
        currentRX = 0
        currentRY = 0
        remX = 0
        remY = 0
    }

    func applyTrackpad(_ tp: TrackpadPacket) {
        lastApplyTime = Date()
        packetWantsCursor = true
        packetWantsLock = false
        lockedMode = false

        let dragging = tp.drag > 0
        if dragging != prevLeftDown {
            postMouseButton(.left, down: dragging)
            prevLeftDown = dragging
        }

        if tp.tap > 0 {
            switch tp.tap {
            case 1:
                postMouseButton(.left, down: true)
                postMouseButton(.left, down: false)
            case 2:
                postMouseButton(.right, down: true)
                postMouseButton(.right, down: false)
            default:
                postMouseButton(.center, down: true)
                postMouseButton(.center, down: false)
            }
        }

        let safeDx = SecurityHelpers.clampFinite(tp.dx, min: -180, max: 180)
        let safeDy = SecurityHelpers.clampFinite(tp.dy, min: -180, max: 180)
        let safePinch = SecurityHelpers.clampFinite(tp.pinch, min: -180, max: 180)
        let safeFingers = max(0, min(5, tp.fingers))

        let scale = sensitivity / 18.0
        switch safeFingers {
        case 0:
            tpSwipeX = 0
            tpSwipeY = 0
            tpSwipeFired = false
            tpPinchAcc = 0
        case 1:
            if safeDx != 0 || safeDy != 0 {
                applyMouseDelta(rawDx: safeDx * scale * 1.4, rawDy: safeDy * scale * 1.4, allowLockDetection: false)
            }
        case 2:
            tpPinchAcc += safePinch
            if abs(tpPinchAcc) >= 22 {
                // Cmd + '=' (keyCode 24) to zoom in, Cmd + '-' (keyCode 27) to zoom out
                postModifiedKey(tpPinchAcc > 0 ? 24 : 27, flags: .maskCommand)
                tpPinchAcc = 0
            } else if safeDx != 0 || safeDy != 0 {
                let vy = Int32((safeDy * 2.5 * scale).rounded())
                let vx = Int32((safeDx * 2.5 * scale).rounded())
                if vy != 0 || vx != 0 {
                    postPixelScroll(dy: vy, dx: vx)
                }
            }
        default:
            // 3+ fingers: dynamic macOS Mission Control / App Expose / Spaces swipe (rate-limited)
            tpSwipeX += safeDx
            tpSwipeY += safeDy
            let now = Date()
            if !tpSwipeFired && now.timeIntervalSince(lastThreeFingerAction) > 0.8 && (abs(tpSwipeX) > 45 || abs(tpSwipeY) > 45) {
                tpSwipeFired = true
                lastThreeFingerAction = now
                if abs(tpSwipeX) > abs(tpSwipeY) {
                    // Ctrl + Left (123) / Right (124) -> Switch Space
                    postModifiedKey(tpSwipeX > 0 ? 123 : 124, flags: [.maskControl, .maskSecondaryFn, .maskNumericPad], modKey: keyCtrl)
                } else if tpSwipeY < 0 {
                    // Swipe Up -> Native Mission Control animation
                    NSWorkspace.shared.open(URL(fileURLWithPath: "/System/Applications/Mission Control.app"))
                } else {
                    // Swipe Down -> App Expose (Ctrl + Down)
                    postModifiedKey(125, flags: [.maskControl, .maskSecondaryFn, .maskNumericPad], modKey: keyCtrl)
                }
            }
        }
    }

    private func postPixelScroll(dy: Int32, dx: Int32) {
        let ev = CGEvent(scrollWheelEvent2Source: nil, units: .pixel, wheelCount: 2, wheel1: dy, wheel2: dx, wheel3: 0)
        ev?.post(tap: .cghidEventTap)
    }

    private func postModifiedKey(_ keyCode: CGKeyCode, flags: CGEventFlags, modKey: CGKeyCode? = nil) {
        if let mk = modKey {
            postKey(mk, down: true)
        }
        if let down = CGEvent(keyboardEventSource: nil, virtualKey: keyCode, keyDown: true) {
            down.flags = flags
            down.post(tap: .cghidEventTap)
        }
        if let up = CGEvent(keyboardEventSource: nil, virtualKey: keyCode, keyDown: false) {
            up.flags = flags
            up.post(tap: .cghidEventTap)
        }
        if let mk = modKey {
            postKey(mk, down: false)
        }
    }

    func apply(_ pkt: GamepadPacket) {
        lastApplyTime = Date()
        packetWantsCursor = (pkt.cur ?? 0) > 0
        packetWantsLock = (pkt.lock ?? 0) > 0
        if packetWantsCursor {
            lockedMode = false
            frozenCount = 0
        } else if packetWantsLock && lookMode == .auto {
            lockedMode = true
        }
        let safeLX = SecurityHelpers.clampFinite(pkt.lx, min: -1, max: 1)
        let safeLY = SecurityHelpers.clampFinite(pkt.ly, min: -1, max: 1)
        let safeRX = SecurityHelpers.clampFinite(pkt.rx, min: -1, max: 1)
        let safeRY = SecurityHelpers.clampFinite(pkt.ry, min: -1, max: 1)
        currentRX = abs(safeRX) > 0.08 ? safeRX : 0
        currentRY = abs(safeRY) > 0.08 ? safeRY : 0

        if let pdx = pkt.dx, let pdy = pkt.dy {
            let safePdx = SecurityHelpers.clampFinite(pdx, min: -180, max: 180)
            let safePdy = SecurityHelpers.clampFinite(pdy, min: -180, max: 180)
            if safePdx != 0 || safePdy != 0 {
                let scale = sensitivity / 18.0
                applyMouseDelta(rawDx: safePdx * scale * 1.5, rawDy: safePdy * scale * 1.5)
            }
        }

        var desiredKeys: Set<CGKeyCode> = []
        if safeLY < -0.25 { desiredKeys.insert(keyW) }
        if safeLY > 0.25  { desiredKeys.insert(keyS) }
        if safeLX < -0.25 { desiredKeys.insert(keyA) }
        if safeLX > 0.25  { desiredKeys.insert(keyD) }

        if safeLY < -0.85 { desiredKeys.insert(keyCtrl) }

        if (pkt.btn & (1 << 0)) != 0 { desiredKeys.insert(keySpace) } // A: Jump
        if (pkt.btn & (1 << 1)) != 0 { desiredKeys.insert(keyQ) }     // B: Drop
        if (pkt.btn & (1 << 2)) != 0 { desiredKeys.insert(keyE) }     // X: Inventory
        if (pkt.btn & (1 << 3)) != 0 { desiredKeys.insert(keyF) }     // Y: Swap Offhand
        if (pkt.btn & (1 << 6)) != 0 { desiredKeys.insert(keyCtrl) }  // LS: Sprint
        if (pkt.btn & (1 << 7)) != 0 { desiredKeys.insert(keyShift) } // RS: Sneak
        if (pkt.btn & (1 << 8)) != 0 { desiredKeys.insert(keyEsc) }   // Start: Pause
        if (pkt.btn & (1 << 9)) != 0 { desiredKeys.insert(keyF5) }    // Back: Perspective
        if (pkt.btn & (1 << 10)) != 0 { desiredKeys.insert(keyT) }    // Chat
        if (pkt.btn & (1 << 11)) != 0 { desiredKeys.insert(keyTab) }  // Tab

        for key in desiredKeys.subtracting(prevKeys) {
            postKey(key, down: true)
        }
        for key in prevKeys.subtracting(desiredKeys) {
            postKey(key, down: false)
        }
        prevKeys = desiredKeys

        let lbPressed = (pkt.btn & (1 << 4)) != 0
        let lbWasPressed = (prevBtnMask & (1 << 4)) != 0
        if lbPressed && !lbWasPressed {
            postScroll(delta: 1)
        }
        let rbPressed = (pkt.btn & (1 << 5)) != 0
        let rbWasPressed = (prevBtnMask & (1 << 5)) != 0
        if rbPressed && !rbWasPressed {
            postScroll(delta: -1)
        }
        prevBtnMask = pkt.btn

        let leftDown = pkt.rt > 0
        if leftDown != prevLeftDown {
            postMouseButton(.left, down: leftDown)
            prevLeftDown = leftDown
        }
        let rightDown = pkt.lt > 0
        if rightDown != prevRightDown {
            postMouseButton(.right, down: rightDown)
            prevRightDown = rightDown
        }
    }

    private func curved(_ v: Double) -> Double {
        let a = abs(v)
        if a < 0.08 { return 0 }
        let norm = (a - 0.08) / 0.92
        let s = pow(norm, 1.35)
        return v < 0 ? -s : s
    }

    private func tickMouse() {
        if Date().timeIntervalSince(lastApplyTime) > 0.5 {
            if !prevKeys.isEmpty || prevLeftDown || prevRightDown || currentRX != 0 || currentRY != 0 {
                releaseAll()
            }
            return
        }
        guard currentRX != 0 || currentRY != 0 else { return }
        remX += curved(currentRX) * sensitivity
        remY += curved(currentRY) * sensitivity
        applyMouseDelta(rawDx: 0, rawDy: 0)
    }

    private func applyMouseDelta(rawDx: Double, rawDy: Double, allowLockDetection: Bool = true) {
        let clampedDx = min(max(rawDx, -180), 180)
        let clampedDy = min(max(rawDy, -180), 180)
        remX += clampedDx
        remY += clampedDy
        let dx = Int64(remX.rounded(.towardZero))
        let dy = Int64(remY.rounded(.towardZero))
        remX -= Double(dx)
        remY -= Double(dy)
        guard dx != 0 || dy != 0 else { return }

        let loc = CGEvent(source: nil)?.location ?? CGPoint(x: 400, y: 400)
        let moveType: CGEventType = prevLeftDown ? .leftMouseDragged : (prevRightDown ? .rightMouseDragged : .mouseMoved)

        if !allowLockDetection || lookMode == .desktop || (lookMode == .auto && packetWantsCursor) {
            lockedMode = false
            frozenCount = 0
        } else if lookMode == .game3D || (lookMode == .auto && packetWantsLock) {
            lockedMode = true
        } else if !lockedMode {
            if let prev = lastLoc, hypot(loc.x - prev.x, loc.y - prev.y) < 0.5 {
                frozenCount += 1
                if frozenCount >= 2 {
                    lockedMode = true
                }
            } else {
                frozenCount = 0
            }
        }
        lastLoc = loc

        let useLocked = allowLockDetection && ((lookMode == .game3D) || (lockedMode && lookMode != .desktop && !(lookMode == .auto && packetWantsCursor)))
        if useLocked {
            if let ev = CGEvent(mouseEventSource: nil, mouseType: moveType, mouseCursorPosition: loc, mouseButton: .left) {
                ev.setIntegerValueField(.mouseEventDeltaX, value: dx)
                ev.setIntegerValueField(.mouseEventDeltaY, value: dy)
                ev.post(tap: .cgSessionEventTap)
            }
        } else {
            let newLoc = CGPoint(x: loc.x + CGFloat(dx), y: loc.y + CGFloat(dy))
            if let ev = CGEvent(mouseEventSource: nil, mouseType: moveType, mouseCursorPosition: newLoc, mouseButton: .left) {
                ev.setIntegerValueField(.mouseEventDeltaX, value: dx)
                ev.setIntegerValueField(.mouseEventDeltaY, value: dy)
                ev.post(tap: .cghidEventTap)
            }
        }
    }

    private func postKey(_ keyCode: CGKeyCode, down: Bool) {
        let ev = CGEvent(keyboardEventSource: nil, virtualKey: keyCode, keyDown: down)
        ev?.post(tap: .cghidEventTap)
    }

    private func postMouseButton(_ button: CGMouseButton, down: Bool) {
        let loc = CGEvent(source: nil)?.location ?? CGPoint(x: 400, y: 400)
        let type: CGEventType
        switch (button, down) {
        case (.left, true): type = .leftMouseDown
        case (.left, false): type = .leftMouseUp
        case (.right, true): type = .rightMouseDown
        case (.right, false): type = .rightMouseUp
        case (.center, true): type = .otherMouseDown
        case (.center, false): type = .otherMouseUp
        default: return
        }
        let useLockedTap = !packetWantsCursor && ((lookMode == .game3D) || (lockedMode && lookMode != .desktop))
        let ev = CGEvent(mouseEventSource: nil, mouseType: type, mouseCursorPosition: loc, mouseButton: button)
        ev?.post(tap: useLockedTap ? .cgSessionEventTap : .cghidEventTap)
    }

    private func postScroll(delta: Int32) {
        let ev = CGEvent(scrollWheelEvent2Source: nil, units: .line, wheelCount: 1, wheel1: delta, wheel2: 0, wheel3: 0)
        ev?.post(tap: .cghidEventTap)
    }
}

final class PocketPadViewModel: ObservableObject {
    @Published var isConnected = false
    @Published var connectedEndpoint = ""
    @Published var localIP = "127.0.0.1"
    @Published var pairingPIN = "000000"
    @Published var rejectedPackets = 0
    @Published var liveInput = "Idle"
    @Published var isTrackpadActive = false
    @Published var accessibilityGranted = false
    @Published var sensitivity: Double = 18.0
    @Published var lookMode: LookMode = .auto
    @Published var copiedIP = false

    var onSensitivityChange: ((Double) -> Void)?
    var onLookModeChange: ((LookMode) -> Void)?
    var onRequestAccessibility: (() -> Void)?
    var onRegeneratePIN: (() -> Void)?

    func copyIP() {
        let firstIP = localIP.split(separator: ",").first.map { $0.trimmingCharacters(in: .whitespaces) } ?? localIP
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(firstIP, forType: .string)
        copiedIP = true
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) { [weak self] in
            self?.copiedIP = false
        }
    }
}

struct PocketPadContentView: View {
    @ObservedObject var model: PocketPadViewModel

    private var modeDescription: String {
        switch model.lookMode {
        case .auto:
            return "Switches automatically between cursor mode and 3D game look."
        case .game3D:
            return "Zero-snap locked delta look for Minecraft & 3D FPS games."
        case .desktop:
            return "Always moves the desktop cursor smoothly."
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            // Header
            HStack(spacing: 12) {
                if let icon = NSApp.applicationIconImage {
                    Image(nsImage: icon)
                        .resizable()
                        .frame(width: 44, height: 44)
                        .cornerRadius(10)
                } else {
                    ZStack {
                        RoundedRectangle(cornerRadius: 11, style: .continuous)
                            .fill(Color.accentColor.opacity(0.18))
                            .frame(width: 44, height: 44)
                        Image(systemName: "gamecontroller.fill")
                            .font(.system(size: 20, weight: .semibold))
                            .foregroundStyle(Color.accentColor)
                    }
                }

                VStack(alignment: .leading, spacing: 2) {
                    Text("PocketPad")
                        .font(.system(size: 20, weight: .bold, design: .rounded))
                    Text("Local Wi-Fi Gamepad & Trackpad Receiver")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }

                Spacer()

                // Live status badge
                HStack(spacing: 6) {
                    Circle()
                        .fill(model.isConnected ? Color.green : Color.orange)
                        .frame(width: 8, height: 8)
                    Text(model.isConnected ? "Connected" : "Waiting")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(model.isConnected ? Color.green : Color.orange)
                }
                .padding(.horizontal, 10)
                .padding(.vertical, 5)
                .background(
                    Capsule()
                        .fill((model.isConnected ? Color.green : Color.orange).opacity(0.14))
                )
            }

            // Connection Card
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    Label("Connection", systemImage: "wifi")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.secondary)
                    Spacer()
                    Text("UDP :55888")
                        .font(.system(size: 11, weight: .semibold, design: .monospaced))
                        .foregroundStyle(.secondary)
                        .padding(.horizontal, 7)
                        .padding(.vertical, 2)
                        .background(Capsule().fill(Color.secondary.opacity(0.14)))
                }

                HStack(alignment: .center, spacing: 10) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Wi-Fi IP Address")
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                        Text(model.localIP)
                            .font(.system(size: 18, weight: .semibold, design: .monospaced))
                            .textSelection(.enabled)
                    }

                    Spacer()

                    Button {
                        model.copyIP()
                    } label: {
                        Label(model.copiedIP ? "Copied" : "Copy IP", systemImage: model.copiedIP ? "checkmark" : "doc.on.doc")
                            .font(.caption.weight(.semibold))
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)
                }

                Divider()

                HStack(alignment: .center, spacing: 10) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Pairing PIN (enter once on phone)")
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                        Text(model.pairingPIN)
                            .font(.system(size: 18, weight: .bold, design: .monospaced))
                            .foregroundStyle(Color.green)
                            .textSelection(.enabled)
                    }

                    Spacer()

                    Button("New PIN") {
                        model.onRegeneratePIN?()
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)
                }

                Divider()

                HStack(spacing: 8) {
                    Image(systemName: "lock.shield.fill")
                        .font(.caption)
                        .foregroundStyle(Color.green)
                    Text(model.rejectedPackets > 0
                         ? "PIN & LAN protected · \(model.rejectedPackets) blocked"
                         : "PIN & LAN protected · Zero cloud")
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                    Spacer()
                }

                HStack(spacing: 8) {
                    Image(systemName: model.isConnected ? (model.isTrackpadActive ? "hand.draw.fill" : "gamecontroller.fill") : "waveform.path.ecg")
                        .font(.caption)
                        .foregroundStyle(model.isConnected ? Color.green : Color.secondary)
                    Text(model.isConnected ? model.connectedEndpoint : "Open PocketPad on your phone and tap Auto-Find Desktop")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                    Spacer()
                }

                Text(model.liveInput)
                    .font(.system(size: 11, design: .monospaced))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 5)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(
                        RoundedRectangle(cornerRadius: 7, style: .continuous)
                            .fill(Color.primary.opacity(0.05))
                    )
            }
            .padding(14)
            .background(cardBackground)

            // Controls Card
            VStack(alignment: .leading, spacing: 12) {
                Label("Controls", systemImage: "slider.horizontal.3")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.secondary)

                VStack(alignment: .leading, spacing: 5) {
                    HStack {
                        Text("Look Sensitivity")
                            .font(.callout.weight(.medium))
                        Spacer()
                        Text("\(Int(model.sensitivity.rounded()))")
                            .font(.system(size: 12, weight: .semibold, design: .monospaced))
                            .foregroundStyle(.secondary)
                    }
                    Slider(
                        value: Binding(
                            get: { model.sensitivity },
                            set: { value in
                                model.sensitivity = value
                                model.onSensitivityChange?(value)
                            }
                        ),
                        in: 5...45
                    )
                }

                VStack(alignment: .leading, spacing: 6) {
                    Text("Look Mode")
                        .font(.callout.weight(.medium))
                    Picker("Look Mode", selection: Binding(
                        get: { model.lookMode },
                        set: { mode in
                            model.lookMode = mode
                            model.onLookModeChange?(mode)
                        }
                    )) {
                        Text("Auto").tag(LookMode.auto)
                        Text("3D Game").tag(LookMode.game3D)
                        Text("Desktop").tag(LookMode.desktop)
                    }
                    .pickerStyle(.segmented)
                    .labelsHidden()

                    Text(modeDescription)
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                }
            }
            .padding(14)
            .background(cardBackground)

            // Accessibility Permission Card
            HStack(spacing: 12) {
                Image(systemName: model.accessibilityGranted ? "checkmark.shield.fill" : "exclamationmark.triangle.fill")
                    .font(.title3)
                    .foregroundStyle(model.accessibilityGranted ? Color.green : Color.orange)

                VStack(alignment: .leading, spacing: 2) {
                    Text(model.accessibilityGranted ? "Accessibility Granted" : "Accessibility Permission Required")
                        .font(.callout.weight(.semibold))
                    Text(model.accessibilityGranted
                         ? "Ready to inject keyboard, mouse & trackpad events."
                         : "Needed so PocketPad can control cursor, keys & games.")
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                }

                Spacer()

                if !model.accessibilityGranted {
                    Button("Grant Access") {
                        model.onRequestAccessibility?()
                    }
                    .buttonStyle(.borderedProminent)
                    .controlSize(.small)
                }
            }
            .padding(12)
            .background(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill((model.accessibilityGranted ? Color.green : Color.orange).opacity(0.08))
                    .overlay(
                        RoundedRectangle(cornerRadius: 12, style: .continuous)
                            .strokeBorder((model.accessibilityGranted ? Color.green : Color.orange).opacity(0.26), lineWidth: 1)
                    )
            )
        }
        .padding(20)
        .frame(width: 480)
    }

    private var cardBackground: some View {
        RoundedRectangle(cornerRadius: 12, style: .continuous)
            .fill(Color.primary.opacity(0.045))
            .overlay(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .strokeBorder(Color.primary.opacity(0.09), lineWidth: 1)
            )
    }
}

final class AppDelegate: NSObject, NSApplicationDelegate {
    private var window: NSWindow!
    private let viewModel = PocketPadViewModel()

    private var listener: NWListener?
    private weak var activeConn: NWConnection?
    private let injector = InputInjector()
    private var pairingPIN: String = "000000"
    private var lastPacketTime = Date.distantPast
    private var lastUIUpdate = Date.distantPast
    private var lastModeSync = Date.distantPast
    private var permTimer: Timer?

    func applicationDidFinishLaunching(_ notification: Notification) {
        if let savedPIN = UserDefaults.standard.string(forKey: "pairing_pin"), savedPIN.count == 6 {
            pairingPIN = savedPIN
        } else {
            pairingPIN = SecurityHelpers.generatePairingPIN()
            UserDefaults.standard.set(pairingPIN, forKey: "pairing_pin")
        }
        viewModel.pairingPIN = pairingPIN

        let savedLook = UserDefaults.standard.integer(forKey: "look_mode")
        if let mode = LookMode(rawValue: savedLook) {
            injector.lookMode = mode
            viewModel.lookMode = mode
        }
        let savedSens = UserDefaults.standard.double(forKey: "look_sensitivity")
        if savedSens >= 5 && savedSens <= 45 {
            injector.sensitivity = savedSens
            viewModel.sensitivity = savedSens
        }

        viewModel.onSensitivityChange = { [weak self] value in
            self?.injector.sensitivity = value
            UserDefaults.standard.set(value, forKey: "look_sensitivity")
        }
        viewModel.onLookModeChange = { [weak self] mode in
            guard let self = self else { return }
            self.injector.lookMode = mode
            UserDefaults.standard.set(mode.rawValue, forKey: "look_mode")
            if let conn = self.activeConn {
                self.sendModeStatus(on: conn)
            }
        }
        viewModel.onRequestAccessibility = { [weak self] in
            self?.requestAccessibility()
        }
        viewModel.onRegeneratePIN = { [weak self] in
            guard let self = self else { return }
            self.pairingPIN = SecurityHelpers.generatePairingPIN()
            UserDefaults.standard.set(self.pairingPIN, forKey: "pairing_pin")
            self.viewModel.pairingPIN = self.pairingPIN
            self.viewModel.isConnected = false
            self.viewModel.connectedEndpoint = ""
            self.injector.releaseAll()
        }

        buildUI()
        injector.startLoop()
        startUDPListener()
        permTimer = Timer.scheduledTimer(withTimeInterval: 1.0, repeats: true) { [weak self] _ in
            self?.refreshStatus()
        }
    }

    func applicationWillTerminate(_ notification: Notification) {
        injector.stopAll()
        listener?.cancel()
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool {
        true
    }

    private func buildUI() {
        let contentView = PocketPadContentView(model: viewModel)
        let hostingView = NSHostingView(rootView: contentView)
        let fitting = hostingView.fittingSize

        window = NSWindow(
            contentRect: NSRect(x: 0, y: 0, width: max(480, fitting.width), height: fitting.height),
            styleMask: [.titled, .closable, .miniaturizable],
            backing: .buffered,
            defer: false
        )
        window.center()
        window.title = "PocketPad"
        window.contentView = hostingView
        window.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
        refreshStatus()
    }

    private func sendModeStatus(on conn: NWConnection) {
        let msg = "POCKETPAD_MODE:\(injector.lookMode.rawValue)".data(using: .utf8)
        conn.send(content: msg, completion: .contentProcessed({ _ in }))
    }

    private func requestAccessibility() {
        let opts = [kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String: true] as CFDictionary
        _ = AXIsProcessTrustedWithOptions(opts)
        if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility") {
            NSWorkspace.shared.open(url)
        }
        refreshStatus()
    }

    private func refreshStatus() {
        viewModel.accessibilityGranted = AXIsProcessTrusted()
        viewModel.localIP = localIPAddresses()

        if Date().timeIntervalSince(lastPacketTime) > 2.5 {
            viewModel.isConnected = false
            viewModel.connectedEndpoint = ""
            viewModel.liveInput = "Idle"
        }
    }

    private func startUDPListener() {
        do {
            let params = NWParameters.udp
            params.allowLocalEndpointReuse = true
            let listener = try NWListener(using: params, on: 55888)
            listener.newConnectionHandler = { [weak self] conn in
                conn.start(queue: .global(qos: .userInteractive))
                self?.receiveLoop(on: conn)
            }
            listener.start(queue: .global(qos: .userInteractive))
            self.listener = listener
        } catch {
            viewModel.liveInput = "UDP Error: \(error.localizedDescription)"
        }
    }

    private func receiveLoop(on conn: NWConnection) {
        conn.receiveMessage { [weak self] data, _, _, error in
            guard let self = self else { return }
            // Restrict to local Wi-Fi / LAN / loopback and cap packet size
            guard SecurityHelpers.isLocalNetworkEndpoint(conn.endpoint) else {
                conn.cancel()
                return
            }

            if let data = data, !data.isEmpty, data.count <= SecurityHelpers.maxPacketBytes {
                if let str = String(data: data, encoding: .utf8), str == "DISCOVER_POCKETPAD" {
                    let reply = "POCKETPAD_OK:Mac".data(using: .utf8)
                    conn.send(content: reply, completion: .contentProcessed({ _ in }))
                } else if let tp = try? JSONDecoder().decode(TrackpadPacket.self, from: data) {
                    guard let providedPin = tp.pin,
                          SecurityHelpers.constantTimeEquals(providedPin, self.pairingPIN) else {
                        DispatchQueue.main.async {
                            self.viewModel.rejectedPackets += 1
                        }
                        if error == nil { self.receiveLoop(on: conn) }
                        return
                    }
                    DispatchQueue.main.async {
                        let now = Date()
                        self.activeConn = conn
                        self.lastPacketTime = now
                        self.injector.applyTrackpad(tp)
                        if now.timeIntervalSince(self.lastModeSync) > 0.4 {
                            self.lastModeSync = now
                            self.sendModeStatus(on: conn)
                        }
                        if now.timeIntervalSince(self.lastUIUpdate) > 0.065 {
                            self.lastUIUpdate = now
                            self.viewModel.isConnected = true
                            self.viewModel.isTrackpadActive = true
                            self.viewModel.connectedEndpoint = "Trackpad · \(conn.endpoint)"
                            self.viewModel.liveInput = String(format: "F:%d  Δ(%.1f, %.1f)  Pinch:%.1f  Tap:%d  Drag:%d", tp.fingers, tp.dx, tp.dy, tp.pinch, tp.tap, tp.drag)
                        }
                    }
                } else if let pkt = try? JSONDecoder().decode(GamepadPacket.self, from: data) {
                    guard let providedPin = pkt.pin,
                          SecurityHelpers.constantTimeEquals(providedPin, self.pairingPIN) else {
                        DispatchQueue.main.async {
                            self.viewModel.rejectedPackets += 1
                        }
                        if error == nil { self.receiveLoop(on: conn) }
                        return
                    }
                    DispatchQueue.main.async {
                        let now = Date()
                        self.activeConn = conn
                        self.lastPacketTime = now
                        self.injector.apply(pkt)
                        if now.timeIntervalSince(self.lastModeSync) > 0.4 {
                            self.lastModeSync = now
                            self.sendModeStatus(on: conn)
                        }
                        if now.timeIntervalSince(self.lastUIUpdate) > 0.065 {
                            self.lastUIUpdate = now
                            self.viewModel.isConnected = true
                            self.viewModel.isTrackpadActive = false
                            self.viewModel.connectedEndpoint = "Gamepad · \(conn.endpoint)"
                            self.viewModel.liveInput = String(format: "L(%.2f,%.2f)  R(%.2f,%.2f)  LT:%d RT:%d  BTN:0x%X", pkt.lx, pkt.ly, pkt.rx, pkt.ry, pkt.lt, pkt.rt, pkt.btn)
                        }
                    }
                }
            }
            if error == nil {
                self.receiveLoop(on: conn)
            }
        }
    }

    private func localIPAddresses() -> String {
        var addrs: [String] = []
        var ifaddr: UnsafeMutablePointer<ifaddrs>?
        if getifaddrs(&ifaddr) == 0 {
            var ptr = ifaddr
            while ptr != nil {
                defer { ptr = ptr?.pointee.ifa_next }
                guard let iface = ptr?.pointee,
                      let addr = iface.ifa_addr,
                      addr.pointee.sa_family == UInt8(AF_INET) else { continue }
                let name = String(cString: iface.ifa_name)
                if name.hasPrefix("en") {
                    var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                    getnameinfo(addr, socklen_t(addr.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST)
                    let ip = String(cString: host)
                    if ip != "127.0.0.1" { addrs.append(ip) }
                }
            }
            freeifaddrs(ifaddr)
        }
        return addrs.isEmpty ? "127.0.0.1" : addrs.joined(separator: ", ")
    }
}

let app = NSApplication.shared
let delegate = AppDelegate()
app.delegate = delegate
app.setActivationPolicy(.regular)
app.run()
