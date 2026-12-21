import QtQuick

Text {
    color: Theme.text
    font.family: Theme.font
    font.pixelSize: Theme.fontSize
    font.features: ({ "tnum": 1 }) // digits of the same width
    renderType: Text.NativeRendering
    textFormat: Text.PlainText
    elide: Text.ElideRight
    verticalAlignment: Text.AlignVCenter
}
