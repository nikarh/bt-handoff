import QtQuick
import QtQuick.Layouts

// As high as its rows, up to a limit, then it scrolls
ListView {
    id: list

    // Leaves room for the scrollbar. By the number of rows, as their height depends on the width in turn
    property int rows
    property int rowHeight: 44
    property int limit: Theme.listHeight
    property bool animated      // grows and shrinks smoothly, for rows that come while the panel is open
    readonly property int rowWidth: width - (rows * rowHeight > limit ? 10 : 0)

    implicitHeight: Math.min(contentHeight, limit)
    Behavior on implicitHeight {
        enabled: list.animated
        NumberAnimation {
            duration: Theme.slow
            easing.type: Easing.OutCubic
        }
    }
    spacing: 2
    clip: true
    cacheBuffer: 2000 // all rows are ready, not only the visible ones
    boundsBehavior: Flickable.StopAtBounds
    interactive: contentHeight > height
    Layout.fillWidth: true

    Rectangle {
        visible: list.interactive
        anchors.right: parent.right
        width: 4
        radius: 2
        color: Theme.muted
        opacity: 0.6
        y: list.visibleArea.yPosition * list.height
        height: list.visibleArea.heightRatio * list.height
    }
}
