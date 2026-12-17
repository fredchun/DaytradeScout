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
    private TextView clock,mini,badgeView,listTitle,emptyView,chartButton,mtkButton;private ListView turnList;private TurnAdapter turnAdapter;private LinearLayout options;
    private static final class Turn {
        final long id,confirmed,lots,observed;long eventId;String sector=SectorIndex.UNKNOWN,reason="",detail="";int evidence;double heat=Double.NaN;final String code,name;final double angle,referencePrice;final boolean verified;final int direction,researchDirection;
        Turn(long id,String code,String name,double angle,long confirmed,long lots,boolean verified,long observed,double referencePrice,int direction,int researchDirection){
            this.id=id;this.eventId=id;this.code=code;this.name=name;this.angle=angle;this.confirmed=confirmed;this.lots=lots;this.verified=verified;this.observed=observed;this.referencePrice=referencePrice;this.direction=direction;this.researchDirection=researchDirection;
        }
    }
    private final java.util.ArrayList<Turn> recentTurns=new java.util.ArrayList<>();
    private final java.util.ArrayList<Turn> visibleTurns=new java.util.ArrayList<>();
    private java.util.List<ScoutPatrol.AttackView> attackRows=java.util.Collections.emptyList();
    private SectorIndex sectors=SectorIndex.load();
    private long sectorLoaded=0;
    private int memberTotal=0,lastAlertCount=0;private boolean showAttack=true;
    private boolean live(ScoutPatrol.AttackView a){return a.direction!=0&&a.id>0&&System.currentTimeMillis()/1000<=a.expires;}
    void setLayers(int total,java.util.List<ScoutPatrol.AttackView> rows){
        memberTotal=total;attackRows=new java.util.ArrayList<>(rows);
        long t=SystemClock.elapsedRealtime();if(t-sectorLoaded>120000){sectors=SectorIndex.load();sectorLoaded=t;}
        if(attached){renderTurns(true);refreshStatus();}
    }
    private Turn selectedTurn;private long confirmedId=-1,lastTapId=-1,lastTapMs=0;private final java.util.HashMap<String,Integer> counts=new java.util.HashMap<>();private boolean explicitSelection=false;
    private String turnDay="";
    private String patrolSummary,patrolMarket,patrolStatus;
    private FrameLayout idleFrame;
    private ScoutStatus.Snapshot latestSnapshot;
    private ScoutStatus current=ScoutStatus.resolve(System.currentTimeMillis(),null);
    private ImageView idleIcon;
    private WindowManager.LayoutParams params;
    private boolean attached=false,collapsed=false;
    private int opacity=245;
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
        int edge=lastAlertCount>0?0xffd64b3e:gold,alpha=130;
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
        listTitle=text("攻擊層｜拐點層",14,gold);listTitle.setOnClickListener(v->{showAttack=!showAttack;selectedTurn=null;confirmedId=-1;explicitSelection=false;renderTurns(false);});header.addView(listTitle,new LinearLayout.LayoutParams(0,dp(40),1));
        clock=text("",11,pale);header.addView(clock,new LinearLayout.LayoutParams(-2,dp(34)));
        mini=control("－",this::toggle);header.addView(mini,new LinearLayout.LayoutParams(dp(34),dp(34)));
        header.addView(control("×",this::requestStop),new LinearLayout.LayoutParams(dp(34),dp(34)));root.addView(header);
        body=new LinearLayout(context);body.setOrientation(LinearLayout.VERTICAL);
        turnList=new ListView(context);turnList.setDivider(new android.graphics.drawable.ColorDrawable(0xff352d21));turnList.setDividerHeight(dp(1));
        turnList.setCacheColorHint(Color.TRANSPARENT);turnList.setVerticalScrollBarEnabled(true);turnList.setSelector(android.R.color.transparent);
        turnAdapter=new TurnAdapter();turnList.setAdapter(turnAdapter);
        turnList.setOnItemClickListener((parent,view,pos,id)->chooseTurn(pos));
        body.addView(turnList,new LinearLayout.LayoutParams(-1,dp(320)));
        emptyView=text("尚無拐點",15,pale);emptyView.setGravity(Gravity.CENTER);body.addView(emptyView,new LinearLayout.LayoutParams(-1,dp(52)));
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
        options.addView(control("返回巡邏清單",()->options.setVisibility(View.GONE)),new LinearLayout.LayoutParams(-1,dp(36)));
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
        params=new WindowManager.LayoutParams(Math.min(dp(390),Math.max(dp(180),screen-dp(12))),WindowManager.LayoutParams.WRAP_CONTENT,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,PixelFormat.TRANSLUCENT);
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
        params.x=Math.max(0,Math.min(params.x,Math.max(0,w-params.width)));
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
        params.width=collapsed?dp(48):Math.min(dp(390),Math.max(dp(180),screen-dp(12)));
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
            android.database.Cursor c=db.rawQuery("SELECT id,symbol,event_ts,payload FROM events WHERE kind='TURN' AND event_ts>=? AND event_ts<?",new String[]{Long.toString(start),Long.toString(start+86400)})){
            while(c.moveToNext()){
                try{
                    String code=c.getString(1);org.json.JSONObject payload=new org.json.JSONObject(c.getString(3));org.json.JSONObject m=payload.optJSONObject("metrics");if(m==null)continue;
                    double angle=m.optDouble("stock_angle",Double.NaN);long confirmed=m.optLong("confirmed_ts",c.getLong(2));
                    if(!Double.isFinite(angle)||confirmed<start||confirmed>=start+86400)continue;
                    String name=m.optString("stock_name",names.getOrDefault(code.split("\\.",2)[0],""));
                    long observed=c.getLong(2);double referencePrice=Double.NaN;
                    org.json.JSONArray stock=payload.optJSONArray("stock");
                    if(stock!=null)for(int k=0;k<stock.length();k++){
                        org.json.JSONObject bar=stock.optJSONObject(k);if(bar==null)continue;
                        long t=bar.optLong("t",0);double price=bar.optDouble("c",Double.NaN);
                        if(t>0&&t+60==confirmed&&confirmed<=observed&&Double.isFinite(price)&&price>0){referencePrice=price;}
                    }
                    int direction=0; // Legacy angle sign is never a valid live direction.
                    try(android.database.Cursor ev=db.rawQuery("SELECT state FROM direction_eval WHERE event_id=?",new String[]{Long.toString(c.getLong(0))})){
                        if(ev.moveToFirst())direction=TurnIntegrity.direction(ev.getString(0));
                    }catch(Exception ignored){}
                    Turn row=new Turn(c.getLong(0),code,name,angle,confirmed,m.optLong("quote_lots"),m.optBoolean("volume_unit_verified"),observed,referencePrice,direction,2);row.sector=m.optString("sector",sectors.sector(code));recentTurns.add(row);
                }catch(Exception ignored){}
            }
        }catch(Exception ignored){}
        sortTurns();
    }
    void showTurn(long id,String code,String name,double angle,long confirmed,long lots,boolean volumeVerified,long observed,double referencePrice,int direction,int researchDirection){
        if(!attached)return;
        String d=dateText(confirmed,"yyyy-MM-dd");
        if(!d.equals(turnDay)){recentTurns.clear();selectedTurn=null;confirmedId=-1;lastTapId=-1;explicitSelection=false;turnDay=d;}
        for(Turn t:recentTurns)if(t.id==id)return;
        Turn row=new Turn(id,code,name,angle,confirmed,lots,volumeVerified,observed,referencePrice,direction,researchDirection);row.sector=sectors.sector(code);recentTurns.add(row);sortTurns();
        renderTurns(true);
        root.post(()->{if(attached){clamp();update();}});
    }
    private void chooseTurn(int pos){
        if(pos<0||pos>=visibleTurns.size())return;
        Turn t=visibleTurns.get(pos);long now=SystemClock.uptimeMillis();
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
        long anchor=-1;int offset=0;
        if(keepScroll&&turnList.getChildCount()>0){
            View v=turnList.getChildAt(0);Object tag=v.getTag();if(tag instanceof Long)anchor=(Long)tag;offset=v.getTop();
        }
        visibleTurns.clear();
        java.util.HashSet<String> active=new java.util.HashSet<>();
        for(ScoutPatrol.AttackView a:attackRows){
            active.add(a.code);
            if(showAttack){boolean ok=live(a);long id=-(long)a.code.hashCode()-2147483649L;
                Turn row=new Turn(id,a.code,a.name,Double.NaN,a.time,a.lots,ok,ok?a.time:a.quoteTime,a.price,ok?a.direction:a.preliminary,2);row.eventId=ok?a.id:-1;row.evidence=a.confidence;row.heat=a.heat;row.sector=a.sector;row.reason=ok?"方向已核":a.reason;row.detail=a.detail;visibleTurns.add(row);}
        }
        if(!showAttack){java.util.HashSet<String> seen=new java.util.HashSet<>();for(Turn t:recentTurns)if(!active.contains(t.code)&&seen.add(t.code)){if(t.sector.equals(SectorIndex.UNKNOWN))t.sector=sectors.sector(t.code);visibleTurns.add(t);}}
        visibleTurns.sort((a,b)->{int cmp=sectors.compare(a.sector,b.sector);return cmp!=0?cmp:a.code.compareTo(b.code);});
        if(selectedTurn!=null){Turn match=null;for(Turn t:visibleTurns)if(t.id==selectedTurn.id){match=t;break;}selectedTurn=match;if(match==null){confirmedId=-1;lastTapId=-1;explicitSelection=false;}}
        turnAdapter.notifyDataSetChanged();
        listTitle.setText(showAttack?"攻擊 "+attackRows.size()+"｜核定 "+lastAlertCount+"｜切換":"拐點 "+Math.max(0,memberTotal-attackRows.size())+"｜切換");
        emptyView.setText(showAttack?"尚無攻擊候選":"尚無新拐點");
        emptyView.setVisibility(visibleTurns.isEmpty()?View.VISIBLE:View.GONE);
        turnList.setVisibility(visibleTurns.isEmpty()?View.GONE:View.VISIBLE);
        int screenH=context.getResources().getDisplayMetrics().heightPixels;
        int groups=0;String lastGroup=null;for(Turn t:visibleTurns){if(!t.sector.equals(lastGroup)){groups++;lastGroup=t.sector;}}
        int desired=dp(76)*Math.max(1,visibleTurns.size())+dp(34)*groups;
        int height=Math.min(desired,Math.min(dp(336),Math.max(dp(112),screenH-dp(205))));
        turnList.getLayoutParams().height=height;turnList.requestLayout();
        boolean allowed=selectedTurn!=null&&confirmedId==selectedTurn.id;
        chartButton.setEnabled(allowed);chartButton.setAlpha(allowed?1f:.4f);mtkButton.setEnabled(allowed);mtkButton.setAlpha(allowed?1f:.4f);
        if(anchor>=0&&explicitSelection){for(int k=0;k<visibleTurns.size();k++)if(visibleTurns.get(k).id==anchor){turnList.setSelectionFromTop(k,offset);break;}}
        else if(!explicitSelection)turnList.setSelection(0);
    }
    private final class TurnAdapter extends BaseAdapter{
        public int getCount(){return visibleTurns.size();}
        public Object getItem(int p){return visibleTurns.get(p);}
        public long getItemId(int p){return visibleTurns.get(p).id;}
        public boolean hasStableIds(){return true;}
        public View getView(int p,View old,ViewGroup parent){
            Turn t=visibleTurns.get(p);
            LinearLayout row=new LinearLayout(context);row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(dp(3),dp(3),dp(3),dp(3));
            row.setMinimumHeight(dp(56));row.setTag(t.id);
            boolean active=selectedTurn!=null&&selectedTurn.id==t.id,checked=confirmedId==t.id;
            GradientDrawable bg=new GradientDrawable();bg.setColor(active?0xff3d281b:0xff141414);bg.setCornerRadius(dp(3));if(active)bg.setStroke(dp(1),gold);row.setBackground(bg);
            TextView check=text(checked?"☑":"☐",19,checked?gold:0xff948570);check.setGravity(Gravity.CENTER);row.addView(check,new LinearLayout.LayoutParams(dp(27),-1));
            LinearLayout detail=new LinearLayout(context);detail.setOrientation(LinearLayout.VERTICAL);
            TextView name=text(t.code.split("\\.",2)[0]+" "+t.name,16,pale);name.setSingleLine(true);name.setEllipsize(android.text.TextUtils.TruncateAt.END);detail.addView(name);
            String refPrice=Double.isFinite(t.referencePrice)&&t.referencePrice>0?String.format(Locale.TAIWAN,"%.2f",t.referencePrice):"待核";
            TextView when=text((showAttack?(t.observed>0?dateText(t.observed,"HH:mm:ss"):"時間待核")+" 參 ": (t.confirmed>0?"K "+dateText(t.confirmed,"HH:mm:ss"):"K待核")+" 收 ")+refPrice,12,0xffc9baa0);when.setSingleLine(true);detail.addView(when);
            TextView volume=text(showAttack?(t.lots>0?t.lots+"張｜":"")+t.reason:t.lots+"張"+(t.verified?"":"*"),11,0xffc9baa0);volume.setSingleLine(true);detail.addView(volume);
            row.addView(detail,new LinearLayout.LayoutParams(0,-2,1));
            LinearLayout prediction=new LinearLayout(context);prediction.setOrientation(LinearLayout.VERTICAL);prediction.setGravity(Gravity.RIGHT|Gravity.CENTER_VERTICAL);
            TextView direction=text(t.direction==1?(showAttack?(t.eventId>0?"核定偏多 ↑":"初判偏多 ↑"):"預估偏多 ↑"):t.direction==-1?(showAttack?(t.eventId>0?"核定偏空 ↓":"初判偏空 ↓"):"預估偏空 ↓"):"方向不明",12,t.direction==1?0xffef5252:t.direction==-1?0xff36a66c:gold);direction.setGravity(Gravity.RIGHT);direction.setSingleLine(true);prediction.addView(direction);
            if(t.researchDirection!=2){direction.setText(t.direction==1?"原偏多 ↑":t.direction==-1?"原偏空 ↓":"原方向待核");TextView rd=text(t.researchDirection==1?"研偏多 ↑":t.researchDirection==-1?"研偏空 ↓":"研究待核",12,t.researchDirection==1?0xffef5252:t.researchDirection==-1?0xff36a66c:gold);rd.setGravity(Gravity.RIGHT);rd.setSingleLine(true);prediction.addView(rd);}
            String evidence=showAttack?(t.eventId>0?"已核":t.evidence>0?"證據 "+t.evidence+"/3":"未核定"):String.format(Locale.TAIWAN,"%+.1f°",t.angle);
            TextView angle=text(evidence,showAttack?12:16,gold);angle.setGravity(Gravity.RIGHT|Gravity.CENTER_VERTICAL);prediction.addView(angle);
            if(showAttack){TextView heat=text(Double.isFinite(t.heat)?String.format(Locale.TAIWAN,"熱 %.2f倍",t.heat):"熱度待核",11,0xffc9baa0);heat.setGravity(Gravity.RIGHT);prediction.addView(heat);}
            row.addView(prediction,new LinearLayout.LayoutParams(dp(92),-2));
            int n=counts.getOrDefault(t.code,1);TextView repeated=text(showAttack?"":n+"次",13,n>1?0xffff886e:0xffaa9b84);repeated.setGravity(Gravity.CENTER);if(!showAttack)row.addView(repeated,new LinearLayout.LayoutParams(dp(42),-1));
            LinearLayout group=new LinearLayout(context);group.setOrientation(LinearLayout.VERTICAL);group.setTag(t.id);
            if(p==0||!visibleTurns.get(p-1).sector.equals(t.sector)){
                int nGroup=0,nLong=0,nShort=0;for(Turn item:visibleTurns)if(item.sector.equals(t.sector)){nGroup++;if(item.direction>0)nLong++;if(item.direction<0)nShort++;}
                String shortSector=t.sector.replaceFirst("^官方\\s*[｜|]\\s*","").replaceFirst("\\s*[（(][0-9]+[）)]$","");
                TextView sec=text(shortSector+"｜"+nGroup+"檔 "+(showAttack?"初判 ":"")+"多"+nLong+" 空"+nShort,14,gold);sec.setBackgroundColor(0xff38291b);sec.setPadding(dp(5),dp(4),dp(5),dp(4));group.addView(sec,new LinearLayout.LayoutParams(-1,-2));
            }
            group.addView(row,new LinearLayout.LayoutParams(-1,-2));return group;
        }
    }
    void setPatrol(String summary,String market,String status,ScoutStatus.Snapshot snapshot){
        patrolSummary=summary;patrolMarket=market;patrolStatus=status;setSnapshot(snapshot);
    }
    void setSnapshot(ScoutStatus.Snapshot snapshot){
        if(Looper.myLooper()!=Looper.getMainLooper()){handler.post(()->setSnapshot(snapshot));return;}
        latestSnapshot=snapshot;
        if(attached)refreshStatus();
    }
    private void refreshStatus(){
        current=ScoutStatus.resolve(System.currentTimeMillis(),latestSnapshot);
        int n=0;for(ScoutPatrol.AttackView a:attackRows)if(live(a))n++;
        if(n!=lastAlertCount){lastAlertCount=n;renderTurns(true);}
        badgeView.setVisibility(n>0?View.VISIBLE:View.GONE);badgeView.setText(Integer.toString(n));
        GradientDrawable badge=new GradientDrawable();badge.setColor(0xffb93428);badge.setCornerRadius(dp(10));badgeView.setBackground(badge);
        idleIcon.setAlpha(n>0?1f:0.78f);
        idleFrame.setContentDescription("展開當沖偵察機｜有效攻擊 "+n);
        background();
    }
    private void toggleVolumeSource(){String next="PChome".equals(ScoutPatrol.selectedSource(context))?"Yahoo":"PChome";ScoutPatrol.setSelectedSource(context,next);Toast.makeText(context,"下輪採用 "+next+" 成交量，不混用來源",Toast.LENGTH_SHORT).show();}
    private void cycleOpacity(){opacity=opacity==208?160:opacity==160?240:208;background();}
    private void launchMtk(){
        if(selectedTurn==null||confirmedId!=selectedTurn.id)return;
        try{
            Intent i=new Intent(context,HistoryActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            i.putExtra("event_id",selectedTurn.eventId);i.putExtra("mtk_handoff_symbol",selectedTurn.code);
            context.startActivity(i);setCollapsed(true);
        }catch(Exception e){Toast.makeText(context,"無法開啟三竹交接",Toast.LENGTH_SHORT).show();}
    }
    private void launchAllHistory(){
        try{context.startActivity(new Intent(context,HistoryActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));setCollapsed(true);}catch(Exception e){Toast.makeText(context,"無法開啟歷史",Toast.LENGTH_SHORT).show();}
    }
    private void launchHistory(){
        if(selectedTurn==null||confirmedId!=selectedTurn.id)return;
        try{Intent i=new Intent(context,HistoryActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);i.putExtra("event_id",selectedTurn.eventId);if(showAttack){i.putExtra("inspect_symbol",selectedTurn.code);i.putExtra("inspect_detail",selectedTurn.detail);i.putExtra("inspect_sector",selectedTurn.sector);
                i.putExtra("inspect_name",selectedTurn.name);
                org.json.JSONObject snap=new org.json.JSONObject();
                snap.put("symbol",selectedTurn.code).put("stock_name",selectedTurn.name).put("sector",selectedTurn.sector).put("selected_at",System.currentTimeMillis()/1000L).put("observed_ts",selectedTurn.observed).put("event_id",selectedTurn.eventId).put("direction",selectedTurn.direction).put("confirmed",selectedTurn.eventId>0).put("direction_evidence",selectedTurn.evidence).put("cumulative_lots",selectedTurn.lots).put("reason",selectedTurn.reason).put("detail",selectedTurn.detail);
                if(Double.isFinite(selectedTurn.referencePrice))snap.put("reference_price",selectedTurn.referencePrice);
                if(Double.isFinite(selectedTurn.heat))snap.put("heat",selectedTurn.heat);
                i.putExtra("inspect_snapshot",snap.toString());}context.startActivity(i);setCollapsed(true);}
        catch(Exception e){Toast.makeText(context,"無法開啟歷史",Toast.LENGTH_SHORT).show();}
    }
    void close(){handler.removeCallbacksAndMessages(null);if(attached){attached=false;try{wm.removeView(root);}catch(RuntimeException ignored){}}}
}
