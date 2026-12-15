import QtQuick
import QtQuick.Window
Window {
    width: 380; height: 240; visible: true; color: "#141414"
    title: "當沖偵察機 R1.0"
    Rectangle {
        anchors.fill: parent; anchors.margins: 8
        color: "#181818"; border.color: "#c8a56a"; radius: 5
        Column {
            anchors.fill: parent; anchors.margins: 12; spacing: 8
            Text { text: "當沖偵察機｜R1.0 核心測試"; color: "#e7c98d"; font.pixelSize: 17 }
            Text { text: dbStatus; color: "#f1e5d2"; font.pixelSize: 13; width: parent.width; wrapMode: Text.Wrap }
            Text { text: "待核：共用SQL、即時行情、交易日曆"; color: "#f1e5d2"; font.pixelSize: 13; width: parent.width; wrapMode: Text.Wrap }
            Text { text: "巡邏未啟動｜無警報｜不繪製未發生行情"; color: "#e7c98d"; font.pixelSize: 13; width: parent.width; wrapMode: Text.Wrap }
            Text { text: dbPath; color: "#aaa"; font.pixelSize: 11; width: parent.width; wrapMode: Text.WrapAnywhere }
        }
    }
}
