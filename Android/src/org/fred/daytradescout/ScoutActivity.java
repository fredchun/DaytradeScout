package org.fred.daytradescout;
import android.content.Intent;
import android.app.AlertDialog;
import android.view.KeyEvent;
import android.net.Uri;
import android.provider.Settings;
import android.widget.Toast;
import org.qtproject.qt.android.bindings.QtActivity;
public class ScoutActivity extends QtActivity {
    private boolean pendingOverlay = false, backgroundOnStart=false;
    private AlertDialog exitDialog;
    public void startScoutDashboard(){requestOverlay(false);}
    public void openScoutOverlay(){requestOverlay(true);}
    private void requestOverlay(boolean background){
        backgroundOnStart=background;
        if(!Settings.canDrawOverlays(this)) {
            if(pendingOverlay) return;
            pendingOverlay=true;
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:"+getPackageName())));
            } catch(Exception e) {
                pendingOverlay=false;
                Toast.makeText(this,"請在系統設定開啟浮窗授權",Toast.LENGTH_LONG).show();
            }
            return;
        }
        startOverlay();
    }
    @Override public void onResume() {
        super.onResume();ScoutService.setDashboardVisible(true);
        if(pendingOverlay) {
            pendingOverlay=false;
            if(Settings.canDrawOverlays(this)) startOverlay();
            else Toast.makeText(this,"尚未取得浮窗權限",Toast.LENGTH_SHORT).show();
        }
        handleStopRequest(getIntent());
    }
    @Override protected void onNewIntent(Intent intent){super.onNewIntent(intent);setIntent(intent);handleStopRequest(intent);}
    private void handleStopRequest(Intent intent){if(intent!=null&&intent.getBooleanExtra("scout_confirm_stop",false)){intent.removeExtra("scout_confirm_stop");confirmExit(false);}}
    public void cycleScoutIconOpacity(){ScoutService.cycleIconOpacity();}
    private void startOverlay() {
        try {
            Intent i=new Intent(this,ScoutService.class);
            i.setAction(ScoutService.SHOW);
            if(android.os.Build.VERSION.SDK_INT>=26) startForegroundService(i); else startService(i);
            if(backgroundOnStart)moveTaskToBack(true);
        } catch(Exception e) {
            Toast.makeText(this,"浮窗服務啟動失敗："+e.getClass().getSimpleName(),Toast.LENGTH_LONG).show();
        }
    }
    @Override protected void onPause(){ScoutService.setDashboardVisible(false);super.onPause();}
    public void openScoutHistory(long id,String code,boolean mtk){Intent i=new Intent(this,HistoryActivity.class);if(id>0)i.putExtra("event_id",id);else if(!mtk&&code!=null&&!code.isEmpty())i.putExtra("manual_symbol",code);if(mtk&&id>0)i.putExtra("mtk_handoff_symbol",code);startActivity(i);}
    public void openScoutReview(long id,String symbol){
        Intent i=new Intent(this,HistoryActivity.class);
        if(id>0)i.putExtra("event_id",id);
        if(symbol!=null&&!symbol.isEmpty())i.putExtra("review_symbol",symbol);
        startActivity(i);
    }
    public boolean scoutAutoObservation(){return DfgObservation.automatic(this);}
    public void setScoutAutoObservation(boolean enabled){DfgObservation.setAutomatic(this,enabled);}
    public void openScoutObservation(String symbol){DfgObservation.launch(this,symbol,false,-1,0);}
    public String scoutFilterJson(){return ScoutPatrol.selectedFilterJson(this);}
    public boolean setScoutFiltersJson(String json){
        ScoutRules.PoolFilter before=ScoutPatrol.selectedFilter(this);
        if(!ScoutPatrol.saveFilter(this,json))return false;
        if(!before.same(ScoutPatrol.selectedFilter(this)))new android.os.Handler(android.os.Looper.getMainLooper()).post(ScoutService::changeFilters);
        return true;
    }
    public void setScoutSource(String source){ScoutPatrol.setSelectedSource(this,source);}
    public void setScoutWatchGroup(String group){
        String next=ScoutPatrol.normalizeGroup(group);
        if(next.equals(ScoutPatrol.selectedGroup(this)))return;
        ScoutPatrol.setSelectedGroup(this,next);
        ScoutService.changeWatchGroup();
    }
    public void openDataAccess(){
        try{if(android.os.Build.VERSION.SDK_INT>=30&&!android.os.Environment.isExternalStorageManager())startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,Uri.parse("package:"+getPackageName())));else Toast.makeText(this,"已有共用資料讀取授權",Toast.LENGTH_SHORT).show();}catch(Exception e){Toast.makeText(this,"請在系統設定允許共用資料存取",Toast.LENGTH_LONG).show();}
    }
    public void stopScoutOverlay() {confirmExit(false);}
    private void confirmExit(boolean back){
        if(isFinishing()||isDestroyed()||(exitDialog!=null&&exitDialog.isShowing()))return;
        AlertDialog.Builder b=new AlertDialog.Builder(this)
            .setTitle("確定結束當沖偵察機？")
            .setMessage("結束將停止浮窗及背景巡邏，已儲存的歷史資料不會刪除。")
            .setNegativeButton("取消",null)
            .setPositiveButton("確定結束",(dialog,which)->{
                pendingOverlay=false;
                stopService(new Intent(this,ScoutService.class));
                if(back)finishAndRemoveTask();
            });
        if(back)b.setNeutralButton("返回桌面（繼續巡邏）",(dialog,which)->moveTaskToBack(true));
        exitDialog=b.create();exitDialog.show();
    }
    @Override public boolean dispatchKeyEvent(KeyEvent e){
        if(e.getKeyCode()==KeyEvent.KEYCODE_BACK){
            if(e.getAction()==KeyEvent.ACTION_UP&&!e.isCanceled())confirmExit(true);
            return true;
        }
        return super.dispatchKeyEvent(e);
    }
    @Override public void onBackPressed(){confirmExit(true);}
    @Override protected void onDestroy(){
        if(exitDialog!=null){exitDialog.dismiss();exitDialog=null;}
        super.onDestroy();
    }
}
