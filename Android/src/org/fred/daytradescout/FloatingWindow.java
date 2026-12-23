package org.fred.daytradescout;
import android.content.*;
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

/** Original floating shortcut, read-only dashboard and latest automatic observation notice. */
final class FloatingWindow {
    private final Context context;
    private final WindowManager wm;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private ImageView idleIcon;
    private TextView badgeView;
    private WindowManager.LayoutParams params;
    private boolean attached=false;
    private LinearLayout noticeView;
    private AutoEvidence autoEvidence;
    private static final class AutoEvidence {
        final long id,confirmed,priceTs;
        final String code,name,route,source;
        final double price;
        final int direction;
        AutoEvidence(long id,String code,String name,long confirmed,double price,long priceTs,int direction,String route,String source){
            this.id=id;this.code=code;this.name=name;this.confirmed=confirmed;this.price=price;this.priceTs=priceTs;this.direction=direction;this.route=route;this.source=source;
        }
    }
    private float iconAlpha=.78f;
    private static final class Turn {
        final long id,confirmed,lots,observed;final String code,name;final double angle,referencePrice;final boolean verified;final int direction,researchDirection;
        Turn(long id,String code,String name,double angle,long confirmed,long lots,boolean verified,long observed,double referencePrice,int direction,int researchDirection){
            this.id=id;this.code=code;this.name=name;this.angle=angle;this.confirmed=confirmed;this.lots=lots;this.verified=verified;this.observed=observed;this.referencePrice=referencePrice;this.direction=direction;this.researchDirection=researchDirection;
        }
    }

    private final java.util.ArrayList<Turn> recentTurns=new java.util.ArrayList<>();
    private final java.util.HashMap<String,Integer> counts=new java.util.HashMap<>();
    private String turnDay="";
    private String patrolSummary,patrolMarket,patrolStatus;
    private int groupCount=-1,validCount=-1,eligibleCount=-1,rejectedCount=-1,waitingCount=-1,attackExcludedCount=0;
    void setGroupCount(int count){groupCount=count;validCount=-1;eligibleCount=-1;rejectedCount=-1;waitingCount=-1;attackExcludedCount=0;publishDashboard();}
    void setFilterCounts(int valid,int eligible,int rejected,int waiting,int active){validCount=valid;eligibleCount=eligible;rejectedCount=rejected;waitingCount=waiting;attackExcludedCount=active;publishDashboard();}
    void resetWatchGroup(String reason){minimizeNotice();autoEvidence=null;activeIds.clear();pendingRows.clear();trackingRows.clear();recentTurns.clear();counts.clear();scoutCounts.clear();sectors.clear();groupCount=-1;validCount=-1;eligibleCount=-1;rejectedCount=-1;waitingCount=-1;attackExcludedCount=0;patrolSummary=null;patrolMarket=null;patrolStatus=reason+"｜等待舊巡邏停止";restoreToday();refreshStatus();publishDashboard();}
    private java.util.Set<Long> activeIds=new java.util.HashSet<>();
    private final java.util.ArrayList<org.json.JSONObject> pendingRows=new java.util.ArrayList<>();
    private final java.util.ArrayList<org.json.JSONObject> trackingRows=new java.util.ArrayList<>();
    void setTracking(java.util.List<String> rows){trackingRows.clear();for(String row:rows)try{trackingRows.add(new org.json.JSONObject(row));}catch(Exception ignored){}publishDashboard();}
    private java.util.Map<String,Integer> scoutCounts=new java.util.HashMap<>();
    private java.util.Map<String,String> sectors=new java.util.HashMap<>();
    FloatingWindow(Context c,Runnable stop){context=c;wm=(WindowManager)c.getSystemService(Context.WINDOW_SERVICE);}
    private int dp(float n){return Math.round(n*context.getResources().getDisplayMetrics().density);}
    void setMetadata(java.util.Map<String,Integer> counts,java.util.Map<String,String> boards){scoutCounts=counts;sectors=boards;publishDashboard();}
    void setPending(java.util.List<String> rows){pendingRows.clear();for(String row:rows)try{pendingRows.add(new org.json.JSONObject(row));}catch(Exception ignored){}publishDashboard();}
    private static String boardLabel(String raw){
        String s=raw==null?"":raw.trim();
        if(s.startsWith("官方｜"))s=s.substring(3).replaceFirst(" \\([0-9]{2}\\)$","");
        return s.isEmpty()?"未分類":s;
    }
    private String codeOnly(String s){int i=s.indexOf('.');return i<0?s:s.substring(0,i);}
    private void publishDashboard(){
        try{org.json.JSONArray pending=new org.json.JSONArray(),confirmed=new org.json.JSONArray();for(org.json.JSONObject p:pendingRows){org.json.JSONObject copy=new org.json.JSONObject(p.toString());copy.put("sector",boardLabel(p.optString("sector")));pending.put(copy);}
            for(Turn t:recentTurns){String code=codeOnly(t.code);confirmed.put(new org.json.JSONObject().put("id",t.id).put("code",code).put("symbol",t.code).put("name",t.name).put("sector",boardLabel(sectors.getOrDefault(code,"未分類"))).put("count",scoutCounts.getOrDefault(code,0)).put("confirmedCount",counts.getOrDefault(t.code,1)).put("price",Double.isFinite(t.referencePrice)?t.referencePrice:org.json.JSONObject.NULL).put("time",dateText(t.confirmed,"HH:mm:ss")).put("lots",t.lots).put("angle",Double.isFinite(t.angle)?t.angle:org.json.JSONObject.NULL).put("direction",t.direction).put("live",activeIds.contains(t.id)));}
            org.json.JSONArray tracking=new org.json.JSONArray();
            for(org.json.JSONObject row:trackingRows){org.json.JSONObject copy=new org.json.JSONObject(row.toString());String code=copy.optString("code");copy.put("sector",boardLabel(sectors.getOrDefault(code,copy.optString("sector"))));copy.put("count",scoutCounts.getOrDefault(code,0));tracking.put(copy);}
            ScoutService.setDashboardJson(new org.json.JSONObject().put("tracking",tracking).put("running",true).put("market",patrolMarket==null?"加權待核\n櫃買待核":patrolMarket).put("status",patrolStatus==null?"":patrolStatus).put("source",ScoutPatrol.selectedSource(context)).put("watchGroup",ScoutPatrol.selectedGroup(context)).put("groupCount",groupCount).put("validCount",validCount).put("eligibleCount",eligibleCount).put("rejectedCount",rejectedCount).put("waitingCount",waitingCount).put("attackExcludedCount",attackExcludedCount).put("pending",pending).put("confirmed",confirmed).put("active",activeIds.size()).toString());
        }catch(Exception ignored){}
    }

