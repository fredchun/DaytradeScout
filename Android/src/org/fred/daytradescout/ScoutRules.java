package org.fred.daytradescout;
final class ScoutRules {
    static int minimum(int minute){return minute<540||minute>=810?-1:minute<545?1000:3000;}
    // Analysis context and alert freshness are deliberately separate.
    // A completed 5m bar is normal for the next five minutes; allow 120s delivery grace.
    static boolean contextFresh(long cut,long closed,int period){
        return closed>0&&cut>=closed&&(period==60||period==300)&&cut-closed<=(period==60?120:420);
    }
    static boolean newAlert(long cut,long stockClosed,long marketClosed,long watermark){
        return stockClosed>watermark&&marketClosed>watermark&&cut>=stockClosed&&cut>=marketClosed&&cut-stockClosed<=120&&cut-marketClosed<=120;
    }
    // R5 research formula: two consecutive 1m close moves, normalized by ATR14.
    // Observation only; it does not relax any L2/L3 rule.
    static double stockTurn(double u,double v,double atr){
        if(!Double.isFinite(u)||!Double.isFinite(v)||!Double.isFinite(atr)||atr<=0)return Double.NaN;
        double deg=Math.toDegrees(Math.atan(v/atr)-Math.atan(u/atr));
        return Math.abs(deg)>=30&&Math.abs(v-u)>=.5*atr?deg:Double.NaN;
    }
    // Shadow research only: missing evidence is not a neutral vote or a fabricated value.
    // 25 middle, 20 outer/width, 20 price, 15 aligned RS, 5 market, 15 verified volume.
    static int researchDirection(int score,int coverage,int priceVote,int midVote,boolean bbReady){
        if(coverage<40||Math.abs(score)<Math.max(25,coverage*.50))return 0;
        int d=score>0?1:-1;
        if(priceVote!=d||(bbReady&&midVote==-d))return 0;
        return d;
    }
    static String turnShape(double u,double v){
        if(u<0&&v>0)return "向上反轉";
        if(u>0&&v<0)return "向下反轉";
        if(u<=0&&v<=0)return v>u?"下跌減速":"下跌加速";
        if(u>=0&&v>=0)return v<u?"上漲減速":"上漲加速";
        return v>0?"向上變化":v<0?"向下變化":"走平";
    }
    static int vote(double value,double threshold){return !Double.isFinite(value)?0:value>threshold?1:value< -threshold?-1:0;}
    static double angle(double previous,double current){return Math.toDegrees(Math.atan(current/.1)-Math.atan(previous/.1));}
    static int angleLevel(double previous,double current){
        if(!Double.isFinite(previous)||!Double.isFinite(current)||Math.abs(current)<.10-1e-9||Math.abs(current-previous)<.15-1e-9)return 0;
        double a=Math.abs(angle(previous,current));return a>=60?3:a>=45?2:a>=30?1:0;
    }
    // Normal directional attack only. Fades/DOM alone cannot become attack alerts.
    static int level(int marketLevel,double m1,double m3,double va,double rs,double room,boolean bb){
        if(!bb||!Double.isFinite(m1)||!Double.isFinite(m3)||!Double.isFinite(va)||!Double.isFinite(rs)||!Double.isFinite(room)||room<2)return 0;
        if(marketLevel>=3&&m1>=2.5&&m3>=4&&va>=2.5&&rs>=.5&&room>=3)return 3;
        if(marketLevel>=2&&m1>=1.5&&m3>=2.5&&va>=1.5&&rs>=.2&&room>=3)return 2;
        // 2–3pp conditional zone: only a full L3 combination can be reduced to L2.
        if(marketLevel>=3&&m1>=2.5&&m3>=4&&va>=2.5&&rs>=.5)return 2;
        return 0;
    }
    static int domLevel(long bid,long ask){
        if(bid<0||ask<0||bid+ask<500||Math.abs(bid-ask)<300)return 0;
        long small=Math.min(bid,ask),large=Math.max(bid,ask);
        double ratio=small==0?Double.POSITIVE_INFINITY:(double)large/small;
        return ratio>9?3:ratio>4?2:0;
    }
}
