import QtQuick

// A symbol in the middle of its column
Text {
    property int size: 20

    width: Theme.iconWidth
    color: Theme.muted
    font.family: Theme.iconFont
    font.pixelSize: size
    renderType: Text.NativeRendering
    textFormat: Text.PlainText
    horizontalAlignment: Text.AlignHCenter
    verticalAlignment: Text.AlignVCenter
}
