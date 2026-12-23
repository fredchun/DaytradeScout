package org.fred.daytradescout;
import android.app.*;
import android.content.*;
import android.os.*;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;
public class ScoutService extends Service {
    static final String SHOW="org.fred.daytradescout.SHOW", STOP="org.fred.daytradescout.STOP";
    private FloatingWindow overlay;
    private ScoutPatrol patrol,draining;
    private final Handler switchHandler=new Handler(Looper.getMainLooper());
    private static volatile String dashboard="{}";private static ScoutService instance;private static boolean dashboardVisible;
    public static String dashboardJson(){return dashboard;}
    static void setDashboardJson(String json){dashboard=json;}
    static boolean dashboardVisible(){return dashboardVisible;}
    static void changeWatchGroup(){if(instance!=null)instance.restartPatrol("切換追蹤來源");}
    static void changeFilters(){if(instance!=null)instance.restartPatrol("套用標的過濾");}
    private void restartPatrol(String reason){
        if(patrol!=null){patrol.close();draining=patrol;patrol=null;}
        if(overlay!=null)overlay.resetWatchGroup(reason);
        switchHandler.removeCallbacksAndMessages(null);
        switchHandler.post(resumePatrol);
    }
    private final Runnable resumePatrol=new Runnable(){public void run(){
        if(instance!=ScoutService.this||overlay==null)return;
        if(draining!=null&&!draining.drained()){switchHandler.postDelayed(this,250);return;}
        draining=null;startPatrol();
    }};
    static void cycleIconOpacity(){if(instance!=null&&instance.overlay!=null)instance.overlay.cycleOpacity();}
    static void setDashboardVisible(boolean visible){dashboardVisible=visible;if(instance!=null&&instance.overlay!=null)instance.overlay.setDashboardVisible(visible);}
    private final BroadcastReceiver noticeDismiss=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){
            if("org.fred.daytradescout.DISMISS_NOTICE".equals(intent.getAction())&&overlay!=null)
                overlay.dismissAutoEvidence(intent.getLongExtra("event_id",-1L));
        }
    };
    private boolean noticeReceiverRegistered;
    @Override public void onCreate(){
        super.onCreate();instance=this;
        IntentFilter filter=new IntentFilter("org.fred.daytradescout.DISMISS_NOTICE");
        if(Build.VERSION.SDK_INT>=33)registerReceiver(noticeDismiss,filter,Context.RECEIVER_EXPORTED);
        else registerReceiver(noticeDismiss,filter);
        noticeReceiverRegistered=true;
    }
    // Reserved for verified live engine integration; currently no live producer.
    void publishSnapshot(ScoutStatus.Snapshot snapshot){
        new Handler(Looper.getMainLooper()).post(()->{if(overlay!=null)overlay.setSnapshot(snapshot);});
    }
    @Override public IBinder onBind(Intent i){return null;}
    @Override public int onStartCommand(Intent i,int flags,int startId){
        if(i==null){stopSelf();return START_NOT_STICKY;}
        if(STOP.equals(i.getAction())){if(overlay!=null)overlay.requestStop();else stopSelf();return START_NOT_STICKY;}
        try {
            final String channel="scout_overlay";
            if(Build.VERSION.SDK_INT>=26){
                NotificationManager nm=getSystemService(NotificationManager.class);
                nm.createNotificationChannel(new NotificationChannel(channel,"當沖偵察機",NotificationManager.IMPORTANCE_LOW));
            }
            PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,ScoutService.class).setAction(STOP),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
            PendingIntent open=PendingIntent.getActivity(this,2,new Intent(this,ScoutActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder nb=Build.VERSION.SDK_INT>=26?new Notification.Builder(this,channel):new Notification.Builder(this);
            nb.setSmallIcon(android.R.drawable.ic_menu_search).setContentTitle("當沖偵察機").setContentText("120秒巡邏｜唯讀大富貴自選股").setOngoing(true).setContentIntent(open).addAction(android.R.drawable.ic_menu_close_clear_cancel,"結束確認",stop);
            startForeground(103,nb.build());
            if(!Settings.canDrawOverlays(this)){stopSelf();return START_NOT_STICKY;}
            if(overlay==null){try(android.database.sqlite.SQLiteDatabase db=ScoutPatrol.openHistory(this)){}overlay=new FloatingWindow(this,this::stopSelf);overlay.show();overlay.setDashboardVisible(dashboardVisible);}
            if(draining==null)startPatrol();
        } catch(Exception e){
            Log.e("DayTradeScout","Overlay failed",e);
            Toast.makeText(this,"浮窗啟動失敗："+e.getClass().getSimpleName(),Toast.LENGTH_LONG).show();
            stopSelf();
        }
        return START_NOT_STICKY;
    }
    private void startPatrol(){
        if(patrol==null){patrol=new ScoutPatrol(this,new ScoutPatrol.Listener(){
                @Override public void groupCount(int count){if(overlay!=null)overlay.setGroupCount(count);}
                @Override public void filterCounts(int valid,int eligible,int rejected,int waiting,int active){if(overlay!=null)overlay.setFilterCounts(valid,eligible,rejected,waiting,active);}
                @Override public void update(String summary,String market,String status,ScoutStatus.Snapshot snapshot){if(overlay!=null)overlay.setPatrol(summary,market,status,snapshot);}
                @Override public void active(java.util.Set<Long> ids){if(overlay!=null)overlay.setActive(ids);}
                @Override public void tracking(java.util.List<String> rows){if(overlay!=null)overlay.setTracking(rows);}
                @Override public void pending(java.util.List<String> rows){if(overlay!=null)overlay.setPending(rows);}
                @Override public void metadata(java.util.Map<String,Integer> counts,java.util.Map<String,String> sectors){if(overlay!=null)overlay.setMetadata(counts,sectors);}
                @Override public void turn(long eventId,String code,String name,double angle,long confirmed,long lots,boolean volumeVerified,long observed,double referencePrice,int direction,int researchDirection,long referencePriceTs,String triggerRoute,String source){if(overlay!=null)overlay.showTurn(eventId,code,name,angle,confirmed,lots,volumeVerified,observed,referencePrice,direction,researchDirection);if(volumeVerified&&(direction==1||direction==-1)&&DfgObservation.launch(ScoutService.this,code,true,eventId,confirmed,referencePrice,referencePriceTs,direction,triggerRoute,source)&&overlay!=null)overlay.recordAutoEvidence(eventId,code,name,confirmed,referencePrice,referencePriceTs,direction,triggerRoute,source);}
            });patrol.start();}
    }
    @Override public void onDestroy(){
        switchHandler.removeCallbacksAndMessages(null);
        if(draining!=null){draining.close();draining=null;}
        if(noticeReceiverRegistered){unregisterReceiver(noticeDismiss);noticeReceiverRegistered=false;}
        instance=null;dashboard="{}";
        if(patrol!=null){patrol.close();patrol=null;}
        if(overlay!=null){overlay.close();overlay=null;}
        if(Build.VERSION.SDK_INT>=24) stopForeground(STOP_FOREGROUND_REMOVE); else stopForeground(true);
        super.onDestroy();
    }
}
