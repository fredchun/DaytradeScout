package org.fred.daytradescout;
import java.util.Calendar;
import java.util.TimeZone;
final class ScoutStatus {
    enum Mode { OFF_SESSION, TRIAL_ONLY, FEED_STALE, STANDBY, SCANNING, L2, L3 }
    // A future in-process producer must provide verified LIVE data only.
    static final class Snapshot {
        final boolean tradingDayVerified, liveVerified, scanning;
        final int l2,l3;
        final long observedMs, validUntilMs;
        Snapshot(boolean day,boolean live,boolean scanning,int l2,int l3,long observed,long until){
            tradingDayVerified=day;liveVerified=live;this.scanning=scanning;
            this.l2=l2;this.l3=l3;observedMs=observed;validUntilMs=until;
        }
    }
    final Mode mode; final int l2,l3;
    private ScoutStatus(Mode mode,int l2,int l3){this.mode=mode;this.l2=l2;this.l3=l3;}
    static boolean regularHours(long now){
        Calendar c=Calendar.getInstance(TimeZone.getTimeZone("Asia/Taipei"));
        c.setTimeInMillis(now);
        int day=c.get(Calendar.DAY_OF_WEEK), minute=c.get(Calendar.HOUR_OF_DAY)*60+c.get(Calendar.MINUTE);
        return day>=Calendar.MONDAY&&day<=Calendar.FRIDAY&&minute>=540&&minute<810;
    }
    static boolean alertHours(long now){
        Calendar c=Calendar.getInstance(TimeZone.getTimeZone("Asia/Taipei"));c.setTimeInMillis(now);
        return regularHours(now)&&ScoutRules.alertMinute(c.get(Calendar.HOUR_OF_DAY)*60+c.get(Calendar.MINUTE));
    }
    static ScoutStatus resolve(long now,Snapshot s){
        if(!regularHours(now))return new ScoutStatus(Mode.OFF_SESSION,0,0);
        if(s==null||!s.tradingDayVerified||!s.liveVerified)return new ScoutStatus(Mode.TRIAL_ONLY,0,0);
        if(s.observedMs<=0||s.observedMs>now||s.validUntilMs<=now||s.validUntilMs<s.observedMs||
            s.validUntilMs-s.observedMs>300000L||s.l2<0||s.l3<0)
            return new ScoutStatus(Mode.FEED_STALE,0,0);
        if(alertHours(now)&&s.l3>0)return new ScoutStatus(Mode.L3,s.l2,s.l3);
        if(alertHours(now)&&s.l2>0)return new ScoutStatus(Mode.L2,s.l2,0);
        return new ScoutStatus(s.scanning?Mode.SCANNING:Mode.STANDBY,0,0);
    }
    String badge(){
        if(mode==Mode.L2||mode==Mode.L3){long n=(long)l2+l3;return n>99?"99+":Long.toString(n);}
        if(mode==Mode.SCANNING)return "巡";
        if(mode==Mode.STANDBY)return "待";
        if(mode==Mode.TRIAL_ONLY||mode==Mode.FEED_STALE)return "!";
        return "";
    }
    String label(){
        switch(mode){
            case OFF_SESSION:return "非交易時段｜巡邏停止";
            case TRIAL_ONLY:return "TRIAL_ONLY｜行情或交易日待驗證";
            case FEED_STALE:return "FEED_STALE｜即時資料過期";
            case STANDBY:return "盤中待命｜無警報";
            case SCANNING:return "巡邏中｜無警報";
            case L2:case L3:return "有效警報 L2 "+l2+"｜L3 "+l3;
            default:return "";
        }
    }
}
