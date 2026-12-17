package org.fred.daytradescout;
import java.util.Calendar;
import java.util.TimeZone;
public class ScoutStatusTest {
    static long at(int h,int m){
        Calendar c=Calendar.getInstance(TimeZone.getTimeZone("Asia/Taipei"));
        c.clear();c.set(2026,11,16,h,m);return c.getTimeInMillis();
    }
    static void check(boolean x){if(!x)throw new AssertionError();}
    public static void main(String[] args){
        long n=at(10,0);
        check(ScoutStatus.resolve(at(14,0),null).mode==ScoutStatus.Mode.OFF_SESSION);
        check(ScoutStatus.resolve(n,null).mode==ScoutStatus.Mode.TRIAL_ONLY);
        check(ScoutStatus.resolve(n,new ScoutStatus.Snapshot(true,true,false,0,0,n-1000,n+1000)).mode==ScoutStatus.Mode.STANDBY);
        check(ScoutStatus.resolve(n,new ScoutStatus.Snapshot(true,true,true,0,0,n-1000,n+1000)).mode==ScoutStatus.Mode.SCANNING);
        ScoutStatus l2=ScoutStatus.resolve(n,new ScoutStatus.Snapshot(true,true,true,2,0,n-1000,n+1000));
        check(l2.mode==ScoutStatus.Mode.L2&&l2.badge().equals("2"));
        ScoutStatus l3=ScoutStatus.resolve(n,new ScoutStatus.Snapshot(true,true,false,2,1,n-1000,n+1000));
        check(l3.mode==ScoutStatus.Mode.L3&&l3.badge().equals("3"));
        check(ScoutStatus.resolve(n,new ScoutStatus.Snapshot(true,true,false,2,1,n-2000,n-1)).mode==ScoutStatus.Mode.FEED_STALE);
        check(ScoutStatus.resolve(n,new ScoutStatus.Snapshot(true,false,true,2,1,n-1000,n+1000)).mode==ScoutStatus.Mode.TRIAL_ONLY);
        check(ScoutStatus.resolve(n,new ScoutStatus.Snapshot(true,true,false,0,1,n+1,n+1000)).mode==ScoutStatus.Mode.FEED_STALE);
        check(ScoutStatus.alertHours(at(11,59)));check(!ScoutStatus.alertHours(at(12,0)));check(!ScoutStatus.regularHours(at(13,30)));
        long noon=at(12,0);check(ScoutStatus.resolve(noon,new ScoutStatus.Snapshot(true,true,false,0,1,noon-1000,noon+1000)).mode==ScoutStatus.Mode.STANDBY);
        System.out.println("Scout status tests passed");
    }
}
