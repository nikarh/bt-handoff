import QtQuick
import QtQuick.Layouts

// A network or device. A click does what hovering says where the status is (`action`: Connect, Disconnect…), at once.
// Forgetting it is the bin that hovering shows at the end, which has to be held (HoldButton). Both have room kept at
// the end of the row, so that hovering moves nothing. With the keyboard: Tab, Enter or Space for a click, Delete held
// for the bin
Rectangle {
    id: row

    property string icon
    property string title
    property string note        // under the title
    property string error       // instead of the note, or else at the end, so that the row keeps its height
    property string status      // at the end, before `trailing`
    property bool busy          // a spinner instead of `trailing`
    property string trailing    // at the end, while not hovered
    property string action      // what a click does, instead of the status and `trailing` while hovered
    property string actionRoom: "Disconnect" // the room kept for it, so that its other words fit too
    property string choice      // something to choose, at the end: a click on it opens the list
    property bool choosing
    property bool opens         // the row itself opens a list
    property bool active
    property bool checkable     // reserves a check mark for selectable rows
    property bool checked       // has a check mark
    property bool hasSwitch     // or a switch
    property bool clickable: true
    property bool forgettable

    signal triggered
    signal forget
    signal choose

    readonly property bool hasSecondLine: note !== ""
    readonly property bool lit: hover.hovered || activeFocus
    readonly property bool showBin: forgettable && !busy && (lit || bin.holding)
    readonly property bool showAction: lit && clickable && !busy && action !== ""

    implicitHeight: Theme.textExtent(hasSecondLine ? 54 : 42)
    radius: Theme.rowRadius
    color: hover.hovered && clickable ? Theme.hover : active ? Theme.selected : Qt.alpha(Theme.hover, 0)
    border.color: activeFocus ? Theme.focus : "transparent"
    activeFocusOnTab: clickable

    Keys.onPressed: event => {
        if (event.key === Qt.Key_Return || event.key === Qt.Key_Enter || event.key === Qt.Key_Space)
            row.triggered();
        else if (event.key === Qt.Key_Delete && row.forgettable && !event.isAutoRepeat)
            bin.hold();
        else
            return;
        event.accepted = true;
    }
    Keys.onReleased: event => {
        if (event.key === Qt.Key_Delete && !event.isAutoRepeat) {
            bin.release();
            event.accepted = true;
        }
    }
    onActiveFocusChanged: {
        if (!activeFocus) {
            bin.release();
            return;
        }
        // Scrolled to, in a list that scrolls
        for (let view = parent; view; view = view.parent)
            if (view.contentY !== undefined && view.contentItem) {
                const top = mapToItem(view.contentItem, 0, 0).y;
                view.contentY = Math.max(Math.min(view.contentY, top), top + height - view.height);
                break;
            }
    }

    Behavior on color {
        ColorAnimation {
            duration: Theme.fast
        }
    }

    HoverHandler {
        id: hover
    }

    MouseArea {
        anchors.fill: parent
        enabled: row.clickable
        cursorShape: row.clickable ? Qt.PointingHandCursor : Qt.ArrowCursor
        onClicked: row.triggered()
    }

    Icon {
        x: Theme.inset
        height: parent.height
        text: row.icon
        color: row.active ? Theme.on : Theme.muted
    }

    RowLayout {
        anchors.fill: parent
        anchors.leftMargin: Theme.textStart
        anchors.rightMargin: Theme.inset
        spacing: 12

        ColumnLayout {
            spacing: 1
            Layout.fillWidth: true

            Item {
                implicitHeight: Theme.textExtent(22)
                Layout.fillWidth: true

                Label {
                    id: name
                    width: Math.min(Math.ceil(implicitWidth), parent.width - (choice.visible ? choice.width + 12 : 0))
                    height: parent.height
                    text: row.title
                    color: row.clickable ? Theme.text : Theme.muted
                }
                LinkButton {
                    id: choice

                    visible: row.choice !== ""
                    anchors.left: name.right
                    anchors.leftMargin: 12
                    height: parent.height
                    rightPadding: 18
                    text: row.choice
                    normal: row.choosing ? Theme.on : Theme.muted
                    onClicked: row.choose()

                    Icon {
                        anchors.right: parent.right
                        anchors.verticalCenter: parent.verticalCenter
                        width: 16
                        size: 16
                        text: row.choosing ? "\u{f0143}" : "\u{f0140}"
                        color: parent.color
                    }
                }
            }
            Label {
                visible: text !== ""
                text: row.hasSecondLine && row.error ? row.error : row.note
                color: row.error ? Theme.danger : Theme.muted
                font.pixelSize: Theme.smallSize
                Layout.fillWidth: true
            }
        }

        // Status, spinner and `trailing`; while hovered, what a click does and the bin instead. As wide as the widest of
        // them, its content at the end, so that nothing moves when they change places
        Item {
            id: end

            readonly property int binRoom: row.forgettable ? bin.width - 4 : 0
            readonly property int actionWidth: row.action === "" && !row.forgettable ? 0 : Math.ceil(Math.max(actionText.advanceWidth, row.action === "" ? 0 : roomText.advanceWidth, row.forgettable ? holdText.advanceWidth : 0))

            implicitWidth: Math.max(info.implicitWidth, actionWidth + (actionWidth && binRoom ? 8 : 0) + binRoom)
            implicitHeight: Math.max(info.implicitHeight, 30)
            visible: implicitWidth > 0

            TextMetrics {
                id: actionText
                text: row.action
                font: hint.font
            }
            TextMetrics {
                id: roomText
                text: row.actionRoom
                font: hint.font
            }
            TextMetrics {
                id: holdText
                text: hint.holdWords
                font: hint.font
            }

            RowLayout {
                id: info
                anchors.right: parent.right
                anchors.verticalCenter: parent.verticalCenter
                spacing: 12
                opacity: row.showAction || row.showBin ? 0 : 1

                Behavior on opacity {
                    Swap {
                        target: info
                    }
                }

                Label {
                    visible: text !== ""
                    text: !row.hasSecondLine && row.error ? row.error : row.status
                    color: !row.hasSecondLine && row.error ? Theme.danger : Theme.muted
                    font.pixelSize: Theme.smallSize
                }
                Spinner {
                    visible: row.busy
                }
                Label {
                    visible: text !== "" && !row.busy
                    text: row.trailing
                    color: Theme.muted
                    font.pixelSize: Theme.smallSize
                }
            }

            Label {
                id: hint

                readonly property string holdWords: "Hold to forget"
                readonly property bool aboutBin: bin.hovered || bin.holding

                anchors.right: parent.right
                anchors.rightMargin: end.binRoom ? end.binRoom + 8 : 0
                anchors.verticalCenter: parent.verticalCenter
                text: aboutBin ? holdWords : row.action
                color: aboutBin ? Theme.danger : Theme.text
                font.pixelSize: Theme.smallSize
                opacity: row.showAction || aboutBin && row.showBin ? 1 : 0

                Behavior on opacity {
                    Swap {
                        target: hint
                    }
                }
            }

            HoldButton {
                id: bin
                anchors.right: parent.right
                anchors.rightMargin: -7
                anchors.verticalCenter: parent.verticalCenter
                icon: "\u{f0a7a}"
                opacity: row.showBin ? 1 : 0
                visible: row.forgettable && opacity > 0
                onActivated: row.forget()

                Behavior on opacity {
                    Swap {
                        target: bin
                    }
                }
            }
        }
        // The switch (SwitchRow) is drawn over the end of the row: its room, so that the text stops before it
        Item {
            visible: row.hasSwitch
            Layout.preferredWidth: 36
        }
        Icon {
            visible: row.checkable && !row.hasSwitch || row.opens
            opacity: row.checked || row.opens ? 1 : 0
            text: !row.opens ? "\u{f012c}" : row.choosing ? "\u{f0143}" : "\u{f0140}"
            size: 18
            color: row.opens ? Theme.muted : Theme.on
            Layout.preferredWidth: 18
        }
    }

    // What fades out goes first, then what takes its place fades in, so that two texts in one place never show at once
    component Swap: SequentialAnimation {
        property Item target
        PauseAnimation {
            duration: target.opacity < 0.5 ? Theme.fast / 2 : 0
        }
        NumberAnimation {
            duration: Theme.fast / 2
        }
    }
}
