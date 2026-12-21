import QtQuick
import QtQuick.Layouts

// The top of a panel: title, status and a switch
RowLayout {
    id: header

    property string title
    property string status
    property bool hasSwitch
    property bool checked
    signal toggled

    spacing: 12
    Layout.leftMargin: Theme.inset
    Layout.rightMargin: Theme.inset
    Layout.topMargin: 8
    Layout.fillWidth: true

    ColumnLayout {
        spacing: 0
        Layout.fillWidth: true

        Label {
            text: header.title
            font.pixelSize: Theme.titleSize
            font.bold: true
            Layout.fillWidth: true
        }
        Label {
            text: header.status
            color: Theme.muted
            font.pixelSize: Theme.smallSize
            Layout.fillWidth: true
        }
    }

    Toggle {
        visible: header.hasSwitch
        checked: header.checked
        onToggled: header.toggled()
    }
}
