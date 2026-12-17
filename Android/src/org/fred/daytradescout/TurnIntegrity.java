package org.fred.daytradescout;

/** R4 data integrity: a turn is a completed-bar event, not a direction.
 * Direction assessment is a separate research record at the actual decision time.
 * A conflict cannot generate two directional records. No heat, angle, or secondary
 * indicator can override the primary price/book conflict.
 */
final class TurnIntegrity {
    static final String LONG="LONG",SHORT="SHORT",CONFLICT="CONFLICT",PENDING="PENDING";
    static String key(String symbol,long barEnd){
        if(symbol==null||!symbol.matches("[0-9]{4,6}\\.(TW|TWO)")||barEnd<=0||barEnd%60!=0)throw new IllegalArgumentException("invalid turn identity");
        return symbol+":STOCK_TURN:"+barEnd; // same existing canonical key; no direction.
    }
    static final class Assessment {
        final String state;final int preliminary,direction;final String reason;
        Assessment(String s,int p,int d,String r){state=s;preliminary=p;direction=d;reason=r;}
    }
    static Assessment assess(int priceVote,double move3,double move5,double imbalance,boolean bookFresh){
        if(Double.isFinite(move3)&&Double.isFinite(move5)&&Math.abs(move3)>.25&&Math.abs(move5)>.5&&Math.signum(move3)!=Math.signum(move5))
            return new Assessment(CONFLICT,0,0,"3分／5分價格結構矛盾");
        if(priceVote!=1&&priceVote!=-1)return new Assessment(PENDING,0,0,"價格主方向待核");
        if(!bookFresh||!Double.isFinite(imbalance))return new Assessment(PENDING,priceVote,0,"五檔時間／資料待核");
        if(priceVote*imbalance<=-AttackRules.IMBALANCE)return new Assessment(CONFLICT,0,0,"價格與五檔背離");
        if(priceVote*imbalance<AttackRules.IMBALANCE)return new Assessment(PENDING,priceVote,0,"五檔支持不足");
        return new Assessment(priceVote>0?LONG:SHORT,priceVote,priceVote,"價格與五檔同向（初步研究，非攻擊警報）");
    }
    static String merge(String a,String b){
        if(CONFLICT.equals(a)||CONFLICT.equals(b))return CONFLICT;
        if(LONG.equals(a)&&SHORT.equals(b)||SHORT.equals(a)&&LONG.equals(b))return CONFLICT;
        if(PENDING.equals(a))return b;
        if(PENDING.equals(b))return a;
        return a.equals(b)?a:CONFLICT;
    }
    static int direction(String s){return LONG.equals(s)?1:SHORT.equals(s)?-1:0;}
    static String legacy(int sign){return sign>0?LONG:sign<0?SHORT:PENDING;}
}
