import QtQuick
import QtQuick.Window
Window {
    width: 360; height: 230; visible: true; color: "#141414"
    title: "當沖偵察機 R" + Qt.application.version
    Component.onCompleted: if (Qt.platform.os === "android") Qt.callLater(function() { overlayBridge.openOverlay() })
    Rectangle {
        anchors.fill: parent; anchors.margins: 10
        color: "#181818"; border.color: "#c8a56a"; radius: 5
        Column {
            anchors.centerIn: parent; width: parent.width - 24; spacing: 12
            Text { text: "當沖偵察機｜浮窗啟動器"; color: "#e7c98d"; font.pixelSize: 18; width: parent.width; wrapMode: Text.Wrap }
            Text { text: dbStatus; color: "#f1e5d2"; font.pixelSize: 13; width: parent.width; wrapMode: Text.Wrap }
            Text { text: "R" + Qt.application.version + "｜120秒龍頭巡邏"; color: "#c8a56a"; font.pixelSize: 13 }
            Rectangle {
                width: parent.width; height: 44; radius: 4; color: "#30271e"; border.color: "#c8a56a"
                Text { anchors.centerIn: parent; text: "開啟浮動小雷達"; color: "#efd39b"; font.pixelSize: 17 }
                MouseArea { anchors.fill: parent; enabled: Qt.platform.os === "android"; onClicked: overlayBridge.openOverlay() }
            }
            Rectangle {
                width: parent.width; height: 36; radius: 4; color: "#1e1e1e"; border.color: "#826f4d"
                Text { anchors.centerIn: parent; text: "結束偵察機（需確認）"; color: "#e7c98d"; font.pixelSize: 14 }
                MouseArea { anchors.fill: parent; enabled: Qt.platform.os === "android"; onClicked: overlayBridge.stopOverlay() }
            }
            Rectangle {
                width: parent.width; height: 42; radius: 4; color: "#30271e"; border.color: "#c8a56a"
                Text { anchors.centerIn: parent; text: "共用 SQL 資料授權"; color: "#efd39b"; font.pixelSize: 15 }
                MouseArea { anchors.fill: parent; enabled: Qt.platform.os === "android"; onClicked: overlayBridge.openDataAccess() }
            }
            Text { text: "首次須允許浮窗；若SQL待核，點上方授權。只讀大富貴資料。"; color: "#aaa"; font.pixelSize: 12; width: parent.width; wrapMode: Text.Wrap }
        }
    }
}
