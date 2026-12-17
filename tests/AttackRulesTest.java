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
        System.out.println("AttackRules direction-first tests passed");
    }
}
