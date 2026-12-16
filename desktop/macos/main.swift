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
    let lt: Int
    let rt: Int
    let btn: Int
}

final class InputInjector {
    var sensitivity: Double = 18.0
    private var prevKeys: Set<CGKeyCode> = []
    private var prevLeftDown = false
    private var prevRightDown = false
    private var prevBtnMask = 0
    private var timer: Timer?

    private var currentRX: Double = 0
    private var currentRY: Double = 0
    private var remX: Double = 0
    private var remY: Double = 0
    private var lastExpectedLoc: CGPoint?
    private var lockedMode = false
    private var usingJoystickLook = false
    private var lastApplyTime = Date.distantPast
    private let eventSource = CGEventSource(stateID: .hidSystemState)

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
        lastExpectedLoc = nil
        lockedMode = false
        usingJoystickLook = false
    }

    func apply(_ pkt: GamepadPacket) {
        lastApplyTime = Date()
        currentRX = abs(pkt.rx) > 0.08 ? pkt.rx : 0
        currentRY = abs(pkt.ry) > 0.08 ? pkt.ry : 0

        if let pdx = pkt.dx, let pdy = pkt.dy, (pdx != 0 || pdy != 0) {
            usingJoystickLook = false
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
        guard currentRX != 0 || currentRY != 0 else {
            if usingJoystickLook {
                usingJoystickLook = false
                remX = 0
                remY = 0
                lastExpectedLoc = nil
                lockedMode = false
            }
            return
        }
        usingJoystickLook = true
        remX += curved(currentRX) * sensitivity
        remY += curved(currentRY) * sensitivity
        applyMouseDelta(rawDx: 0, rawDy: 0)
    }

    private func applyMouseDelta(rawDx: Double, rawDy: Double) {
        remX += rawDx
        remY += rawDy
        let dx = Int64(remX.rounded(.towardZero))
        let dy = Int64(remY.rounded(.towardZero))
        remX -= Double(dx)
        remY -= Double(dy)
        guard dx != 0 || dy != 0 else { return }

        let loc = CGEvent(source: eventSource)?.location ?? CGPoint(x: 400, y: 400)
        let moveType: CGEventType = prevLeftDown ? .leftMouseDragged : (prevRightDown ? .rightMouseDragged : .mouseMoved)

        // If we previously moved the cursor to lastExpectedLoc and the OS cursor stayed
        // frozen or snapped back (e.g. Minecraft cursor capture), stay in lockedMode
        // for the rest of this stick gesture so deltas never oscillate frame-by-frame.
        if !lockedMode, let expected = lastExpectedLoc {
            if hypot(loc.x - expected.x, loc.y - expected.y) > 2.0 {
                lockedMode = true
            }
        }

        if lockedMode {
            if let ev = CGEvent(mouseEventSource: eventSource, mouseType: moveType, mouseCursorPosition: loc, mouseButton: .left) {
                ev.setIntegerValueField(.mouseEventDeltaX, value: dx)
                ev.setIntegerValueField(.mouseEventDeltaY, value: dy)
                ev.post(tap: .cgSessionEventTap)
            }
        } else {
            let newLoc = CGPoint(x: loc.x + CGFloat(dx), y: loc.y + CGFloat(dy))
            lastExpectedLoc = newLoc
            if let ev = CGEvent(mouseEventSource: eventSource, mouseType: moveType, mouseCursorPosition: newLoc, mouseButton: .left) {
                ev.setIntegerValueField(.mouseEventDeltaX, value: dx)
                ev.setIntegerValueField(.mouseEventDeltaY, value: dy)
                ev.post(tap: .cghidEventTap)
            }
        }
    }

    private func postKey(_ keyCode: CGKeyCode, down: Bool) {
        let ev = CGEvent(keyboardEventSource: eventSource, virtualKey: keyCode, keyDown: down)
        ev?.post(tap: .cghidEventTap)
    }

    private func postMouseButton(_ button: CGMouseButton, down: Bool) {
        let loc = CGEvent(source: eventSource)?.location ?? CGPoint(x: 400, y: 400)
        let type: CGEventType
        switch (button, down) {
        case (.left, true): type = .leftMouseDown
        case (.left, false): type = .leftMouseUp
        case (.right, true): type = .rightMouseDown
        case (.right, false): type = .rightMouseUp
        default: return
        }
        let ev = CGEvent(mouseEventSource: eventSource, mouseType: type, mouseCursorPosition: loc, mouseButton: button)
        ev?.post(tap: .cghidEventTap)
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
    private let injector = InputInjector()
    private var lastPacketTime = Date.distantPast
    private var permTimer: Timer?

    func applicationDidFinishLaunching(_ notification: Notification) {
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
            contentRect: NSRect(x: 0, y: 0, width: 440, height: 310),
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
        title.frame = NSRect(x: 20, y: 266, width: 400, height: 24)
        root.addSubview(title)

        ipLabel = NSTextField(labelWithString: "Wi-Fi IP: \(localIPAddresses())  |  UDP Port: 55888")
        ipLabel.isSelectable = true
        ipLabel.font = .monospacedSystemFont(ofSize: 12, weight: .medium)
        ipLabel.frame = NSRect(x: 20, y: 234, width: 400, height: 22)
        root.addSubview(ipLabel)

        statusLabel = NSTextField(labelWithString: "Status: Waiting for PocketPad mobile app on port 55888...")
        statusLabel.frame = NSRect(x: 20, y: 204, width: 400, height: 20)
        root.addSubview(statusLabel)

        liveLabel = NSTextField(labelWithString: "Input: Idle")
        liveLabel.font = .monospacedSystemFont(ofSize: 11, weight: .regular)
        liveLabel.textColor = .secondaryLabelColor
        liveLabel.frame = NSRect(x: 20, y: 178, width: 400, height: 20)
        root.addSubview(liveLabel)

        let sensTitle = NSTextField(labelWithString: "Look Sensitivity:")
        sensTitle.frame = NSRect(x: 20, y: 138, width: 120, height: 20)
        root.addSubview(sensTitle)

        let slider = NSSlider(value: 18, minValue: 5, maxValue: 45, target: self, action: #selector(sensitivityChanged(_:)))
        slider.frame = NSRect(x: 145, y: 136, width: 270, height: 22)
        root.addSubview(slider)

        permLabel = NSTextField(labelWithString: "Accessibility Permission: Checking...")
        permLabel.frame = NSRect(x: 20, y: 90, width: 260, height: 22)
        root.addSubview(permLabel)

        permButton = NSButton(title: "Grant Permission", target: self, action: #selector(requestAccessibility))
        permButton.bezelStyle = .rounded
        permButton.frame = NSRect(x: 285, y: 85, width: 135, height: 30)
        root.addSubview(permButton)

        let hint = NSTextField(wrappingLabelWithString: "Controls: Left Stick=WASD | Right Stick=Look | A=Jump | B=Drop | X=Inventory | Y=Offhand | RT=Mine | LT=Use | LB/RB=Hotbar | Esc=Pause")
        hint.font = .systemFont(ofSize: 11)
        hint.textColor = .secondaryLabelColor
        hint.frame = NSRect(x: 20, y: 18, width: 400, height: 50)
        root.addSubview(hint)

        window.contentView = root
        window.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
        refreshStatus()
    }

    @objc private func sensitivityChanged(_ sender: NSSlider) {
        injector.sensitivity = sender.doubleValue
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
                } else if let pkt = try? JSONDecoder().decode(GamepadPacket.self, from: data) {
                    DispatchQueue.main.async {
                        self.lastPacketTime = Date()
                        self.statusLabel.stringValue = "Status: Connected (\(conn.endpoint))"
                        self.statusLabel.textColor = .systemGreen
                        self.liveLabel.stringValue = String(format: "L:(%.2f, %.2f) R:(%.2f, %.2f) D:(%.1f, %.1f) LT:%d RT:%d BTN:0x%X", pkt.lx, pkt.ly, pkt.rx, pkt.ry, pkt.dx ?? 0, pkt.dy ?? 0, pkt.lt, pkt.rt, pkt.btn)
                        self.injector.apply(pkt)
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
