package org.fred.daytradescout;
import android.content.*;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

final class FloatingWindow {
    private final Context context;
    private final Runnable stop;
    private final WindowManager wm;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private LinearLayout root,body,header;
    private TextView clock,mini,badgeView,listTitle,emptyView,chartButton,mtkButton,summaryText;private ListView turnList;private TurnAdapter turnAdapter;private LinearLayout options;
    private static final class Turn {
        final long id,confirmed,lots,observed;final String code,name;final double angle,referencePrice;final boolean verified;final int direction,researchDirection;
        Turn(long id,String code,String name,double angle,long confirmed,long lots,boolean verified,long observed,double referencePrice,int direction,int researchDirection){
            this.id=id;this.code=code;this.name=name;this.angle=angle;this.confirmed=confirmed;this.lots=lots;this.verified=verified;this.observed=observed;this.referencePrice=referencePrice;this.direction=direction;this.researchDirection=researchDirection;
        }
    }
    private final java.util.ArrayList<Turn> recentTurns=new java.util.ArrayList<>();
    private Turn selectedTurn;private long confirmedId=-1,lastTapId=-1,lastTapMs=0;private final java.util.HashMap<String,Integer> counts=new java.util.HashMap<>();private boolean explicitSelection=false;
    private String turnDay="";
    private String patrolSummary,patrolMarket,patrolStatus;
    private FrameLayout idleFrame;
    private ScoutStatus.Snapshot latestSnapshot;
    private java.util.Set<Long> activeIds=new java.util.HashSet<>();
    private final java.util.ArrayList<org.json.JSONObject> pendingRows=new java.util.ArrayList<>();
    private java.util.Map<String,Integer> scoutCounts=new java.util.HashMap<>();
    private java.util.Map<String,String> sectors=new java.util.HashMap<>();
    void setMetadata(java.util.Map<String,Integer> counts,java.util.Map<String,String> boards){scoutCounts=counts;sectors=boards;publishDashboard();}
    void setPending(java.util.List<String> rows){pendingRows.clear();for(String row:rows)try{pendingRows.add(new org.json.JSONObject(row));}catch(Exception ignored){}pendingRows.sort((x,y)->{int k=x.optString("sector").compareTo(y.optString("sector"));if(k==0)k=Integer.compare(y.optInt("count"),x.optInt("count"));return k!=0?k:x.optString("code").compareTo(y.optString("code"));});if(attached)renderTurns(true);publishDashboard();}
    private static String boardLabel(String raw){
        String s=raw==null?"":raw.trim();
        if(s.startsWith("官方｜"))s=s.substring(3).replaceFirst(" \\([0-9]{2}\\)$","");
        return s.isEmpty()?"未分類":s;
    }
    private static final class BoardHeader{
        final String board;int pending,confirmed;
        BoardHeader(String board){this.board=board;}
    }
    private final java.util.ArrayList<Object> displayRows=new java.util.ArrayList<>();
    private String boardOf(Object row){
        if(row instanceof Turn)return boardLabel(sectors.getOrDefault(codeOnly(((Turn)row).code),"未分類"));
        return boardLabel(((org.json.JSONObject)row).optString("sector"));
    }
    private String rowCode(Object row){return row instanceof Turn?codeOnly(((Turn)row).code):((org.json.JSONObject)row).optString("code");}
    private int rowCount(Object row){return scoutCounts.getOrDefault(rowCode(row),row instanceof Turn?counts.getOrDefault(((Turn)row).code,1):((org.json.JSONObject)row).optInt("count"));}
    private String rowKey(Object row){
        if(row instanceof BoardHeader)return "B:"+((BoardHeader)row).board;
        if(row instanceof Turn)return "C:"+((Turn)row).id;
        return "P:"+rowCode(row);
    }
    private void rebuildBoardRows(){
        java.util.TreeMap<String,java.util.ArrayList<Object>> groups=new java.util.TreeMap<>();
        for(org.json.JSONObject p:pendingRows)groups.computeIfAbsent(boardOf(p),k->new java.util.ArrayList<>()).add(p);
        for(Turn t:recentTurns)groups.computeIfAbsent(boardOf(t),k->new java.util.ArrayList<>()).add(t);
        displayRows.clear();
        for(java.util.Map.Entry<String,java.util.ArrayList<Object>> entry:groups.entrySet()){
            java.util.ArrayList<Object> rows=entry.getValue();
            rows.sort((x,y)->{
                int c=Integer.compare(rowCount(y),rowCount(x));if(c!=0)return c;
                c=rowCode(x).compareTo(rowCode(y));if(c!=0)return c;
                if(x instanceof Turn&&y instanceof Turn)return Long.compare(((Turn)y).confirmed,((Turn)x).confirmed);
                return Boolean.compare(x instanceof Turn,y instanceof Turn);
            });
            BoardHeader head=new BoardHeader(entry.getKey());
            for(Object row:rows){if(row instanceof Turn)head.confirmed++;else head.pending++;}
            displayRows.add(head);displayRows.addAll(rows);
        }
    }
    private String codeOnly(String s){int i=s.indexOf('.');return i<0?s:s.substring(0,i);}
    private void publishDashboard(){
        try{org.json.JSONArray pending=new org.json.JSONArray(),confirmed=new org.json.JSONArray();for(org.json.JSONObject p:pendingRows){org.json.JSONObject copy=new org.json.JSONObject(p.toString());copy.put("sector",boardLabel(p.optString("sector")));pending.put(copy);}
            for(Turn t:recentTurns){String code=codeOnly(t.code);confirmed.put(new org.json.JSONObject().put("id",t.id).put("code",code).put("symbol",t.code).put("name",t.name).put("sector",boardLabel(sectors.getOrDefault(code,"未分類"))).put("count",scoutCounts.getOrDefault(code,0)).put("confirmedCount",counts.getOrDefault(t.code,1)).put("price",Double.isFinite(t.referencePrice)?t.referencePrice:org.json.JSONObject.NULL).put("time",dateText(t.confirmed,"HH:mm:ss")).put("lots",t.lots).put("angle",Double.isFinite(t.angle)?t.angle:org.json.JSONObject.NULL).put("direction",t.direction).put("live",activeIds.contains(t.id)));}
            ScoutService.setDashboardJson(new org.json.JSONObject().put("running",true).put("market",patrolMarket==null?"加權待核\n櫃買待核":patrolMarket).put("status",patrolStatus==null?"":patrolStatus).put("source",ScoutPatrol.selectedSource(context)).put("pending",pending).put("confirmed",confirmed).put("active",activeIds.size()).toString());
        }catch(Exception ignored){}
    }
    void setDashboardVisible(boolean visible){if(root==null)return;if(visible&&!collapsed)setCollapsed(true);root.setVisibility(visible?View.GONE:View.VISIBLE);if(!visible){clamp();update();}}
    private int tone(org.json.JSONObject p){switch(p.optString("tone")){case "up":return 0xffef6558;case "down":return 0xff42b77b;case "wait":return 0xffe5a347;case "quiet":return 0xffa0a0a0;default:return gold;}}
    private View pendingRow(org.json.JSONObject p){int color=tone(p);LinearLayout row=new LinearLayout(context);row.setOrientation(LinearLayout.VERTICAL);row.setPadding(dp(4),dp(4),dp(4),dp(4));row.setBackgroundColor(0xff181818);
        row.setTag(rowKey(p));LinearLayout top=new LinearLayout(context);TextView n=text(p.optString("code")+" "+p.optString("name"),15,pale);n.setSingleLine(true);n.setEllipsize(android.text.TextUtils.TruncateAt.END);top.addView(n,new LinearLayout.LayoutParams(0,dp(22),1));top.addView(text(p.optInt("count")+"次",13,gold));row.addView(top);
        LinearLayout sub=new LinearLayout(context);TextView status=text(p.optString("price")+" "+p.optString("status"),12,color);status.setSingleLine(true);status.setEllipsize(android.text.TextUtils.TruncateAt.END);sub.addView(status,new LinearLayout.LayoutParams(0,dp(19),1));long remain=Math.max(0,p.optLong("expires")-System.currentTimeMillis()/1000);sub.addView(text(remain+"秒",12,pale));row.addView(sub);
        LinearLayout bars=new LinearLayout(context);for(int i=0;i<5;i++){View v=new View(context);v.setBackgroundColor(i<p.optInt("stage")?color:0xff403b33);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(4),1);lp.setMargins(dp(1),0,dp(1),0);bars.addView(v,lp);}row.addView(bars);
        TextView details=text("成交 "+Math.min(3,p.optInt("trades"))+"/3｜同向 "+p.optInt("moves")+"/2",11,0xffc9baa0);details.setSingleLine(true);details.setEllipsize(android.text.TextUtils.TruncateAt.END);row.addView(details);return row;
    }
    void setActive(java.util.Set<Long> ids){if(!ScoutStatus.alertHours(System.currentTimeMillis()))ids=java.util.Collections.emptySet();if(activeIds.equals(ids))return;activeIds=new java.util.HashSet<>(ids);if(attached){refreshStatus();renderTurns(true);}publishDashboard();}
    private ScoutStatus current=ScoutStatus.resolve(System.currentTimeMillis(),null);
    private ImageView idleIcon;
    private WindowManager.LayoutParams params;
    private boolean attached=false,collapsed=false;
    private int opacity=255;
    private LinearLayout exitConfirm;
    private final int gold=0xffd6b77c, pale=0xffe8dfcf;
    private final Runnable ticker=new Runnable(){public void run(){
        if(!attached)return;
        refreshStatus();
        if(!collapsed){
            SimpleDateFormat taipeiClock=new SimpleDateFormat("HH:mm:ss",Locale.TAIWAN);
            taipeiClock.setTimeZone(TimeZone.getTimeZone("Asia/Taipei"));
            clock.setText(taipeiClock.format(new Date()));
        }
        handler.postDelayed(this,collapsed?5000:1000);
    }};
    FloatingWindow(Context c,Runnable s){context=c;stop=s;wm=(WindowManager)c.getSystemService(Context.WINDOW_SERVICE);}
    private int dp(float n){return Math.round(n*context.getResources().getDisplayMetrics().density);}
    private TextView text(String value,int size,int color){
        TextView t=new TextView(context);t.setText(value);t.setTextSize(size);t.setTextColor(color);
        t.setGravity(Gravity.CENTER_VERTICAL);t.setIncludeFontPadding(false);return t;
    }
    private void background(){
        GradientDrawable bg=new GradientDrawable();
        int edge=gold,alpha=130;
        bg.setColor(Color.argb(collapsed?alpha:opacity,15,15,15));
        bg.setCornerRadius(dp(collapsed?12:5));
        bg.setStroke(dp(1),edge);
        root.setBackground(bg);
    }
    private TextView control(String label,Runnable action){
        TextView t=text(label,13,gold);t.setGravity(Gravity.CENTER);t.setMinHeight(dp(32));
        t.setPadding(dp(4),0,dp(4),0);t.setOnClickListener(v->action.run());return t;
    }
    private void line(String value){
        TextView t=text(value,12,pale);t.setPadding(0,dp(3),0,dp(3));body.addView(t,new LinearLayout.LayoutParams(-1,-2));
    }
    void show(){
        if(attached)return;
        root=new LinearLayout(context);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(dp(8),dp(4),dp(8),dp(4));background();
        idleIcon=new ImageView(context);
        idleIcon.setImageResource(R.mipmap.scout_icon);idleIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        idleIcon.setAlpha(0.72f);idleIcon.setContentDescription("展開當沖偵察機");
        idleFrame=new FrameLayout(context);
        idleFrame.addView(idleIcon,new FrameLayout.LayoutParams(dp(42),dp(42),Gravity.CENTER));
        badgeView=text("",10,Color.WHITE);badgeView.setGravity(Gravity.CENTER);
        badgeView.setMinWidth(dp(16));badgeView.setPadding(dp(2),0,dp(2),0);
        badgeView.setVisibility(View.GONE);
        idleFrame.addView(badgeView,new FrameLayout.LayoutParams(-2,dp(17),Gravity.TOP|Gravity.RIGHT));
        root.addView(idleFrame,new LinearLayout.LayoutParams(dp(42),dp(42)));
        header=new LinearLayout(context);header.setGravity(Gravity.CENTER_VERTICAL);
        listTitle=text("拐點清單",16,gold);header.addView(listTitle,new LinearLayout.LayoutParams(0,dp(40),1));
        clock=text("",11,pale);header.addView(clock,new LinearLayout.LayoutParams(-2,dp(34)));
        mini=control("－",this::toggle);header.addView(mini,new LinearLayout.LayoutParams(dp(34),dp(34)));
        header.addView(control("×",this::requestStop),new LinearLayout.LayoutParams(dp(34),dp(34)));root.addView(header);
        body=new LinearLayout(context);body.setOrientation(LinearLayout.VERTICAL);
        summaryText=text("加權待核\n櫃買待核",12,gold);summaryText.setMaxLines(3);summaryText.setEllipsize(android.text.TextUtils.TruncateAt.END);body.addView(summaryText,new LinearLayout.LayoutParams(-1,-2));
        turnList=new ListView(context);turnList.setDivider(new android.graphics.drawable.ColorDrawable(0xff352d21));turnList.setDividerHeight(dp(1));
        turnList.setCacheColorHint(Color.TRANSPARENT);turnList.setVerticalScrollBarEnabled(true);turnList.setSelector(android.R.color.transparent);
        turnAdapter=new TurnAdapter();turnList.setAdapter(turnAdapter);
        turnList.setOnItemClickListener((parent,view,pos,id)->chooseTurn(pos));
        body.addView(turnList,new LinearLayout.LayoutParams(-1,dp(320)));
        emptyView=text("尚無已確認攻擊",15,pale);emptyView.setGravity(Gravity.CENTER);body.addView(emptyView,new LinearLayout.LayoutParams(-1,dp(52)));
        LinearLayout footer=new LinearLayout(context);
        chartButton=control("看圖驗證",this::launchHistory);chartButton.setTextSize(17);
        footer.addView(chartButton,new LinearLayout.LayoutParams(0,dp(44),1));
        // Historical review is independent of live patrol and confirmed turn selection.
        TextView reviewButton=control("盤後複盤",this::launchAllHistory);reviewButton.setTextSize(17);
        footer.addView(reviewButton,new LinearLayout.LayoutParams(0,dp(44),1));
        mtkButton=control("三竹",this::launchMtk);mtkButton.setTextSize(17);footer.addView(mtkButton,new LinearLayout.LayoutParams(0,dp(44),1));body.addView(footer);
        options=new LinearLayout(context);options.setOrientation(LinearLayout.VERTICAL);options.setVisibility(View.GONE);
        options.addView(control("成交量來源切換",this::toggleVolumeSource),new LinearLayout.LayoutParams(-1,dp(36)));
        options.addView(control("透明度",this::cycleOpacity),new LinearLayout.LayoutParams(-1,dp(36)));
        options.addView(control("所有歷史／巡邏紀錄",this::launchAllHistory),new LinearLayout.LayoutParams(-1,dp(36)));
        options.addView(control("返回拐點清單",()->options.setVisibility(View.GONE)),new LinearLayout.LayoutParams(-1,dp(36)));
        body.addView(options);
        exitConfirm=new LinearLayout(context);exitConfirm.setOrientation(LinearLayout.VERTICAL);
        exitConfirm.setPadding(dp(5),dp(7),dp(5),dp(5));
        TextView ask=text("確定結束當沖偵察機？\n結束後將停止背景巡邏。",13,gold);
        exitConfirm.addView(ask,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout choices=new LinearLayout(context);
        choices.addView(control("取消",()->exitConfirm.setVisibility(View.GONE)),new LinearLayout.LayoutParams(0,dp(40),1));
        TextView confirm=control("確定結束",()->{exitConfirm.setVisibility(View.GONE);stop.run();});
        confirm.setTextColor(0xffff8877);
        choices.addView(confirm,new LinearLayout.LayoutParams(0,dp(40),1));exitConfirm.addView(choices);
        exitConfirm.setVisibility(View.GONE);body.addView(exitConfirm);
        root.addView(body);
        int screen=context.getResources().getDisplayMetrics().widthPixels;
        params=new WindowManager.LayoutParams(Math.min(dp(350),Math.max(dp(140),screen-dp(20))),WindowManager.LayoutParams.WRAP_CONTENT,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,PixelFormat.TRANSLUCENT);
        params.gravity=Gravity.TOP|Gravity.LEFT;params.x=Math.max(0,screen-params.width-dp(8));params.y=dp(100);
        installDrag(listTitle,false);installDrag(idleFrame,true);listTitle.setOnClickListener(v->options.setVisibility(options.getVisibility()==View.VISIBLE?View.GONE:View.VISIBLE));restoreToday();renderTurns(false);
        setCollapsed(true);
        wm.addView(root,params);attached=true;ticker.run();
    }
    private void installDrag(View view,boolean expandOnTap){
        view.setOnClickListener(v->{if(expandOnTap)setCollapsed(false);});
        view.setOnTouchListener(new View.OnTouchListener(){
            float x,y;int px,py;boolean dragged;
            final int slop=ViewConfiguration.get(context).getScaledTouchSlop();
            public boolean onTouch(View v,MotionEvent e){
                switch(e.getActionMasked()){
                    case MotionEvent.ACTION_DOWN:
                        x=e.getRawX();y=e.getRawY();px=params.x;py=params.y;dragged=false;return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx=e.getRawX()-x,dy=e.getRawY()-y;
                        if(!dragged && Math.hypot(dx,dy)>slop)dragged=true;
                        if(dragged){params.x=px+Math.round(dx);params.y=py+Math.round(dy);clamp();update();}
                        return true;
                    case MotionEvent.ACTION_UP:
                        if(!dragged)v.performClick();
                        return true;
                    case MotionEvent.ACTION_CANCEL:return true;
                    default:return false;
                }
            }
        });
    }
    // Only the user can collapse the overlay; no idle timer.
    void requestStop(){
        if(!attached)return;
        setCollapsed(false);
        exitConfirm.setVisibility(View.VISIBLE);
    }
    private void clamp(){
        int w=context.getResources().getDisplayMetrics().widthPixels,h=context.getResources().getDisplayMetrics().heightPixels;
        params.x=Math.max(dp(4),Math.min(params.x,Math.max(dp(4),w-params.width-dp(4))));
        params.y=Math.max(0,Math.min(params.y,Math.max(0,h-dp(65)-(collapsed?dp(48):Math.max(dp(140),root.getHeight())))));
    }
    private void update(){if(attached)try{wm.updateViewLayout(root,params);}catch(RuntimeException ignored){}}
    private void toggle(){setCollapsed(!collapsed);}
    private void setCollapsed(boolean value){
        if(collapsed==value)return;
        int screen=context.getResources().getDisplayMetrics().widthPixels;
        boolean right=params.x+params.width/2>screen/2;
        int oldRight=params.x+params.width;
        collapsed=value;
        if(collapsed&&exitConfirm!=null)exitConfirm.setVisibility(View.GONE);if(collapsed&&options!=null)options.setVisibility(View.GONE);
        root.setPadding(dp(collapsed?3:8),dp(collapsed?3:4),dp(collapsed?3:8),dp(collapsed?3:4));
        idleFrame.setVisibility(collapsed?View.VISIBLE:View.GONE);
        header.setVisibility(collapsed?View.GONE:View.VISIBLE);
        body.setVisibility(collapsed?View.GONE:View.VISIBLE);
        params.width=collapsed?dp(48):Math.min(dp(350),Math.max(dp(140),screen-dp(20)));
        params.height=collapsed?dp(48):WindowManager.LayoutParams.WRAP_CONTENT;
        if(right)params.x=oldRight-params.width;
        background();clamp();update();
        handler.removeCallbacks(ticker);
        if(attached)ticker.run();
    }
    private String dateText(long seconds,String pattern){
        SimpleDateFormat df=new SimpleDateFormat(pattern,Locale.TAIWAN);df.setTimeZone(TimeZone.getTimeZone("Asia/Taipei"));return df.format(new Date(seconds*1000));
    }
    private void sortTurns(){
        recentTurns.sort((a,b)->{int c=Long.compare(b.confirmed,a.confirmed);if(c==0)c=a.code.compareTo(b.code);return c!=0?c:Long.compare(b.id,a.id);});
        counts.clear();for(Turn t:recentTurns)counts.put(t.code,counts.getOrDefault(t.code,0)+1);
    }
    private void restoreToday(){
        long now=System.currentTimeMillis()/1000L;turnDay=dateText(now,"yyyy-MM-dd");
        long start=java.time.LocalDate.parse(turnDay).atStartOfDay(java.time.ZoneId.of("Asia/Taipei")).toEpochSecond();
        java.util.HashMap<String,String> names=new java.util.HashMap<>();
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase("/storage/emulated/0/Documents/DaFuGui/DaFuGui_Mobile.sqlite",null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
            android.database.Cursor c=db.rawQuery("SELECT code,name FROM stocks",null)){
            while(c.moveToNext())names.put(c.getString(0),c.getString(1));
        }catch(Exception ignored){}
        java.io.File file=context.getDatabasePath("history_lab.sqlite3");if(!file.isFile())return;
        try(android.database.sqlite.SQLiteDatabase db=android.database.sqlite.SQLiteDatabase.openDatabase(file.getPath(),null,android.database.sqlite.SQLiteDatabase.OPEN_READONLY);
            android.database.Cursor c=db.rawQuery("SELECT id,symbol,event_ts,payload FROM events WHERE kind='ATTACK' AND event_ts>=? AND event_ts<?",new String[]{Long.toString(start),Long.toString(start+86400)})){
            while(c.moveToNext()){
                try{
                    String code=c.getString(1);org.json.JSONObject payload=new org.json.JSONObject(c.getString(3));org.json.JSONObject m=payload.optJSONObject("metrics");if(m==null)continue;
                    double angle=m.optDouble("stock_angle",Double.NaN);long confirmed=m.optLong("confirmed_ts",c.getLong(2));
                    if(confirmed<start||confirmed>=start+86400||!m.optBoolean("alert_allowed",true)||!ScoutStatus.alertHours(confirmed*1000L))continue;
                    String name=m.optString("stock_name",names.getOrDefault(code.split("\\.",2)[0],""));
                    long observed=c.getLong(2),latest=Long.MIN_VALUE;double referencePrice=Double.NaN;
                    org.json.JSONArray stock=payload.optJSONArray("stock");
                    if(stock!=null)for(int k=0;k<stock.length();k++){
                        org.json.JSONObject bar=stock.optJSONObject(k);if(bar==null)continue;
                        long t=bar.optLong("t",0);double price=bar.optDouble("c",Double.NaN);
                        if(t>0&&t+60<=observed&&t>latest&&Double.isFinite(price)&&price>0){latest=t;referencePrice=price;}
                    }
                    double frozen=m.optDouble("reference_price",Double.NaN);if(Double.isFinite(frozen)&&frozen>0)referencePrice=frozen;
                    int direction=m.optInt("direction",0);if(direction==0)direction=payload.optInt("direction",0);
                    org.json.JSONObject research=m.optJSONObject("direction_research");
                    recentTurns.add(new Turn(c.getLong(0),code,name,angle,confirmed,m.optLong("quote_lots"),m.optBoolean("volume_unit_verified"),observed,referencePrice,direction,research==null?2:research.optInt("research_direction",0)));
                }catch(Exception ignored){}
            }
        }catch(Exception ignored){}
        sortTurns();publishDashboard();
    }
    void showTurn(long id,String code,String name,double angle,long confirmed,long lots,boolean volumeVerified,long observed,double referencePrice,int direction,int researchDirection){
        if(!attached||!ScoutStatus.alertHours(System.currentTimeMillis())||!ScoutStatus.alertHours(confirmed*1000L))return;
        String d=dateText(confirmed,"yyyy-MM-dd");
        if(!d.equals(turnDay)){recentTurns.clear();selectedTurn=null;confirmedId=-1;lastTapId=-1;explicitSelection=false;turnDay=d;}
        for(Turn t:recentTurns)if(t.id==id)return;
        recentTurns.add(new Turn(id,code,name,angle,confirmed,lots,volumeVerified,observed,referencePrice,direction,researchDirection));sortTurns();
        renderTurns(true);publishDashboard();if(!ScoutService.dashboardVisible())setCollapsed(false);
        root.post(()->{if(attached){clamp();update();}});
    }
    private void chooseTurn(int pos){
        if(pos<0||pos>=displayRows.size()||!(displayRows.get(pos) instanceof Turn))return;
        Turn t=(Turn)displayRows.get(pos);long now=SystemClock.uptimeMillis();
        if(lastTapId==t.id&&now-lastTapMs<=ViewConfiguration.getDoubleTapTimeout()+120){
            confirmedId=t.id;lastTapId=-1;
        }else{
            if(selectedTurn==null||selectedTurn.id!=t.id)confirmedId=-1;
            lastTapId=t.id;lastTapMs=now;
        }
        selectedTurn=t;explicitSelection=true;renderTurns(true);
    }
    private void renderTurns(boolean keepScroll){
        if(turnAdapter==null)return;
        String anchor=null;int offset=0;
        if(keepScroll&&turnList.getChildCount()>0){
            View v=turnList.getChildAt(0);Object tag=v.getTag();if(tag instanceof String)anchor=(String)tag;offset=v.getTop();
        }
        rebuildBoardRows();turnAdapter.notifyDataSetChanged();
        listTitle.setText("有效攻擊 "+activeIds.size()+"｜今日 "+recentTurns.size()+"筆");
        boolean empty=pendingRows.isEmpty()&&recentTurns.isEmpty();emptyView.setText("目前無追蹤或確認標的");emptyView.setVisibility(empty?View.VISIBLE:View.GONE);
        turnList.setVisibility(empty?View.GONE:View.VISIBLE);
        int screenH=context.getResources().getDisplayMetrics().heightPixels;
        int desired=0;for(Object row:displayRows)desired+=dp(row instanceof BoardHeader?28:row instanceof Turn?64:78);int height=Math.min(Math.max(dp(78),desired),Math.min(dp(300),Math.max(dp(78),screenH-dp(220))));
        turnList.getLayoutParams().height=height;turnList.requestLayout();
        boolean allowed=selectedTurn!=null&&confirmedId==selectedTurn.id;
        chartButton.setEnabled(allowed);chartButton.setAlpha(allowed?1f:.4f);mtkButton.setEnabled(allowed);mtkButton.setAlpha(allowed?1f:.4f);
        if(anchor!=null){for(int k=0;k<displayRows.size();k++)if(rowKey(displayRows.get(k)).equals(anchor)){turnList.setSelectionFromTop(k,offset);break;}}
    }
    private final class TurnAdapter extends BaseAdapter{
        public int getCount(){return displayRows.size();}
        public Object getItem(int p){return displayRows.get(p);}
        public long getItemId(int p){return p;}
        public boolean hasStableIds(){return false;}
        public boolean areAllItemsEnabled(){return false;}
        public boolean isEnabled(int p){return displayRows.get(p) instanceof Turn;}
        public View getView(int p,View old,ViewGroup parent){
            Object item=getItem(p);
            if(item instanceof BoardHeader){
                BoardHeader b=(BoardHeader)item;
                TextView h=text(b.board+"｜追蹤 "+b.pending+"｜確認 "+b.confirmed,13,gold);
                h.setPadding(dp(6),0,dp(4),0);h.setMinHeight(dp(28));h.setSingleLine(true);h.setEllipsize(android.text.TextUtils.TruncateAt.END);h.setBackgroundColor(0xff30271d);h.setTag(rowKey(b));return h;
            }
            if(item instanceof org.json.JSONObject)return pendingRow((org.json.JSONObject)item);
            Turn t=(Turn)item;
            LinearLayout row=new LinearLayout(context);row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(dp(3),dp(3),dp(3),dp(3));
            row.setMinimumHeight(dp(56));row.setTag(rowKey(t));
            boolean active=selectedTurn!=null&&selectedTurn.id==t.id,checked=confirmedId==t.id;
            GradientDrawable bg=new GradientDrawable();bg.setColor(active?0xff3d281b:0xff141414);bg.setCornerRadius(dp(3));if(active)bg.setStroke(dp(1),gold);row.setBackground(bg);
            TextView check=text(checked?"☑":"☐",19,checked?gold:0xff948570);check.setGravity(Gravity.CENTER);row.addView(check,new LinearLayout.LayoutParams(dp(27),-1));
            LinearLayout detail=new LinearLayout(context);detail.setOrientation(LinearLayout.VERTICAL);
            TextView name=text(t.code.split("\\.",2)[0]+" "+t.name,16,pale);name.setSingleLine(true);name.setEllipsize(android.text.TextUtils.TruncateAt.END);detail.addView(name);
            String refPrice=Double.isFinite(t.referencePrice)&&t.referencePrice>0?String.format(Locale.TAIWAN,"%.2f",t.referencePrice):"待核";
            TextView when=text((t.observed>0?dateText(t.observed,"HH:mm:ss"):"時間待核")+"  參 "+refPrice,12,0xffc9baa0);when.setSingleLine(true);detail.addView(when);
            TextView volume=text(t.lots+"張"+(t.verified?"":"*"),11,0xffc9baa0);volume.setEllipsize(android.text.TextUtils.TruncateAt.END);volume.setSingleLine(true);detail.addView(volume);
            row.addView(detail,new LinearLayout.LayoutParams(0,-2,1));
            LinearLayout prediction=new LinearLayout(context);prediction.setOrientation(LinearLayout.VERTICAL);prediction.setGravity(Gravity.RIGHT|Gravity.CENTER_VERTICAL);
            boolean live=activeIds.contains(t.id)&&ScoutStatus.alertHours(System.currentTimeMillis());
            TextView direction=text((live?"":"歷史 ")+(t.direction==1?"核驗偏多 ↑":t.direction==-1?"核驗偏空 ↓":"方向待核"),12,live?(t.direction==1?0xffef5252:t.direction==-1?0xff36a66c:gold):0xffaa9b84);direction.setGravity(Gravity.RIGHT);direction.setSingleLine(true);prediction.addView(direction);
            // Legacy and auxiliary directions are historical, never an active signal.
            TextView angle=text(Double.isFinite(t.angle)?String.format(Locale.TAIWAN,"%+.1f°",t.angle):"盤口",16,gold);angle.setGravity(Gravity.RIGHT|Gravity.CENTER_VERTICAL);prediction.addView(angle);
            row.addView(prediction,new LinearLayout.LayoutParams(dp(81),-2));
            int n=counts.getOrDefault(t.code,1);TextView repeated=text(n+"次",13,n>1?0xffff886e:0xffaa9b84);repeated.setGravity(Gravity.CENTER);row.addView(repeated,new LinearLayout.LayoutParams(dp(42),-1));
            return row;
        }
    }
    void setPatrol(String summary,String market,String status,ScoutStatus.Snapshot snapshot){
        patrolSummary=summary;patrolMarket=market;patrolStatus=status;if(summaryText!=null)summaryText.setText(market);setSnapshot(snapshot);publishDashboard();
    }
    void setSnapshot(ScoutStatus.Snapshot snapshot){
        if(Looper.myLooper()!=Looper.getMainLooper()){handler.post(()->setSnapshot(snapshot));return;}
        latestSnapshot=snapshot;
        if(attached)refreshStatus();
    }
    private void refreshStatus(){
        current=ScoutStatus.resolve(System.currentTimeMillis(),latestSnapshot);
        int active=ScoutStatus.alertHours(System.currentTimeMillis())?activeIds.size():0;
        badgeView.setVisibility(active>0?View.VISIBLE:View.GONE);if(active>0){badgeView.setText(active>99?"99+":Integer.toString(active));badgeView.setBackgroundColor(0xffb62b35);}
        idleIcon.setAlpha(active>0?1f:0.78f);
        idleFrame.setContentDescription("展開當沖偵察機");
        background();
    }
    private void toggleVolumeSource(){String next="PChome".equals(ScoutPatrol.selectedSource(context))?"Yahoo":"PChome";ScoutPatrol.setSelectedSource(context,next);Toast.makeText(context,"下輪採用 "+next+" 成交量，不混用來源",Toast.LENGTH_SHORT).show();}
    private void cycleOpacity(){opacity=opacity==255?230:opacity==230?208:255;background();}
    private void launchMtk(){
        if(selectedTurn==null||confirmedId!=selectedTurn.id)return;
        try{
            Intent i=new Intent(context,HistoryActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            i.putExtra("event_id",selectedTurn.id);i.putExtra("mtk_handoff_symbol",selectedTurn.code);
            context.startActivity(i);setCollapsed(true);
        }catch(Exception e){Toast.makeText(context,"無法開啟三竹交接",Toast.LENGTH_SHORT).show();}
    }
    private void launchAllHistory(){
        try{context.startActivity(new Intent(context,HistoryActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));setCollapsed(true);}catch(Exception e){Toast.makeText(context,"無法開啟歷史",Toast.LENGTH_SHORT).show();}
    }
    private void launchHistory(){
        if(selectedTurn==null||confirmedId!=selectedTurn.id)return;
        try{Intent i=new Intent(context,HistoryActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);i.putExtra("event_id",selectedTurn.id);context.startActivity(i);setCollapsed(true);}
        catch(Exception e){Toast.makeText(context,"無法開啟歷史",Toast.LENGTH_SHORT).show();}
    }
    void close(){handler.removeCallbacksAndMessages(null);if(attached){attached=false;try{wm.removeView(root);}catch(RuntimeException ignored){}}}
}
