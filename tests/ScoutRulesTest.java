package org.fred.daytradescout;
public class ScoutRulesTest {
 static void c(boolean b){if(!b)throw new AssertionError();}
 public static void main(String[] args){
  c(ScoutRules.minimum(539)==-1);c(ScoutRules.minimum(540)==1000);c(ScoutRules.minimum(544)==1000);c(ScoutRules.minimum(545)==3000);c(ScoutRules.minimum(570)==3000);c(ScoutRules.minimum(810)==-1);
  c(ScoutRules.angleLevel(-.2,.15)==3);c(ScoutRules.angleLevel(.01,.02)==0);c(ScoutRules.angleLevel(.3,.02)==0);
  c(ScoutRules.level(3,2.5,4,2.5,.5,3,true)==3);c(ScoutRules.level(3,2.5,4,2.5,.5,2.5,true)==2);c(ScoutRules.level(2,1.5,2.5,1.5,.2,3,true)==2);c(ScoutRules.level(3,4,5,3,1,1,true)==0);c(ScoutRules.level(3,4,5,3,1,5,false)==0);c(ScoutRules.level(3,4,5,Double.NaN,1,5,true)==0);
  c(ScoutRules.domLevel(400,100)==0);c(ScoutRules.domLevel(450,100)==2);c(ScoutRules.domLevel(1000,100)==3);
  System.out.println("Scout threshold and MSO-V tests passed");
 }
}
