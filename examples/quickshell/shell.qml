// A Bluetooth panel for Quickshell that knows about bt-handoff: each paired device says where it is ("on Pixel 9"),
// Connect takes it from there, and Handoff shows the QR codes that add a phone or join a household.
//
//   quickshell -p examples/quickshell                                  start it
//   quickshell -p examples/quickshell ipc call bluetooth toggle        open or close it (bind this to a key or a bar icon)
//
// It needs bt-handoff on PATH (or $BT_HANDOFF), a Nerd Font for the icons, and Quickshell 0.2 or later. It's a copy of
// the panel in nikarh's dotfiles, cut down to stand alone: take what you like into your own shell.

import QtQuick
import Quickshell
import Quickshell.Io
import Quickshell.Wayland

ShellRoot {
    id: root

    property bool open

    IpcHandler {
        target: "bluetooth"

        function toggle(): void {
            root.open = !root.open;
        }
        function close(): void {
            root.open = false;
        }
    }

    // The window has the size of the screen's right edge and never resizes, which would show a half-drawn panel; while
    // closed it lets every click through
    PanelWindow {
        visible: root.open
        color: "transparent"
        implicitWidth: Theme.width + 2
        implicitHeight: (screen?.height ?? 900) - 100
        exclusionMode: ExclusionMode.Normal
        exclusiveZone: 0
        anchors {
            top: true
            right: true
        }
        margins {
            top: 8
            right: 6
        }
        mask: Region {
            item: card
        }
        WlrLayershell.namespace: "bt-handoff-panel"
        WlrLayershell.layer: WlrLayer.Overlay
        // On demand, not exclusive: typing a new name for this computer needs the keyboard, the rest doesn't
        WlrLayershell.keyboardFocus: WlrKeyboardFocus.OnDemand

        Rectangle {
            id: card

            width: Theme.width
            height: Math.min(bluetooth.implicitHeight + 2 * Theme.padding, parent.height)
            radius: Theme.radius
            color: Theme.background
            border.color: Theme.border
            onVisibleChanged: if (visible) {
                forceActiveFocus();
                opening.run(false);
            }
            Keys.onEscapePressed: root.open = false

            Appear {
                id: opening
                target: card
            }

            Flickable {
                anchors.fill: parent
                contentHeight: bluetooth.implicitHeight + 2 * Theme.padding
                clip: true
                interactive: contentHeight > height
                boundsBehavior: Flickable.StopAtBounds

                BluetoothPanel {
                    id: bluetooth
                    shown: root.open
                    onCloseRequested: root.open = false
                }
            }
        }
    }
}
