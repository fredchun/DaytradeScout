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

final class FloatingWindow {
    private final Context context;
    private final Runnable stop;
    private final WindowManager wm;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private LinearLayout root,body,header;
    private TextView clock,mini;
    private WindowManager.LayoutParams params;
    private boolean attached=false,collapsed=false;
    private int opacity=208;
    private final int gold=0xffd6b77c, pale=0xffe8dfcf;
    private final Runnable ticker=new Runnable(){public void run(){
        if(!attached)return;
        clock.setText(new SimpleDateFormat("HH:mm:ss",Locale.TAIWAN).format(new Date()));
        handler.postDelayed(this,1000);
    }};
    FloatingWindow(Context c,Runnable s){context=c;stop=s;wm=(WindowManager)c.getSystemService(Context.WINDOW_SERVICE);}
    private int dp(float n){return Math.round(n*context.getResources().getDisplayMetrics().density);}
    private TextView text(String value,int size,int color){
        TextView t=new TextView(context);t.setText(value);t.setTextSize(size);t.setTextColor(color);
        t.setGravity(Gravity.CENTER_VERTICAL);t.setIncludeFontPadding(false);return t;
    }
    private void background(){
        GradientDrawable bg=new GradientDrawable();bg.setColor(Color.argb(opacity,15,15,15));bg.setCornerRadius(dp(5));bg.setStroke(dp(1),gold);root.setBackground(bg);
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
        header=new LinearLayout(context);header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title=text("當沖偵察機",14,gold);header.addView(title,new LinearLayout.LayoutParams(0,dp(34),1));
        clock=text("",11,pale);header.addView(clock,new LinearLayout.LayoutParams(-2,dp(34)));
        mini=control("－",this::toggle);header.addView(mini,new LinearLayout.LayoutParams(dp(34),dp(34)));
        header.addView(control("×",stop),new LinearLayout.LayoutParams(dp(34),dp(34)));root.addView(header);
        body=new LinearLayout(context);body.setOrientation(LinearLayout.VERTICAL);
        line("龍頭 —｜達量 —｜例外 —｜警報 0");
        line("加權 —｜櫃買 —");
        TextView status=text("巡邏未啟動｜行情待驗證",12,gold);status.setPadding(0,dp(7),0,dp(7));body.addView(status);
        LinearLayout footer=new LinearLayout(context);
        footer.addView(control("三竹",this::launchMtk),new LinearLayout.LayoutParams(0,dp(32),1));
        footer.addView(control("Yahoo",this::launchYahoo),new LinearLayout.LayoutParams(0,dp(32),1));
        footer.addView(control("歷史",()->Toast.makeText(context,"回溯功能尚未接通",Toast.LENGTH_SHORT).show()),new LinearLayout.LayoutParams(0,dp(32),1));
        footer.addView(control("透明度",this::cycleOpacity),new LinearLayout.LayoutParams(0,dp(32),1));
        body.addView(footer);root.addView(body);
        int screen=context.getResources().getDisplayMetrics().widthPixels;
        params=new WindowManager.LayoutParams(Math.min(dp(320),Math.max(dp(180),screen-dp(16))),WindowManager.LayoutParams.WRAP_CONTENT,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,PixelFormat.TRANSLUCENT);
        params.gravity=Gravity.TOP|Gravity.LEFT;params.x=dp(8);params.y=dp(100);
        title.setOnTouchListener(new View.OnTouchListener(){
            float x,y;int px,py;
            public boolean onTouch(View v,MotionEvent e){
                switch(e.getActionMasked()){
                    case MotionEvent.ACTION_DOWN:x=e.getRawX();y=e.getRawY();px=params.x;py=params.y;return true;
                    case MotionEvent.ACTION_MOVE:params.x=px+Math.round(e.getRawX()-x);params.y=py+Math.round(e.getRawY()-y);clamp();update();return true;
                    case MotionEvent.ACTION_UP:v.performClick();return true;
                    case MotionEvent.ACTION_CANCEL:return true;
                    default:return false;
                }
            }
        });
        wm.addView(root,params);attached=true;ticker.run();
    }
    private void clamp(){
        int w=context.getResources().getDisplayMetrics().widthPixels,h=context.getResources().getDisplayMetrics().heightPixels;
        params.x=Math.max(0,Math.min(params.x,Math.max(0,w-params.width)));
        params.y=Math.max(0,Math.min(params.y,Math.max(0,h-dp(65)-root.getHeight())));
    }
    private void update(){if(attached)try{wm.updateViewLayout(root,params);}catch(RuntimeException ignored){}}
    private void toggle(){
        collapsed=!collapsed;body.setVisibility(collapsed?View.GONE:View.VISIBLE);mini.setText(collapsed?"＋":"－");
        int screen=context.getResources().getDisplayMetrics().widthPixels;
        params.width=Math.min(dp(collapsed?235:320),Math.max(dp(180),screen-dp(16)));clamp();update();
    }
    private void cycleOpacity(){opacity=opacity==208?160:opacity==160?240:208;background();}
    private void launchMtk(){
        try{
            Intent i=context.getPackageManager().getLaunchIntentForPackage("com.mtk");
            if(i==null){Toast.makeText(context,"未找到三竹 App",Toast.LENGTH_SHORT).show();return;}
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);context.startActivity(i);
        }catch(Exception e){Toast.makeText(context,"無法開啟三竹",Toast.LENGTH_SHORT).show();}
    }
    private void launchYahoo(){
        try{context.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("https://tw.stock.yahoo.com/")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));}
        catch(Exception e){Toast.makeText(context,"無法開啟 Yahoo",Toast.LENGTH_SHORT).show();}
    }
    void close(){handler.removeCallbacksAndMessages(null);if(attached){attached=false;try{wm.removeView(root);}catch(RuntimeException ignored){}}}
}
