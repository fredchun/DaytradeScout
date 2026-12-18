import QtQuick
import QtQuick.Window
Window {
    id: win
    width:360; height:640; visible:true; color:"#141414"
    title:"當沖偵察機 R"+Qt.application.version
    property var snapshot: ({})
    property string rawState:""
    property bool settings:false
    property string selectedCode:""
    property real selectedId:-1
    property real checkedId:-1
    property double clockSec:Date.now()/1000
    readonly property color gold:"#d6b77c"
    readonly property color pale:"#e8dfcf"
    function refresh(){
        clockSec=Date.now()/1000
        if(Qt.platform.os!=="android")return
        var raw=overlayBridge.dashboardJson()
        if(raw===rawState)return
        try{snapshot=JSON.parse(raw);rawState=raw}catch(e){}
    }
    function rows(){
        var result=[],groups={}
        function add(items,confirmed){
            for(var i=0;i<(items||[]).length;i++){
                var r=Object.assign({},items[i]);r.confirmed=confirmed
                var board=r.sector||"未分類";if(!groups[board])groups[board]=[]
                groups[board].push(r)
            }
        }
        add(snapshot.pending,false);add(snapshot.confirmed,true)
        var boards=Object.keys(groups).sort()
        for(var j=0;j<boards.length;j++){
            var name=boards[j],a=groups[name]
            a.sort(function(x,y){return (y.count||0)-(x.count||0)||String(x.code).localeCompare(String(y.code))||Number(x.confirmed)-Number(y.confirmed)||(y.id||0)-(x.id||0)})
            var p=a.filter(function(r){return !r.confirmed}).length
            result.push({heading:true,label:name+"｜追蹤 "+p+"｜確認 "+(a.length-p),sector:true})
            for(var k=0;k<a.length;k++)result.push(a[k])
        }
        return result
    }
    function tone(r){return r.tone==="up"?"#ef6558":r.tone==="down"?"#42b77b":r.tone==="wait"?"#e5a347":r.tone==="quiet"?"#999999":gold}
    function marketColor(s){return s.indexOf("待核")>=0?gold:s.indexOf(" -")>=0?"#42b77b":s.indexOf(" +")>=0?"#ef6558":pale}
    function select(r){selectedCode=r.code;selectedId=r.id||-1;checkedId=-1}
    Component.onCompleted:if(Qt.platform.os==="android")Qt.callLater(function(){overlayBridge.startDashboard();refresh()})
    Timer{interval:1000;running:win.visible&&Qt.application.state===Qt.ApplicationActive;repeat:true;onTriggered:win.refresh()}
    component GoldButton:Rectangle{
        property string label:"";property bool available:true;signal tapped()
        color:"#24201b";border.color:"#78603e";radius:4;opacity:available?1:.4
        Text{anchors.centerIn:parent;text:parent.label;color:win.gold;font.pixelSize:15}
        MouseArea{anchors.fill:parent;enabled:parent.available;onClicked:parent.tapped()}
    }
    Rectangle{
        anchors.fill:parent;anchors.margins:8;color:"#181818";border.color:win.gold;radius:5
        Column{
            id:layout;anchors.fill:parent;anchors.margins:10;spacing:8
            Row{
                width:parent.width;height:40;spacing:6
                Column{width:parent.width-50;spacing:2
                    Text{text:"當沖偵察機 R"+Qt.application.version;color:win.gold;font.pixelSize:19}
                    Text{text:Qt.formatTime(new Date(win.clockSec*1000),"HH:mm:ss")+"｜"+(win.snapshot.running?(win.snapshot.source||"PChome"):"尚未啟動");color:win.pale;font.pixelSize:13}
                }
                GoldButton{width:44;height:36;label:win.settings?"×":"⚙";onTapped:win.settings=!win.settings}
            }
            Flickable{
                visible:win.settings;width:parent.width;height:Math.max(0,layout.height-48);contentHeight:settingsColumn.height;clip:true
                Column{id:settingsColumn;width:parent.width;spacing:9
                    Text{text:dbStatus;color:win.pale;font.pixelSize:14;width:parent.width;wrapMode:Text.Wrap}
                    GoldButton{width:parent.width;height:42;label:"縮小為桌面小雷達";onTapped:overlayBridge.openOverlay()}
                    GoldButton{width:parent.width;height:42;label:"啟動主畫面巡邏";onTapped:overlayBridge.startDashboard()}
                    GoldButton{width:parent.width;height:42;label:"共用 SQL 資料授權";onTapped:overlayBridge.openDataAccess()}
                    GoldButton{width:parent.width;height:42;label:"成交量來源："+(win.snapshot.source||"PChome");onTapped:overlayBridge.setSource(win.snapshot.source==="Yahoo"?"PChome":"Yahoo")}
                    GoldButton{width:parent.width;height:42;label:"結束偵察機（需確認）";onTapped:overlayBridge.stopOverlay()}
                    GoldButton{width:parent.width;height:42;label:"小雷達透明度";onTapped:overlayBridge.cycleIconOpacity()}
                    Text{text:"點擊桌面小雷達返回主畫面。只讀大富貴資料。";color:"#aaa";font.pixelSize:13;width:parent.width;wrapMode:Text.Wrap}
                }
            }
            Column{
                id:mainPanel;visible:!win.settings;width:parent.width;height:Math.max(0,layout.height-48);spacing:7
                Column{id:market;width:parent.width;spacing:3
                    Repeater{model:(win.snapshot.market||"加權待核\n櫃買待核").split("\n")
                        Text{required property string modelData;width:market.width;text:modelData;color:win.marketColor(modelData);font.pixelSize:15;wrapMode:Text.Wrap}
                    }
                    Text{width:parent.width;text:win.snapshot.status||"等待巡邏";color:"#a99c87";font.pixelSize:12;elide:Text.ElideRight}
                }
                ListView{
                    id:list;width:parent.width;height:Math.max(40,mainPanel.height-market.height-footer.height-14);clip:true;spacing:4;model:win.rows()
                    delegate:Rectangle{
                        id:itemCard;required property var modelData
                        width:list.width;height:modelData.heading?(modelData.sector?24:28):modelData.confirmed?80:87
                        color:modelData.heading?"#30271d":(modelData.confirmed?win.selectedId===modelData.id:win.selectedCode===modelData.code&&win.selectedId<0)?"#38271c":"#1e1e1e"
                        border.color:modelData.heading?"#473923":(modelData.confirmed?win.selectedId===modelData.id:win.selectedCode===modelData.code&&win.selectedId<0)?win.gold:"#302c26";radius:3
                        Text{visible:!!modelData.heading;anchors.verticalCenter:parent.verticalCenter;anchors.left:parent.left;anchors.leftMargin:6;width:parent.width-12;text:modelData.label||"";elide:Text.ElideRight;color:win.gold;font.pixelSize:14}
                        Column{
                            visible:!modelData.heading;anchors.fill:parent;anchors.margins:6;spacing:4
                            Row{width:parent.width
                                Text{width:parent.width-86;text:(modelData.confirmed?(win.checkedId===modelData.id?"☑ ":"☐ "):"")+(modelData.code||"")+" "+(modelData.name||"");color:win.pale;font.pixelSize:17;elide:Text.ElideRight}
                                Text{width:86;text:(modelData.count||0)+"次"+(modelData.confirmed?"／"+(modelData.confirmedCount||1)+"確認":"");color:win.gold;font.pixelSize:13;horizontalAlignment:Text.AlignRight}
                            }
                            Row{width:parent.width
                                Text{width:parent.width-72;text:modelData.confirmed?((modelData.live?"":"歷史 ")+(modelData.direction===1?"偏多 ↑":modelData.direction===-1?"偏空 ↓":"方向待核")+" "+(modelData.price!=null?Number(modelData.price).toFixed(2):"待核")):((modelData.price!=null?Number(modelData.price).toFixed(2):"待核")+" "+(modelData.status||""));color:modelData.confirmed?(modelData.live?(modelData.direction===1?"#ef6558":"#42b77b"):"#aa9b84"):win.tone(modelData);font.pixelSize:14;elide:Text.ElideRight}
                                Text{width:72;text:modelData.confirmed?(modelData.time||""):Math.max(0,Math.ceil((modelData.expires||0)-win.clockSec))+"秒";color:win.pale;font.pixelSize:12;horizontalAlignment:Text.AlignRight}
                            }
                            Row{visible:!modelData.confirmed;width:parent.width;height:5;spacing:3
                                Repeater{model:5;Rectangle{required property int index;width:(list.width-24)/5;height:5;radius:2;color:index<(itemCard.modelData.stage||0)?win.tone(itemCard.modelData):"#403b33"}}
                            }
                            Text{width:parent.width;elide:Text.ElideRight;color:"#c9baa0";font.pixelSize:12;text:modelData.confirmed?((modelData.lots||0)+"張｜"+(modelData.angle!=null?Number(modelData.angle).toFixed(1)+"°":"盤口")):("成交 "+Math.min(3,modelData.trades||0)+"/3｜同向 "+(modelData.moves||0)+"/2")}
                        }
                        MouseArea{anchors.fill:parent;enabled:!modelData.heading;onClicked:win.select(modelData);onDoubleClicked:{win.select(modelData);if(modelData.confirmed)win.checkedId=modelData.id}}
                    }
                }
                Row{id:footer;width:parent.width;height:40;spacing:4
                    GoldButton{width:(parent.width-8)/3;height:40;label:"看圖驗證";available:win.checkedId>0;onTapped:overlayBridge.openHistory(win.checkedId,win.selectedCode,false)}
                    GoldButton{width:(parent.width-8)/3;height:40;label:"盤後複盤";onTapped:overlayBridge.openHistory(-1,"",false)}
                    GoldButton{width:(parent.width-8)/3;height:40;label:"三竹";available:win.checkedId>0;onTapped:overlayBridge.openHistory(win.checkedId,win.selectedCode,true)}
                }
            }
        }
    }
}
