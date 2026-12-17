package org.fred.daytradescout;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.*;
import android.util.Log;
import org.json.*;
import java.io.*;
import java.net.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

/** Independent read-only leader patrol. No orders and no fabricated signals. */
final class ScoutPatrol implements AutoCloseable {
    interface Listener {void update(String summary,String market,String status,ScoutStatus.Snapshot snapshot);default void layers(int total,List<AttackView> rows){} default void turn(long eventId,String code,String name,double angle,long confirmed,long lots,boolean volumeVerified,long observed,double referencePrice,int direction,int researchDirection){}}
    private static final String DB="/storage/emulated/0/Documents/DaFuGui/DaFuGui_Mobile.sqlite";
    private static final ZoneId TZ=ZoneId.of("Asia/Taipei");
    private static final DateTimeFormatter CLOCK=DateTimeFormatter.ofPattern("HH:mm:ss");
    private final Context context;private final Listener listener;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final ExecutorService controller=Executors.newSingleThreadExecutor(), pool=Executors.newFixedThreadPool(4), domPool=Executors.newFixedThreadPool(2);
    private final ExecutorService attackController=Executors.newFixedThreadPool(2), attackPool=Executors.newFixedThreadPool(4);
    private final Object layerLock=new Object();
    private final HashMap<String,AttackState> attacks=new HashMap<>();
    private final HashMap<String,BroadState> broad=new HashMap<>();
    private final ConcurrentHashMap<String,HistoryActivity.Feed> sharedMarkets=new ConcurrentHashMap<>();
    private volatile int memberCount;
    private volatile SectorIndex sectors=new SectorIndex();
    private String layerDay="";
    private static final class BroadState {
        Quote last; final ArrayDeque<Double> rates=new ArrayDeque<>(); double heat=Double.NaN,baseline=Double.NaN;
    }
    private static final class AttackState {
        final Member member;final String symbol;final long entered;final ArrayDeque<AttackRules.Sample> samples=new ArrayDeque<>();
        final ArrayDeque<Double> warmup=new ArrayDeque<>();
        double baseline;long lastValid,structureTs,alertId=-1,alertTs,nextDue,nextContext,quoteTime;int structure,contextDir,preliminary,confidence,cool,alertDir;long preliminaryTs;double alertPrice,lastPrice;long lastLots;boolean inFlight,contextBusy;String reason="等待首次有效取樣",structureReason="1分K待核",marketReason="大盤待核";JSONObject frozen,contextMetrics,diagnostic;
        AttackState(Quote q,double b){member=q.member;symbol=q.symbol;entered=now();lastValid=entered;baseline=b;lastPrice=q.price;lastLots=q.lots;quoteTime=q.observed;}
    }
    static final class AttackView {
        final String code,name,sector,reason,detail;final long id,time,expires,lots,quoteTime;final double price;final int direction,preliminary,confidence;final double heat;
        AttackView(AttackState a,String group){code=a.symbol;name=a.member.name;sector=group;id=a.alertId;time=a.alertTs>0?a.alertTs:a.entered;expires=a.lastValid+65;price=a.alertId>0?a.alertPrice:a.lastPrice;direction=a.alertDir;preliminary=now()-a.preliminaryTs<=120?a.preliminary:0;confidence=preliminary==0?0:a.confidence;heat=a.diagnostic==null?Double.NaN:a.diagnostic.optDouble("heat",Double.NaN);lots=a.lastLots;quoteTime=a.quoteTime;reason=a.reason;detail=a.reason+"\n"+a.structureReason+"｜"+a.marketReason+(a.diagnostic==null?"\n取樣細項待核":"\n取樣證據 "+a.diagnostic.toString())+(a.contextMetrics==null?"\n價格結構待核":"\n價格結構證據 "+a.contextMetrics.toString());}
    }
    private final java.util.concurrent.atomic.AtomicInteger turnCount=new java.util.concurrent.atomic.AtomicInteger();
    private final HashMap<String,TreeMap<Integer,PchomeMinute.Sample>> yahooCache=new HashMap<>();
    private String cacheDay="",roundSource="PChome";
    static final String SOURCE_PREF="scout_feed",SOURCE_KEY="trade_volume_source";
    // USER REQUIREMENT: PChome is the only individual-stock 1m OHLCV source; no Yahoo fallback.
    static String selectedSource(Context c){return "PChome";}
    static void setSelectedSource(Context c,String source){c.getSharedPreferences(SOURCE_PREF,Context.MODE_PRIVATE).edit().putString(SOURCE_KEY,"PChome").apply();}
    private synchronized TreeMap<Integer,PchomeMinute.Sample> cacheSamples(String sym,String d,List<PchomeMinute.Sample> samples){
        if(!d.equals(cacheDay)){yahooCache.clear();cacheDay=d;}
        TreeMap<Integer,PchomeMinute.Sample> cache=yahooCache.computeIfAbsent(sym,k->new TreeMap<>());
        for(PchomeMinute.Sample s:samples)cache.put(s.second,s);
        return new TreeMap<>(cache);
    }
    private final long watermark=System.currentTimeMillis()/1000;
    private boolean busy;private volatile boolean closed;private int total,valid,qualified,roomCount,analysed,unknown,domCount,domConfirmed,stockReady;
    private String marketText="加權 —｜櫃買 —";
    private static long now(){return System.currentTimeMillis()/1000;}
    private static ZonedDateTime dt(long t){return Instant.ofEpochSecond(t).atZone(TZ);}
    private static String day(long t){return dt(t).toLocalDate().toString();}
    private static String clock(long t){return dt(t).format(CLOCK);}
    private static int minute(long t){ZonedDateTime z=dt(t);return z.getHour()*60+z.getMinute();}
    private static boolean session(long t){return dt(t).getDayOfWeek().getValue()<=5&&ScoutRules.minimum(minute(t))>0;}
    private static class Member{String code,name,market;Member(String c,String n,String m){code=c;name=n;market=m;}}
    private static class Quote{Member member;String symbol,url;long observed,received,lots;double price,ref;Long bid,ask;boolean exactSeconds;String error="";}
    private static class Check{Quote quote;String reason="";int level,dir,dom;boolean room,analysed,stockReady,turnSaved;long confirmed,cut,turnTime;JSONObject original,metrics,turnMetrics,turnOriginal,turnEval;}
    ScoutPatrol(Context c,Listener l){context=c.getApplicationContext();listener=l;}
    void start(){handler.post(tick);handler.post(attackTick);}
    private final Runnable attackTick=new Runnable(){public void run(){
        if(closed)return;handler.postDelayed(this,5000);
        if(!session(now())){synchronized(layerLock){attacks.clear();broad.clear();sharedMarkets.clear();memberCount=0;}publishLayers();return;}
        scheduleAttacks();publishLayers();
    }};
    private void publishLayers(){
        ArrayList<AttackView> rows=new ArrayList<>();int n;
        synchronized(layerLock){n=memberCount;for(AttackState a:attacks.values())rows.add(new AttackView(a,sectors.sector(a.symbol)));}
        rows.sort((a,b)->{int cmp=sectors.compare(a.sector,b.sector);return cmp!=0?cmp:a.code.compareTo(b.code);});
        handler.post(()->{if(!closed)listener.layers(n,rows);});
    }
    private void broadObserve(Quote q){
        synchronized(layerLock){
            BroadState b=broad.computeIfAbsent(q.member.code,k->new BroadState());Quote p=b.last;
            if(p!=null&&p.symbol.equals(q.symbol)&&p.ref==q.ref){
                long dt=q.observed-p.observed,dv=q.lots-p.lots;
                if(dt>=30&&dt<=240&&dv>=0){
                    double rate=(double)dv/dt,base=AttackRules.median(b.rates);
                    b.baseline=base;b.heat=base>0?rate/base:Double.NaN;b.rates.addLast(rate);while(b.rates.size()>5)b.rates.removeFirst();
                }else if(dt>240||dv<0){b.rates.clear();b.heat=b.baseline=Double.NaN;}
            }
            if(p==null||q.observed>p.observed)b.last=q;
        }
    }
    private void promote(Quote q,boolean turn,int dom,JSONObject turnMetrics)throws Exception{
        if(!session(now())||now()-q.observed>120||(!turn&&dom==0))return;
        double imbalance=q.bid!=null&&q.ask!=null&&q.bid+q.ask>0?Math.abs((double)(q.bid-q.ask)/(q.bid+q.ask)):0;
        synchronized(layerLock){
            if(attacks.containsKey(q.member.code))return;
            BroadState b=broad.get(q.member.code);
            boolean warm=b!=null&&b.heat>=AttackRules.ENTER_HEAT;
            if(dom==0&&(!turn||(!warm&&imbalance<AttackRules.IMBALANCE)))return;
            AttackState a=new AttackState(q,b==null?Double.NaN:b.baseline);
            JSONObject r=turnMetrics==null?null:turnMetrics.optJSONObject("direction_research");
            if(r!=null&&!TurnIntegrity.CONFLICT.equals(turnMetrics.optString("state"))){long ts=r.optLong("feature_end_ts");int pv=r.optInt("pivot_direction"),mid=r.optInt("bb_mid_vote");double signed=q.bid!=null&&q.ask!=null&&q.bid+q.ask>0?(double)(q.bid-q.ask)/(q.bid+q.ask):0;
                if(ts>0&&now()-ts<=120&&pv!=0&&room(q,pv)>=2&&signed*pv> -AttackRules.IMBALANCE){a.contextDir=pv;a.structureTs=ts;a.preliminary=pv;a.preliminaryTs=ts;a.confidence=1;}}
            a.reason=a.preliminary!=0?"初判｜等待五檔複查":"等待首次有效取樣";
            JSONObject p=new JSONObject().put("reason",dom>0?"DOM_WATCH":"TURN_WARM").put("quote_ts",q.observed).put("price",q.price).put("sector",sectors.sector(q.symbol));
            if(b!=null)finite(p,"relative_heat",b.heat);
            journal(a,"ENTER",p);attacks.put(q.member.code,a);
        }
    }
    private void journal(AttackState a,String state,JSONObject payload)throws Exception{
        try(SQLiteDatabase db=history()){
            ContentValues v=new ContentValues();v.put("symbol",a.symbol);v.put("event_ts",now());v.put("state",state);v.put("payload",payload.toString());db.insertOrThrow("attack_journal",null,v);
        }
    }
    // R2: each stock has an independent due time and request budget.
    // No common deadline cancels queued peers. K-line research runs in a separate bounded pool.
    private void scheduleAttacks(){
        synchronized(layerLock){
            if(closed)return;
            long t=now();
            ArrayList<AttackState> due=new ArrayList<>(attacks.values());
            due.sort((a,b)->Long.compare(a.nextDue,b.nextDue));
            for(AttackState a:due){
                if(a.inFlight||t<a.nextDue)continue;
                a.inFlight=true;a.nextDue=t+AttackRules.PERIOD;
                attackPool.submit(()->{
                    try{attackSample(a,now()+35);}
                    catch(Exception e){attackInvalid(a,shortError(e));}
                    finally{synchronized(layerLock){a.inFlight=false;a.nextDue=now()+AttackRules.PERIOD;}publishLayers();}
                });
            }
        }
    }
    private void attackInvalid(AttackState a,String why){
        synchronized(layerLock){
            if(attacks.get(a.member.code)!=a)return;
            int old=a.alertDir;a.alertDir=0;a.alertId=-1;a.alertTs=0;a.alertPrice=0;a.cool=0;a.reason=why;
            // A transport failure is not a reverse trade. Keep valid evidence until it actually ages out.
            if(now()-a.lastValid>AttackRules.STALE){a.samples.clear();a.warmup.clear();a.preliminary=0;a.confidence=0;}
            try{journal(a,old==0?"PENDING":"REVOKE_DATA",new JSONObject().put("reason",why).put("retained_samples",a.samples.size()));}catch(Exception ignored){}
            if(now()-a.lastValid>180){
                attacks.remove(a.member.code);
                try{journal(a,"EXIT_DATA_STALE",new JSONObject().put("reason",why));}catch(Exception ignored){}
            }
        }
    }
    private void requestStructure(AttackState a,Quote q){
        synchronized(layerLock){
            if(closed||attacks.get(a.member.code)!=a||a.contextBusy||now()<a.nextContext)return;
            a.contextBusy=true;a.nextContext=now()+60;
            attackController.submit(()->{
                try{refreshStructure(a,q);}
                catch(Exception ex){synchronized(layerLock){if(attacks.get(a.member.code)==a)a.structureReason="1分K待核："+shortError(ex);}}
                finally{synchronized(layerLock){a.contextBusy=false;a.nextContext=now()+60;}publishLayers();}
            });
        }
    }
    private void refreshStructure(AttackState a,Quote q)throws Exception{
        if(closed||Thread.currentThread().isInterrupted()||!session(now()))return;
        HistoryActivity.Feed stock=minuteFeed(q,selectedSource(context),now()+35);
        HistoryActivity.Feed market=sharedMarkets.get(q.symbol.endsWith(".TWO")?"^TWOII":"^TWII");
        long cut=now();String d=day(cut);
        JSONArray sb=HistoryActivity.bands(HistoryActivity.slice(stock.bars,d,stock.received,60));
        JSONArray mb=market==null?new JSONArray():HistoryActivity.slice(market.bars,d,market.received,300);
        TreeMap<Long,JSONObject> s=map(sb),m=map(mb);
        if(s.isEmpty()||!ScoutRules.contextFresh(cut,s.lastKey()+60,60))throw new IOException("1分K缺失或過期");
        long z=s.lastKey();
        if(!contiguous(s,z,23))throw new IOException("BB20及3分斜率尚未成熟");
        double atr=atr(s,z),u=close(s.get(z-60))-close(s.get(z-120)),v=close(s.get(z))-close(s.get(z-60));
        if(!Double.isFinite(atr)||atr<=0)throw new IOException("ATR14待核");
        boolean marketFresh=!m.isEmpty()&&ScoutRules.contextFresh(cut,m.lastKey()+300,300);
        if(!marketFresh){market=null;m.clear();mb=new JSONArray();}
        JSONObject r=directionResearch(s,m,market,q,z,cut,u,v,atr,ScoutRules.angle(u/atr,v/atr));
        int p=r.optInt("price_vote"),mid=r.optInt("bb_mid_vote"),mv=r.optInt("market_vote"),rs=r.optInt("rs_vote");
        boolean marketKnown=r.has("market_vote");
        int pivot=r.optInt("pivot_direction");
        if(pivot!=0&&room(q,pivot)<2)pivot=0;
        int dir=r.optBoolean("bb_ready")&&pivot!=0&&(p==0||p==pivot)&&(!marketKnown||mv!=-pivot||rs==pivot)?pivot:0;
        String why=!r.optBoolean("bb_ready")?"BB待核":p==0?"價格結構方向未定":mid!=p?"布林中軌與價格未同向":marketKnown&&mv==-p&&rs!=p?"大盤反向且RS未支持":"個股結構同向";
        JSONObject frozen=HistoryActivity.payload(sb,mb,stock,market,d,"ATTACK 完成K線與共用大盤").put("baseline",q.ref);
        synchronized(layerLock){
            if(closed||attacks.get(a.member.code)!=a||!session(now()))return;
            a.structure=dir;a.contextDir=pivot;a.structureTs=z+60;a.frozen=frozen;a.contextMetrics=r;a.structureReason=r.optString("pivot_reason")+"｜"+why;
            ArrayDeque<AttackRules.Sample> recent=new ArrayDeque<>();for(AttackRules.Sample sample:a.samples)if(now()-sample.time<=AttackRules.STALE)recent.add(sample);
            AttackRules.Result preliminaryResult=AttackRules.evaluate(recent,a.baseline,a.contextDir,tick(q.price));
            a.preliminary=preliminaryResult.preliminary;a.confidence=preliminaryResult.confidence;a.preliminaryTs=z+60;
            a.marketReason=marketKnown?"大盤環境已核":"大盤待核（個股獨立）";
            if(a.alertDir!=0&&a.alertDir!=dir){
                journal(a,"REVOKE_STRUCTURE",new JSONObject().put("reason",why).put("structure_ts",a.structureTs));
                a.alertDir=0;a.alertId=-1;a.alertTs=0;a.alertPrice=0;a.reason=why;
            }
        }
    }
    private void attackSample(AttackState a,long deadline)throws Exception{
        if(closed||Thread.currentThread().isInterrupted())throw new IOException("ATTACK_CANCELLED");
        Quote q=quote(a.member);
        if(!q.symbol.equals(a.symbol)||q.bid==null||q.ask==null||q.bid+q.ask<=0)throw new IOException("五檔報價待核");
        if(now()-q.observed>(q.exactSeconds?30:75))throw new IOException("五檔報價過期");
        requestStructure(a,q);
        Trade tr=latestTrade(q);
        // A minute label denotes an interval, not an exact second. Require matched trade price,
        // fresh receipt, same day and compatible timestamp; never invent intraminute quote time.
        boolean aligned=q.exactSeconds?Math.abs(tr.ts-q.observed)<=15:tr.ts>=q.observed-5&&tr.ts<=q.observed+64;
        if(tr.ts<a.entered-30||now()-tr.ts>30||Math.abs(tr.ts-q.received)>25||!aligned||!day(tr.ts).equals(day(q.observed)))throw new IOException("成交時間與五檔待核");
        long sampleTime=q.exactSeconds?q.observed:q.received;
        AttackRules.Sample sample=new AttackRules.Sample(sampleTime,q.lots,q.bid,q.ask,tr.price);
        synchronized(layerLock){
            if(closed||Thread.currentThread().isInterrupted()||now()>deadline||!session(now())||attacks.get(a.member.code)!=a)return;
            a.lastPrice=q.price;a.lastLots=q.lots;a.quoteTime=q.observed;
            if(now()-a.structureTs>120){a.structure=0;a.contextDir=0;}
            AttackRules.Sample previous=a.samples.peekLast();
            if(previous!=null&&sample.lots<previous.lots){a.samples.clear();a.warmup.clear();attackInvalid(a,"累計量倒退｜重新取樣");return;}
            if(previous!=null&&(sample.time-previous.time<10||sample.lots==previous.lots&&sample.price==previous.price&&sample.bid==previous.bid&&sample.ask==previous.ask)){
                a.reason="重複快照｜不重複計數";
                if(now()-a.lastValid>65)attackInvalid(a,"快照未更新");
                return;
            }
            if(!AttackRules.append(a.samples,sample)){attackInvalid(a,"快照不合規");return;}
            a.lastValid=now();
            boolean warmed=false;
            if(previous!=null&&(!Double.isFinite(a.baseline)||a.baseline<=0)){
                double rate=AttackRules.speed(previous,sample);if(Double.isFinite(rate))a.warmup.addLast(rate);
                while(a.warmup.size()>5)a.warmup.removeFirst();
                if(a.warmup.size()>=2){a.baseline=AttackRules.median(a.warmup);warmed=true;}
            }
            AttackRules.Result r=AttackRules.evaluate(a.samples,a.baseline,a.structure,tick(q.price));
            AttackRules.Result d=AttackRules.evaluate(a.samples,a.baseline,a.contextDir,tick(q.price));
            a.preliminary=d.preliminary;a.confidence=d.confidence;a.preliminaryTs=now();
            int dir=warmed||d.conflict?0:r.direction;boolean noRoom=dir!=0&&room(q,dir)<2;if(noRoom)dir=0;
            String why=dir!=0?"五檔、價格、結構已核":(r.conflict||d.conflict)?"五檔／價格／結構背離":r.intervals<2?"有效樣本不足":!Double.isFinite(r.heat)||warmed?"相對密度基準待成熟":r.heat<AttackRules.ENTER_HEAT?"成交密度未達":a.structure==0?a.structureReason:noRoom?"剩餘空間不足":"方向持續／價格位移不足";
            JSONObject p=new JSONObject().put("reason",why).put("quote_ts",q.observed).put("trade_ts",tr.ts).put("received_ts",q.received).put("sample_ts",sampleTime).put("quote_time_precision",q.exactSeconds?"second":"minute").put("price",tr.price).put("lots",q.lots).put("bid5",q.bid).put("ask5",q.ask).put("source",q.url).put("trade_source",q.url+"/time-sales").put("structure",a.structure).put("structure_ts",a.structureTs).put("structure_reason",a.structureReason).put("market_context",a.marketReason).put("direction",dir).put("preliminary_direction",a.preliminary).put("direction_evidence",a.confidence).put("context_direction",a.contextDir).put("consistent",r.consistent).put("intervals",r.intervals).put("conflict",r.conflict||d.conflict).put("move_pct",r.move).put("sector",sectors.sector(a.symbol)).put("sector_asof",sectors.asof);
            finite(p,"heat",r.heat);finite(p,"baseline_lots_per_second",a.baseline);finite(p,"imbalance",r.imbalance);
            finite(p,"snapshot_imbalance",sample.imbalance());
            a.reason=why;a.diagnostic=p;
            journal(a,"SAMPLE",p);
            boolean revoked=a.alertDir!=0&&a.alertDir!=dir;
            if(dir==0||revoked){
                if(revoked)journal(a,"REVOKE",p);
                a.alertDir=0;a.alertId=-1;a.alertTs=0;a.alertPrice=0;
            }
            if(dir!=0&&a.alertDir==0&&a.frozen!=null&&!r.conflict&&!revoked&&previous!=null&&a.structure==dir&&now()-tr.ts<=30){
                long cut=now();JSONObject original=new JSONObject(a.frozen.toString());
                JSONArray ss=new JSONArray();for(AttackRules.Sample v:a.samples)ss.put(new JSONObject().put("sample_ts",v.time).put("price",v.price).put("cumulative_lots",v.lots).put("bid5",v.bid).put("ask5",v.ask));
                p.put("route","DUAL_ATTACK").put("stock_name",a.member.name).put("direction",dir).put("confirmed_ts",cut).put("reference_price",tr.price).put("samples",ss).put("direction_research",a.contextMetrics);
                original.put("metrics",p).put("direction",dir).put("rule_version","DUAL-R3");
                try(SQLiteDatabase db=history()){
                    ContentValues cv=new ContentValues();cv.put("kind","ATTACK");cv.put("symbol",a.symbol);cv.put("event_ts",cut);cv.put("created_ts",cut);cv.put("payload",original.toString());a.alertId=db.insertOrThrow("events",null,cv);
                }
                a.alertDir=dir;a.alertTs=cut;a.alertPrice=tr.price;journal(a,"ALERT",p);
            }
            a.cool=r.cool?a.cool+1:0;
            if(a.cool>=3||(a.alertDir==0&&now()-a.entered>=600)){
                journal(a,a.cool>=3?"EXIT_COOL":"EXIT_UNCONFIRMED",p);attacks.remove(a.member.code);
            }
        }
    }
    private final Runnable tick=new Runnable(){public void run(){
        if(closed)return;handler.postDelayed(this,120000);
        if(!session(now())){listener.update("龍頭 —｜達量 —｜新拐點 —",marketText,"非交易時段｜巡邏停止",null);return;}
        if(busy){listener.update("龍頭 "+total+"｜有效 "+valid+"｜達量 "+qualified,marketText,"上輪未結束｜不重疊巡邏",null);return;}
        busy=true;listener.update("讀取雷達龍頭｜120秒巡邏",marketText,"正在查詢｜不等於零訊號",null);
        controller.submit(()->{try{round();}catch(Exception e){publish("巡邏待核："+shortError(e),false);}finally{handler.post(()->busy=false);}});
    }};
    private static String shortError(Exception e){String s=e.getMessage();if(s==null)s=e.getClass().getSimpleName();return s.length()>100?s.substring(0,100):s;}
    private void publish(String status,boolean live){
        long t=now();
        String s="成交量 "+roundSource+"｜龍頭 "+total+"｜有效 "+valid+"｜達量 "+qualified+"｜有肉 "+roomCount+"\n1分K "+stockReady+"｜新拐點 "+turnCount.get()+"｜精查 "+analysed+"\n待核 "+unknown+"｜DOM "+domConfirmed+"/"+domCount;
        String m=marketText;ScoutStatus.Snapshot snap=live&&session(t)?new ScoutStatus.Snapshot(true,true,false,0,0,t*1000,(t+125)*1000):null;
        handler.post(()->{if(!closed)listener.update(s,m,clock(t)+"｜"+status,snap);});
    }
    private ArrayList<Member> members()throws Exception{
        if(!new File(DB).isFile()){
            if(Build.VERSION.SDK_INT>=30&&!Environment.isExternalStorageManager())throw new IOException("共用SQL無權讀取；啟動器點資料授權");
            throw new IOException("找不到 "+DB);
        }
        ArrayList<Member> out=new ArrayList<>();HashSet<String> seen=new HashSet<>();
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(DB,null,SQLiteDatabase.OPEN_READONLY|SQLiteDatabase.NO_LOCALIZED_COLLATORS);
            Cursor c=db.rawQuery("SELECT s.code,s.name,s.market FROM watchlists w JOIN watchlist_items i ON w.id=i.group_id JOIN stocks s ON s.code=i.code WHERE w.name=? ORDER BY s.code",new String[]{"雷達龍頭"})){
            while(c.moveToNext()){
                String code=c.getString(0),name=c.getString(1),market=c.getString(2);
                if(code==null||!code.matches("[1-9][0-9]{3}")||name==null||name.trim().isEmpty()||!seen.add(code))throw new IOException("龍頭SQL欄位不符");
                out.add(new Member(code,name,market==null?"":market));
                if(out.size()>200)throw new IOException("龍頭超過200檔，停止巡邏");
            }
        }
        if(out.isEmpty())throw new IOException("雷達龍頭群組無資料");return out;
    }
    // Port of the R9.3.3 visible HTML quote parser, no remote script execution.
    private static final Pattern TOKEN=Pattern.compile("<(?:[^\"'<>]|\"[^\"]*\"|'[^']*')*>|[^<]+");
    private static String decode(String s){
        s=s.replace("&nbsp;"," ").replace("&amp;","&").replace("&quot;","\"").replace("&lt;","<").replace("&gt;",">").replace("&apos;","'");
        Matcher m=Pattern.compile("&#(x[0-9a-fA-F]+|[0-9]+);").matcher(s);StringBuffer b=new StringBuffer();
        while(m.find()){String x=m.group(1);String v=m.group();try{int n=x.startsWith("x")?Integer.parseInt(x.substring(1),16):Integer.parseInt(x);if(Character.isValidCodePoint(n)&&n>0)v=new String(Character.toChars(n));}catch(Exception ignored){}m.appendReplacement(b,Matcher.quoteReplacement(v));}m.appendTail(b);return b.toString().trim();
    }
    private static String norm(String s){return s.replaceAll("[\\s,，()（）:：]","");}
    private static Double number(String s){try{String v=s.trim().replace(",","").replace("，","").replace("−","-");if(!v.matches("[+-]?(?:\\d+(?:\\.\\d+)?|\\.\\d+)"))return null;double n=Double.parseDouble(v);return Double.isFinite(n)?n:null;}catch(Exception e){return null;}}
    private static Double field(List<String> a,String key,boolean zero){Double found=null;for(int i=0;i+1<a.size();i++)if(norm(a.get(i)).equals(key)){Double v=number(a.get(i+1));if(v!=null&&(v>0||zero&&v==0)){if(found!=null&&Math.abs(found-v)>1e-6)return null;found=v;}}return found;}
    private static Long qty(Double v){return v!=null&&v>=0&&v<=1000000000&&v==Math.rint(v)?v.longValue():null;}
    private static Long side(List<String> a,boolean bid,double ref){
        ArrayList<String> t=new ArrayList<>();for(String s:a){String n=norm(s);if(n.equals("量委買價")){t.add("量");t.add("委買價");}else if(n.equals("委賣價量")){t.add("委賣價");t.add("量");}else if(n.matches("小計[0-9]+")){t.add("小計");t.add(n.substring(2));}else if(n.matches("[0-9]+小計")){t.add(n.substring(0,n.length()-2));t.add("小計");}else t.add(s);}
        HashSet<String> hits=new HashSet<>();Long result=null;
        for(int i=0;i+1<t.size();i++){
            if(!norm(t.get(i)).equals(bid?"量":"委賣價")||!norm(t.get(i+1)).equals(bid?"委買價":"量"))continue;
            for(int j=i+2;j<Math.min(t.size(),i+18);j++)if(norm(t.get(j)).equals("小計"))for(boolean before:new boolean[]{true,false}){
                int k=before?j-1:j+1,end=before?j-1:j;if(k<i+2||k>=t.size())continue;Long total=qty(number(t.get(k)));if(total==null)continue;
                List<String> raw=t.subList(i+2,end);if(raw.size()==0&&total==0){hits.add("empty");result=0L;continue;}if(raw.size()!=10)continue;
                for(boolean interleaved:new boolean[]{true,false}){
                    long sum=0;double prev=0;boolean ok=true,empty=false;StringBuilder signature=new StringBuilder();
                    for(int z=0;z<5;z++){
                        int first=interleaved?2*z:z,second=interleaved?2*z+1:z+5;
                        String ps=raw.get(bid?second:first),qs=raw.get(bid?first:second);Double price=number(ps);Long q=qty(number(qs));
                        if(ps.matches("[-—–]+")&&((q!=null&&q==0)||qs.matches("[-—–]+"))){empty=true;signature.append("0;");continue;}
                        if(empty||price==null||price<ref*.7||price>ref*1.3||q==null||q<=0||prev>0&&(bid?price>=prev:price<=prev)){ok=false;break;}
                        sum+=q;prev=price;signature.append(price).append('/').append(q).append(';');
                    }
                    if(ok&&sum==total){hits.add(signature.toString());result=total;}
                }
            }
        }return hits.size()==1?result:null;
    }
    private static Quote parse(Member m,String sym,String url,String html,long received)throws Exception{
        Matcher title=Pattern.compile("(?is)<title\\b[^>]*>(.*?)</title>").matcher(html);
        if(!title.find()||!Pattern.compile("(^|[^0-9A-Z])"+m.code+"(?:\\.(?:TW|TWO))?(?![0-9A-Z])",Pattern.CASE_INSENSITIVE).matcher(decode(title.group(1))).find())throw new IOException("股票標題不符");
        String body=html.replaceAll("(?is)<!--.*?-->|<(script|style|noscript)\\b[^>]*>.*?</\\1\\s*>","");
        ArrayList<String> a=new ArrayList<>();Matcher t=TOKEN.matcher(body);while(t.find()){String x=t.group();if(x.startsWith("<"))continue;x=decode(x);if(!x.isEmpty())a.add(x);if(a.size()>120000)throw new IOException("HTML過大");}
        Matcher time=Pattern.compile("資料時間\\s*[:：]?\\s*(\\d{4})[/-](\\d{1,2})[/-](\\d{1,2})\\s+(\\d{1,2}):(\\d{2})(?::(\\d{2}))?").matcher(String.join(" ",a));
        if(!time.find())throw new IOException("日期未確認");
        long observed=ZonedDateTime.of(Integer.parseInt(time.group(1)),Integer.parseInt(time.group(2)),Integer.parseInt(time.group(3)),Integer.parseInt(time.group(4)),Integer.parseInt(time.group(5)),time.group(6)==null?0:Integer.parseInt(time.group(6)),0,TZ).toEpochSecond();
        Double price=field(a,"成交",false),ref=field(a,"昨收",false);if(ref==null)ref=field(a,"昨日收盤",false);if(ref==null)ref=field(a,"昨收價",false);Long lots=qty(field(a,"總量",true));
        if(price==null||ref==null||lots==null)throw new IOException("報價欄位待核");
        if(!day(observed).equals(day(received))||minute(observed)<540)throw new IOException("行情日期／交易時段待核");
        if(observed>received||received-observed>120)throw new IOException("報價時間差 "+(received-observed)+"秒");
        Quote q=new Quote();q.member=m;q.symbol=sym;q.url=url;q.price=price;q.ref=ref;q.lots=lots;q.observed=observed;q.received=received;q.exactSeconds=time.group(6)!=null;q.bid=side(a,true,ref);q.ask=side(a,false,ref);return q;
    }
    private static Quote quote(Member m)throws Exception{
        String first=m.market.toUpperCase(Locale.ROOT).contains("TPEX")||m.market.toUpperCase(Locale.ROOT).contains("OTC")?"TWO":"TW";
        Exception last=null;for(String suffix:new String[]{first,first.equals("TW")?"TWO":"TW"}){
            String sym=m.code+"."+suffix,url="https://tw.stock.yahoo.com/quote/"+sym;HttpURLConnection cn=null;
            try{cn=(HttpURLConnection)new URL(url).openConnection();cn.setConnectTimeout(4500);cn.setReadTimeout(6000);cn.setRequestProperty("User-Agent","Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36");cn.setRequestProperty("Accept","text/html,application/xhtml+xml");cn.setRequestProperty("Accept-Language","zh-TW,zh;q=0.9");
                int code=cn.getResponseCode();if(code==429)throw new IOException("Yahoo 429");if(code!=200||!"tw.stock.yahoo.com".equals(cn.getURL().getHost())||!cn.getURL().getPath().matches("/quote/"+Pattern.quote(sym)+"/?"))throw new IOException("HTTP "+code+"／代號路徑不符");
                ByteArrayOutputStream out=new ByteArrayOutputStream();try(InputStream in=cn.getInputStream()){byte[] buf=new byte[8192];int n;while((n=in.read(buf))!=-1){out.write(buf,0,n);if(out.size()>2000000)throw new IOException("HTML過大");}}
                return parse(m,sym,url,out.toString("UTF-8"),now());
            }catch(Exception e){last=e;if(shortError(e).contains("429"))break;}finally{if(cn!=null)cn.disconnect();}
        }throw last==null?new IOException("Yahoo 無報價"):last;
    }

    private static class Trade{long ts,lots;double price;}
    private static String tradeKey(String s){String n=norm(s);if(Arrays.asList("時間","成交時間").contains(n))return "t";if(Arrays.asList("成交","成交價","成交價格","價位","價格").contains(n))return "p";if(Arrays.asList("漲跌","漲跌元").contains(n))return "d";if(Arrays.asList("成交張數","成交量張","成交量","張數","彙整量","量整量","彙整張數").contains(n))return "q";return "";}
    private static TreeMap<Long,Trade> tradeRows(Quote q)throws Exception{
        String url=q.url+"/time-sales";HttpURLConnection cn=null;
        try{cn=(HttpURLConnection)new URL(url).openConnection();cn.setConnectTimeout(4000);cn.setReadTimeout(5000);cn.setRequestProperty("User-Agent","Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36");cn.setRequestProperty("Accept","text/html,application/xhtml+xml");cn.setRequestProperty("Accept-Language","zh-TW,zh;q=0.9");
            int http=cn.getResponseCode();if(http!=200||!"tw.stock.yahoo.com".equals(cn.getURL().getHost())||!cn.getURL().getPath().matches("/quote/"+Pattern.quote(q.symbol)+"/time-sales/?"))throw new IOException("成交彙整HTTP "+http);
            ByteArrayOutputStream out=new ByteArrayOutputStream();try(InputStream in=cn.getInputStream()){byte[] buf=new byte[8192];int n;while((n=in.read(buf))!=-1){out.write(buf,0,n);if(out.size()>2000000)throw new IOException("成交彙整過大");}}
            String html=out.toString("UTF-8");long received=now();
            Matcher title=Pattern.compile("(?is)<title\\b[^>]*>(.*?)</title>").matcher(html);if(!title.find()||!Pattern.compile("(^|[^0-9A-Z])"+q.member.code+"(?:\\.(?:TW|TWO))?(?![0-9A-Z])",Pattern.CASE_INSENSITIVE).matcher(decode(title.group(1))).find())throw new IOException("成交彙整代號不符");
            String body=html.replaceAll("(?is)<!--.*?-->|<(script|style|noscript)\\b[^>]*>.*?</\\1\\s*>","");
            ArrayList<String> a=new ArrayList<>();Matcher t=TOKEN.matcher(body);while(t.find()){String s=t.group();if(s.startsWith("<"))continue;s=decode(s);if(!s.isEmpty())a.add(s);if(a.size()>120000)throw new IOException("成交彙整過大");}
            Matcher stamp=Pattern.compile("資料時間\\s*[:：]?\\s*(\\d{4})[/-](\\d{1,2})[/-](\\d{1,2})\\s+(\\d{1,2}):(\\d{2})(?::(\\d{2}))?").matcher(String.join(" ",a));
            if(!stamp.find())throw new IOException("成交彙整日期待核");
            LocalDate date=LocalDate.of(Integer.parseInt(stamp.group(1)),Integer.parseInt(stamp.group(2)),Integer.parseInt(stamp.group(3)));if(!date.toString().equals(day(received)))throw new IOException("成交彙整非今日");
            HashSet<String> headers=new HashSet<>();for(int i=0;i+3<a.size();i++){String keys=tradeKey(a.get(i))+tradeKey(a.get(i+1))+tradeKey(a.get(i+2))+tradeKey(a.get(i+3));if(keys.length()==4&&keys.contains("t")&&keys.contains("p")&&keys.contains("d")&&keys.contains("q"))headers.add(keys);}
            if(headers.size()!=1)throw new IOException("成交彙整欄位未唯一核對");String keys=headers.iterator().next();
            TreeMap<Long,Trade> trades=new TreeMap<>();
            for(int i=0;i+3<a.size();i++){String tm=a.get(i+keys.indexOf("t"));if(!tm.matches("(?:0[89]|1[0-4]):[0-5]\\d:[0-5]\\d(?:\\.\\d+)?"))continue;
                Double price=number(a.get(i+keys.indexOf("p"))),delta=number(a.get(i+keys.indexOf("d")));Long qty=qty(number(a.get(i+keys.indexOf("q"))));if(price==null||price<=0||delta==null||qty==null||qty<=0||Math.abs(Math.abs(price-q.ref)-Math.abs(delta))>1e-5)continue;
                long ts=date.atTime(LocalTime.parse(tm)).atZone(TZ).toEpochSecond();if(ts>received||received-ts>180||minute(ts)<540||minute(ts)>=810)continue;
                Trade old=trades.get(ts);if(old!=null&&(old.price!=price||old.lots!=qty))throw new IOException("成交彙整同秒衝突");
                Trade v=new Trade();v.ts=ts;v.price=price;v.lots=qty;trades.put(ts,v);
            }
            if(trades.isEmpty())throw new IOException("無新成交證據");return trades;
        }finally{if(cn!=null)cn.disconnect();}
    }
    private static Trade latestTrade(Quote q)throws Exception{
        Trade v=tradeRows(q).lastEntry().getValue();
        long age=now()-v.ts,offset=v.ts-q.observed;
        if(age<0||age>30||now()-q.received>25)throw new IOException("成交或五檔快照過期");
        if(q.exactSeconds?Math.abs(offset)>30:(offset< -5||offset>65))throw new IOException("成交與五檔時間窗未吻合");
        if(Math.abs(v.price-q.price)>1e-6)throw new IOException("成交與五檔價格未吻合");
        return v;
    }
    static HistoryActivity.Feed captureLive(Context context,String symbol,String source)throws Exception{
        if(symbol==null||!symbol.matches("[1-9][0-9]{3}\\.(TW|TWO)"))throw new IOException("請輸入上市櫃完整股票代號");
        String code=symbol.substring(0,4);
        try(ScoutPatrol reader=new ScoutPatrol(context,(summary,market,status,snapshot)->{})){
            Quote q=quote(new Member(code,code,symbol.endsWith(".TWO")?"TPEX":"TWSE"));
            if(!symbol.equals(q.symbol))throw new IOException("股票市場別不符："+q.symbol);
            HistoryActivity.Feed feed=reader.minuteFeed(q,source,now()+25);
            feed.evidence.put("quote_ref",q.ref).put("quote_lots",q.lots).put("quote_ts",q.observed).put("quote_price",q.price).put("bid5",q.bid==null?JSONObject.NULL:q.bid).put("ask5",q.ask==null?JSONObject.NULL:q.ask);
            return feed;
        }
    }
    private HistoryActivity.Feed minuteFeed(Quote q,String source,long deadline)throws Exception{
        // Yahoo trades are independent date/unit corroboration only, never candle input.
        source="PChome";
        PchomeMinute.Snapshot pc=PchomeMinute.fetch(q.member.code,deadline*1000);
        TreeMap<Long,Trade> trades=tradeRows(q);
        long received=now();String d=day(received);
        if(!day(pc.received).equals(d)||!day(q.observed).equals(d)||!session(received))throw new IOException("交易日待核");
        long open=LocalDate.parse(d).atStartOfDay(TZ).toEpochSecond();
        int second=(int)(pc.received-open);
        ArrayList<PchomeMinute.Sample> recent=new ArrayList<>();
        for(Trade t:trades.values()){
            if(!day(t.ts).equals(d))continue;
            // Only finished 5-second samples; never accept a future/partial bucket.
            if(t.ts+5>received)continue;
            recent.add(new PchomeMinute.Sample((int)(t.ts-open),(int)Math.round(t.price*100),t.lots));
        }
        PchomeMinute.Match match;String verifyError="";
        try{match=PchomeMinute.verify(pc.ticks,recent,second);}
        catch(IOException e){verifyError=e.getMessage();match=PchomeMinute.verifyPrice(pc.ticks,recent,second);}
        TreeMap<Integer,PchomeMinute.Sample> cached=cacheSamples(q.symbol,d,recent);
        JSONArray bars=new JSONArray();int known=0;
        for(PchomeMinute.Bar b:PchomeMinute.aggregate(pc.ticks,second)){
            Long shares=null;
            if("PChome".equals(source)&&match.scale>0){
                // Canonical storage unit = shares; normalize the actual summed raw quantity only after unit corroboration.
                shares=match.scale==1000?b.raw:Math.multiplyExact(b.raw,1000L);
            }
            if(shares!=null)known++;
            bars.put(new JSONObject().put("t",open+b.minute*60L).put("o",b.o/100.0).put("h",b.h/100.0).put("l",b.l/100.0).put("c",b.c/100.0)
                .put("v",shares==null?JSONObject.NULL:shares).put("pchome_raw_qty",b.raw).put("volume_source",source).put("volume_verified",shares!=null));
        }
        if(bars.length()==0)throw new IOException("PChome 無已完成1分K");
        HistoryActivity.Feed feed=new HistoryActivity.Feed(bars,PchomeMinute.SOURCE,pc.received);
        feed.evidence=new JSONObject().put("price_source","PChome Msg46實際成交").put("volume_source",source).put("quote_source",q.url)
            .put("yahoo_trades_url",q.url+"/time-sales").put("chart_id",pc.chartId).put("date",d).put("date_status","與今日Yahoo成交核合")
            .put("pchome_raw_per_lot",match.scale==0?JSONObject.NULL:match.scale).put("matched_buckets",match.count).put("bucket_mode",match.mode)
            .put("matched_yahoo_lots",match.yahooLots).put("matched_raw_qty",match.rawSum).put("unit_note",verifyError)
            .put("volume_ready_bars",known).put("bar_count",bars.length()).put("yahoo_cached_buckets",cached.size());
        return feed;
    }
    private Check confirmDom(Quote initial,long deadline)throws Exception{
        Check x=new Check();x.quote=initial;x.reason="DOM_WATCH_未完成複查";
        if(initial.bid==null||initial.ask==null)return x;int dir=initial.bid>initial.ask?1:-1,min=3;long prevTrade=0,prevLots=-1,prevReceived=0;
        JSONArray samples=new JSONArray();Quote q=initial;
        for(int i=0;i<3;i++){
            if(i>0){long wait=prevReceived+5-now();if(wait>0)Thread.sleep(wait*1000);if(now()>deadline-7)return x;q=quote(initial.member);}
            if(now()>deadline-4||!session(now())||q.bid==null||q.ask==null||!q.symbol.equals(initial.symbol)||q.ref!=initial.ref)return x;
            int level=ScoutRules.domLevel(q.bid,q.ask);if(level<2||(q.bid>q.ask?1:-1)!=dir||room(q,dir)<2)return x;
            Trade tr=latestTrade(q);if(tr.ts<=watermark||i>0&&(tr.ts<=prevTrade||q.lots<=prevLots||q.received-prevReceived<5))return x;
            min=Math.min(min,level);prevTrade=tr.ts;prevLots=q.lots;prevReceived=q.received;
            samples.put(new JSONObject().put("quote_ts",q.observed).put("received_ts",q.received).put("trade_ts",tr.ts).put("trade_price",tr.price).put("trade_lots",tr.lots).put("cumulative_lots",q.lots).put("bid5",q.bid).put("ask5",q.ask).put("obi_pct",100.0*(q.bid-q.ask)/(q.bid+q.ask)).put("room_pp",room(q,dir)).put("source",q.url).put("trade_source",q.url+"/time-sales"));
        }
        if(now()>deadline||now()-prevTrade>30)return x;
        if(room(q,dir)<3){if(min<3)return x;min=2;}
        x.quote=q;x.dir=dir;x.level=min;x.dom=min;x.room=true;x.analysed=true;x.confirmed=prevTrade;x.cut=now();x.reason="DOM_L"+min+"_三次複查_提前偵察";
        x.metrics=new JSONObject().put("route","DOM_WATCH").put("direction",dir).put("samples",samples).put("room_pp",room(q,dir)).put("quote_lots",q.lots).put("quote_price",q.price).put("quote_ref",q.ref).put("quote_ts",q.observed).put("confirmed_ts",prevTrade).put("note","五檔失衡提前偵察，不等於確認攻擊方向；無已凍結K線則不補畫");
        x.original=HistoryActivity.payload(new JSONArray(),new JSONArray(),null,null,day(x.cut),"Scout LIVE Yahoo DOM").put("baseline",q.ref).put("metrics",x.metrics).put("rule_version","MSOV-R1").put("direction",dir);
        return x;
    }
    private static double close(JSONObject b){return b.optDouble("c",Double.NaN);}
    private static double vol(JSONObject b){return b.optDouble("v",Double.NaN);}
    private static long time(JSONObject b){return b.optLong("t");}
    private static TreeMap<Long,JSONObject> map(JSONArray a){TreeMap<Long,JSONObject> r=new TreeMap<>();for(int i=0;i<a.length();i++){JSONObject b=a.optJSONObject(i);if(b!=null)r.put(time(b),b);}return r;}
    private static double tick(double p){return p<10?.01:p<50?.05:p<100?.1:p<500?.5:p<1000?1:5;}
    private static double room(Quote q,int dir){double upper=q.ref*1.1,lower=q.ref*.9;upper=Math.floor((upper+1e-8)/tick(upper))*tick(upper);lower=Math.ceil((lower-1e-8)/tick(lower))*tick(lower);return (dir>0?upper-q.price:q.price-lower)/q.ref*100;}
    private static double sum(TreeMap<Long,JSONObject> a,long end,int count){double s=0;for(int i=0;i<count;i++){JSONObject b=a.get(end-i*60);if(b==null||!Double.isFinite(vol(b))||vol(b)<0)return Double.NaN;s+=vol(b);}return s;}
    private static double atr(TreeMap<Long,JSONObject> a,long end){double s=0;for(int i=0;i<14;i++){JSONObject b=a.get(end-i*60),prev=a.get(end-(i+1)*60);if(b==null||prev==null)return Double.NaN;double h=b.optDouble("h"),l=b.optDouble("l"),p=close(prev);s+=Math.max(h-l,Math.max(Math.abs(h-p),Math.abs(l-p)));}return s/14;}
    private static boolean bbCondition(TreeMap<Long,JSONObject> a,long end,int dir){
        for(int i=0;i<3;i++){JSONObject b=a.get(end-i*60),p=a.get(end-(i+1)*60);if(b==null||p==null)continue;
            double lo=b.optDouble("lower",Double.NaN),hi=b.optDouble("upper",Double.NaN),mid=b.optDouble("mid",Double.NaN),pm=p.optDouble("mid",Double.NaN);
            if(dir>0&&(b.optDouble("l")<=lo&&close(b)>lo&&close(b)>b.optDouble("o")||close(p)<=pm&&close(b)>mid))return true;
            if(dir<0&&(b.optDouble("h")>=hi&&close(b)<hi&&close(b)<b.optDouble("o")||close(p)>=pm&&close(b)<mid))return true;
        }return false;
    }
    private static void finite(JSONObject out,String key,double value)throws JSONException{
        out.put(key,Double.isFinite(value)?value:JSONObject.NULL);
    }
    private static boolean contiguous(TreeMap<Long,JSONObject> s,long end,int count){
        for(int i=0;i<count;i++){JSONObject b=s.get(end-i*60);if(b==null||!Double.isFinite(close(b))||close(b)<=0)return false;}
        return true;
    }
    private static double verifiedSum(TreeMap<Long,JSONObject> s,long end){
        for(int i=0;i<5;i++){JSONObject b=s.get(end-i*60);if(b==null||!b.optBoolean("volume_verified"))return Double.NaN;}
        return sum(s,end,5);
    }
    // MSO-V R6 六大原則見 ScoutRules.java（2026-12-17）。
    // All features are restricted to the triggering completed candle, not later comparison data.
    // Score/coverage is signed weighted evidence, not a probability; missing fields are not votes.
    // Keep the legacy direction immutable; research is a separately stored hypothesis.
    // USER RULE: PChome completed 1m BB20 + actual pivot H/L price and verified volume
    // are mandatory directional evidence. Angle, DOM and market alone cannot override.
    // Research thresholds (RV 1.3, displacement 0.25 ATR) require replay validation.
    private static void pivotEvidence(TreeMap<Long,JSONObject> s,long z,double atr,JSONObject out)throws JSONException{
        out.put("pivot_direction",0).put("pivot_reason","布林極值／成交量待核");
        if(!Double.isFinite(atr)||atr<=0||!contiguous(s,z,26))return;
        int direction=0;JSONObject best=null;
        for(int offset=1;offset<=3;offset++){
            long t=z-offset*60L;JSONObject p=s.get(t),before=s.get(t-60),after=s.get(t+60),last=s.get(z);
            double l=p.optDouble("l"),h=p.optDouble("h"),lo=p.optDouble("lower"),up=p.optDouble("upper"),px=close(last);
            if(!Double.isFinite(lo)||!Double.isFinite(up)||up<=lo)continue;
            boolean low=l<=before.optDouble("l")&&l<after.optDouble("l")&&l<=lo+.1*(up-lo)&&px>lo&&px-l>=.25*atr;
            boolean high=h>=before.optDouble("h")&&h>after.optDouble("h")&&h>=up-.1*(up-lo)&&px<up&&h-px>=.25*atr;
            for(long k=t+60;k<=z;k+=60){JSONObject b=s.get(k);if(b.optDouble("l")<=l)low=false;if(b.optDouble("h")>=h)high=false;}
            double slope=out.optDouble("bb_mid_slope",Double.NaN),outer=out.optDouble(low?"bb_lower_slope":"bb_upper_slope",Double.NaN);
            if(low&&slope<-.05&&outer<-.05)low=false;
            if(high&&slope>.05&&outer>.05)high=false;
            int dir=low==high?0:low?1:-1;if(dir==0)continue;
            double prior=0,post=0;boolean verified=p.optBoolean("volume_verified")&&Double.isFinite(vol(p));
            for(long k=t-300;k<t;k+=60){JSONObject b=s.get(k);if(b==null||!b.optBoolean("volume_verified")||!Double.isFinite(vol(b))){verified=false;break;}prior+=vol(b);}
            for(long k=t+60;k<=z;k+=60){JSONObject b=s.get(k);if(!b.optBoolean("volume_verified")||!Double.isFinite(vol(b))){verified=false;break;}post+=vol(b);}
            double rv=verified&&prior>0?post/offset/(prior/5):Double.NaN;
            JSONObject e=new JSONObject().put("pivot_ts",t).put("pivot_price",dir>0?l:h).put("pivot_kind",dir>0?"LOW":"HIGH").put("pivot_candidate",dir).put("confirmation_price",px).put("volume_verified",verified);
            finite(e,"pivot_lots",verified?vol(p)/1000:Double.NaN);finite(e,"pivot_rv",rv);
            if(best==null)best=e;
            if(!Double.isFinite(rv)||rv<1.3)continue;
            if(direction!=0&&direction!=dir){out.put("pivot_reason","高低極值方向衝突");return;}
            if(direction==0){direction=dir;best=e;}
        }
        if(best!=null)out.put("pivot_evidence",best);
        out.put("pivot_direction",direction).put("pivot_reason",direction==0?"極值或反轉量未確認":"布林極值與反轉量已核");
    }
    private static JSONObject directionResearch(TreeMap<Long,JSONObject> s,TreeMap<Long,JSONObject> m,HistoryActivity.Feed market,Quote q,long z,long cut,double u,double v,double atr,double angle)throws JSONException{
        JSONObject out=new JSONObject().put("version","MSOV-R6-shadow-2").put("feature_end_ts",z+60).put("observed_ts",cut)
            .put("legacy_direction",angle>0?1:-1).put("turn_shape",ScoutRules.turnShape(u,v));
        int score=0,coverage=0,priceVote=0,midVote=0;boolean bbReady=false;
        double px=close(s.get(z));
        if(contiguous(s,z,6)&&Double.isFinite(atr)&&atr>0){
            double p3=(px-close(s.get(z-180)))/atr,p5=(px-close(s.get(z-300)))/atr;
            int d3=ScoutRules.vote(p3,.25),d5=ScoutRules.vote(p5,.5);
            priceVote=d3!=0&&d3==d5?d3:0;
            score+=20*priceVote;coverage+=20;finite(out,"price_move3_atr",p3);finite(out,"price_move5_atr",p5);
        }
        out.put("price_vote",priceVote);
        // Need 23 consecutive same-session closes for BB20 at t and t-3.
        if(contiguous(s,z,23)&&Double.isFinite(atr)&&atr>0){
            JSONObject a=s.get(z),b=s.get(z-180);
            double up=a.optDouble("upper",Double.NaN),mid=a.optDouble("mid",Double.NaN),lo=a.optDouble("lower",Double.NaN);
            double pu=b.optDouble("upper",Double.NaN),pm=b.optDouble("mid",Double.NaN),pl=b.optDouble("lower",Double.NaN);
            if(Double.isFinite(up)&&Double.isFinite(lo)&&Double.isFinite(mid)&&Double.isFinite(pu)&&Double.isFinite(pm)&&Double.isFinite(pl)&&mid>0&&pm>0&&up>lo&&pu>pl){
                bbReady=true;
                double su=(up-pu)/(3*atr),sm=(mid-pm)/(3*atr),sl=(lo-pl)/(3*atr);
                double bw=(up-lo)/mid*100,old=(pu-pl)/pm*100,pb=(px-lo)/(up-lo),oldPb=(close(s.get(z-180))-pl)/(pu-pl);
                midVote=ScoutRules.vote(sm,.05);
                int midSupport=midVote>0&&pb>=.5?1:midVote<0&&pb<=.5?-1:0;
                int outer=bw-old>.01?(su>.05&&midVote>0?1:sl<-.05&&midVote<0?-1:0):0;
                score+=25*midSupport+20*outer;coverage+=45;
                String state=outer==1?"多方擴張":outer==-1?"空方擴張":bw-old<-.01?"收口":midVote<0&&sl>0?"空方衰竭待核":midVote>0&&su<0?"多方衰竭待核":"結構觀察";
                // A second three-minute slope needs 26 consecutive completed candles.
                // Record curvature separately, without changing the initial scoring weights.
                if(contiguous(s,z,26)){
                    JSONObject earlier=s.get(z-360);
                    double eu=earlier.optDouble("upper",Double.NaN),em=earlier.optDouble("mid",Double.NaN),el=earlier.optDouble("lower",Double.NaN);
                    if(Double.isFinite(eu)&&Double.isFinite(em)&&Double.isFinite(el)){
                        double prevU=(pu-eu)/(3*atr),prevM=(pm-em)/(3*atr),prevL=(pl-el)/(3*atr);
                        finite(out,"bb_upper_slope_change",su-prevU);finite(out,"bb_mid_slope_change",sm-prevM);finite(out,"bb_lower_slope_change",sl-prevL);
                        if(prevM<-.05&&sm>.05&&pb>=.5)state="向上結構反轉候選";
                        else if(prevM>.05&&sm<-.05&&pb<=.5)state="向下結構反轉候選";
                    }
                }
                out.put("bb_state",state).put("bb_mid_vote",midVote).put("bb_outer_vote",outer);
                finite(out,"bb_upper_slope",su);finite(out,"bb_mid_slope",sm);finite(out,"bb_lower_slope",sl);finite(out,"bb_width_pct",bw);finite(out,"bb_width_change_pp",bw-old);finite(out,"percent_b",pb);finite(out,"percent_b_change",pb-oldPb);
            }
        }
        out.put("bb_ready",bbReady);if(!bbReady)out.put("bb_state","待核");
        pivotEvidence(s,z,atr,out);
        // A market bar is start-labelled; its node becomes available only at start+300.
        // Require it to have been received before observation, and use matched stock end times.
        if(market!=null&&market.received<=cut&&q.ref>0){
            Map.Entry<Long,JSONObject> entry=m.floorEntry(z+60-300);
            if(entry!=null){
                long mt=entry.getKey(),node=mt+300;JSONObject cur=entry.getValue(),prev=m.get(mt-300),prev2=m.get(mt-600);
                double ref=cur.optDouble("mis_previous_close",Double.NaN);
                if(ref>0&&Double.isFinite(ref)&&cut-node<=420&&prev!=null){
                    double mr=(close(cur)-close(prev))/ref*100;
                    int marketVote=ScoutRules.vote(mr,.10);score+=5*marketVote;coverage+=5;
                    finite(out,"market_move5_pp",mr);out.put("market_node_ts",node).put("market_vote",marketVote);
                    if(prev2!=null)finite(out,"market_angle",ScoutRules.angle((close(prev)-close(prev2))/ref*100,mr));
                    double amount=cur.optDouble("market_amount_yi",Double.NaN),before=prev.optDouble("market_amount_yi",Double.NaN);
                    finite(out,"market_amount_yi",amount);finite(out,"market_cumulative_yi",cur.optDouble("market_cumulative_yi",Double.NaN));finite(out,"market_amount_ratio",before>0?amount/before:Double.NaN);
                    // Turnover supports the market context; it is activity, never net flow or a direction by itself.
                    out.put("market_amount_expansion",Double.isFinite(amount)&&Double.isFinite(before)&&before>0?(Object)(amount/before>=1.3):JSONObject.NULL);
                    JSONObject a=s.get(node-60),b=s.get(node-360);
                    if(a!=null&&b!=null&&contiguous(s,node-60,6)){
                        double sr=(close(a)-close(b))/q.ref*100,rs=sr-mr;
                        int rv=ScoutRules.vote(rs,.10);
                        score+=15*rv;coverage+=15;
                        finite(out,"stock_aligned_move5_pp",sr);finite(out,"delta_rs5_pp",rs);finite(out,"rs_level_pp",(close(a)/q.ref-close(cur)/ref)*100);out.put("rs_vote",rv);
                    }
                }
            }
        }
        double va=verifiedSum(s,z),vb=verifiedSum(s,z-300);
        if(Double.isFinite(va)&&Double.isFinite(vb)&&vb>0&&contiguous(s,z,6)){
            double ratio=va/vb;int vv=ratio>=1.3?ScoutRules.vote((px-close(s.get(z-300)))/atr,.25):0;
            score+=15*vv;coverage+=15;finite(out,"stock_va5",ratio);finite(out,"stock_v5_lots",va/1000);finite(out,"stock_prev_v5_lots",vb/1000);out.put("volume_vote",vv);
        }
        // DOM is a snapshot at quote time, not the completed-candle feature cutoff.
        // Preserve separately as observation evidence; never award a direction vote from it.
        out.put("dom_quote_ts",q.observed);
        if(q.bid!=null&&q.ask!=null&&q.bid>=0&&q.ask>=0&&q.bid+q.ask>0){
            out.put("dom_bid5",q.bid).put("dom_ask5",q.ask);
            finite(out,"dom_imbalance_pct",100.0*(q.bid-q.ask)/(q.bid+q.ask));
        }
        int dir=ScoutRules.researchDirection(score,coverage,priceVote,midVote,bbReady);
        if(dir!=0&&room(q,dir)<2)dir=0;
        return out.put("score",score).put("coverage",coverage).put("research_direction",dir).put("mode","SHADOW_ONLY");
    }
    private Check analyse(Quote q,HistoryActivity.Feed market,long roundDeadline,String source)throws Exception{
        Check x=new Check();x.quote=q;int threshold=ScoutRules.minimum(minute(now()));if(threshold<0){x.reason="OFF_SESSION";return x;}
        if(q.bid!=null&&q.ask!=null)x.dom=ScoutRules.domLevel(q.bid,q.ask);
        if(now()-q.observed>120){x.reason="QUOTE_STALE";return x;}
        if(q.lots<threshold){x.reason=x.dom>0?"DOM_WATCH_未完成複查":"BELOW_VOLUME";return x;}
        x.room=Math.max(room(q,1),room(q,-1))>=2;
        if(!x.room){x.reason="NO_ROOM";return x;}
        if(now()>roundDeadline){x.reason="ROUND_TIMEOUT";return x;}
        HistoryActivity.Feed stock=minuteFeed(q,source,roundDeadline);
        long cut=now();String d=day(cut);if(!session(cut)||!day(q.observed).equals(d)||cut-q.observed>120){x.reason="QUOTE_STALE_AFTER_FETCH";return x;}
        JSONArray raw=HistoryActivity.slice(stock.bars,d,stock.received,60),sb=HistoryActivity.bands(raw),mb=market==null?new JSONArray():HistoryActivity.slice(market.bars,d,market.received,300);
        TreeMap<Long,JSONObject> s=map(sb),m=map(mb);
        if(s.isEmpty()){x.reason="個股1分K缺資料";return x;}
        long last=s.lastKey();x.cut=cut;
        if(!ScoutRules.contextFresh(cut,last+60,60)){x.reason="1分K過期 "+(cut-last-60)+"秒";return x;}
        x.stockReady=true;
        // R4: raw completed-bar evidence is immutable; direction assessment is a separate decision.
        // Inspect both completed bars, but publish at most one current assessment for this stock/scan.
        long latestId=-1;JSONArray evidenceIds=new JSONArray();
        for(long z=last-60;z<=last;z+=60){
            if(closed||Thread.currentThread().isInterrupted()||now()>roundDeadline||z+60<=watermark||cut-z-60>120||cut<z+60)continue;
            JSONObject b0=s.get(z-120),b1=s.get(z-60),b2=s.get(z);
            if(b0==null||b1==null||b2==null)continue;
            double ta=atr(s,z),u=close(b1)-close(b0),v=close(b2)-close(b1),angle=ScoutRules.stockTurn(u,v,ta);
            if(!Double.isFinite(angle))continue;
            Check obs=new Check();obs.quote=q;obs.cut=cut;obs.turnTime=z+60;
            obs.turnMetrics=new JSONObject().put("route","STOCK_TURN_OBSERVATION").put("event_schema","TURN-R4").put("stock_angle",angle).put("angle_delta",angle).put("stock_name",q.member.name).put("atr",ta).put("previous_move",u).put("current_move",v).put("turn_shape",ScoutRules.turnShape(u,v)).put("pivot_ts",z).put("bar_time",z+60).put("confirmed_ts",z+60).put("detected_at",cut).put("observed_ts",cut).put("source_time",q.observed).put("bar_close",close(b2)).put("direction",0).put("direction_state","PENDING").put("room_long_pp",room(q,1)).put("room_short_pp",room(q,-1)).put("quote_lots",q.lots).put("quote_ts",q.observed).put("quote_price",q.price).put("quote_ref",q.ref).put("quote_url",q.url).put("volume_unit_verified",b2.optBoolean("volume_verified")).put("volume_source",source).put("note","角度為結構變化，不是方向預測；方向評估另表");
            JSONObject research=directionResearch(s,m,market,q,z,cut,u,v,ta,angle);
            obs.turnMetrics.put("direction_research",research).put("sector",sectors.sector(q.symbol)).put("sector_asof",sectors.asof).put("sector_source",sectors.source);
            obs.turnOriginal=HistoryActivity.payload(sb,mb,stock,market,d,"Scout LIVE 股價拐點觀察").put("baseline",q.ref).put("metrics",obs.turnMetrics).put("rule_version","TURN-R4").put("direction",0);
            long eventId=storeTurn(obs);
            if(eventId>0){
                turnCount.incrementAndGet();x.turnSaved=true;latestId=eventId;evidenceIds.put(eventId);
                x.turnTime=obs.turnTime;x.turnMetrics=obs.turnMetrics;x.turnOriginal=obs.turnOriginal;
            }
        }
        if(latestId>0){
            JSONObject r=new JSONObject();
            JSONObject b0=s.get(last-120),b1=s.get(last-60),b2=s.get(last);
            if(b0!=null&&b1!=null&&b2!=null){
                double ta=atr(s,last),u=close(b1)-close(b0),v=close(b2)-close(b1);
                if(Double.isFinite(ta)&&ta>0)r=directionResearch(s,m,market,q,last,cut,u,v,ta,ScoutRules.angle(u/ta,v/ta));
            }
            long evaluated=now();
            double imbalance=q.bid!=null&&q.ask!=null&&q.bid>=0&&q.ask>=0&&q.bid+q.ask>0?(double)(q.bid-q.ask)/(q.bid+q.ask):Double.NaN;
            boolean bookFresh=Double.isFinite(imbalance)&&q.observed<=evaluated&&q.received<=evaluated&&evaluated-q.observed<=(q.exactSeconds?30:75)&&evaluated-q.received<=35;
            int pivotDirection=r.optInt("pivot_direction");
            if(pivotDirection!=0&&room(q,pivotDirection)<2)pivotDirection=0;
            TurnIntegrity.Assessment a=TurnIntegrity.assess(pivotDirection,r.optDouble("price_move3_atr",Double.NaN),r.optDouble("price_move5_atr",Double.NaN),imbalance,bookFresh);
            JSONObject ev=new JSONObject().put("state",a.state).put("preliminary_direction",a.preliminary).put("direction",a.direction).put("reason",a.reason).put("bar_time",x.turnTime).put("feature_end_ts",last+60).put("detected_at",cut).put("evaluated_at",evaluated).put("source_time",q.observed).put("reference_price",q.price).put("reference_price_type","observed_quote_not_fill").put("book_fresh",bookFresh).put("evidence_ids",evidenceIds).put("direction_research",r).put("rule_version","TURN-R4");
            finite(ev,"snapshot_imbalance",imbalance);
            ev.put("bid5",q.bid==null?JSONObject.NULL:q.bid).put("ask5",q.ask==null?JSONObject.NULL:q.ask);
            saveDirectionEval(latestId,q.symbol,cut,evaluated,ev);
            x.turnEval=ev;
            final long id=latestId,bar=x.turnTime;final double angle=x.turnMetrics.optDouble("stock_angle"),barPrice=x.turnMetrics.optDouble("bar_close");
            final boolean volumeVerified=x.turnMetrics.optBoolean("volume_unit_verified");
            // Only the latest current decision is shown; all raw events remain accessible in history.
            handler.post(()->{if(!closed&&session(now()))listener.turn(id,q.symbol,q.member.name,angle,bar,q.lots,volumeVerified,cut,barPrice,a.direction,2);});
        }
        if(market==null||m.isEmpty()){x.reason="大盤5分K待核（個股已獨立檢查）";return x;}
        long mt=m.lastKey(),confirmed=mt+300;x.confirmed=confirmed;
        if(!ScoutRules.contextFresh(cut,confirmed,300)){x.reason="5分K過期 "+(cut-confirmed)+"秒";return x;}
        boolean newAlert=ScoutRules.newAlert(cut,last+60,confirmed,watermark);
        String ageNote="｜1分 "+(cut-last-60)+"秒｜5分 "+(cut-confirmed)+"秒";
        JSONObject cur=m.get(mt),prev=m.get(mt-300),prev2=m.get(mt-600);
        double marketRef=HistoryActivity.previous(market.bars,d);
        if(!Double.isFinite(marketRef)||marketRef<=0||prev==null){x.reason="MARKET_BASELINE_OR_NODES_MISSING";return x;}
        double first=prev2==null&&minute(mt-300)==540&&!prev.has("mis_previous_close")?prev.optDouble("o",Double.NaN):prev2==null?Double.NaN:close(prev2);
        double a=(close(prev)-first)/marketRef*100,b=(close(cur)-close(prev))/marketRef*100;
        int ml=ScoutRules.angleLevel(a,b),dir=b>0?1:-1;
        if(!Double.isFinite(a)||!Double.isFinite(b)){x.reason="5分K缺相鄰節點";return x;}
        boolean marketAttack=ml>=2&&Math.signum(ScoutRules.angle(a,b))==dir;
        double rr=room(q,dir);
        JSONObject k=s.get(last),k1=s.get(last-60),k3=s.get(last-180),at=s.get(confirmed-60),at5=s.get(confirmed-360);
        double atr=atr(s,last-180),v1=sum(s,last,5),v0=sum(s,last-300,5);
        if(!Double.isFinite(v1)||!Double.isFinite(v0)||v0<=0){int ready=0;for(long z=last-540;z<=last;z+=60){JSONObject bar=s.get(z);if(bar!=null&&bar.optBoolean("volume_verified")&&Double.isFinite(vol(bar)))ready++;}x.reason=source+"成交量待核｜最近10分鐘 "+ready+"/10根已核"+(Double.isFinite(v0)&&v0<=0?"｜前5分量為零":"");return x;}
        if(k1==null||k3==null||at==null||at5==null||!Double.isFinite(atr)||atr<=0||!Double.isFinite(v1)||!Double.isFinite(v0)||v0<=0||!Double.isFinite(k.optDouble("mid",Double.NaN))){x.reason="精查缺資料："+(k1==null||k3==null?"1分連續K ":"")+(at==null||at5==null?"RS對齊K ":"")+(!Double.isFinite(atr)||atr<=0?"ATR14 ":"")+(!Double.isFinite(v1)||!Double.isFinite(v0)||v0<=0?"VA5 ":"")+(!Double.isFinite(k.optDouble("mid",Double.NaN))?"BB20":"");return x;}
        // Actual matched trade quantities, not book quantities. Yahoo mode requires complete 5s coverage
        // of both VA5 windows. PChome mode also checks the full-session sum against the dated quote total.
        double cv=0;boolean gap=false,allVolume=true;long expected=s.firstKey();
        for(JSONObject z:s.values()){if(time(z)!=expected)gap=true;expected=time(z)+60;double v=vol(z);if(!Double.isFinite(v)||!z.optBoolean("volume_verified"))allVolume=false;else cv+=v;}
        if("PChome".equals(source)&&(gap||minute(s.firstKey())!=540||!allVolume||cv<=0||cv/1000>q.lots*1.1||cv/1000<q.lots*.55)){
            x.reason="PChome成交量待核｜"+(gap?"缺分鐘 ":minute(s.firstKey())!=540?"缺開盤 ":!allVolume?"單位待核 ":"")+"已核 "+Math.round(cv/1000)+"張／報價 "+q.lots+"張";return x;
        }
        if("Yahoo".equals(source)&&!allVolume){/* only the two contiguous, verified windows used by VA5 are required */}

        double m1=dir*(close(k)-close(k1))/atr,m3=dir*(close(k)-close(k3))/atr,va=v1/v0,rs=dir*((close(at)-close(at5))/q.ref-(close(cur)-close(prev))/marketRef)*100;
        boolean bb=bbCondition(s,last,dir);x.analysed=true;x.dir=dir;
        x.metrics=new JSONObject().put("market_angle",ScoutRules.angle(a,b)).put("previous_segment_pp",a).put("current_segment_pp",b).put("confirmed_ts",confirmed).put("stock_last_closed_ts",last+60).put("move1_atr",m1).put("move3_atr",m3).put("atr",atr).put("va5",va).put("delta_rs5_pp",rs).put("room_pp",rr).put("bb",bb).put("direction",dir).put("threshold_lots",threshold).put("quote_lots",q.lots).put("quote_ts",q.observed).put("quote_price",q.price).put("quote_ref",q.ref).put("quote_url",q.url).put("bid5",q.bid==null?JSONObject.NULL:q.bid).put("ask5",q.ask==null?JSONObject.NULL:q.ask).put("volume_source",source).put("v5_lots",v1/1000).put("previous_v5_lots",v0/1000);
        if(cur.has("market_amount_yi"))x.metrics.put("market_amount_yi",cur.getDouble("market_amount_yi"));if(cur.has("market_cumulative_yi"))x.metrics.put("market_cumulative_yi",cur.getDouble("market_cumulative_yi"));if(cur.has("market_amount_yi")&&prev.has("market_amount_yi")&&prev.optDouble("market_amount_yi")>0)x.metrics.put("market_amount_ratio",cur.getDouble("market_amount_yi")/prev.getDouble("market_amount_yi"));
        x.metrics.put("stock_age_sec",cut-last-60).put("market_age_sec",cut-confirmed).put("startup_watermark",watermark).put("market_context_fresh",newAlert).put("market_attack",marketAttack);
        x.reason="已精查｜MSO-V供研究，不作分級提示"+ageNote;
        return x;
    }
    private SQLiteDatabase history()throws Exception{return openHistory(context);}
    static SQLiteDatabase openHistory(Context context){
        SQLiteDatabase db=context.openOrCreateDatabase("history_lab.sqlite3",Context.MODE_PRIVATE,null);
        try{
        db.execSQL("PRAGMA foreign_keys=ON");
        db.execSQL("CREATE TABLE IF NOT EXISTS events(id INTEGER PRIMARY KEY,kind TEXT NOT NULL,symbol TEXT NOT NULL,event_ts INTEGER NOT NULL,created_ts INTEGER NOT NULL,payload TEXT NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS checks(id INTEGER PRIMARY KEY,event_id INTEGER NOT NULL REFERENCES events(id),created_ts INTEGER NOT NULL,source TEXT NOT NULL,payload TEXT NOT NULL)");
        db.execSQL("CREATE TRIGGER IF NOT EXISTS events_no_update BEFORE UPDATE ON events BEGIN SELECT RAISE(ABORT,'immutable event'); END");
        db.execSQL("CREATE TRIGGER IF NOT EXISTS events_no_delete BEFORE DELETE ON events BEGIN SELECT RAISE(ABORT,'immutable event'); END");
        db.execSQL("CREATE TABLE IF NOT EXISTS patrol_keys(key TEXT PRIMARY KEY,event_id INTEGER NOT NULL REFERENCES events(id))");
        db.execSQL("CREATE TABLE IF NOT EXISTS direction_eval(event_id INTEGER PRIMARY KEY REFERENCES events(id),symbol TEXT NOT NULL,detected_at INTEGER NOT NULL,evaluated_at INTEGER NOT NULL,state TEXT NOT NULL CHECK(state IN ('LONG','SHORT','CONFLICT','PENDING')),payload TEXT NOT NULL,UNIQUE(symbol,detected_at))");
        db.execSQL("CREATE TABLE IF NOT EXISTS attack_journal(id INTEGER PRIMARY KEY,symbol TEXT NOT NULL,event_ts INTEGER NOT NULL,state TEXT NOT NULL,payload TEXT NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS patrol_audit(id INTEGER PRIMARY KEY,started_ts INTEGER NOT NULL,finished_ts INTEGER NOT NULL,payload TEXT NOT NULL)");
        return db;
        }catch(RuntimeException ex){db.close();throw ex;}
    }
    private synchronized long storeTurn(Check x)throws Exception{
        if(x.turnOriginal==null||x.turnTime<=0)return -1;
        String key=TurnIntegrity.key(x.quote.symbol,x.turnTime);
        try(SQLiteDatabase db=history()){
            db.beginTransaction();try{
                try(Cursor c=db.rawQuery("SELECT event_id FROM patrol_keys WHERE key=?",new String[]{key})){if(c.moveToFirst())return -1;}
                ContentValues v=new ContentValues();v.put("kind","TURN");v.put("symbol",x.quote.symbol);v.put("event_ts",x.cut);v.put("created_ts",now());v.put("payload",x.turnOriginal.toString());long id=db.insertOrThrow("events",null,v);
                ContentValues k=new ContentValues();k.put("key",key);k.put("event_id",id);db.insertOrThrow("patrol_keys",null,k);db.setTransactionSuccessful();return id;
            }finally{db.endTransaction();}
        }
    }
    private void saveDirectionEval(long eventId,String symbol,long detected,long evaluated,JSONObject eval)throws Exception{
        try(SQLiteDatabase db=history()){
            ContentValues v=new ContentValues();v.put("event_id",eventId);v.put("symbol",symbol);v.put("detected_at",detected);v.put("evaluated_at",evaluated);v.put("state",eval.getString("state"));v.put("payload",eval.toString());
            db.insertOrThrow("direction_eval",null,v);
        }
    }
    private void round()throws Exception{
        long began=now(),deadline=began+105;final String source=selectedSource(context);roundSource=source;total=valid=qualified=roomCount=analysed=unknown=domCount=domConfirmed=stockReady=0;turnCount.set(0);marketText="加權待核｜櫃買待核";
        ArrayList<Member> members=members();sectors=SectorIndex.load();total=members.size();
        synchronized(layerLock){String today=day(began);if(!today.equals(layerDay)){attacks.clear();broad.clear();sharedMarkets.clear();layerDay=today;}memberCount=total;HashSet<String> keys=new HashSet<>();for(Member m:members)keys.add(m.code);attacks.keySet().retainAll(keys);broad.keySet().retainAll(keys);members.removeIf(m->attacks.containsKey(m.code));}
        publishLayers();JSONArray audit=new JSONArray();HashMap<String,HistoryActivity.Feed> markets=new HashMap<>();
        ArrayList<Callable<Quote>> tasks=new ArrayList<>();for(Member m:members)tasks.add(()->{try{return quote(m);}catch(Exception e){Quote q=new Quote();q.member=m;q.error=shortError(e);return q;}});
        List<Future<Quote>> quotes=pool.invokeAll(tasks,Math.max(1,Math.min(55,deadline-now())),TimeUnit.SECONDS);ArrayList<Quote> candidates=new ArrayList<>();ArrayList<Future<Check>> domJobs=new ArrayList<>();ArrayList<Quote> domQuotes=new ArrayList<>();
        int threshold=ScoutRules.minimum(minute(now()));for(int i=0;i<quotes.size();i++){
            Future<Quote> f=quotes.get(i);Member member=members.get(i);if(f.isCancelled()){unknown++;audit.put(new JSONObject().put("symbol",member.code).put("reason","QUOTE_TIMEOUT"));continue;}
            Quote q=f.get();if(!q.error.isEmpty()||now()-q.observed>120){unknown++;audit.put(new JSONObject().put("symbol",member.code).put("reason",q.error.isEmpty()?"QUOTE_STALE":q.error));continue;}
            valid++;broadObserve(q);if(q.lots>=threshold&&threshold>0)qualified++;
            int dom=q.bid==null||q.ask==null?0:ScoutRules.domLevel(q.bid,q.ask);
            if(dom>0){domCount++;domQuotes.add(q);}
            if(q.lots>=threshold&&threshold>0){candidates.add(q);}else{audit.put(new JSONObject().put("symbol",q.symbol).put("lots",q.lots).put("reason",dom>0?"DOM_WATCH_未完成複查":"BELOW_VOLUME"));}
        }
        publish("行情 "+valid+"/"+total+"｜達量 "+qualified+"｜進入精查",valid>0);
        HashSet<String> indexes=new HashSet<>();for(Quote q:candidates)indexes.add(q.symbol.endsWith(".TWO")?"^TWOII":"^TWII");synchronized(layerLock){for(AttackState a:attacks.values())indexes.add(a.symbol.endsWith(".TWO")?"^TWOII":"^TWII");}
        ArrayList<String> ix=new ArrayList<>(indexes);ArrayList<Callable<HistoryActivity.Feed>> idxTasks=new ArrayList<>();for(String sym:ix)idxTasks.add(()->{try{return HistoryActivity.fetch(sym,"5m");}catch(Exception e){return null;}});
        List<Future<HistoryActivity.Feed>> idx=pool.invokeAll(idxTasks,Math.max(1,Math.min(20,deadline-now())),TimeUnit.SECONDS);
        for(int i=0;i<idx.size();i++)if(!idx.get(i).isCancelled()){HistoryActivity.Feed f=idx.get(i).get();if(f!=null){markets.put(ix.get(i),f);sharedMarkets.put(ix.get(i),f);JSONArray a=HistoryActivity.slice(f.bars,day(now()),f.received,300);double ref=HistoryActivity.previous(f.bars,day(now()));if(a.length()>0&&Double.isFinite(ref)&&ref>0){String s=String.format(Locale.TAIWAN,"%+.2f%%",(close(a.optJSONObject(a.length()-1))/ref-1)*100);marketText=marketText.replace(ix.get(i).equals("^TWII")?"加權待核":"櫃買待核",(ix.get(i).equals("^TWII")?"加權 ":"櫃買 ")+s);}}}
        ArrayList<Callable<Check>> jobs=new ArrayList<>();for(Quote q:candidates)jobs.add(()->{try{return analyse(q,markets.get(q.symbol.endsWith(".TWO")?"^TWOII":"^TWII"),deadline,source);}catch(Exception e){Check x=new Check();x.quote=q;x.reason="精查待核 "+shortError(e);return x;}});
        List<Future<Check>> results=pool.invokeAll(jobs,Math.max(1,deadline-now()),TimeUnit.SECONDS);
        for(int i=0;i<results.size();i++){
            Future<Check> f=results.get(i);if(f.isCancelled()){unknown++;audit.put(new JSONObject().put("symbol",candidates.get(i).symbol).put("reason","ANALYSIS_TIMEOUT"));continue;}
            Check x=f.get();if(x.room)roomCount++;if(x.stockReady)stockReady++;if(x.analysed)analysed++;else if(!x.reason.equals("NO_ROOM"))unknown++;
            JSONObject a=new JSONObject().put("symbol",x.quote.symbol).put("lots",x.quote.lots).put("reason",x.reason).put("dom_watch",x.dom);
            if(x.metrics!=null)a.put("metrics",x.metrics);
            if(x.turnMetrics!=null){a.put("turn",x.turnMetrics);a.put("turn_saved",x.turnSaved);}
            if(x.turnEval!=null)a.put("direction_eval",x.turnEval);
            if(x.turnSaved)promote(x.quote,true,x.dom,x.turnEval);
            audit.put(a);
        }
        for(Quote q:domQuotes)promote(q,false,ScoutRules.domLevel(q.bid,q.ask),null);
        publishLayers();
        try(SQLiteDatabase db=history()){ContentValues v=new ContentValues();v.put("started_ts",began);v.put("finished_ts",now());v.put("payload",new JSONObject().put("total",total).put("valid",valid).put("qualified",qualified).put("room",roomCount).put("analysed",analysed).put("stock_ready",stockReady).put("volume_source",source).put("turn_count",turnCount.get()).put("unknown",unknown).put("decisions",audit).toString());db.insertOrThrow("patrol_audit",null,v);}
        publish(valid==0?"Yahoo 無有效行情":unknown>0?"部分完成｜待核不等於無標的":analysed==0&&qualified>0?"資料待成熟｜未完成精查":"本輪完成｜雙層巡邏",valid>0);
    }
    @Override public void close(){closed=true;handler.removeCallbacksAndMessages(null);controller.shutdownNow();pool.shutdownNow();domPool.shutdownNow();attackController.shutdownNow();attackPool.shutdownNow();synchronized(layerLock){attacks.clear();}}
}
