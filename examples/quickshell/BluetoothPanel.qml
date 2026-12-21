import QtQuick
import QtQuick.Layouts
import Quickshell
import Quickshell.Bluetooth
import Quickshell.Io

Panel {
    id: panel

    // bt-handoff moves headphones and the like between this computer and your other hosts: the rows say where a device
    // is, Connect takes it from there, and its QR codes add a phone or join a household. Without it installed none of
    // this shows. $BT_HANDOFF names the binary when it isn't on PATH
    readonly property string handoffBin: Quickshell.env("BT_HANDOFF") || "bt-handoff"
    property string handoffState: ""    // ready, unconfigured, stopped; empty while unknown or not installed
    property var handoff: ({})           // the devices it can move: address → the host that has it, "" for none
    property bool askAgain               // the watch was stopped to start again at once, asking the other hosts
    property string qrFor: ""            // the code shown: "pair" (this household's key) or "join"
    property var qrRows: []
    property string qrError: ""
    property string handoffName: ""     // this computer's, as the other hosts show it
    property bool renaming
    property string renameError: ""

    // A name has 1 to 32 bytes of UTF-8
    function nameFits(name) {
        const bytes = unescape(encodeURIComponent(name.trim())).length;
        return bytes > 0 && bytes <= 32;
    }

    function rename(name) {
        name = name.trim();
        renaming = false;
        if (name === handoffName || !nameFits(name))
            return;
        renameError = "";
        handoffName = name;
        renamer.command = [handoffBin, "name", name];
        renamer.running = true;
    }

    // Renaming restarts the service, which tells the other hosts at once
    Process {
        id: renamer
        onExited: code => {
            if (code !== 0)
                panel.renameError = "Couldn't rename";
        }
    }

    function readHandoff(line) {
        let state;
        try {
            state = JSON.parse(line);
        } catch (e) {
            return;
        }
        handoffState = state.state ?? "";
        if (state.name)
            handoffName = state.name;
        if (handoffState !== "ready")
            return;
        const where = {};
        for (const device of state.devices ?? [])
            where[device.mac] = device.here ? "" : device.holder ?? "";
        handoff = where;
    }

    function canMove(device) {
        return handoffState === "ready" && handoff[device.address] !== undefined;
    }

    function showQr(kind) {
        const was = qrFor;
        renaming = false;
        qrProcess.running = false;
        qrFor = "";
        if (was === kind)
            return;
        qrRows = [];
        qrError = "";
        scan(false);
        nearbyOpen = false;
        qrFor = kind;
        qrProcess.running = true;
    }

    function readQr(line) {
        let reply;
        try {
            reply = JSON.parse(line);
        } catch (e) {
            return;
        }
        if (reply.qr)
            qrRows = reply.qr;
        else if (reply.error)
            qrError = reply.error;
        else if (reply.joined) {
            qrFor = "";
            retry.restart();
        }
    }

    // Always running, so that the rows know at once where each device is when the panel opens
    Process {
        id: watcher
        running: true
        command: [panel.handoffBin, "watch"]
        stdout: SplitParser {
            onRead: line => panel.readHandoff(line)
        }
        onExited: {
            if (panel.askAgain) {
                panel.askAgain = false;
                Qt.callLater(() => watcher.running = true);
            } else {
                retry.restart();
            }
        }
    }
    // Not running or not set up yet: looked at again now and then
    Timer {
        id: retry
        interval: 5000
        onTriggered: watcher.running = true
    }
    Process {
        id: qrProcess
        command: [panel.handoffBin, panel.qrFor || "pair", "--json"]
        stdout: SplitParser {
            onRead: line => panel.readQr(line)
        }
    }

    readonly property var adapter: Bluetooth.defaultAdapter
    readonly property bool on: adapter?.enabled ?? false
    readonly property var devices: on ? Bluetooth.devices.values : []
    readonly property var known: devices.filter(isKnown).sort((a, b) => onTop(b) - onTop(a) || a.name.localeCompare(b.name))
    // Nameless ones are the beacons of the neighbours
    readonly property var nearby: devices.filter(device => !isKnown(device) && !/^([0-9A-F]{2}[-:]){5}/i.test(device.name)).sort((a, b) => a.name.localeCompare(b.name))
    readonly property int connectedCount: known.filter(device => device.connected).length
    property bool scanning
    property bool nearbyOpen    // the list of the devices around, folded otherwise
    // Connected when the panel opened. The order stays after that: otherwise the second click of a double click could
    // land on a mouse that has just moved there
    property var firstOnes: []

    function isKnown(device) {
        return device.paired || device.trusted || device.connected;
    }

    function onTop(device) {
        return firstOnes.includes(device.address);
    }

    function icon(device) {
        const type = device.icon;
        if (/headset|headphone/.test(type))
            return "\u{f02cb}";
        if (/^audio/.test(type))
            return "\u{f04c3}";
        if (/mouse|tablet/.test(type))
            return "\u{f037d}";
        if (/keyboard/.test(type))
            return "\u{f030c}";
        if (/gaming/.test(type))
            return "\u{f0eb5}";
        if (/phone/.test(type))
            return "\u{f011c}";
        if (/computer/.test(type))
            return "\u{f0322}";
        return "\u{f00af}";
    }

    // The QR code and the devices around take turns, so that both don't make the panel taller than the screen
    function openNearby() {
        if (qrFor !== "")
            showQr(qrFor);
        nearbyOpen = true;
        scan(true);
    }

    function scan(start) {
        if (!adapter || scanning === start)
            return;
        scanning = start;
        adapter.discovering = start;
    }

    onShownChanged: {
        if (shown) {
            firstOnes = devices.filter(device => device.connected).map(device => device.address);
            // A new watch asks the other hosts what they have; what is known stays shown meanwhile
            if (watcher.running) {
                askAgain = true;
                watcher.running = false;
            }
        } else {
            scan(false);
            nearbyOpen = false;
            renaming = false;
            renameError = "";
            if (qrFor !== "")
                showQr(qrFor);
        }
    }
    onOnChanged: if (!on)
        scanning = false

    Header {
        title: "Bluetooth"
        status: !panel.adapter ? "No adapter" : !panel.on ? "Off" : panel.connectedCount ? `${panel.connectedCount} connected` : "Nothing connected"
        hasSwitch: !!panel.adapter
        checked: panel.on
        onToggled: panel.adapter.enabled = !panel.on
    }

    Section {
        visible: panel.known.length > 0
        title: "Devices"
    }
    ScrollList {
        visible: panel.known.length > 0
        rows: panel.known.length
        limit: 620
        model: ScriptModel {
            values: panel.known
        }
        delegate: DeviceRow {}
    }

    Section {
        visible: panel.handoffState !== ""
        title: panel.handoffState === "stopped" ? "Handoff isn't running" : "Handoff"
        button: panel.handoffState === "ready" ? (panel.qrFor === "pair" ? "Done" : "Add a phone") : panel.handoffState === "unconfigured" ? (panel.qrFor === "join" ? "Cancel" : "Join") : ""
        onClicked: panel.showQr(panel.handoffState === "ready" ? "pair" : "join")
    }
    ListRow {
        visible: panel.handoffState === "unconfigured" && panel.qrFor === ""
        icon: "\u{f0415}"
        title: "Start a new household"
        note: "On the first computer; the others join it"
        action: "Start"
        Layout.fillWidth: true
        onTriggered: Quickshell.execDetached(["sh", "-c", "\"$1\" init && systemctl --user restart bt-handoff.service", "sh", panel.handoffBin])
    }

    // The QR code, dark on white as cameras expect, sliding open
    Item {
        implicitHeight: panel.qrFor !== "" ? qrBox.implicitHeight : 0
        visible: implicitHeight > 0
        clip: true
        Layout.fillWidth: true

        Behavior on implicitHeight {
            NumberAnimation {
                duration: Theme.slow
                easing.type: Easing.OutCubic
            }
        }

        Column {
            id: qrBox

            width: parent.width
            topPadding: 8
            bottomPadding: 8
            spacing: 10

            Rectangle {
                anchors.horizontalCenter: parent.horizontalCenter
                width: 232
                height: 232
                radius: Theme.rowRadius
                color: "white"

                Canvas {
                    id: qrCanvas

                    readonly property int count: panel.qrRows.length
                    readonly property int module: count ? Math.floor(width / count) : 0

                    anchors.centerIn: parent
                    width: 200
                    height: 200
                    onCountChanged: requestPaint()
                    onPaint: {
                        const ctx = getContext("2d");
                        ctx.reset();
                        if (!count)
                            return;
                        const start = Math.floor((width - module * count) / 2);
                        ctx.fillStyle = "black";
                        panel.qrRows.forEach((row, y) => {
                            for (let x = 0; x < row.length; x++)
                                if (row[x] === "1")
                                    ctx.fillRect(start + x * module, start + y * module, module, module);
                        });
                    }

                    Connections {
                        target: panel
                        function onQrRowsChanged() {
                            qrCanvas.requestPaint();
                        }
                    }
                }
            }
            Label {
                width: parent.width
                leftPadding: Theme.inset
                rightPadding: Theme.inset
                horizontalAlignment: Text.AlignHCenter
                wrapMode: Text.Wrap
                color: panel.qrError ? Theme.danger : Theme.muted
                font.pixelSize: Theme.smallSize
                text: panel.qrError || (panel.qrFor === "pair" ? "Scan it in BT handoff on the phone: Settings → Scan QR. It holds the household's key: show it only to your own devices" : "Scan it in BT handoff on a phone that is set up already: Settings → Scan QR, near this computer")
            }
            // This computer's name, as the phone will show it: here, where it matters, and only while adding one
            ListRow {
                visible: panel.qrFor === "pair"
                icon: "\u{f0322}"
                title: panel.handoffName
                note: panel.renameError || "This computer, as your other devices show it"
                error: panel.renameError
                action: panel.renaming ? "Cancel" : "Rename"
                width: parent.width
                onTriggered: panel.renaming = !panel.renaming
            }
            // The new name, opening under the row like a Wi-Fi password; the box around grows smoothly
            Item {
                // The field grows with the text size: its room with it, so that its border isn't cut
                height: panel.renaming ? nameField.height + 10 : 0
                width: parent.width
                visible: height > 0
                clip: true

                Rectangle {
                    id: nameField

                    visible: panel.renaming
                    y: 4
                    x: Theme.textStart
                    width: parent.width - x - Theme.inset
                    height: Theme.textExtent(38)
                    radius: Theme.rowRadius
                    color: "transparent"
                    border.color: nameInput.activeFocus ? Theme.focus : Theme.border

                    TextInput {
                        id: nameInput

                        anchors.left: parent.left
                        anchors.right: save.left
                        anchors.margins: 10
                        anchors.verticalCenter: parent.verticalCenter
                        clip: true
                        color: Theme.text
                        selectionColor: Theme.selection
                        font.family: Theme.font
                        font.pixelSize: Theme.fontSize
                        renderType: Text.NativeRendering
                        onVisibleChanged: {
                            if (visible) {
                                text = panel.handoffName;
                                selectAll();
                                forceActiveFocus();
                            } else {
                                panel.parent.forceActiveFocus(); // Esc closes the panel again
                            }
                        }
                        onAccepted: panel.rename(text)
                        Keys.onEscapePressed: panel.renaming = false

                        Label {
                            visible: !nameInput.text
                            text: "Name"
                            color: Theme.muted
                        }
                    }
                    LinkButton {
                        id: save

                        anchors.right: parent.right
                        anchors.rightMargin: 12
                        height: parent.height
                        text: "Save"
                        opacity: panel.nameFits(nameInput.text) ? 1 : 0.4
                        onClicked: nameInput.accepted()
                    }
                }
            }
        }
    }

    // Folded until searched for, and folded again when the panel closes: the neighbours' gadgets take a lot of room
    Section {
        visible: panel.on
        title: panel.scanning ? "Nearby, searching…" : "Nearby"
        button: panel.scanning ? "Stop" : panel.nearbyOpen ? "Hide" : "Search"
        onClicked: {
            if (panel.scanning)
                panel.scan(false);
            else if (panel.nearbyOpen)
                panel.nearbyOpen = false;
            else
                panel.openNearby();
        }
    }
    ScrollList {
        // Shown while it shrinks after folding
        visible: panel.on && (panel.nearbyOpen || implicitHeight > 0)
        rows: panel.nearbyOpen ? panel.nearby.length : 0
        animated: panel.shown
        model: ScriptModel {
            values: panel.nearbyOpen ? panel.nearby : []
        }
        delegate: DeviceRow {}
    }

    component DeviceRow: Column {
        id: entry

        required property var modelData

        width: ListView.view?.rowWidth ?? 0

        ListRow {
            id: row

            readonly property var modelData: entry.modelData
            readonly property int link: modelData.state
            property bool connecting    // asked for here, so a failure is worth a message
            property bool disconnecting // asked for here: said at once, before BlueZ does
            property bool pairing
            property bool failed
            // Headphones stop telling it for a moment now and then
            readonly property string batteryNow: modelData.batteryAvailable ? `${Math.round(modelData.battery * 100)}%` : ""
            property string battery: ""

            Component.onCompleted: battery = batteryNow
            onBatteryNowChanged: {
                if (batteryNow)
                    battery = batteryNow;
                else
                    noBattery.restart();
            }

            // BlueZ didn't answer at all
            Timer {
                id: stuck
                interval: 30000
                onTriggered: {
                    if (take.running)
                        return;
                    if (row.connecting && !row.modelData.connected)
                        row.failed = true;
                    row.connecting = false;
                    row.disconnecting = false;
                }
            }

            Timer {
                id: noBattery
                interval: 8000
                onTriggered: row.battery = row.batteryNow
            }

            width: entry.width
            icon: panel.icon(modelData)
            title: modelData.name
            active: modelData.connected
            forgettable: modelData.paired || modelData.trusted
            error: failed ? "Couldn't connect" : ""
            busy: status !== ""
            status: {
                if (pairing || modelData.pairing)
                    return "Pairing…";
                if (link === BluetoothDeviceState.Connecting || connecting && !modelData.connected)
                    return "Connecting…";
                return link === BluetoothDeviceState.Disconnecting || disconnecting ? "Disconnecting…" : "";
            }
            // Another of the user's hosts has it: Connect takes it from there
            readonly property string holder: modelData.connected ? "" : panel.handoff[modelData.address] ?? ""
            // While it moves here, only "Connecting…": where it was is no news then
            trailing: modelData.connected ? battery : holder && !busy ? `on ${holder}` : ""
            action: modelData.connected ? "Disconnect" : panel.isKnown(modelData) ? "Connect" : "Pair"

            // bt-handoff asks the host that has it to let go, then connects; it says so in a notification
            Process {
                id: take
                command: [panel.handoffBin, "take", row.modelData.address]
                onExited: code => {
                    if (code !== 0 && !row.modelData.connected)
                        row.failed = true;
                    row.connecting = false;
                }
            }

            Connections {
                target: panel
                function onShownChanged() {
                    row.failed = false;
                }
            }

            onForget: modelData.forget()
            onTriggered: {
                failed = false;
                if (busy)
                    return;
                stuck.restart();
                if (modelData.connected) {
                    disconnecting = true;
                    modelData.disconnect();
                } else if (panel.isKnown(modelData)) {
                    connecting = true;
                    if (panel.canMove(modelData))
                        take.running = true;
                    else
                        modelData.connect();
                } else {
                    panel.scan(false);
                    pairing = true;
                    modelData.pair();
                }
            }
            onLinkChanged: {
                // A take tries again after a failed attempt: its own end says how it went
                if (link === BluetoothDeviceState.Connected)
                    failed = false;
                if (take.running && link !== BluetoothDeviceState.Connected)
                    return;
                if (link === BluetoothDeviceState.Disconnected && connecting)
                    failed = true;
                if (link === BluetoothDeviceState.Connected || link === BluetoothDeviceState.Disconnected) {
                    connecting = false;
                    disconnecting = false;
                }
            }

            Connections {
                target: row.modelData
                function onPairedChanged() {
                    if (!row.pairing || !row.modelData.paired)
                        return;
                    row.pairing = false;
                    row.modelData.trusted = true; // so that it may connect by itself later
                    row.connecting = true;
                    row.modelData.connect();
                }
                function onPairingChanged() {
                    if (row.modelData.pairing || !row.pairing || row.modelData.paired)
                        return;
                    row.pairing = false;
                    row.failed = true;
                }
            }
        }
    }
}
