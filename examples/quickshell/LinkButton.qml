import QtQuick

Label {
    id: button

    property color normal: Theme.muted
    signal clicked

    color: mouse.containsMouse ? Theme.text : normal
    font.pixelSize: Theme.smallSize

    MouseArea {
        id: mouse
        anchors.fill: parent
        anchors.margins: -6
        hoverEnabled: true
        cursorShape: Qt.PointingHandCursor
        onClicked: button.clicked()
    }
}
