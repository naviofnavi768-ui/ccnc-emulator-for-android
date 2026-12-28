// Test screen of the mock firmware. Deliberately does not imitate the vehicle's design.
import QtQuick 2.12

Rectangle {
    id: root
    width: 1920
    height: 720
    gradient: Gradient {
        GradientStop { position: 0; color: "#10202c" }
        GradientStop { position: 1; color: "#1f4a5c" }
    }
    property int touches: 0

    Text {
        x: 60; y: 40
        text: "MOCK FIRMWARE  /  모의 펌웨어"
        color: "#ffb74d"; font.pixelSize: 40; font.bold: true
    }
    Text {
        x: 60; y: 100
        text: screenName + "   ·   " + brand
        color: "white"; font.pixelSize: 72
    }
    Text {
        id: clock
        anchors { right: parent.right; rightMargin: 60; top: parent.top; topMargin: 40 }
        color: "white"; font.pixelSize: 72
        Timer {
            interval: 1000; running: true; repeat: true; triggeredOnStart: true
            onTriggered: clock.text = Qt.formatTime(new Date(), "hh:mm:ss")
        }
    }
    Row {
        x: 60; y: 230; spacing: 40
        Repeater {
            model: ["A", "B", "C"]
            Rectangle {
                width: 573; height: 380; radius: 28
                color: area.pressed ? "#ff9800" : "#2f6f88"
                border { color: "#9fd3e6"; width: 3 }
                Text { anchors.centerIn: parent; text: modelData; color: "white"; font.pixelSize: 160 }
                MouseArea {
                    id: area
                    anchors.fill: parent
                    onClicked: { root.touches++; bridge.touched(modelData) }
                }
            }
        }
    }
    Text {
        x: 60; y: 640
        text: "touches: " + root.touches
        color: "#cfe8f1"; font.pixelSize: 40
    }
    // Continuous animation, only on the screen used to measure the frame rate.
    Rectangle {
        visible: screenName === "MEDIA"
        x: 1740; y: 630; width: 70; height: 70; radius: 12; color: "#ffb74d"
        RotationAnimation on rotation { running: screenName === "MEDIA"; from: 0; to: 360; duration: 4000; loops: Animation.Infinite }
    }
}
