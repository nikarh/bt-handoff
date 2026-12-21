import QtQuick
import QtQuick.Layouts

// What the three panels share. They're always there, `shown` while open
ColumnLayout {
    property bool shown
    signal closeRequested

    visible: shown
    x: Theme.padding
    y: Theme.padding
    width: Theme.width - 2 * Theme.padding
    spacing: 2
}
