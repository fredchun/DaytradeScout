package org.fred.daytradescout;
import java.util.ArrayDeque;

public class AttackRulesTest {
    static void check(boolean ok,String name){if(!ok)throw new AssertionError(name);}
    static ArrayDeque<AttackRules.Sample> scenario(double p,int priceDir,int bookDir,long increment){
        ArrayDeque<AttackRules.Sample> q=new ArrayDeque<>();
        long b=bookDir>0?900:100,a=bookDir>0?100:900;
        for(int i=0;i<3;i++)check(AttackRules.append(q,new AttackRules.Sample(100+i*30,1000+i*increment,b,a,p*(1+priceDir*.002*i))),"append");
        return q;
    }
    public static void main(String[] args){
        check(AttackRules.evaluate(scenario(50,1,1,90),1,1,.1).direction==1,"bullish");
        check(AttackRules.evaluate(scenario(50,-1,-1,90),1,-1,.1).direction==-1,"bearish");
        check(AttackRules.evaluate(scenario(50,-1,1,90),1,1,.1).direction==0,"false support");
        check(AttackRules.evaluate(scenario(50,1,-1,90),1,1,.1).direction==0,"absorption pending");
        check(AttackRules.evaluate(scenario(50,0,1,900),1,1,.1).direction==0,"hot but flat");
        check(AttackRules.evaluate(scenario(50,1,1,90),1,0,.1).direction==0,"missing structure");
        check(AttackRules.evaluate(scenario(50,1,1,90),1,-1,.1).direction==0,"opposite structure");
        check(AttackRules.evaluate(scenario(50,1,1,90),Double.NaN,1,.1).direction==0,"missing baseline");
        check(AttackRules.evaluate(scenario(30,1,1,900),10,1,.05).direction==1,"low price/high lots");
        check(AttackRules.evaluate(scenario(500,1,1,90),1,1,.5).direction==1,"high price/low lots");
        check(AttackRules.evaluate(scenario(50,1,1,30),2,1,.1).cool,"cool");
        ArrayDeque<AttackRules.Sample> q=scenario(50,1,1,90);
        check(!AttackRules.append(q,new AttackRules.Sample(160,1300,900,100,51)),"duplicate time");
        check(!AttackRules.append(q,new AttackRules.Sample(190,900,900,100,51)),"volume rollback");
        check(AttackRules.append(q,new AttackRules.Sample(300,1300,900,100,51))&&q.size()==1,"gap resets evidence");
        check(AttackRules.evaluate(q,1,1,.1).direction==0,"gap no attack");
        ArrayDeque<AttackRules.Sample> staggered=new ArrayDeque<>();
        for(int i=0;i<3;i++)check(AttackRules.append(staggered,new AttackRules.Sample(100+i*55,1000+i*220,900,100,50+i*.2)),"staggered");
        check(AttackRules.evaluate(staggered,1,1,.1).direction==1,"three minute window tolerates staggered samples");
        check(!AttackRules.append(staggered,new AttackRules.Sample(210,1440,900,100,50.4)),"duplicate not counted");
        check(staggered.size()==3,"duplicate preserves valid samples");
        check(AttackRules.append(staggered,new AttackRules.Sample(250,1600,900,100,50.3)),"new opposite trade");
        check(AttackRules.evaluate(staggered,1,1,.1).direction==0,"latest opposite move veto");
        AttackRules.Result lowHeat=AttackRules.evaluate(scenario(50,1,1,30),2,1,.1);
        check(lowHeat.direction==0&&lowHeat.preliminary==1,"low heat retains bullish hypothesis");
        AttackRules.Result coldShort=AttackRules.evaluate(scenario(50,-1,-1,30),2,-1,.1);
        check(coldShort.direction==0&&coldShort.preliminary==-1,"low heat retains bearish hypothesis");
        check(AttackRules.evaluate(scenario(50,1,1,90),Double.NaN,1,.1).preliminary==1,"missing baseline does not erase direction");
        check(AttackRules.evaluate(scenario(50,-1,1,90),1,1,.1).preliminary==0,"false support vetoes preliminary");
        check(AttackRules.evaluate(scenario(50,1,-1,90),1,1,.1).preliminary==0,"opposite book vetoes preliminary");
        check(AttackRules.evaluate(scenario(50,1,1,90),1,0,.1).preliminary==1,"price and book preliminary without BB");
        ArrayDeque<AttackRules.Sample> one=new ArrayDeque<>();
        AttackRules.append(one,new AttackRules.Sample(100,1000,900,100,50));
        check(AttackRules.evaluate(one,1,0,.1).preliminary==0,"book alone not directional");
        check(AttackRules.evaluate(one,1,1,.1).preliminary==1,"completed structure gives preliminary");
        check(AttackRules.evaluate(one,1,-1,.1).preliminary==0,"single contradictory book veto");
        check(AttackRules.evaluate(staggered,1,1,.1).preliminary==0,"latest opposite move invalidates preliminary");
        System.out.println("AttackRules R3 direction-first tests passed");
    }
}
