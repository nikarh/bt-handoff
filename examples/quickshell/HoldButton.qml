import QtQuick
import QtQuick.Shapes

// A button that only acts after being held: a red ring fills around its icon in `holdMs`, letting go earlier runs the
// ring back and does nothing. For what can't be undone, such as forgetting a device, so a stray click does nothing.
// Its hover is the circle around the icon. `hold()` and `release()` do the same from a key
Item {
    id: button

    property string icon
    property int holdMs: 800
    property real progress
    readonly property bool hovered: area.containsMouse
    readonly property bool holding: progress > 0
    signal activated

    function hold() {
        unwind.stop();
        fill.restart();
    }
    function release() {
        if (progress < 1) {
            fill.stop();
            unwind.restart();
        }
    }

    implicitWidth: 30
    implicitHeight: 30

    Rectangle {
        anchors.fill: parent
        radius: width / 2
        color: button.hovered || button.holding ? Qt.alpha(Theme.danger, 0.18) : Qt.alpha(Theme.danger, 0)

        Behavior on color {
            ColorAnimation {
                duration: Theme.fast
            }
        }
    }

    Shape {
        anchors.fill: parent
        visible: button.holding
        preferredRendererType: Shape.CurveRenderer

        ShapePath {
            strokeColor: Theme.danger
            strokeWidth: 2.5
            fillColor: "transparent"
            capStyle: ShapePath.RoundCap

            PathAngleArc {
                centerX: button.width / 2
                centerY: button.height / 2
                radiusX: button.width / 2 - 1.5
                radiusY: button.height / 2 - 1.5
                startAngle: -90
                sweepAngle: 360 * button.progress
            }
        }
    }

    Icon {
        anchors.fill: parent
        text: button.icon
        size: 17
        color: button.hovered || button.holding ? Theme.danger : Theme.muted

        Behavior on color {
            ColorAnimation {
                duration: Theme.fast
            }
        }
    }

    NumberAnimation {
        id: fill
        target: button
        property: "progress"
        to: 1
        duration: (1 - button.progress) * button.holdMs
        onFinished: if (button.progress >= 1) {
            button.progress = 0;
            button.activated();
        }
    }
    NumberAnimation {
        id: unwind
        target: button
        property: "progress"
        to: 0
        duration: button.progress * 250
    }

    MouseArea {
        id: area
        anchors.fill: parent
        anchors.margins: -2
        hoverEnabled: true
        cursorShape: Qt.PointingHandCursor
        onPressed: button.hold()
        onReleased: button.release()
        onCanceled: button.release()
    }
}
