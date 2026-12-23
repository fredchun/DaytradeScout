import QtQuick
import QtQuick.Window
import QtCore
Window {
    id: win
    width:360; height:640; visible:true; color:"#141414"
    title:"當沖偵察機 R"+Qt.application.version
    property var snapshot: ({})
    Settings { id: uiSettings; category: "Dashboard"; property real splitRatio: 0.55 }
    property real splitRatio: Math.max(0.2,Math.min(0.8,uiSettings.splitRatio))
    property string rawState:""
    property bool settings:false
    property bool filterAbsolute:false
    property string filterMessage:""
    function loadFilters(){
        var f={absolute:false,minPct:-10,maxPct:10,minLots:5000,minPrice:100,maxPrice:600,minAmplitude:4}
        if(Qt.platform.os==="android"){try{var saved=JSON.parse(overlayBridge.scanFilterJson());for(var k in f)if(saved[k]!==undefined)f[k]=saved[k]}catch(e){}}
        fillFilters(f)
    }
    function fillFilters(f){
        filterAbsolute=f.absolute;filterMinPct.text=String(f.minPct);filterMaxPct.text=String(f.maxPct);filterMinLots.text=String(f.minLots);filterMinPrice.text=String(f.minPrice);filterMaxPrice.text=String(f.maxPrice);filterAmplitude.text=String(f.minAmplitude);filterMessage=""
    }
    function useDfgPreset(pool){
        fillFilters(pool?{absolute:false,minPct:-10,maxPct:10,minLots:5000,minPrice:100,maxPrice:600,minAmplitude:4}:{absolute:true,minPct:.5,maxPct:7.5,minLots:0,minPrice:20,maxPrice:500,minAmplitude:1.5})
    }
    function applyFilters(){
        var values=[filterMinPct.text,filterMaxPct.text,filterMinLots.text,filterMinPrice.text,filterMaxPrice.text,filterAmplitude.text]
        for(var i=0;i<values.length;i++){if(values[i].trim()===""||!isFinite(Number(values[i]))){filterMessage="請輸入有效數值";return}}
        var lo=Number(values[0]),hi=Number(values[1]),lots=Number(values[2]),price=Number(values[3]),maxPrice=Number(values[4]),amp=Number(values[5])
        if(lo>hi||lo<(filterAbsolute?0:-100)||hi>1000||lots<0||lots>500000||lots!==Math.floor(lots)||price<0||maxPrice<0||(maxPrice>0&&maxPrice<price)||amp<0){filterMessage="請檢查幅度區間、張數與股價";return}
        var cfg={absolute:filterAbsolute,minPct:lo,maxPct:hi,minLots:lots,minPrice:price,maxPrice:maxPrice,minAmplitude:amp}
        if(!overlayBridge.setScanFilterJson(JSON.stringify(cfg))){filterMessage="設定儲存失敗";return}
        selectedCode="";selectedSymbol="";selectedId=-1;checkedId=-1;selectedAttack=false
        // Old live cards cannot be used after new settings: wait for the service's fresh snapshot.
        snapshot=({watchGroup:watchGroup,groupCount:snapshot.groupCount,source:snapshot.source,running:snapshot.running,status:"套用過濾｜等待重新巡邏"})
        settings=false
    }

    readonly property string watchGroup:snapshot.watchGroup||"雷達龍頭"
    function changeWatchGroup(group){if(group===watchGroup)return;selectedCode="";selectedSymbol="";selectedId=-1;checkedId=-1;selectedAttack=false;overlayBridge.setWatchGroup(group)}
    property string selectedCode:""
    property string selectedSymbol:""
    property real selectedId:-1
    property real checkedId:-1
    property bool selectedAttack:false
    property bool automaticObservation:true
    readonly property bool observationAvailable: /^[0-9]{4,6}(\.(TW|TWO))?$/.test(selectedSymbol)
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
    function rows(attack){
        var result=[],groups=Object.create(null),active=Object.create(null),chosen=Object.create(null)
        function add(r){var board=r.sector||"未分類";if(!groups[board])groups[board]=[];groups[board].push(r)}
        var pending=snapshot.pending||[],confirmed=snapshot.confirmed||[],tracking=snapshot.tracking||[]
        for(var i=0;i<pending.length;i++){var p=Object.assign({},pending[i]);active[p.code]=true;if(attack){p.confirmed=false;chosen[p.code]=p}}
        for(var j=0;j<confirmed.length;j++){var c=Object.assign({},confirmed[j]);if(c.live){active[c.code]=true;if(attack){c.confirmed=true;chosen[c.code]=c}}}
        if(!attack){
            for(var k=0;k<tracking.length;k++){var t=Object.assign({},tracking[k]);if(!active[t.code]){t.tracking=true;t.confirmed=false;chosen[t.code]=t}}
            for(var n=0;n<confirmed.length;n++){var h=Object.assign({},confirmed[n]);if(!active[h.code]&&chosen[h.code]&&!chosen[h.code].confirmed){h.confirmed=true;chosen[h.code]=h}}
        }
        Object.keys(chosen).forEach(function(code){add(chosen[code])})
        Object.keys(groups).sort().forEach(function(board){
            var a=groups[board];a.sort(function(x,y){return (y.count||0)-(x.count||0)||String(x.code).localeCompare(String(y.code))})
            result.push({heading:true,label:board+"｜"+a.length+"檔",sector:true})
            for(var z=0;z<a.length;z++)result.push(a[z])
        })
        return result
    }
    function tone(r){return r.tone==="up"?"#ef6558":r.tone==="down"?"#42b77b":r.tone==="wait"?"#e5a347":r.tone==="quiet"?"#999999":gold}
    function marketColor(s){return s.indexOf("待核")>=0?gold:s.indexOf(" -")>=0?"#42b77b":s.indexOf(" +")>=0?"#ef6558":pale}
    function select(r,attack){selectedCode=r.code;selectedSymbol=r.symbol||r.code||"";selectedId=r.id||-1;selectedAttack=attack;checkedId=-1}
    function isSelected(r,attack){
        if(r.heading || attack!==selectedAttack)return false
        return attack ? selectedCode===r.code : (r.confirmed?selectedId===r.id:selectedCode===r.code&&selectedId<0)
    }
    Component.onCompleted:if(Qt.platform.os==="android")Qt.callLater(function(){automaticObservation=overlayBridge.autoObservation();overlayBridge.startDashboard();refresh()})
    Timer{interval:1000;running:win.visible&&Qt.application.state===Qt.ApplicationActive;repeat:true;onTriggered:win.refresh()}
    component SectorList:ListView{
                    id:list;clip:true;spacing:4;property bool attackLayer:false;model:win.rows(attackLayer)
                    delegate:Rectangle{
                        id:itemCard;required property var modelData
                        width:list.width;height:modelData.heading?(modelData.sector?24:28):modelData.confirmed?80:modelData.tracking?62:87
                        color:modelData.heading?"#30271d":win.isSelected(modelData,list.attackLayer)?"#38271c":"#1e1e1e"
                        border.color:modelData.heading?"#473923":win.isSelected(modelData,list.attackLayer)?win.gold:"#302c26";radius:3
                        Text{visible:!!modelData.heading;anchors.verticalCenter:parent.verticalCenter;anchors.left:parent.left;anchors.leftMargin:6;width:parent.width-12;text:modelData.label||"";elide:Text.ElideRight;color:win.gold;font.pixelSize:14}
                        Column{
                            visible:!modelData.heading;anchors.fill:parent;anchors.margins:6;spacing:4
                            Row{width:parent.width
                                Text{width:parent.width-86;text:(modelData.confirmed?(win.checkedId===modelData.id?"☑ ":"☐ "):"")+(modelData.code||"")+" "+(modelData.name||"");color:win.pale;font.pixelSize:17;elide:Text.ElideRight}
                                Text{width:86;text:(modelData.count||0)+"次"+(modelData.confirmed?"／"+(modelData.confirmedCount||1)+"確認":"");color:win.gold;font.pixelSize:13;horizontalAlignment:Text.AlignRight}
                            }
                            Row{width:parent.width
                                Text{width:parent.width-72;text:modelData.confirmed?((modelData.live?"":"歷史 ")+(modelData.direction===1?"偏多 ↑":modelData.direction===-1?"偏空 ↓":"方向待核")+" "+(modelData.price!=null?Number(modelData.price).toFixed(2):"待核")):(modelData.tracking?(modelData.price!=null&&modelData.change_pct!=null?Number(modelData.price).toFixed(2)+"  "+(Number(modelData.change_pct)>=0?"+":"")+Number(modelData.change_pct).toFixed(2)+"%":(modelData.status||"追蹤")):((modelData.price!=null?Number(modelData.price).toFixed(2):"待核")+" "+(modelData.status||"")));color:modelData.confirmed?(modelData.live?(modelData.direction===1?"#ef6558":"#42b77b"):"#aa9b84"):win.tone(modelData);font.pixelSize:14;elide:Text.ElideRight}
                                Text{width:72;text:modelData.confirmed?(modelData.time||""):modelData.tracking?(modelData.angle!=null?Number(modelData.angle).toFixed(1)+"°":""):Math.max(0,Math.ceil((modelData.expires||0)-win.clockSec))+"秒";color:win.pale;font.pixelSize:12;horizontalAlignment:Text.AlignRight}
                            }
                            Row{visible:!modelData.confirmed&&!modelData.tracking;width:parent.width;height:5;spacing:3
                                Repeater{model:5;Rectangle{required property int index;width:(list.width-24)/5;height:5;radius:2;color:index<(itemCard.modelData.stage||0)?win.tone(itemCard.modelData):"#403b33"}}
                            }
                            Text{width:parent.width;elide:Text.ElideRight;color:"#c9baa0";font.pixelSize:12;text:modelData.confirmed?((modelData.lots||0)+"張｜"+(modelData.angle!=null?Number(modelData.angle).toFixed(1)+"°":"盤口")):modelData.tracking?((modelData.lots!=null?modelData.lots+"張｜":"")+(modelData.shape||modelData.status||"追蹤")):("成交 "+Math.min(3,modelData.trades||0)+"/3｜同向 "+(modelData.moves||0)+"/2")}
                        }
                        MouseArea{anchors.fill:parent;enabled:!modelData.heading;onClicked:win.select(modelData,list.attackLayer);onDoubleClicked:{win.select(modelData,list.attackLayer);if(modelData.confirmed)win.checkedId=modelData.id}}
                    }
                }
    component FilterField:Column{
        id:field
        property string label:""
        property int step:0
        function bump(delta){var v=Number(editor.text);if(!isFinite(v))v=0;editor.text=String(Math.max(0,Math.min(500000,Math.round(v+delta))))}

        property alias text:editor.text
        spacing:3
        height:59
        Text{width:parent.width;text:parent.label;color:win.gold;font.pixelSize:13;elide:Text.ElideRight}
        Rectangle{
            width:parent.width;height:36;radius:4;color:"#24201b";border.color:editor.activeFocus?win.gold:"#78603e"
            GoldButton{id:minusStep;visible:field.step>0;anchors.left:parent.left;anchors.verticalCenter:parent.verticalCenter;width:field.step>0?28:0;height:32;label:"−";onTapped:field.bump(-field.step)}
            GoldButton{id:plusStep;visible:field.step>0;anchors.right:parent.right;anchors.verticalCenter:parent.verticalCenter;width:field.step>0?28:0;height:32;label:"+";onTapped:field.bump(field.step)}
            TextInput{
                id:editor;anchors.left:minusStep.right;anchors.right:plusStep.left;anchors.top:parent.top;anchors.bottom:parent.bottom;anchors.margins:5;color:win.pale;font.pixelSize:16
                clip:true;selectByMouse:true;inputMethodHints:Qt.ImhFormattedNumbersOnly
                verticalAlignment:TextInput.AlignVCenter;horizontalAlignment:TextInput.AlignRight
            }
        }
    }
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
                GoldButton{width:44;height:36;label:win.settings?"×":"⚙";onTapped:{win.settings=!win.settings;if(win.settings)win.loadFilters()}}
            }
            Flickable{
                visible:win.settings;width:parent.width;height:Math.max(0,layout.height-48);contentHeight:settingsColumn.height;clip:true
                Column{id:settingsColumn;width:parent.width;spacing:9
                    Text{text:"巡邏標的過濾";color:win.gold;font.pixelSize:18;width:parent.width}
                    Row{width:parent.width;height:34;spacing:4
                        GoldButton{width:(parent.width-4)/2;height:34;label:"大富貴共用";onTapped:win.useDfgPreset(true)}
                        GoldButton{width:(parent.width-4)/2;height:34;label:"大富貴雷達";onTapped:win.useDfgPreset(false)}
                    }
                    Row{width:parent.width;spacing:8
                        FilterField{id:filterMinPrice;width:(parent.width-8)/2;label:"價格下限（元）";text:"100"}
                        FilterField{id:filterMaxPrice;width:(parent.width-8)/2;label:"價格上限（元）";text:"600"}
                    }
                    Row{width:parent.width;spacing:8
                        FilterField{id:filterMinLots;width:(parent.width-8)/2;label:"量下限（張）";text:"5000";step:500}
                        FilterField{id:filterAmplitude;width:(parent.width-8)/2;label:"振幅下限（%）";text:"4"}
                    }

                    Row{
                        width:parent.width;height:34;spacing:4
                        GoldButton{width:(parent.width-4)/2;height:34;label:"雙向幅度";color:win.filterAbsolute?"#542c32":"#24201b";border.width:win.filterAbsolute?2:1;onTapped:win.filterAbsolute=true}
                        GoldButton{width:(parent.width-4)/2;height:34;label:"正負漲跌區間";color:!win.filterAbsolute?"#542c32":"#24201b";border.width:!win.filterAbsolute?2:1;onTapped:win.filterAbsolute=false}
                    }
                    Row{
                        width:parent.width;spacing:8
                        FilterField{id:filterMinPct;width:(parent.width-8)/2;label:win.filterAbsolute?"幅度下限%":"漲跌下限%";text:"-10"}
                        FilterField{id:filterMaxPct;width:(parent.width-8)/2;label:win.filterAbsolute?"幅度上限%":"漲跌上限%";text:"10"}
                    }
                    Text{width:parent.width;text:"張數0＝原分時門檻（1000／3000張），價格上限及振幅0＝不限。";color:"#aaa";font.pixelSize:12;wrapMode:Text.Wrap}
                    Text{visible:win.filterMessage!=="";width:parent.width;text:win.filterMessage;color:"#ef6558";font.pixelSize:13;wrapMode:Text.Wrap}
                    GoldButton{width:parent.width;height:40;label:"儲存並重新巡邏";color:"#542c32";border.width:2;onTapped:win.applyFilters()}
                    Rectangle{width:parent.width;height:1;color:"#78603e"}
                    Text{text:dbStatus;color:win.pale;font.pixelSize:14;width:parent.width;wrapMode:Text.Wrap}
                    GoldButton{width:parent.width;height:42;label:"縮小為桌面小雷達";onTapped:overlayBridge.openOverlay()}
                    GoldButton{width:parent.width;height:42;label:"啟動主畫面巡邏";onTapped:overlayBridge.startDashboard()}
                    GoldButton{width:parent.width;height:42;label:"共用 SQL 資料授權";onTapped:overlayBridge.openDataAccess()}
                    GoldButton{width:parent.width;height:42;label:"成交量來源："+(win.snapshot.source||"PChome");onTapped:overlayBridge.setSource(win.snapshot.source==="Yahoo"?"PChome":"Yahoo")}
                    GoldButton{width:parent.width;height:42;label:win.automaticObservation?"手動模式：關（全自動）":"手動模式：開（停止自動）";onTapped:{win.automaticObservation=!win.automaticObservation;overlayBridge.setAutoObservation(win.automaticObservation)}}
                    GoldButton{width:parent.width;height:42;label:"結束偵察機（需確認）";onTapped:overlayBridge.stopOverlay()}
                    GoldButton{width:parent.width;height:42;label:"小雷達透明度";onTapped:overlayBridge.cycleIconOpacity()}
                    Text{text:"點擊桌面小雷達返回主畫面。只讀大富貴資料。";color:"#aaa";font.pixelSize:13;width:parent.width;wrapMode:Text.Wrap}
                }
            }
            Column{
                id:mainPanel;visible:!win.settings;width:parent.width;height:Math.max(0,layout.height-48);spacing:7
                Column{id:market;width:parent.width;spacing:3
                    Row{width:parent.width;height:34;spacing:4
                        Repeater{model:[{name:"雷達龍頭",label:"① 龍頭"},{name:"外資買超50",label:"② 外資買"},{name:"外資賣超50",label:"③ 外資賣"}]
                            GoldButton{required property var modelData;width:(market.width-8)/3;height:34;label:modelData.label;color:win.watchGroup===modelData.name?"#542c32":"#24201b";border.color:win.watchGroup===modelData.name?win.gold:"#78603e";border.width:win.watchGroup===modelData.name?2:1;onTapped:win.changeWatchGroup(modelData.name)}
                        }
                    }
                    Repeater{model:(win.snapshot.market||"加權待核\n櫃買待核").split("\n")
                        Text{required property string modelData;width:market.width;text:modelData;color:win.marketColor(modelData);font.pixelSize:15;wrapMode:Text.Wrap}
                    }
                    Text{width:parent.width;text:(win.snapshot.validCount>=0?("有效 "+win.snapshot.validCount+"/"+win.snapshot.groupCount+"｜"):"")+(win.snapshot.status||"等待巡邏");color:"#a99c87";font.pixelSize:12;elide:Text.ElideRight}
                }
                Item {
                    id:splitArea;width:parent.width;height:Math.max(0,mainPanel.height-market.height-footer.height-14)
                    property real usable:Math.max(0,height-66)
                    Text{id:trackTitle;anchors.top:parent.top;width:parent.width;height:23;text:"拐點追蹤｜120秒｜"+(win.snapshot.eligibleCount>=0?("符合 "+win.snapshot.eligibleCount+"/"+win.snapshot.groupCount+"檔"):(win.snapshot.groupCount>=0?win.snapshot.groupCount+"檔待篩選":"待讀取"));color:win.gold;font.pixelSize:15}
                    SectorList{id:trackingList;anchors.top:trackTitle.bottom;width:parent.width;height:splitArea.usable*win.splitRatio}
                    Rectangle{
                        id:handle;anchors.top:trackingList.bottom;width:parent.width;height:20;color:"#30271d";radius:3
                        Rectangle{anchors.centerIn:parent;width:parent.width*.35;height:3;color:win.gold;radius:2}
                        MouseArea{anchors.fill:parent;preventStealing:true
                            onPositionChanged:function(mouse){if(pressed&&splitArea.usable>0){var pos=mapToItem(splitArea,mouse.x,mouse.y);win.splitRatio=Math.max(.2,Math.min(.8,(pos.y-23-10)/splitArea.usable))}}
                            onReleased:uiSettings.splitRatio=win.splitRatio
                        }
                    }
                    Text{id:attackTitle;anchors.top:handle.bottom;width:parent.width;height:23;text:"攻擊核驗｜15秒"+(win.automaticObservation?"｜自動觀盤":"｜手動觀盤");color:win.gold;font.pixelSize:15}
                    SectorList{anchors.top:attackTitle.bottom;width:parent.width;height:splitArea.usable*(1-win.splitRatio);attackLayer:true}
                }
                Row{id:footer;width:parent.width;height:40;spacing:4
                    GoldButton{width:(parent.width-8)/3;height:40;label:"大富貴";available:win.observationAvailable;onTapped:overlayBridge.openObservation(win.selectedSymbol)}
                    GoldButton{width:(parent.width-8)/3;height:40;label:"盤後複盤";onTapped:overlayBridge.openReview(win.selectedId,win.selectedSymbol)}
                    GoldButton{width:(parent.width-8)/3;height:40;label:"三竹";available:win.checkedId>0;onTapped:overlayBridge.openHistory(win.checkedId,win.selectedCode,true)}
                }
            }
        }
    }
}
