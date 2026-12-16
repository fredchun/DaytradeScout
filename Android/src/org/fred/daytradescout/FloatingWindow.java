package org.fred.daytradescout;
import android.content.*;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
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
    private TextView clock,mini,badgeView,statusView,summaryView,marketView,sourceView;
    private String patrolSummary,patrolMarket,patrolStatus;
    private FrameLayout idleFrame;
    private ScoutStatus.Snapshot latestSnapshot;
    private ScoutStatus current=ScoutStatus.resolve(System.currentTimeMillis(),null);
    private ImageView idleIcon;
    private WindowManager.LayoutParams params;
    private boolean attached=false,collapsed=false;
    private int opacity=208;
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
        int edge=gold,alpha=105;
        if(collapsed){
            switch(current.mode){
                case OFF_SESSION:edge=0x80958254;alpha=90;break;
                case TRIAL_ONLY:case FEED_STALE:edge=0xff97856b;alpha=135;break;
                case STANDBY:edge=0xffe7c47c;alpha=130;break;
                case SCANNING:edge=0xffffe3a2;alpha=170;break;
                case L2:edge=0xffff9b36;alpha=230;break;
                case L3:edge=0xffff4039;alpha=240;break;
            }
        }
        bg.setColor(Color.argb(collapsed?alpha:opacity,15,15,15));
        bg.setCornerRadius(dp(collapsed?12:5));
        bg.setStroke(dp(collapsed&&(current.mode==ScoutStatus.Mode.L2||current.mode==ScoutStatus.Mode.L3)?2:1),edge);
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
        TextView title=text("當沖偵察機",14,gold);header.addView(title,new LinearLayout.LayoutParams(0,dp(34),1));
        clock=text("",11,pale);header.addView(clock,new LinearLayout.LayoutParams(-2,dp(34)));
        mini=control("－",this::toggle);header.addView(mini,new LinearLayout.LayoutParams(dp(34),dp(34)));
        header.addView(control("×",this::requestStop),new LinearLayout.LayoutParams(dp(34),dp(34)));root.addView(header);
        body=new LinearLayout(context);body.setOrientation(LinearLayout.VERTICAL);
        summaryView=text("龍頭 —｜達量 —｜例外 —｜警報 0",12,pale);
        summaryView.setPadding(0,dp(3),0,dp(3));body.addView(summaryView);
        marketView=text("加權 —｜櫃買 —",12,pale);body.addView(marketView);
        sourceView=control("成交量："+ScoutPatrol.selectedSource(context)+" ⇄",this::toggleVolumeSource);body.addView(sourceView,new LinearLayout.LayoutParams(-1,dp(28)));
        statusView=text(current.label(),12,gold);statusView.setPadding(0,dp(7),0,dp(7));body.addView(statusView);
        LinearLayout footer=new LinearLayout(context);
        footer.addView(control("三竹",this::launchMtk),new LinearLayout.LayoutParams(0,dp(32),1));
        footer.addView(control("Yahoo",this::launchYahoo),new LinearLayout.LayoutParams(0,dp(32),1));
        footer.addView(control("歷史",this::launchHistory),new LinearLayout.LayoutParams(0,dp(32),1));
        footer.addView(control("透明度",this::cycleOpacity),new LinearLayout.LayoutParams(0,dp(32),1));
        body.addView(footer);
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
        params=new WindowManager.LayoutParams(Math.min(dp(320),Math.max(dp(180),screen-dp(16))),WindowManager.LayoutParams.WRAP_CONTENT,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,PixelFormat.TRANSLUCENT);
        params.gravity=Gravity.TOP|Gravity.LEFT;params.x=Math.max(0,screen-params.width-dp(8));params.y=dp(100);
        installDrag(title,false);installDrag(idleFrame,true);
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
        if(collapsed&&exitConfirm!=null)exitConfirm.setVisibility(View.GONE);
        root.setPadding(dp(collapsed?3:8),dp(collapsed?3:4),dp(collapsed?3:8),dp(collapsed?3:4));
        idleFrame.setVisibility(collapsed?View.VISIBLE:View.GONE);
        header.setVisibility(collapsed?View.GONE:View.VISIBLE);
        body.setVisibility(collapsed?View.GONE:View.VISIBLE);
        params.width=collapsed?dp(48):Math.min(dp(320),Math.max(dp(180),screen-dp(16)));
        params.height=collapsed?dp(48):WindowManager.LayoutParams.WRAP_CONTENT;
        if(right)params.x=oldRight-params.width;
        background();clamp();update();
        handler.removeCallbacks(ticker);
        if(attached)ticker.run();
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
        String mark=current.badge();
        badgeView.setText(mark);badgeView.setVisibility(mark.isEmpty()?View.GONE:View.VISIBLE);
        int badgeColor=0xff77634a;
        if(current.mode==ScoutStatus.Mode.L3)badgeColor=0xffbc201d;
        else if(current.mode==ScoutStatus.Mode.L2)badgeColor=0xffae550c;
        else if(current.mode==ScoutStatus.Mode.SCANNING)badgeColor=0xff8b6b20;
        else if(current.mode==ScoutStatus.Mode.STANDBY)badgeColor=0xff64502c;
        GradientDrawable shape=new GradientDrawable();shape.setColor(badgeColor);shape.setCornerRadius(dp(8));
        badgeView.setBackground(shape);
        idleIcon.setAlpha(current.mode==ScoutStatus.Mode.OFF_SESSION?0.43f:current.mode==ScoutStatus.Mode.L2||current.mode==ScoutStatus.Mode.L3?1f:0.78f);
        idleFrame.setContentDescription("展開當沖偵察機："+current.label());
        statusView.setText(patrolStatus==null?current.label():patrolStatus+"\n"+current.label());
        summaryView.setText(patrolSummary==null?"龍頭 —｜達量 —｜例外 —｜警報 "+((long)current.l2+current.l3):patrolSummary);
        if(patrolMarket!=null)marketView.setText(patrolMarket);
        background();
    }
    private void toggleVolumeSource(){String next="PChome".equals(ScoutPatrol.selectedSource(context))?"Yahoo":"PChome";ScoutPatrol.setSelectedSource(context,next);sourceView.setText("成交量："+next+" ⇄");Toast.makeText(context,"下輪採用 "+next+" 成交量，不混用來源",Toast.LENGTH_SHORT).show();}
    private void cycleOpacity(){opacity=opacity==208?160:opacity==160?240:208;background();}
    private void launchMtk(){
        try{
            Intent i=context.getPackageManager().getLaunchIntentForPackage("com.mtk");
            if(i==null){Toast.makeText(context,"未找到三竹 App",Toast.LENGTH_SHORT).show();return;}
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);context.startActivity(i);
        }catch(Exception e){Toast.makeText(context,"無法開啟三竹",Toast.LENGTH_SHORT).show();}
    }
    private void launchHistory(){
        try{context.startActivity(new Intent(context,HistoryActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));}
        catch(Exception e){Toast.makeText(context,"無法開啟歷史",Toast.LENGTH_SHORT).show();}
    }
    private void launchYahoo(){
        try{context.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("https://tw.stock.yahoo.com/")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));}
        catch(Exception e){Toast.makeText(context,"無法開啟 Yahoo",Toast.LENGTH_SHORT).show();}
    }
    void close(){handler.removeCallbacksAndMessages(null);if(attached){attached=false;try{wm.removeView(root);}catch(RuntimeException ignored){}}}
}
