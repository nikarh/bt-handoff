import QtQuick

// How a panel opens, the same for all of them: a short fade (Theme.open), call run() once its window is shown. Not
// growing: the blur behind a panel has its full size from the start, and would stand out around a smaller one.
// run(true) shows it at once: when it takes the place of another panel, or of the notification center
NumberAnimation {
    id: appear

    function run(instant: bool): void {
        stop();
        if (instant || Theme.open <= 0) {
            target.opacity = 1;
            return;
        }
        target.opacity = 0;
        restart();
    }

    property: "opacity"
    to: 1
    duration: Theme.open
    easing.type: Easing.OutQuad
}
