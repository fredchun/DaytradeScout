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
 * 拐角負責偵察，結構決定方向，歷史驗證成敗。
 * 架構固定、數據驗證、策略演進。初始權重與門檻不是已驗證最佳參數，
 * 必須累積成功與失敗樣本後才可調整；不得因單一案例任意提高門檻或覆寫歷史。
 * R7：TURN只記錄，ATTACK經新成交與價格結構核驗才提示；五檔不投方向票。不覆寫R6歷史、不自動下單。
 */
final class ScoutRules {
    static final String VERSION="MSOV-R7.4-dual-pivot";
    static final String SCHEDULER_REVISION="R7.4.4-adaptive-workers";
    static final long ATTACK_TTL_SEC=180,CONFIRMED_PROGRESS_SEC=45;
    static final long TURN_QUOTE_MAX_SEC=120,STOCK_BAR_MAX_SEC=120,MARKET_BAR_MAX_SEC=420,ATTACK_TRADE_MAX_SEC=30;
    static final long ROUND_WATCHDOG_MS=110000;
    /**
     * Conservative, bounded online tuning; never controls signal validity.
     * Each trial uses ten natural busy observations, no synthetic market requests.
     * Cost is normalized by work by the caller (scan), or end-to-end sample time (attack).
     * Only comparable load, non-degraded coverage, mean and tail improvement can retain a trial.
     */
    static final class AdaptiveWorkers {
        private static final int WINDOW=10;
        private final int max;
        private int workers,proven,epoch=1,n,bad,cooldown;
        private double sumCost,sumLoad,sumCoverage,baseCost,baseLoad,baseCoverage,baseP95;
        private final double[] costs=new double[WINDOW];
        private boolean trial;
        private String decision="BASELINE";
        AdaptiveWorkers(int saved,int max){
            this.max=max;workers=proven=(saved>=4&&saved<=max&&saved%2==0)?saved:4;
        }
        synchronized int size(){return workers;}
        synchronized int proven(){return proven;}
        synchronized int epoch(){return epoch;}
        synchronized String status(){return decision;}
        synchronized String summary(){return "workers="+workers+" proven="+proven+" observations="+n+" state="+decision;}
        private void clear(){n=0;sumCost=sumLoad=sumCoverage=0;}
        private void change(int next,String why){
            workers=next;epoch++;bad=0;clear();decision=why;
        }
        synchronized void observe(int observedEpoch,int load,double cost,double coverage){
            if(observedEpoch!=epoch||load<=0||!Double.isFinite(cost)||cost<=0||
               !Double.isFinite(coverage)||coverage<0||coverage>1)return;
            // Fail-safe even with little work; do not confuse an empty scan with failure.
            if(coverage<.70){
                if(++bad>=3&&workers>4){proven=4;trial=false;cooldown=30;change(4,"BACKOFF_DATA");return;}
            }else bad=0;
            // Small or nearly idle jobs are not evidence that additional threads help.
            if(load<4)return;
            costs[n++]=cost;sumCost+=cost;sumLoad+=load;sumCoverage+=coverage;
            if(n<WINDOW)return;
            double mean=sumCost/n,work=sumLoad/n,valid=sumCoverage/n;
            double[] sorted=costs.clone();java.util.Arrays.sort(sorted);double p95=sorted[WINDOW-1];
            clear();
            if(trial){
                boolean comparable=work>=baseLoad*.70&&work<=baseLoad*1.40;
                boolean better=comparable&&valid>=.85&&valid>=baseCoverage-.02&&
                    mean<=baseCost*.90&&p95<=baseP95*1.10;
                if(better){proven=workers;trial=false;decision="ACCEPTED";cooldown=0;}
                else{trial=false;cooldown=30;change(proven,comparable?"ROLLBACK":"LOAD_CHANGED");}
                return;
            }
            if(cooldown>0){cooldown=Math.max(0,cooldown-WINDOW);decision="COOLDOWN";return;}
            if(workers<max&&work>workers&&valid>=.85){
                baseCost=mean;baseLoad=work;baseCoverage=valid;baseP95=p95;
                trial=true;change(workers+2,"TRIAL");
            }else decision="HOLD";
        }
    }
    static boolean fresh(long now,long evidence,long age){return evidence>0&&now>=evidence&&age>=0&&now-evidence<=age;}
    static boolean turnQuoteFresh(long cut,long observed,long watermark){return observed>watermark&&fresh(cut,observed,TURN_QUOTE_MAX_SEC);}
    static boolean attackFresh(long cut,long observed,long received,long trade,long watermark){return observed>watermark&&trade>watermark&&observed<=received&&fresh(cut,observed,ATTACK_TRADE_MAX_SEC)&&fresh(cut,trade,ATTACK_TRADE_MAX_SEC)&&fresh(cut,received,25)&&Math.abs(trade-observed)<=ATTACK_TRADE_MAX_SEC;}
    // A minute-only quote is an interval, not a trade at :00. Receipt time is not a trade timestamp.
    static String tradeMatchReason(long cut,long observed,long received,boolean exact,long trade,long previousReceived,long watermark){
        if(observed<=0||observed>received||!fresh(cut,received,25))return "QUOTE_RECEIPT_STALE";
        if(!fresh(cut,trade,ATTACK_TRADE_MAX_SEC)||trade<=watermark)return "TRADE_STALE_OR_WATERMARK";
        if(trade>received||previousReceived<=0||previousReceived>=received||trade<previousReceived-ATTACK_TRADE_MAX_SEC)return "TRADE_OUTSIDE_RECEIPT_WINDOW";
        if(exact){if(observed<=watermark||!fresh(cut,observed,ATTACK_TRADE_MAX_SEC)||Math.abs(trade-observed)>ATTACK_TRADE_MAX_SEC)return "EXACT_QUOTE_TIME_MISMATCH";}
        else if(received-observed>TURN_QUOTE_MAX_SEC)return "MINUTE_QUOTE_STALE";
        return "";
    }
    // Ordinary Taiwan stock price grid, integer cents.
    static long tickCents(long p){return p<1000?1:p<5000?5:p<10000?10:p<50000?50:p<100000?100:500;}
    static boolean validPrice(double p){return Double.isFinite(p)&&p>0&&Math.abs(p*100-Math.round(p*100))<1e-5&&Math.round(p*100)%tickCents(Math.round(p*100))==0;}
    static String tradePriceMatch(double trade,double quote,double bid,double ask){
        if(!validPrice(trade)||!validPrice(quote))return "";
        long tr=Math.round(trade*100),q=Math.round(quote*100);
        if(tr==q)return "EXACT_PRICE";
        if(validPrice(bid)&&validPrice(ask)&&bid<=ask&&tr>=Math.round(bid*100)&&tr<=Math.round(ask*100))return "WITHIN_BOOK";
        long lo=Math.min(tr,q),hi=Math.max(tr,q);
        return hi-lo==tickCents(lo)?"ONE_TICK":"";
    }
    static boolean attackAlive(long now,long entered,long lastDirectionalProgress,boolean confirmed){
        return entered>0&&now>=entered&&now-entered<ATTACK_TTL_SEC&&(!confirmed||activeFresh(now,lastDirectionalProgress));
    }
    static String attackExit(long now,long entered,long lastDirectionalProgress,boolean confirmed){
        if(now-entered>=ATTACK_TTL_SEC)return "EXPIRED_TTL";
        return confirmed&&!activeFresh(now,lastDirectionalProgress)?"NO_PROGRESS":"";
    }
    static double normalizedPriceChange(double before,double after){
        if(!Double.isFinite(before)||!Double.isFinite(after))return Double.NaN;
        // Taiwan ordinary-stock quote grid is denominated in integer cents.
        // Keep the real delta across tick-size boundaries; do not round it to the final price tier.
        return (Math.round(after*100)-Math.round(before*100))/100.0;
    }
    static boolean alertMinute(int minute){return minute>=540&&minute<720;}
    static final class RoundLease {
        final long generation,startMs,deadlineMs;volatile boolean cancelled;
        RoundLease(long generation,long startMs){this.generation=generation;this.startMs=startMs;deadlineMs=startMs+ROUND_WATCHDOG_MS;}
        boolean valid(long elapsedMs){return !cancelled&&elapsedMs>=startMs&&elapsedMs<deadlineMs;}
        void cancel(){cancelled=true;}
    }
    static final int[] VERIFY_MINUTES={3,5,10,15,20,30};
    static long verifyEnd(long observed,int minutes){return ((observed+minutes*60L+59)/60)*60;}
    static int priceDirection(double before,double after){return !Double.isFinite(before)||!Double.isFinite(after)?0:after>before+1e-8?1:after<before-1e-8?-1:0;}
    static double earlyScale(double sum,int n,double tick){return n>=2&&Double.isFinite(sum)&&sum>=0&&Double.isFinite(tick)&&tick>0?Math.max(tick,sum/n):Double.NaN;}
    // Actual price movement and new trades only. No static book direction vote.
    static int attackDirection(double a,double b,double c,long va,long vb,long vc,int structure,int threshold,long total,double roomUp,double roomDown){
        int d=priceDirection(a,b);
        if(d==0||priceDirection(b,c)!=d||va<0||vb<=va||vc<=vb||structure!=d||threshold<=0||total<threshold)return 0;
        double room=d>0?roomUp:roomDown;return Double.isFinite(room)&&room>=2?d:0;
    }
    static String bookPattern(long bid,long ask,int priceDir,boolean increasedVolume){
        if(!increasedVolume)return "成交待核";
        if(priceDir==0)return "成交增加價格停滯";
        if(bid>ask&&priceDir<0)return "買多價跌";
        if(ask>bid&&priceDir>0)return "賣多價漲";
        return "成交價格移動";
    }
    static boolean activeFresh(long now,long last){return last>0&&now>=last&&now-last<=CONFIRMED_PROGRESS_SEC;}
    static double volumeRate(long before,long after,long t0,long t1){return before>=0&&after>before&&t1>t0?(double)(after-before)/(t1-t0):Double.NaN;}

