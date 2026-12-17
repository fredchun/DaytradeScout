package org.fred.daytradescout;
/**
 * MSO-V R6 策略憲章｜2026-12-17 使用者確認
 * 1. 拐角是偵察起點，不直接等同多空方向；維持原有 30° 偵察門檻。
 * 2. 布林三軌是趨勢結構的主要依據；中軌看方向、上下軌與寬度看擴張/衰竭，
 *    %B 看價格位置。BB20 與三分鐘斜率必須使用連續已完成 K 棒；不足即待核。
 * 3. 大盤方向與同時間 RS 背離用於相對強弱判讀，不將大盤上漲直接視為個股偏多。
 * 4. 大盤成交額與個股已核實成交量是動能佐證，不等於資金淨流向；
 *    五檔失衡只供提前偵察，剩餘空間至少 2 個百分點，無量/無肉/無動/過時不追。
 * 5. 資料不足或互相矛盾就待核；不補造、不使用未完成 K 棒、不偷看未來。
 * 6. 原始預估永久保留；新研究方向獨立凍結，以其後 5/10/20 分鐘的完整 K 棒驗證。
 *
 * 使用者固定規格：120秒巡邏；交易日09:00–13:30；09:05前1000張、其後3000張；
 * 30度及0.5 ATR；方向剩餘空間2百分點；1m/5m時效120/420秒。
 * PChome為唯一個股1m OHLCV；新增BB極值與成交量只補充方向，不取代上述偵察門檻。
 * 極端五檔只可提前偵察；固定R4簽章、原始SQLite證據不可覆寫。
 * 拐角負責偵察，結構決定方向，歷史驗證成敗。
 * 架構固定、數據驗證、策略演進。初始權重與門檻不是已驗證最佳參數，
 * 必須累積成功與失敗樣本後才可調整；不得因單一案例任意提高門檻或覆寫歷史。
 * 現階段 SHADOW_ONLY：不更改原警報條件、資料引擎、SQLite、簽章，不自動下單。
 */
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
        if(!Double.isFinite(u)||!Double.isFinite(v))return "待核";
        if(u==v)return u==0?"走平":u>0?"上漲延續":"下跌延續";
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
