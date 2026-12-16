package org.fred.daytradescout;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;
import android.widget.Toast;
import org.qtproject.qt.android.bindings.QtActivity;
public class ScoutActivity extends QtActivity {
    private boolean pendingOverlay = false;
    public void openScoutOverlay() {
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
        super.onResume();
        if(pendingOverlay) {
            pendingOverlay=false;
            if(Settings.canDrawOverlays(this)) startOverlay();
            else Toast.makeText(this,"尚未取得浮窗權限",Toast.LENGTH_SHORT).show();
        }
    }
    private void startOverlay() {
        try {
            Intent i=new Intent(this,ScoutService.class);
            i.setAction(ScoutService.SHOW);
            if(android.os.Build.VERSION.SDK_INT>=26) startForegroundService(i); else startService(i);
            moveTaskToBack(true);
        } catch(Exception e) {
            Toast.makeText(this,"浮窗服務啟動失敗："+e.getClass().getSimpleName(),Toast.LENGTH_LONG).show();
        }
    }
    public void openDataAccess(){
        try{if(android.os.Build.VERSION.SDK_INT>=30&&!android.os.Environment.isExternalStorageManager())startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,Uri.parse("package:"+getPackageName())));else Toast.makeText(this,"已有共用資料讀取授權",Toast.LENGTH_SHORT).show();}catch(Exception e){Toast.makeText(this,"請在系統設定允許共用資料存取",Toast.LENGTH_LONG).show();}
    }
    public void stopScoutOverlay() {pendingOverlay=false;stopService(new Intent(this,ScoutService.class));}
}
