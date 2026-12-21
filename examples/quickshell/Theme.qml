pragma Singleton

import QtQuick
import Quickshell

// The look of the panel: dark glass on Dracula's accents, Cantarell for text, icons from a Nerd Font. Change it here
Singleton {
    id: theme

    // Text size factor: 1.25 makes all text a quarter larger, and the panel with it
    property real textScale: 1

    function textSize(pixels) {
        return Math.round(pixels * textScale);
    }

    // Keep room for larger text in controls with fixed geometry, without shrinking their hit areas.
    function textExtent(pixels) {
        return Math.round(pixels * Math.max(1, textScale));
    }

    // See-through, for a compositor that blurs behind the panel (sway: `layer_effects "bt-handoff-panel" blur enable`
    // with SwayFX, Hyprland: a layerrule). Without blur, text showing through is noise: false makes it nearly opaque
    readonly property bool blur: false
    readonly property real opacity: blur ? 0.72 : 0.985
    readonly property color background: Qt.rgba(0.118, 0.122, 0.145, opacity) // a panel, the notification center
    readonly property color glass: Qt.rgba(0.165, 0.169, 0.196, opacity)      // a notification on screen, the volume card
    readonly property color solid: "#1e1f25"     // background, without anything through it: a switch's knob
    readonly property color solidGlass: "#2a2b32" // glass, likewise: a menu over the cards of the center
    readonly property color border: Qt.rgba(1, 1, 1, 0.10)                  // a hairline around both
    readonly property color shadow: Qt.rgba(0, 0, 0, 0.55)
    // On a panel, a light tint over it rather than a color of their own, so they follow what shows through it, dark
    // or light: a card in the notification center (and the edges of those behind it in a stack, fainter)
    readonly property real cardTint: 0.08
    readonly property real cardTintHover: 0.12
    readonly property real behindTint: 0.6     // of cardTint: the first card behind; the second gets this squared
    // Rows: a row under the pointer, the row that's in use
    readonly property color hover: Qt.rgba(1, 1, 1, 0.12)
    readonly property color selected: Qt.rgba(1, 1, 1, 0.10)

    readonly property color text: "#f2f3f7"
    readonly property color muted: Qt.rgba(0.95, 0.95, 0.97, 0.70)
    readonly property color tertiary: Qt.rgba(0.95, 0.95, 0.97, 0.46)
    // What's on or chosen is light, without a color: a switch that's on, a tick, the row in use, a level, the tab or
    // filter shown. Purple is only for what's new (unread) and links
    readonly property color on: "#e6e7ec"
    readonly property color chosenFill: Qt.rgba(1, 1, 1, 0.13)   // behind the tab, filter or button that's chosen
    readonly property color focus: Qt.rgba(1, 1, 1, 0.32)        // the frame of a field being typed in
    readonly property color selection: Qt.rgba(1, 1, 1, 0.28)
    readonly property color accent: "#bd93f9"
    readonly property color danger: "#ff6e6e"

    readonly property color button: Qt.rgba(1, 1, 1, 0.09)
    readonly property color buttonHover: Qt.rgba(1, 1, 1, 0.15)
    readonly property color buttonPressed: Qt.rgba(1, 1, 1, 0.21)

    // Any font works; the icons need a Nerd Font
    readonly property string font: "Cantarell"
    readonly property string iconFont: "Hack Nerd Font Propo"
    readonly property int titleSize: textSize(21)     // a panel's title
    readonly property int fontSize: textSize(14)      // rows, a notification's title
    readonly property int bodySize: textSize(13)      // a notification's text, buttons
    readonly property int smallSize: textSize(12)     // what's said about it: status, the app, the time

    // Panels and the notification center have one width. Rows reach over the whole panel, so that their background
    // does; everything in them, and in the titles between, starts and ends `inset` from there, and text after an icon
    // starts at `textStart`. Notification cards are `cardWidth`, on screen and in the center
    readonly property int width: textExtent(420)
    readonly property int padding: radius - rowRadius   // so that the corners of rows and panels run parallel
    readonly property int cardWidth: width - 2 * sheetPadding
    readonly property int sheetPadding: 14  // the notification center's own margin, room for × on its cards' corners
    readonly property int inset: 16
    readonly property int iconWidth: 24
    readonly property int textStart: inset + iconWidth + 12
    readonly property int listHeight: 420

    readonly property int radius: 18        // panels, a notification on screen
    readonly property int innerRadius: 14   // a notification in the center
    readonly property int rowRadius: 12     // a row, a field
    readonly property int pad: 14           // inside a notification
    readonly property int icon: 38          // a notification's picture

    readonly property int fast: 120         // colors
    readonly property int slow: 180         // what grows or shrinks
    // Opening a panel: a fade and a slight grow from its top right corner. 0 opens at once
    // A panel fading in, in ms. 0: at once. Sway blurs behind it at full strength from its first frame, so a fade shows
    // the bare blur before the panel
    readonly property int open: 0
}