    void setDashboardVisible(boolean visible){if(visible)minimizeNotice();if(root==null)return;root.setVisibility(visible?View.GONE:View.VISIBLE);if(!visible){clamp();update();}}
    void setActive(java.util.Set<Long> ids){
        if(!ScoutStatus.alertHours(System.currentTimeMillis()))ids=java.util.Collections.emptySet();
        if(activeIds.equals(ids))return;activeIds=new java.util.HashSet<>(ids);refreshStatus();publishDashboard();
    }
    void show(){
        if(attached)return;
        root=new FrameLayout(context);root.setPadding(dp(3),dp(3),dp(3),dp(3));
        GradientDrawable bg=new GradientDrawable();bg.setColor(0x820f0f0f);bg.setCornerRadius(dp(12));bg.setStroke(dp(1),0xffd6b77c);root.setBackground(bg);
        idleIcon=new ImageView(context);idleIcon.setImageResource(R.mipmap.scout_icon);idleIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        idleIcon.setAlpha(iconAlpha);idleIcon.setContentDescription("開啟當沖偵察機主畫面");
        root.addView(idleIcon,new FrameLayout.LayoutParams(-1,-1));
        badgeView=new TextView(context);badgeView.setTextSize(10);badgeView.setTextColor(Color.WHITE);badgeView.setGravity(Gravity.CENTER);badgeView.setMinWidth(dp(16));badgeView.setPadding(dp(2),0,dp(2),0);badgeView.setVisibility(View.GONE);
        root.addView(badgeView,new FrameLayout.LayoutParams(-2,dp(17),Gravity.TOP|Gravity.RIGHT));
        int screen=context.getResources().getDisplayMetrics().widthPixels;
        params=new WindowManager.LayoutParams(dp(48),dp(48),WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,PixelFormat.TRANSLUCENT);
        params.gravity=Gravity.TOP|Gravity.LEFT;params.x=Math.max(0,screen-params.width-dp(8));params.y=dp(100);
        root.setOnClickListener(v->{if(noticeView!=null)minimizeNotice();else if(autoEvidence!=null)expandNotice();else openDashboard(false);});
        root.setOnTouchListener(new View.OnTouchListener(){
            float x,y;int px,py;boolean dragged;final int slop=ViewConfiguration.get(context).getScaledTouchSlop();
            public boolean onTouch(View v,MotionEvent e){
                switch(e.getActionMasked()){
                    case MotionEvent.ACTION_DOWN:x=e.getRawX();y=e.getRawY();px=params.x;py=params.y;dragged=false;return true;
                    case MotionEvent.ACTION_MOVE:float dx=e.getRawX()-x,dy=e.getRawY()-y;if(!dragged&&Math.hypot(dx,dy)>slop)dragged=true;if(dragged){params.x=px+Math.round(dx);params.y=py+Math.round(dy);clamp();update();}return true;
                    case MotionEvent.ACTION_UP:if(!dragged)v.performClick();return true;
                    case MotionEvent.ACTION_CANCEL:return true;
                    default:return false;
                }
            }
        });
        restoreToday();clamp();wm.addView(root,params);attached=true;refreshStatus();publishDashboard();handler.postDelayed(ticker,5000);
    }
    void recordAutoEvidence(long id,String code,String name,long confirmed,double price,long priceTs,int direction,String route,String source){
        if(Looper.myLooper()!=Looper.getMainLooper()){handler.post(()->recordAutoEvidence(id,code,name,confirmed,price,priceTs,direction,route,source));return;}
        if(!attached||id<=0||confirmed<=0||priceTs<=0||priceTs>confirmed||!Double.isFinite(price)||price<=0||(direction!=1&&direction!=-1))return;
        minimizeNotice();
        autoEvidence=new AutoEvidence(id,code,name,confirmed,price,priceTs,direction,route,source);
        refreshStatus();
    }
    void dismissAutoEvidence(long id){
        if(autoEvidence==null||autoEvidence.id!=id)return;
        minimizeNotice();autoEvidence=null;refreshStatus();
    }
    private TextView noticeText(String value,int size,int color){
        TextView t=new TextView(context);t.setText(value);t.setTextSize(size);t.setTextColor(color);t.setPadding(0,dp(3),0,dp(3));return t;
    }
    private void minimizeNotice(){
        if(noticeView!=null){try{wm.removeView(noticeView);}catch(RuntimeException ignored){}noticeView=null;}
    }
    private void expandNotice(){
        final AutoEvidence e=autoEvidence;
        if(e==null||!attached||ScoutService.dashboardVisible())return;
        minimizeNotice();
        LinearLayout card=new LinearLayout(context);card.setOrientation(LinearLayout.VERTICAL);card.setPadding(dp(12),dp(8),dp(12),dp(8));
        GradientDrawable bg=new GradientDrawable();bg.setColor(0xff32271e);bg.setCornerRadius(dp(8));bg.setStroke(dp(1),0xffd6b77c);card.setBackground(bg);
        int tint=e.direction==1?0xffff7868:0xff75c49e;
        card.addView(noticeText("Scout 自動觀盤｜"+(e.direction==1?"偏多":"偏空"),19,tint));
        card.addView(noticeText(codeOnly(e.code)+" "+(e.name==null?"":e.name),23,Color.WHITE));
        card.addView(noticeText("確認 "+dateText(e.confirmed,"HH:mm:ss")+"  "+String.format(Locale.TAIWAN,"$%.2f",e.price),20,0xffffe3aa));
        card.addView(noticeText("成交 "+dateText(e.priceTs,"HH:mm:ss")+(e.source!=null&&!e.source.isEmpty()?"｜K線 "+e.source:"")+"｜#"+e.id,14,0xffffe3aa));
        String route="TURN".equals(e.route)?"拐點":"DOM_WATCH".equals(e.route)?"五檔觀察":"攻擊";
        card.addView(noticeText(route+"｜雙拐點・五檔2倍・價差核驗\n3筆成交・2次同向・1分K確認",15,Color.WHITE));
        LinearLayout actions=new LinearLayout(context);actions.setOrientation(LinearLayout.HORIZONTAL);
        String[] labels={"縮小","關閉","偵察機"};
        for(int n=0;n<labels.length;n++){
            final int action=n;
            TextView b=noticeText(labels[n],16,0xffffdf99);
            b.setGravity(Gravity.CENTER);b.setMinHeight(dp(44));
            GradientDrawable buttonBg=new GradientDrawable();buttonBg.setColor(0xff25211e);buttonBg.setCornerRadius(dp(4));buttonBg.setStroke(dp(1),0xffbfa36a);b.setBackground(buttonBg);
            actions.addView(b,new LinearLayout.LayoutParams(0,dp(44),1f));
            b.setOnClickListener(v->{if(action==0)minimizeNotice();else if(action==1)dismissAutoEvidence(e.id);else{minimizeNotice();openDashboard(false);}});
        }
        card.addView(actions);
        int width=Math.min(dp(330),context.getResources().getDisplayMetrics().widthPixels-dp(16));
        WindowManager.LayoutParams lp=new WindowManager.LayoutParams(width,WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,PixelFormat.TRANSLUCENT);
        lp.gravity=Gravity.TOP|Gravity.CENTER_HORIZONTAL;lp.y=dp(48);
        try{wm.addView(card,lp);noticeView=card;}catch(RuntimeException ignored){noticeView=null;}
    }
    private void openDashboard(boolean stop){
        try{
            Intent i=new Intent(context,ScoutActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
            if(stop)i.putExtra("scout_confirm_stop",true);
            context.startActivity(i);
        }catch(Exception e){Toast.makeText(context,"請由應用程式圖示開啟偵察機",Toast.LENGTH_SHORT).show();}
    }
    void requestStop(){openDashboard(true);}
    private void clamp(){
        if(params==null)return;
        int w=context.getResources().getDisplayMetrics().widthPixels,h=context.getResources().getDisplayMetrics().heightPixels;
        params.x=Math.max(dp(4),Math.min(params.x,Math.max(dp(4),w-params.width-dp(4))));
        params.y=Math.max(0,Math.min(params.y,Math.max(0,h-dp(65)-params.height)));
    }
    private void update(){if(attached)try{wm.updateViewLayout(root,params);}catch(RuntimeException ignored){}}
    void cycleOpacity(){iconAlpha=iconAlpha>.9f?.78f:iconAlpha>.65f?.55f:1f;refreshStatus();}
    private final Runnable ticker=new Runnable(){public void run(){if(!attached)return;refreshStatus();handler.postDelayed(this,5000);}};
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
                    String code=c.getString(1);org.json.JSONObject payload=new org.json.JSONObject(c.getString(3));org.json.JSONObject m=payload.optJSONObject("metrics");if(m==null||!ScoutPatrol.selectedGroup(context).equals(payload.optString("watchlist_group",ScoutPatrol.RADAR_GROUP)))continue;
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
        String date=dateText(confirmed,"yyyy-MM-dd");
        if(!date.equals(turnDay)){recentTurns.clear();turnDay=date;}
        for(Turn t:recentTurns)if(t.id==id)return;
        recentTurns.add(new Turn(id,code,name,angle,confirmed,lots,volumeVerified,observed,referencePrice,direction,researchDirection));sortTurns();publishDashboard();refreshStatus();
    }
    void setPatrol(String summary,String market,String status,ScoutStatus.Snapshot snapshot){
        patrolSummary=summary;patrolMarket=market;patrolStatus=status;refreshStatus();publishDashboard();
    }
    void setSnapshot(ScoutStatus.Snapshot snapshot){if(Looper.myLooper()!=Looper.getMainLooper()){handler.post(()->setSnapshot(snapshot));return;}refreshStatus();}
    private void refreshStatus(){
        if(!attached||badgeView==null)return;
        int active=ScoutStatus.alertHours(System.currentTimeMillis())?activeIds.size():0;
        badgeView.setVisibility(active>0||autoEvidence!=null?View.VISIBLE:View.GONE);
        if(active>0){badgeView.setText(active>99?"99+":Integer.toString(active));badgeView.setBackgroundColor(0xffb62b35);}
        else if(autoEvidence!=null){badgeView.setText("●");badgeView.setBackgroundColor(0xff9c743a);}
        idleIcon.setAlpha(active>0||autoEvidence!=null?1f:iconAlpha);
        idleIcon.setContentDescription(autoEvidence!=null?"開啟 Scout 最新自動觀盤紀錄":"開啟當沖偵察機主畫面");
    }
    void close(){minimizeNotice();autoEvidence=null;handler.removeCallbacksAndMessages(null);if(attached){attached=false;try{wm.removeView(root);}catch(RuntimeException ignored){}}}
}