    static int minimum(int minute){return minute<540||minute>=810?-1:minute<545?1000:3000;}
    // User-configurable initial quote filter (not a transaction direction vote).
    // A fixed volume of zero selects the existing time-of-day threshold.
    static final class ScanFilter {
        final boolean absolute; final double minPct,maxPct,minPrice,maxPrice,minAmplitude; final int minLots;
        ScanFilter(boolean absolute,double minPct,double maxPct,int minLots,double minPrice){
            this(absolute,minPct,maxPct,minLots,minPrice,0,0);
        }
        ScanFilter(boolean absolute,double minPct,double maxPct,int minLots,double minPrice,double maxPrice,double minAmplitude){
            if(!Double.isFinite(minPct)||!Double.isFinite(maxPct)||!Double.isFinite(minPrice)||!Double.isFinite(maxPrice)||!Double.isFinite(minAmplitude)||minPct>maxPct
                ||minPct< (absolute?0:-100)||maxPct>1000||minLots<0||minLots>500000||minPrice<0||maxPrice<0||maxPrice>0&&maxPrice<minPrice||minAmplitude<0)throw new IllegalArgumentException("invalid scan filter");
            this.absolute=absolute;this.minPct=minPct;this.maxPct=maxPct;this.minLots=minLots;this.minPrice=minPrice;this.maxPrice=maxPrice;this.minAmplitude=minAmplitude;
        }
        static ScanFilter daFuGuiPool(){return new ScanFilter(false,-10,10,5000,100,600,4);}
        static ScanFilter daFuGuiRadar(){return new ScanFilter(true,.5,7.5,0,20,500,1.5);}

