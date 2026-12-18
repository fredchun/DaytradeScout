package org.fred.daytradescout;
public class ScoutRulesTest {
 static void c(boolean b){if(!b)throw new AssertionError();}
 public static void main(String[] args){
  c(ScoutRules.minimum(539)==-1);c(ScoutRules.minimum(540)==1000);c(ScoutRules.minimum(544)==1000);c(ScoutRules.minimum(545)==3000);c(ScoutRules.minimum(570)==3000);c(ScoutRules.minimum(810)==-1);
  c(ScoutRules.angleLevel(-.2,.15)==3);c(ScoutRules.angleLevel(.01,.02)==0);c(ScoutRules.angleLevel(.3,.02)==0);
  c(ScoutRules.level(3,2.5,4,2.5,.5,3,true)==3);c(ScoutRules.level(3,2.5,4,2.5,.5,2.5,true)==2);c(ScoutRules.level(2,1.5,2.5,1.5,.2,3,true)==2);c(ScoutRules.level(3,4,5,3,1,1,true)==0);c(ScoutRules.level(3,4,5,3,1,5,false)==0);c(ScoutRules.level(3,4,5,Double.NaN,1,5,true)==0);
  c(ScoutRules.domLevel(400,100)==0);c(ScoutRules.domLevel(450,100)==2);c(ScoutRules.domLevel(1000,100)==3);
  // 09:37:19, last market close at 09:35:00; usable background, not a fresh alert.
  c(ScoutRules.contextFresh(139,1,300));c(ScoutRules.contextFresh(139,79,60));
  c(!ScoutRules.newAlert(139,79,1,133));
  c(ScoutRules.newAlert(240,239,180,150));
  c(!ScoutRules.newAlert(301,299,180,150));
  c(!ScoutRules.contextFresh(422,1,300));c(!ScoutRules.contextFresh(122,1,60));
  c(!ScoutRules.contextFresh(100,101,300));
  c(Double.isFinite(ScoutRules.stockTurn(-1,1,1)));
  c(ScoutRules.stockTurn(-1,1,1)==90);
  c(Double.isNaN(ScoutRules.stockTurn(.1,.2,1)));
  c(Double.isNaN(ScoutRules.stockTurn(-1,1,0)));
  c(ScoutRules.turnShape(0,0).equals("走平"));c(ScoutRules.turnShape(-1,-1).equals("下跌延續"));c(ScoutRules.turnShape(1,1).equals("上漲延續"));c(ScoutRules.turnShape(Double.NaN,1).equals("待核"));
  c(ScoutRules.turnShape(-1,-.2).equals("下跌減速"));c(ScoutRules.turnShape(1,.2).equals("上漲減速"));
  c(ScoutRules.turnShape(-1,1).equals("向上反轉"));c(ScoutRules.turnShape(1,-1).equals("向下反轉"));
  c(ScoutRules.researchDirection(20,20,1,0,false)==0);
  c(ScoutRules.researchDirection(40,40,1,0,false)==1);
  c(ScoutRules.researchDirection(-40,40,-1,0,false)==-1);
  c(ScoutRules.researchDirection(40,60,1,-1,true)==0);
  c(ScoutRules.researchDirection(50,70,-1,1,true)==0);
  c(ScoutRules.researchDirection(30,80,1,1,true)==0);
  c(ScoutRules.stockTurn(-2,-.5,1)>30);c(ScoutRules.priceDirection(100,99.5)==-1);
  c(ScoutRules.stockTurn(2,.5,1)<-30);c(ScoutRules.priceDirection(100,100.5)==1);
  c(ScoutRules.attackDirection(100,99.5,99,1600,1700,1800,-1,1000,1800,5,5)==-1);
  c(ScoutRules.attackDirection(100,100.5,101,1600,1700,1800,1,1000,1800,5,5)==1);
  c(ScoutRules.attackDirection(100,99.5,99,1600,1700,1800,1,1000,1800,5,5)==0);
  c(ScoutRules.attackDirection(100,99.5,99,1600,1600,1800,-1,1000,1800,5,5)==0);
  c(ScoutRules.attackDirection(100,100,100,1600,1700,1800,1,1000,1800,5,5)==0);
  c(ScoutRules.attackDirection(100,99.5,99,1600,1700,1800,-1,3000,1800,5,5)==0);
  c(ScoutRules.attackDirection(100,99.5,99,1600,1700,1800,-1,1000,1800,1,19)==-1);
  c(ScoutRules.attackDirection(100,99.5,99,1600,1700,1800,-1,1000,1800,19,1)==0);
  c(ScoutRules.bookPattern(1600,400,-1,true).equals("買多價跌"));
  c(ScoutRules.bookPattern(400,1600,1,true).equals("賣多價漲"));
  c(ScoutRules.bookPattern(1600,400,0,true).equals("成交增加價格停滯"));
  c(ScoutRules.earlyScale(.2,2,.1)==.1);c(Double.isNaN(ScoutRules.earlyScale(.1,1,.1)));
  c(ScoutRules.verifyEnd(135,5)==480);c(ScoutRules.activeFresh(145,100));c(!ScoutRules.activeFresh(146,100));
  c(ScoutRules.volumeRate(1000,1100,100,120)==5);c(Double.isNaN(ScoutRules.volumeRate(1000,999,100,120)));c(Double.isNaN(ScoutRules.volumeRate(1000,1100,100,100)));
  c(ScoutRules.turnQuoteFresh(200,80,79));c(!ScoutRules.turnQuoteFresh(201,80,79));c(!ScoutRules.turnQuoteFresh(200,80,80));
  c(ScoutRules.attackFresh(200,170,180,170,169));c(!ScoutRules.attackFresh(201,170,180,170,169));
  c(!ScoutRules.attackFresh(200,169,180,190,160));c(!ScoutRules.attackFresh(200,180,179,190,160));c(!ScoutRules.attackFresh(200,180,190,201,160));
  c(ScoutRules.alertMinute(540)&&ScoutRules.alertMinute(719)&&!ScoutRules.alertMinute(720)&&!ScoutRules.alertMinute(810));
  ScoutRules.RoundLease old=new ScoutRules.RoundLease(1,1000);c(old.valid(1000)&&old.valid(110999)&&!old.valid(111000));old.cancel();c(!old.valid(1001));
  ScoutRules.RoundLease next=new ScoutRules.RoundLease(2,111000);c(next.valid(111000)&&!old.valid(111000)&&next.generation!=old.generation);
  c(ScoutRules.tradeMatchReason(160,120,158,false,155,142,100).isEmpty());
  c(ScoutRules.tradeMatchReason(160,120,158,false,159,142,100).equals("TRADE_OUTSIDE_RECEIPT_WINDOW"));
  c(ScoutRules.tradeMatchReason(160,120,158,false,142,142,100).equals("TRADE_OUTSIDE_RECEIPT_WINDOW"));
  c(ScoutRules.tradeMatchReason(160,120,158,true,155,142,100).equals("EXACT_QUOTE_TIME_MISMATCH"));
  c(ScoutRules.tradeMatchReason(185,120,180,false,180,170,100).equals("MINUTE_QUOTE_WINDOW_MISMATCH"));
  c(ScoutRules.normalizedPriceChange(60.2,60.1)==-.1);
  System.out.println("Scout threshold, MSO-V and R7.2 feed audit tests passed");
 }
}
