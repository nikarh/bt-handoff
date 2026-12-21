import QtQuick

// On/off switch, one size everywhere: in a row and in a panel's header. Shows `checked`, the owner changes it on
// `toggled`. On, the knob stays white and moves right over a frosted track, rather than a light track with a dark
// knob, which stood out as a slab on the panel
Rectangle {
    id: toggle

    property bool checked
    signal toggled

    implicitWidth: 38
    implicitHeight: 21
    radius: height / 2
    color: checked ? Qt.rgba(1, 1, 1, 0.34) : Theme.border
    opacity: enabled ? 1 : 0.4

    Behavior on color {
        ColorAnimation {
            duration: Theme.fast
        }
    }

    Rectangle {
        width: 16
        height: 16
        radius: 8
        y: 2.5
        x: toggle.checked ? parent.width - width - 2.5 : 2.5
        color: Theme.text

        Behavior on x {
            NumberAnimation {
                duration: Theme.fast
                easing.type: Easing.OutCubic
            }
        }
    }

    MouseArea {
        anchors.fill: parent
        anchors.margins: -6
        cursorShape: Qt.PointingHandCursor
        onClicked: toggle.toggled()
    }
}