        static ScanFilter defaults(){return daFuGuiPool();} // Fred’s confirmed DaFuGui R9.4.4 preset, 2026-12-23
        int threshold(int minute){int auto=minimum(minute);return auto<0?auto:minLots==0?auto:minLots;}
        boolean same(ScanFilter f){return f!=null&&absolute==f.absolute&&minPct==f.minPct&&maxPct==f.maxPct&&minLots==f.minLots&&minPrice==f.minPrice&&maxPrice==f.maxPrice&&minAmplitude==f.minAmplitude;}
        static double changePct(double price,double ref){return Double.isFinite(price)&&Double.isFinite(ref)&&price>0&&ref>0?(price-ref)/ref*100:Double.NaN;}
        static double amplitudePct(double price,double ref,double high,double low){
            return Double.isFinite(price)&&Double.isFinite(ref)&&Double.isFinite(high)&&Double.isFinite(low)&&price>0&&ref>0&&low>0&&high>=low&&price>=low-1e-8&&price<=high+1e-8?(high-low)/ref*100:Double.NaN;
        }
        String reject(double price,double ref,long lots,int minute){return reject(price,ref,lots,minute,Double.NaN);}
        String reject(double price,double ref,long lots,int minute,double amplitude){
            double change=changePct(price,ref);int threshold=threshold(minute);
            if(!Double.isFinite(change)||lots<0)return "FILTER_QUOTE_INVALID";
            if(threshold<0)return "OFF_SESSION";
            if(price+1e-8<minPrice||maxPrice>0&&price-1e-8>maxPrice)return "FILTER_PRICE";
            if(lots<threshold)return "FILTER_VOLUME";
            double value=absolute?Math.abs(change):change;
            if(value+1e-8<minPct||value-1e-8>maxPct)return "FILTER_CHANGE";
            if(minAmplitude>0){if(!Double.isFinite(amplitude))return "FILTER_AMPLITUDE_UNKNOWN";if(amplitude+1e-8<minAmplitude)return "FILTER_AMPLITUDE";}
            return "";
        }
    }

