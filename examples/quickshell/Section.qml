import QtQuick
import QtQuick.Layouts

// The name of what follows, with an optional button or switch at the end
RowLayout {
    id: section

    property string title
    property string button
    property bool hasSwitch
    property bool checked
    signal clicked

    Layout.leftMargin: Theme.inset
    Layout.rightMargin: Theme.inset
    Layout.topMargin: 14
    Layout.bottomMargin: 2
    Layout.preferredHeight: Theme.textExtent(26)
    Layout.fillWidth: true

    Label {
        text: section.title
        color: Theme.muted
        font.pixelSize: Theme.smallSize
        font.bold: true
        Layout.alignment: Qt.AlignVCenter
        Layout.fillWidth: true
    }
    LinkButton {
        visible: section.button !== ""
        text: section.button
        Layout.alignment: Qt.AlignVCenter
        onClicked: section.clicked()
    }
    Toggle {
        visible: section.hasSwitch
        checked: section.checked
        onToggled: section.clicked()
    }
}
