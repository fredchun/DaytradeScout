package org.fred.daytradescout;
import java.util.*;
public class TurnIntegrityTest {
    static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    public static void main(String[] args){
        long bar=1800000000L;
        check(TurnIntegrity.key("2471.TW",bar).equals(TurnIntegrity.key("2471.TW",bar)),"canonical key independent of angle");
        check(!TurnIntegrity.key("2471.TW",bar).equals(TurnIntegrity.key("2471.TW",bar+60)),"adjacent bars remain distinct");
        check(!TurnIntegrity.key("2471.TW",bar).equals(TurnIntegrity.key("2471.TWO",bar)),"market identity");
        boolean rejected=false;try{TurnIntegrity.key("2471.TW",bar+1);}catch(IllegalArgumentException ex){rejected=true;}
        check(rejected,"reject scan timestamp as bar identity");
        check(TurnIntegrity.CONFLICT.equals(TurnIntegrity.merge(TurnIntegrity.LONG,TurnIntegrity.SHORT)),"opposite evidence exclusive conflict");
        check(TurnIntegrity.LONG.equals(TurnIntegrity.merge(TurnIntegrity.LONG,TurnIntegrity.LONG)),"same direction merged");
        check(TurnIntegrity.CONFLICT.equals(TurnIntegrity.merge(TurnIntegrity.CONFLICT,TurnIntegrity.LONG)),"conflict not overridden");
        check(TurnIntegrity.direction(TurnIntegrity.CONFLICT)==0&&TurnIntegrity.direction(TurnIntegrity.PENDING)==0,"exclude unresolved");
        check(TurnIntegrity.LONG.equals(TurnIntegrity.assess(1,.8,1.1,.5,true).state),"positive price and book");
        check(TurnIntegrity.SHORT.equals(TurnIntegrity.assess(-1,-.8,-1.1,-.5,true).state),"negative price and book");
        check(TurnIntegrity.CONFLICT.equals(TurnIntegrity.assess(1,.8,1.1,-.5,true).state),"opposite book");
        check(TurnIntegrity.CONFLICT.equals(TurnIntegrity.assess(0,.8,-1.1,.5,true).state),"opposite time horizons");
        check(TurnIntegrity.PENDING.equals(TurnIntegrity.assess(1,.8,1.1,.5,false).state),"stale book cannot validate");
        check(TurnIntegrity.PENDING.equals(TurnIntegrity.assess(0,0,0,.9,true).state),"book alone not direction");
        System.out.println("TurnIntegrity tests passed");
    }
}
