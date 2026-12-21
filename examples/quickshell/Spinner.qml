import QtQuick
import QtQuick.Shapes

// Something is going on
Shape {
    id: spinner

    implicitWidth: 16
    implicitHeight: 16
    preferredRendererType: Shape.CurveRenderer

    ShapePath {
        strokeColor: Theme.on
        strokeWidth: 2
        fillColor: "transparent"
        capStyle: ShapePath.RoundCap

        PathAngleArc {
            centerX: 8
            centerY: 8
            radiusX: 7
            radiusY: 7
            startAngle: 0
            sweepAngle: 270
        }
    }

    RotationAnimator on rotation {
        from: 0
        to: 360
        duration: 900
        loops: Animation.Infinite
        running: spinner.visible
    }
}