    // Port DaFuGui R9.4.4 src/pool.h: each enabled rule is AND, enabled rules are OR.
    // Quote freshness for display/initial screening is independent from event-generation watermark.
    static boolean screenQuoteFresh(long cut,long observed){return fresh(cut,observed,TURN_QUOTE_MAX_SEC);}
    // A new completed pivot still must occur after watermark; minute precision cannot prove a new trade.
    static boolean turnObservationFresh(long cut,long observed,long watermark,boolean exact){
        return screenQuoteFresh(cut,observed)&&(exact?observed>watermark:observed+59>watermark);
    }
    // Pure validator for the official screening snapshot; no Android or network dependency.
    static final class MisScreen {
        final long observed,lots;final double price,ref,high,low;
        MisScreen(long observed,long lots,double price,double ref,double high,double low){this.observed=observed;this.lots=lots;this.price=price;this.ref=ref;this.high=high;this.low=low;}
    }
    static double misNumber(String raw){try{double n=Double.parseDouble(raw.replace(",",""));return Double.isFinite(n)?n:Double.NaN;}catch(Exception ex){return Double.NaN;}}
    static MisScreen misScreen(String expectedEx,String expectedCode,String ex,String code,String ch,String date,String time,long epoch,String z,String y,String v,String h,String l,long received){
        try{
            if(!expectedEx.equals(ex)||!expectedCode.equals(code)||!ch.equals(code+".tw"))return null;
            java.time.ZoneId tz=java.time.ZoneId.of("Asia/Taipei");
            java.time.LocalDate day=java.time.LocalDate.parse(date,java.time.format.DateTimeFormatter.BASIC_ISO_DATE);
            java.time.LocalTime clock=java.time.LocalTime.parse(time);
            long observed=day.atTime(clock).atZone(tz).toEpochSecond();
            if(!day.equals(java.time.Instant.ofEpochSecond(received).atZone(tz).toLocalDate())||day.getDayOfWeek().getValue()>5||minimum(clock.getHour()*60+clock.getMinute())<0||!screenQuoteFresh(received,observed)||epoch<=0||epoch/1000!=observed)return null;
            double p=misNumber(z),ref=misNumber(y),vol=misNumber(v),high=misNumber(h),low=misNumber(l);
            if(!(p>0&&ref>0&&vol>=0&&vol<=1000000000&&vol==Math.rint(vol)))return null;
            if(!Double.isFinite(ScanFilter.amplitudePct(p,ref,high,low))){high=Double.NaN;low=Double.NaN;}
            return new MisScreen(observed,(long)vol,p,ref,high,low);
        }catch(Exception invalid){return null;}
    }
    static final class PoolRule {
        final String name;final boolean enabled,amplitudeEnabled;final double minPrice,maxPrice,minPct,maxPct,minAmp;final int minLots;
        PoolRule(String name,boolean enabled,double minPrice,double maxPrice,int minLots,boolean amplitudeEnabled,double minAmp,double minPct,double maxPct){
            if(name==null||name.trim().isEmpty()||!Double.isFinite(minPrice)||!Double.isFinite(maxPrice)||!Double.isFinite(minAmp)||!Double.isFinite(minPct)||!Double.isFinite(maxPct)||minPrice<0||maxPrice<minPrice||minLots<0||minLots>500000||minAmp<0||minPct>maxPct)throw new IllegalArgumentException("invalid pool rule");
            this.name=name.trim();this.enabled=enabled;this.minPrice=minPrice;this.maxPrice=maxPrice;this.minLots=minLots;this.amplitudeEnabled=amplitudeEnabled;this.minAmp=minAmp;this.minPct=minPct;this.maxPct=maxPct;
        }
        String reject(double price,double change,long lots,double amp){
            if(!enabled)return "FILTER_DISABLED";
            if(price<minPrice||price>maxPrice)return "FILTER_PRICE";
            if(lots<minLots)return "FILTER_VOLUME";
            if(change<minPct-1e-8||change>maxPct+1e-8)return "FILTER_CHANGE";
            if(amplitudeEnabled&&(!Double.isFinite(amp)||amp<minAmp-1e-8))return Double.isFinite(amp)?"FILTER_AMPLITUDE":"FILTER_AMPLITUDE_UNKNOWN";
            return "";
        }
        boolean same(PoolRule r){return name.equals(r.name)&&enabled==r.enabled&&minPrice==r.minPrice&&maxPrice==r.maxPrice&&minLots==r.minLots&&amplitudeEnabled==r.amplitudeEnabled&&minAmp==r.minAmp&&minPct==r.minPct&&maxPct==r.maxPct;}
    }
    static final class PoolFilter {
        final java.util.List<PoolRule> rules;
        PoolFilter(java.util.List<PoolRule> r){if(r==null||r.size()>32)throw new IllegalArgumentException("invalid rule count");rules=java.util.Collections.unmodifiableList(new java.util.ArrayList<>(r));}
        static PoolFilter defaults(){return new PoolFilter(java.util.Collections.singletonList(new PoolRule("共用",true,100,600,5000,true,4,-10,10)));}
        boolean same(PoolFilter f){if(f==null||rules.size()!=f.rules.size())return false;for(int i=0;i<rules.size();i++)if(!rules.get(i).same(f.rules.get(i)))return false;return true;}
        String reject(double p,double ref,long lots,int minute,double amp){
            if(minimum(minute)<0)return "OFF_SESSION";
            double pct=ScanFilter.changePct(p,ref);if(!Double.isFinite(pct)||lots<0)return "FILTER_QUOTE_INVALID";
            String reason="FILTER_DISABLED";boolean unknown=false;
            for(PoolRule r:rules){if(!r.enabled)continue;String why=r.reject(p,pct,lots,amp);if(why.isEmpty())return "";if(why.equals("FILTER_AMPLITUDE_UNKNOWN"))unknown=true;reason=why;}
            return unknown?"FILTER_AMPLITUDE_UNKNOWN":reason;
        }
        int threshold(double p,double ref,long lots,int minute,double amp){
            if(minimum(minute)<0)return -1;
            int min=Integer.MAX_VALUE;double pct=ScanFilter.changePct(p,ref);
            for(PoolRule r:rules)if(r.enabled&&r.reject(p,pct,lots,amp).isEmpty())min=Math.min(min,r.minLots);
            return min==Integer.MAX_VALUE?minimum(minute):Math.max(1,min);
        }
    }

