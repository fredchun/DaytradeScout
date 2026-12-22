package org.fred.daytradescout;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.ComponentName;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.widget.Toast;

// One isolated, read-only inter-app handoff. No trading calls, credentials or order actions.
final class DfgObservation {
    static final String PACKAGE="org.localtools.stockworkbench";
    static final String ACTIVITY=PACKAGE+".ScoutObservationActivity";
    static final String ACTION=PACKAGE+".OBSERVE_STOCK";
    private static final String PREF="scout_observation";
    private static final long AUTO_COOLDOWN_MS=30000L;
    private static long lastAutoAt=-AUTO_COOLDOWN_MS, lastEvent=-1;
    static boolean automatic(Context context){return context.getSharedPreferences(PREF,Context.MODE_PRIVATE).getBoolean("automatic",true);}
    static void setAutomatic(Context context,boolean enabled){context.getSharedPreferences(PREF,Context.MODE_PRIVATE).edit().putBoolean("automatic",enabled).apply();}
    static boolean valid(String symbol){return symbol!=null&&symbol.matches("[0-9]{4,6}(\\.(TW|TWO))?");}
    static boolean launch(Context context,String symbol,boolean automatic,long eventId,long confirmedSec){
        return launch(context,symbol,automatic,eventId,confirmedSec,Double.NaN,0,0,"","");
    }
    static boolean launch(Context context,String symbol,boolean automatic,long eventId,long confirmedSec,double price,long priceTs,int direction,String triggerRoute,String source){
        if(!valid(symbol))return false;
        if(automatic){
            if(!Double.isFinite(price)||price<=0||priceTs<=0||priceTs>confirmedSec||(direction!=1&&direction!=-1))return false;
            long current=SystemClock.elapsedRealtime();
            long age=System.currentTimeMillis()/1000- confirmedSec;
            if(!automatic(context)||eventId<=0||eventId==lastEvent||age<0||age>15||current-lastAutoAt<AUTO_COOLDOWN_MS)return false;
            KeyguardManager lock=context.getSystemService(KeyguardManager.class);
            PowerManager power=context.getSystemService(PowerManager.class);
            if(lock==null||power==null||lock.isKeyguardLocked()||!power.isInteractive())return false;
            lastEvent=eventId;
            lastAutoAt=current;
        }
        try{
            Intent intent=new Intent(ACTION);
            intent.setComponent(new ComponentName(PACKAGE,ACTIVITY));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
            intent.putExtra("stock_symbol",symbol);
            intent.putExtra("issued_ms",System.currentTimeMillis());
            intent.putExtra("scout_event_id",eventId);
            // Snapshot evidence comes from the committed Scout event, not the downstream quote.
            if(automatic){
                intent.putExtra("scout_confirmed_sec",confirmedSec);
                intent.putExtra("scout_reference_price",price);
                intent.putExtra("scout_price_sec",priceTs);
                intent.putExtra("scout_direction",direction);
                intent.putExtra("scout_trigger_route",triggerRoute);
                intent.putExtra("scout_source",source);
                intent.putExtra("scout_reason","ATTACK_CONFIRMED");
            }
            if(intent.resolveActivity(context.getPackageManager())==null){
                if(!automatic)Toast.makeText(context,"請先更新大富貴 R9.3.7",Toast.LENGTH_LONG).show();
                return false;
            }
            context.startActivity(intent);
            Log.i("DayTradeScout","Observation requested "+symbol+" automatic="+automatic+" event="+eventId);
            return true;
        }catch(Exception e){
            Log.w("DayTradeScout","Observation handoff failed",e);
            if(!automatic)Toast.makeText(context,"無法開啟大富貴，請確認已安裝新版",Toast.LENGTH_LONG).show();
            return false;
        }
    }
}
