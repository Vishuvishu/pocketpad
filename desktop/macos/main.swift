import Cocoa
import Network
import ApplicationServices

struct GamepadPacket: Decodable {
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
    let tp: Int
    let fingers: Int
    let dx: Double
    let dy: Double
    let pinch: Double
    let tap: Int
    let drag: Int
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

        let scale = sensitivity / 18.0
        switch tp.fingers {
        case 0:
            tpSwipeX = 0
            tpSwipeY = 0
            tpSwipeFired = false
            tpPinchAcc = 0
        case 1:
            if tp.dx != 0 || tp.dy != 0 {
                applyMouseDelta(rawDx: tp.dx * scale * 1.4, rawDy: tp.dy * scale * 1.4, allowLockDetection: false)
            }
        case 2:
            tpPinchAcc += tp.pinch
            if abs(tpPinchAcc) >= 22 {
                // Cmd + '=' (keyCode 24) to zoom in, Cmd + '-' (keyCode 27) to zoom out
                postModifiedKey(tpPinchAcc > 0 ? 24 : 27, flags: .maskCommand)
                tpPinchAcc = 0
            } else if tp.dx != 0 || tp.dy != 0 {
                let vy = Int32((tp.dy * 2.5 * scale).rounded())
                let vx = Int32((tp.dx * 2.5 * scale).rounded())
                if vy != 0 || vx != 0 {
                    postPixelScroll(dy: vy, dx: vx)
                }
            }
        default:
            // 3+ fingers: dynamic macOS Mission Control / App Expose / Spaces swipe
            tpSwipeX += tp.dx
            tpSwipeY += tp.dy
            if !tpSwipeFired && (abs(tpSwipeX) > 45 || abs(tpSwipeY) > 45) {
                tpSwipeFired = true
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
        currentRX = abs(pkt.rx) > 0.08 ? pkt.rx : 0
        currentRY = abs(pkt.ry) > 0.08 ? pkt.ry : 0

        if let pdx = pkt.dx, let pdy = pkt.dy, (pdx != 0 || pdy != 0) {
            let scale = sensitivity / 18.0
            applyMouseDelta(rawDx: pdx * scale * 1.5, rawDy: pdy * scale * 1.5)
        }

        var desiredKeys: Set<CGKeyCode> = []
        if pkt.ly < -0.25 { desiredKeys.insert(keyW) }
        if pkt.ly > 0.25  { desiredKeys.insert(keyS) }
        if pkt.lx < -0.25 { desiredKeys.insert(keyA) }
        if pkt.lx > 0.25  { desiredKeys.insert(keyD) }

        if pkt.ly < -0.85 { desiredKeys.insert(keyCtrl) }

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

final class AppDelegate: NSObject, NSApplicationDelegate {
    private var window: NSWindow!
    private var statusLabel: NSTextField!
    private var ipLabel: NSTextField!
    private var permLabel: NSTextField!
    private var liveLabel: NSTextField!
    private var permButton: NSButton!

    private var listener: NWListener?
    private weak var activeConn: NWConnection?
    private let injector = InputInjector()
    private var lastPacketTime = Date.distantPast
    private var lastUIUpdate = Date.distantPast
    private var lastModeSync = Date.distantPast
    private var permTimer: Timer?

    func applicationDidFinishLaunching(_ notification: Notification) {
        let savedLook = UserDefaults.standard.integer(forKey: "look_mode")
        if let mode = LookMode(rawValue: savedLook) {
            injector.lookMode = mode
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
        window = NSWindow(
            contentRect: NSRect(x: 0, y: 0, width: 460, height: 345),
            styleMask: [.titled, .closable, .miniaturizable],
            backing: .buffered,
            defer: false
        )
        window.center()
        window.title = "PocketPad"

        let root = NSView(frame: window.contentView!.bounds)
        root.autoresizingMask = [.width, .height]

        let title = NSTextField(labelWithString: "PocketPad — Desktop Receiver")
        title.font = .boldSystemFont(ofSize: 16)
        title.frame = NSRect(x: 20, y: 301, width: 420, height: 24)
        root.addSubview(title)

        ipLabel = NSTextField(labelWithString: "Wi-Fi IP: \(localIPAddresses())  |  UDP Port: 55888")
        ipLabel.isSelectable = true
        ipLabel.font = .monospacedSystemFont(ofSize: 12, weight: .medium)
        ipLabel.frame = NSRect(x: 20, y: 270, width: 420, height: 22)
        root.addSubview(ipLabel)

        statusLabel = NSTextField(labelWithString: "Status: Waiting for PocketPad mobile app on port 55888...")
        statusLabel.frame = NSRect(x: 20, y: 242, width: 420, height: 20)
        root.addSubview(statusLabel)

        liveLabel = NSTextField(labelWithString: "Input: Idle")
        liveLabel.font = .monospacedSystemFont(ofSize: 11, weight: .regular)
        liveLabel.textColor = .secondaryLabelColor
        liveLabel.frame = NSRect(x: 20, y: 216, width: 420, height: 20)
        root.addSubview(liveLabel)

        let sensTitle = NSTextField(labelWithString: "Look Sensitivity:")
        sensTitle.frame = NSRect(x: 20, y: 176, width: 120, height: 20)
        root.addSubview(sensTitle)

        let slider = NSSlider(value: 18, minValue: 5, maxValue: 45, target: self, action: #selector(sensitivityChanged(_:)))
        slider.frame = NSRect(x: 145, y: 174, width: 295, height: 22)
        root.addSubview(slider)

        let modeTitle = NSTextField(labelWithString: "Look Mode:")
        modeTitle.frame = NSRect(x: 20, y: 136, width: 120, height: 20)
        root.addSubview(modeTitle)

        let modeSeg = NSSegmentedControl(labels: ["Auto", "3D Game", "Desktop"], trackingMode: .selectOne, target: self, action: #selector(lookModeChanged(_:)))
        modeSeg.selectedSegment = injector.lookMode.rawValue
        modeSeg.frame = NSRect(x: 145, y: 132, width: 295, height: 26)
        root.addSubview(modeSeg)

        permLabel = NSTextField(labelWithString: "Accessibility Permission: Checking...")
        permLabel.frame = NSRect(x: 20, y: 88, width: 280, height: 22)
        root.addSubview(permLabel)

        permButton = NSButton(title: "Grant Permission", target: self, action: #selector(requestAccessibility))
        permButton.bezelStyle = .rounded
        permButton.frame = NSRect(x: 305, y: 83, width: 135, height: 30)
        root.addSubview(permButton)

        let hint = NSTextField(wrappingLabelWithString: "Tip: Use '3D Game' for zero-snap Minecraft camera look; 'Auto' switches automatically; 'Desktop' always moves cursor.")
        hint.font = .systemFont(ofSize: 11)
        hint.textColor = .secondaryLabelColor
        hint.frame = NSRect(x: 20, y: 16, width: 420, height: 52)
        root.addSubview(hint)

        window.contentView = root
        window.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
        refreshStatus()
    }

    @objc private func sensitivityChanged(_ sender: NSSlider) {
        injector.sensitivity = sender.doubleValue
    }

    @objc private func lookModeChanged(_ sender: NSSegmentedControl) {
        if let mode = LookMode(rawValue: sender.selectedSegment) {
            injector.lookMode = mode
            UserDefaults.standard.set(mode.rawValue, forKey: "look_mode")
            if let conn = activeConn {
                sendModeStatus(on: conn)
            }
        }
    }

    private func sendModeStatus(on conn: NWConnection) {
        let msg = "POCKETPAD_MODE:\(injector.lookMode.rawValue)".data(using: .utf8)
        conn.send(content: msg, completion: .contentProcessed({ _ in }))
    }

    @objc private func requestAccessibility() {
        let opts = [kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String: true] as CFDictionary
        _ = AXIsProcessTrustedWithOptions(opts)
        if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility") {
            NSWorkspace.shared.open(url)
        }
        refreshStatus()
    }

    private func refreshStatus() {
        let trusted = AXIsProcessTrusted()
        permLabel.stringValue = trusted ? "Accessibility Permission: Granted ✓" : "Accessibility Permission: Required!"
        permLabel.textColor = trusted ? .systemGreen : .systemRed
        permButton.isHidden = trusted
        ipLabel.stringValue = "Wi-Fi IP: \(localIPAddresses())  |  UDP Port: 55888"

        if Date().timeIntervalSince(lastPacketTime) > 2.5 {
            statusLabel.stringValue = "Status: Waiting for PocketPad mobile app on port 55888..."
            statusLabel.textColor = .labelColor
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
            statusLabel.stringValue = "UDP Error: \(error.localizedDescription)"
        }
    }

    private func receiveLoop(on conn: NWConnection) {
        conn.receiveMessage { [weak self] data, _, _, error in
            guard let self = self else { return }
            if let data = data, !data.isEmpty {
                if let str = String(data: data, encoding: .utf8), str == "DISCOVER_POCKETPAD" {
                    let reply = "POCKETPAD_OK:\(Host.current().localizedName ?? "Mac")".data(using: .utf8)
                    conn.send(content: reply, completion: .contentProcessed({ _ in }))
                } else if let tp = try? JSONDecoder().decode(TrackpadPacket.self, from: data) {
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
                            self.statusLabel.stringValue = "Status: Connected (\(conn.endpoint))"
                            self.statusLabel.textColor = .systemGreen
                            self.liveLabel.stringValue = String(format: "Trackpad F:%d D:(%.1f, %.1f) P:%.1f Tap:%d Drag:%d", tp.fingers, tp.dx, tp.dy, tp.pinch, tp.tap, tp.drag)
                        }
                    }
                } else if let pkt = try? JSONDecoder().decode(GamepadPacket.self, from: data) {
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
                            self.statusLabel.stringValue = "Status: Connected (\(conn.endpoint))"
                            self.statusLabel.textColor = .systemGreen
                            self.liveLabel.stringValue = String(format: "L:(%.2f, %.2f) R:(%.2f, %.2f) D:(%.1f, %.1f) LT:%d RT:%d BTN:0x%X", pkt.lx, pkt.ly, pkt.rx, pkt.ry, pkt.dx ?? 0, pkt.dy ?? 0, pkt.lt, pkt.rt, pkt.btn)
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