    // Analysis context and alert freshness are deliberately separate.
    // A completed 5m bar is normal for the next five minutes; allow 120s delivery grace.
    static boolean contextFresh(long cut,long closed,int period){
        return (period==60||period==300)&&fresh(cut,closed,period==60?STOCK_BAR_MAX_SEC:MARKET_BAR_MAX_SEC);
    }
    static String contextReason(long cut,long closed,int period){
        if(closed<=0)return "NO_COMPLETED_NODE";
        if(closed>cut)return "FUTURE_NODE";
        return contextFresh(cut,closed,period)?"OK":"NODE_STALE";
    }
    static boolean oppositeAdjacent(long first,long second,double a,double b){
        return second-first==60&&Double.isFinite(a)&&Double.isFinite(b)&&a*b<0;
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
    // A twofold book imbalance is an observation gate, never a direction vote.
    // Keep the existing absolute liquidity floors; a missing/empty side is not executable.
    static int domLevel(long bid,long ask){
        if(bid<=0||ask<=0||bid+ask<500||Math.abs(bid-ask)<300)return 0;
        double ratio=(double)Math.max(bid,ask)/Math.min(bid,ask);
        return ratio>9?3:ratio>=2?2:0;
    }
    static final long PIVOT_MIN_GAP_SEC=120,PIVOT_MAX_GAP_SEC=1800,PIVOT_FRESH_SEC=120;
    static final double MIN_LOCAL_ROOM_PP=2;
    static final class Pivot {
        final long ts,confirmed; final double price,angle,atr,incoming,outgoing; final int dir;
        Pivot(long ts,double price,double angle,double atr,double incoming,double outgoing){
            this.ts=ts;this.confirmed=ts+60;this.price=price;this.angle=angle;this.atr=atr;
            this.incoming=incoming;this.outgoing=outgoing;dir=outgoing>0?1:-1;
        }
    }
    // ts is the close time of the extremum bar. The next completed bar confirms it.
    static Pivot reversal(long ts,double before,double at,double after,double atr){
        double u=at-before,v=after-at,angle=stockTurn(u,v,atr);
        if(ts<=0||!Double.isFinite(at)||at<=0||!Double.isFinite(angle)||u*v>=0)return null;
        return new Pivot(ts,at,angle,atr,u,v);
    }
    static double localRoom(Pivot prior,int dir,double entry,double ref){
        if(prior==null||Math.abs(dir)!=1||!Double.isFinite(entry)||entry<=0||!Double.isFinite(ref)||ref<=0)return Double.NaN;
        return dir*(prior.price-entry)/ref*100;
    }
    // No price target is extrapolated from the exchange limit. Previous opposite extremum
    // is the first historical reference level; the current entry is the adverse executable side.
    static String waveGate(Pivot prior,Pivot current,long now,int dir,long bid,long ask,double entry,double ref){
        if(domLevel(bid,ask)==0)return "WAIT_BOOK_2X";
        if(prior==null||current==null)return "WAIT_DUAL_PIVOT";
        if(!fresh(now,current.confirmed,PIVOT_FRESH_SEC)||prior.confirmed>current.ts)return "WAIT_PIVOT_FRESH";
        long elapsed=current.ts-prior.ts;
        if(elapsed<PIVOT_MIN_GAP_SEC||elapsed>PIVOT_MAX_GAP_SEC)return "WAIT_PIVOT_TIME";
        if(current.dir!=dir||prior.dir!=-dir)return "WAIT_PIVOT_DIRECTION";
        double incomingWave=dir*(prior.price-current.price);
        if(!Double.isFinite(incomingWave)||incomingWave<=0)return "WAIT_PIVOT_DIRECTION";
        if(Math.abs(current.outgoing)<incomingWave/(elapsed/60.0))return "WAIT_WAVE_SPEED";
        double room=localRoom(prior,dir,entry,ref);
        if(!Double.isFinite(room)||room<MIN_LOCAL_ROOM_PP)return "WAIT_LOCAL_ROOM";
        return "";
    }
}
