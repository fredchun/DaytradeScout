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
    interface Listener {void update(String summary,String market,String status,ScoutStatus.Snapshot snapshot);default void turn(long eventId,String code,String name,double angle,long confirmed,long lots,boolean volumeVerified,long observed,double referencePrice,int direction,int researchDirection,long referencePriceTs,String triggerRoute,String source){} default void active(java.util.Set<Long> ids){} default void pending(java.util.List<String> rows){} default void tracking(java.util.List<String> rows){} default void metadata(java.util.Map<String,Integer> counts,java.util.Map<String,String> sectors){} default void groupCount(int count){} default void filterCounts(int valid,int eligible,int rejected,int waiting,int active){}}
    private static final String DB="/storage/emulated/0/Documents/DaFuGui/DaFuGui_Mobile.sqlite";
    private static final ZoneId TZ=ZoneId.of("Asia/Taipei");
    private static final DateTimeFormatter CLOCK=DateTimeFormatter.ofPattern("HH:mm:ss");
    private final Context context;private final Listener listener;private final String watchGroup;private final ScoutRules.PoolFilter scanFilter;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final ExecutorService controller=Executors.newSingleThreadExecutor();
    private final ThreadPoolExecutor pool=workerPool(),domPool=workerPool();
    private final ScoutRules.AdaptiveWorkers scanTuner,attackTuner;
    private final String adaptiveKey;
    private static ThreadPoolExecutor workerPool(){
        return new ThreadPoolExecutor(4,4,30,TimeUnit.SECONDS,new LinkedBlockingQueue<Runnable>());
    }
    private static void resizeWorkers(ThreadPoolExecutor executor,int n){
        if(executor.isShutdown())return;
        if(n>executor.getMaximumPoolSize()){executor.setMaximumPoolSize(n);executor.setCorePoolSize(n);}
        else if(n<executor.getCorePoolSize()){executor.setCorePoolSize(n);executor.setMaximumPoolSize(n);}
        executor.purge();
    }
    private void applyWorkers(ThreadPoolExecutor executor,ScoutRules.AdaptiveWorkers tuner){
        resizeWorkers(executor,tuner.size());
    }
    private synchronized void saveWorkers(){
        // Only persist changed accepted values; do not perform disk writes for each sample.
        SharedPreferences prefs=context.getSharedPreferences(SOURCE_PREF,Context.MODE_PRIVATE);
        int scan=scanTuner.proven(),attack=attackTuner.proven();
        if(prefs.getInt(adaptiveKey+"_scan",4)!=scan||prefs.getInt(adaptiveKey+"_attack",4)!=attack)
            prefs.edit().putInt(adaptiveKey+"_scan",scan).putInt(adaptiveKey+"_attack",attack).apply();
    }
    private static final class AttackProbe {
        boolean quoteValid;
        long quoteAgeSec=-1;
    }
    private final java.util.concurrent.atomic.AtomicInteger turnCount=new java.util.concurrent.atomic.AtomicInteger();
    private final HashMap<String,TreeMap<Integer,PchomeMinute.Sample>> yahooCache=new HashMap<>();
    private String cacheDay="",roundSource="PChome";
    static final String SOURCE_PREF="scout_feed",SOURCE_KEY="trade_volume_source";
    static String selectedSource(Context c){return "Yahoo".equals(c.getSharedPreferences(SOURCE_PREF,Context.MODE_PRIVATE).getString(SOURCE_KEY,"PChome"))?"Yahoo":"PChome";}
    static void setSelectedSource(Context c,String source){c.getSharedPreferences(SOURCE_PREF,Context.MODE_PRIVATE).edit().putString(SOURCE_KEY,"Yahoo".equals(source)?"Yahoo":"PChome").apply();}
    static final String RADAR_GROUP="雷達龍頭", BUY_GROUP="外資買超50", SELL_GROUP="外資賣超50", GROUP_KEY="watchlist_group";
    static String normalizeGroup(String group){return BUY_GROUP.equals(group)?BUY_GROUP:SELL_GROUP.equals(group)?SELL_GROUP:RADAR_GROUP;}
    static String selectedGroup(Context c){return normalizeGroup(c.getSharedPreferences(SOURCE_PREF,Context.MODE_PRIVATE).getString(GROUP_KEY,RADAR_GROUP));}
    static void setSelectedGroup(Context c,String group){c.getSharedPreferences(SOURCE_PREF,Context.MODE_PRIVATE).edit().putString(GROUP_KEY,normalizeGroup(group)).apply();}
    static final String FILTER_KEY="scan_filter_json";
    static ScoutRules.PoolFilter parseRules(JSONArray arr)throws JSONException{
        ArrayList<ScoutRules.PoolRule> rules=new ArrayList<>();
        for(int i=0;i<arr.length();i++){JSONObject o=arr.getJSONObject(i);double lots=o.getDouble("volumeMin");if(lots!=Math.rint(lots)||lots<0||lots>500000)throw new IllegalArgumentException("invalid lots");
            rules.add(new ScoutRules.PoolRule(o.getString("name"),o.getBoolean("enabled"),o.getDouble("priceMin"),o.getDouble("priceMax"),(int)lots,o.getBoolean("amplitudeEnabled"),o.getDouble("amplitudeMin"),o.getDouble("changeMin"),o.getDouble("changeMax")));}
        return new ScoutRules.PoolFilter(rules);
    }
    static JSONArray ruleJson(ScoutRules.PoolFilter f)throws JSONException{
        JSONArray a=new JSONArray();for(ScoutRules.PoolRule r:f.rules)a.put(new JSONObject().put("name",r.name).put("enabled",r.enabled).put("priceMin",r.minPrice).put("priceMax",r.maxPrice).put("volumeMin",r.minLots).put("amplitudeEnabled",r.amplitudeEnabled).put("amplitudeMin",r.minAmp).put("changeMin",r.minPct).put("changeMax",r.maxPct));return a;
    }
    static JSONObject defaultsConfig()throws JSONException{JSONArray rules=ruleJson(ScoutRules.PoolFilter.defaults());return new JSONObject().put("name","共用").put("rules",rules).put("presets",new JSONArray().put(new JSONObject().put("name","共用").put("rules",rules)));}
    static JSONObject normalizedConfig(String raw)throws JSONException{
        if(raw.isEmpty())return defaultsConfig();JSONObject o=new JSONObject(raw);
        if(o.has("rules")){JSONArray rules=ruleJson(parseRules(o.getJSONArray("rules")));JSONArray presets=o.optJSONArray("presets"),checked=new JSONArray();HashSet<String> names=new HashSet<>();
            if(presets!=null){if(presets.length()>32)throw new IllegalArgumentException("too many presets");for(int i=0;i<presets.length();i++){JSONObject p=presets.getJSONObject(i);String name=p.getString("name").trim();if(name.isEmpty()||!names.add(name))throw new IllegalArgumentException("invalid preset");checked.put(new JSONObject().put("name",name).put("rules",ruleJson(parseRules(p.getJSONArray("rules")))));}}
            return new JSONObject().put("name",o.optString("name","共用")).put("rules",rules).put("presets",checked);}
        // R7.4.1 migration: preserve actual saved values; absolute range becomes two signed groups.
        double min=o.getDouble("minPct"),max=o.getDouble("maxPct"),price=o.getDouble("minPrice"),cap=o.optDouble("maxPrice",0),amp=o.optDouble("minAmplitude",0);int lots=o.getInt("minLots");if(cap==0)cap=1000000;
        ArrayList<ScoutRules.PoolRule> r=new ArrayList<>();
        if(o.getBoolean("absolute")){r.add(new ScoutRules.PoolRule("多方",true,price,cap,lots,amp>0,amp,min,max));r.add(new ScoutRules.PoolRule("空方",true,price,cap,lots,amp>0,amp,-max,-min));}
        else r.add(new ScoutRules.PoolRule("共用",true,price,cap,lots,amp>0,amp,min,max));
        // Legacy zero meant a time-dependent minimum; preserve current effective value on migration.
        if(lots==0){int effective=Math.max(1000,ScoutRules.minimum(minute(now())));ArrayList<ScoutRules.PoolRule> fixed=new ArrayList<>();for(ScoutRules.PoolRule a:r)fixed.add(new ScoutRules.PoolRule(a.name,a.enabled,a.minPrice,a.maxPrice,effective,a.amplitudeEnabled,a.minAmp,a.minPct,a.maxPct));r=fixed;}
        JSONArray migrated=ruleJson(new ScoutRules.PoolFilter(r));JSONObject base=defaultsConfig();base.getJSONArray("presets").put(new JSONObject().put("name","原自訂").put("rules",migrated));return base.put("name","原自訂").put("rules",migrated);
    }
    static JSONObject selectedConfig(Context c){try{SharedPreferences pref=c.getSharedPreferences(SOURCE_PREF,Context.MODE_PRIVATE);String raw=pref.getString(FILTER_KEY,"");JSONObject cfg=normalizedConfig(raw);if(!raw.isEmpty()&&!new JSONObject(raw).has("rules"))pref.edit().putString(FILTER_KEY,cfg.toString()).commit();return cfg;}catch(Exception ignored){try{return defaultsConfig();}catch(Exception impossible){throw new IllegalStateException(impossible);}}}
    static ScoutRules.PoolFilter selectedFilter(Context c){try{return parseRules(selectedConfig(c).getJSONArray("rules"));}catch(Exception ignored){return ScoutRules.PoolFilter.defaults();}}
    static JSONObject filterJson(ScoutRules.PoolFilter f)throws JSONException{return new JSONObject().put("rules",ruleJson(f));}
    static String selectedFilterJson(Context c){return selectedConfig(c).toString();}
    static boolean saveFilter(Context c,String raw){try{JSONObject next=normalizedConfig(raw);return c.getSharedPreferences(SOURCE_PREF,Context.MODE_PRIVATE).edit().putString(FILTER_KEY,next.toString()).commit();}catch(Exception invalid){return false;}}
    private double amplitude(Quote q){return ScoutRules.ScanFilter.amplitudePct(q.price,q.ref,q.high,q.low);}
    private String reject(Quote q,long cut){return scanFilter.reject(q.price,q.ref,q.lots,minute(cut),amplitude(q));}
    private int threshold(Quote q,long cut){return scanFilter.threshold(q.price,q.ref,q.lots,minute(cut),amplitude(q));}
    private boolean filterCurrent(){return scanFilter.same(selectedFilter(context));}
    private JSONObject filterEvidence(Quote q,long cut)throws JSONException{
        JSONObject r=filterJson(scanFilter).put("effective_min_lots",threshold(q,cut)).put("checked_ts",cut).put("quote_source",q.quoteSource)
            .put("quote_ts",q.observed).put("lots",q.lots);
        JSONArray hits=new JSONArray();double pct=ScoutRules.ScanFilter.changePct(q.price,q.ref);for(ScoutRules.PoolRule rule:scanFilter.rules)if(rule.enabled&&Double.isFinite(pct)&&rule.reject(q.price,pct,q.lots,amplitude(q)).isEmpty())hits.put(rule.name);r.put("matched_rules",hits);
        finite(r,"price",q.price);finite(r,"previous_close",q.ref);finite(r,"change_pct",ScoutRules.ScanFilter.changePct(q.price,q.ref));finite(r,"day_high",q.high);finite(r,"day_low",q.low);finite(r,"amplitude_pct",amplitude(q));
        return r;
    }
    private String scopedKey(String key){return RADAR_GROUP.equals(watchGroup)?key:watchGroup+":"+key;}
    private synchronized TreeMap<Integer,PchomeMinute.Sample> cacheSamples(String sym,String d,List<PchomeMinute.Sample> samples){
        if(!d.equals(cacheDay)){yahooCache.clear();cacheDay=d;}
        TreeMap<Integer,PchomeMinute.Sample> cache=yahooCache.computeIfAbsent(sym,k->new TreeMap<>());
        for(PchomeMinute.Sample s:samples)cache.put(s.second,s);
        return new TreeMap<>(cache);
    }
    private final long watermark=System.currentTimeMillis()/1000;
    private volatile ScoutRules.RoundLease activeRound;
    private volatile long roundGeneration;
    private volatile Thread roundWorker;
    private boolean started;private volatile boolean closed;private int total,valid,qualified,roomCount,analysed,unknown,domCount,domConfirmed,stockReady;
    private String marketText="加權 —｜櫃買 —";
    private static long now(){return System.currentTimeMillis()/1000;}
    private static ZonedDateTime dt(long t){return Instant.ofEpochSecond(t).atZone(TZ);}
    private static String day(long t){return dt(t).toLocalDate().toString();}
    private static String clock(long t){return dt(t).format(CLOCK);}
    private static int minute(long t){ZonedDateTime z=dt(t);return z.getHour()*60+z.getMinute();}
    private static boolean session(long t){return dt(t).getDayOfWeek().getValue()<=5&&ScoutRules.minimum(minute(t))>0;}
    private static class Member{String code,name,market,sector="未分類";Member(String c,String n,String m){code=c;name=n;market=m;}}
    private static class BookSide{final long total;final JSONArray levels;BookSide(long t,JSONArray l){total=t;levels=l;}}
    private static class Quote{Member member;String symbol,url;long observed,received,lots;double price,ref,high=Double.NaN,low=Double.NaN;Long bid,ask;BookSide bids,asks;boolean exactSeconds;String error="",quoteSource="Yahoo";}
    private static class Check{Quote quote;String reason="";int level,dir,dom;boolean room,analysed,stockReady,turnSaved;long confirmed,cut,turnTime;JSONObject original,metrics,turnMetrics,turnOriginal;JSONArray turns=new JSONArray();}
    ScoutPatrol(Context c,Listener l){
        context=c.getApplicationContext();listener=l;watchGroup=selectedGroup(context);scanFilter=selectedFilter(context);
        adaptiveKey="adaptive_v1_"+watchGroup+"_"+selectedSource(context);
        SharedPreferences prefs=context.getSharedPreferences(SOURCE_PREF,Context.MODE_PRIVATE);
        scanTuner=new ScoutRules.AdaptiveWorkers(prefs.getInt(adaptiveKey+"_scan",4),8);
        attackTuner=new ScoutRules.AdaptiveWorkers(prefs.getInt(adaptiveKey+"_attack",4),6);
        applyWorkers(pool,scanTuner);applyWorkers(domPool,attackTuner);
    }
    boolean drained(){return controller.isTerminated()&&pool.isTerminated()&&domPool.isTerminated();}
    void start(){if(closed||started)return;started=true;handler.post(tick);handler.post(attackTick);}
    private boolean roundValid(ScoutRules.RoundLease lease){return !closed&&lease!=null&&activeRound==lease&&lease.valid(SystemClock.elapsedRealtime())&&!Thread.currentThread().isInterrupted()&&session(now())&&filterCurrent();}
    private void requireRound(ScoutRules.RoundLease lease)throws InterruptedIOException{if(!roundValid(lease))throw new InterruptedIOException("ROUND_CANCELLED_OR_EXPIRED");}
    private void cancelRound(ScoutRules.RoundLease lease,String why){
        if(activeRound!=lease||lease.cancelled)return;lease.cancel();
        Thread worker=roundWorker;if(worker!=null)worker.interrupt();
        if(!closed)listener.update("巡邏已取消｜等待工作退出",marketText,why,null);
    }
    private final Runnable tick=new Runnable(){public void run(){
        if(closed)return;handler.postDelayed(this,120000);
        if(!session(now())){if(activeRound!=null)cancelRound(activeRound,"OFF_SESSION");listener.update(watchGroup+" —｜達量 —｜新拐點 —",marketText,"非交易時段｜巡邏停止",null);return;}
        if(activeRound!=null){listener.update("巡邏待核",marketText,activeRound.cancelled?"逾時取消｜等待舊工作退出":"上輪未結束｜不重疊巡邏",null);return;}
        final long leaseStartedMs=SystemClock.elapsedRealtime();
        final ScoutRules.RoundLease lease=new ScoutRules.RoundLease(++roundGeneration,leaseStartedMs);
        activeRound=lease;listener.update("讀取"+watchGroup+"｜120秒巡邏",marketText,"正在查詢｜不等於零訊號",null);
        final Runnable watchdog=()->cancelRound(lease,"巡邏逾時110秒｜取消舊工作");
        handler.postDelayed(watchdog,ScoutRules.ROUND_WATCHDOG_MS);
        try{controller.submit(()->{
            roundWorker=Thread.currentThread();
            try{requireRound(lease);applyWorkers(pool,scanTuner);round(lease);}
            catch(Exception e){
                // A watchdog-cancelled or failed round must not disappear from the tuning evidence.
                if(!closed&&session(now())&&filterCurrent()&&
                   (roundValid(lease)||SystemClock.elapsedRealtime()-leaseStartedMs>=105000)){
                    scanTuner.observe(scanTuner.epoch(),Math.max(1,total),105000,0);
                    saveWorkers();Log.w("ScoutPerf","SCAN_FAILED "+shortError(e)+" "+scanTuner.summary());
                }
                if(roundValid(lease))publish(lease,"巡邏待核："+shortError(e),false);
            }
            finally{roundWorker=null;handler.post(()->{handler.removeCallbacks(watchdog);if(activeRound==lease){lease.cancel();activeRound=null;}});}
        });}catch(RejectedExecutionException ex){handler.removeCallbacks(watchdog);lease.cancel();activeRound=null;if(!closed)listener.update("巡邏待核",marketText,"工作未啟動",null);}
    }};
    private static String shortError(Exception e){String s=e.getMessage();if(s==null)s=e.getClass().getSimpleName();return s.length()>100?s.substring(0,100):s;}
    private void publish(ScoutRules.RoundLease lease,String status,boolean live){
        if(!roundValid(lease))return;
        long t=now();
        int[] counts=attackCounts(t);String s="成交量 "+roundSource+"｜"+watchGroup+" "+total+"｜有效 "+valid+"｜符合 "+qualified+"\n1分K "+stockReady+"｜新拐點 "+turnCount.get()+"｜精查 "+analysed+"\n觀察 "+counts[0]+"｜確認 "+counts[1]+"｜待核 "+unknown;
        String m=marketText;ScoutStatus.Snapshot snap=live&&session(t)?new ScoutStatus.Snapshot(true,true,false,0,0,t*1000,(t+125)*1000):null;
        handler.post(()->{if(!closed&&!lease.cancelled&&roundGeneration==lease.generation&&session(now()))listener.update(s,m,clock(t)+"｜"+status+(ScoutRules.alertMinute(minute(t))?"":"｜午盤僅記錄"),snap);});
    }
    private static String industryName(String code){
        String[] pairs={"01:水泥","02:食品","03:塑膠","04:紡織纖維","05:電機機械","06:電器電纜","08:玻璃陶瓷","09:造紙","10:鋼鐵","11:橡膠","12:汽車","14:建材營造","15:航運","16:觀光餐旅","17:金融保險","18:貿易百貨","19:綜合","20:其他","21:化學","22:生技醫療","23:油電燃氣","24:半導體","25:電腦及週邊","26:光電","27:通信網路","28:電子零組件","29:電子通路","30:資訊服務","31:其他電子","32:文化創意","33:農業科技","35:綠能環保","36:數位雲端","37:運動休閒","38:居家生活"};
        if(code==null||code.isEmpty())return "未分類";for(String pair:pairs)if(pair.startsWith(code+":"))return pair.substring(3);return "產業 "+code;
    }
    private static Map<String,String> radarSectors(){
        Map<String,TreeSet<String>> themes=new HashMap<>();Map<String,String> result=new HashMap<>();
        try{File file=new File(new File(DB).getParentFile(),"CapitalRada_Handoff.json");if(!file.isFile()||file.length()<=0||file.length()>524288)return result;
            ByteArrayOutputStream out=new ByteArrayOutputStream();try(InputStream in=new FileInputStream(file)){byte[] buf=new byte[4096];int n;while((n=in.read(buf))!=-1){if(out.size()+n>524288)return result;out.write(buf,0,n);}}
            JSONObject data=new JSONObject(out.toString("UTF-8"));LocalDate date=LocalDate.parse(data.getString("asof")),today=dt(now()).toLocalDate();if(!"capitalrada.handoff.v1".equals(data.optString("schema"))||date.isAfter(today)||date.isBefore(today.minusDays(7)))return result;
            JSONArray sectors=data.getJSONArray("sectors");if(sectors.length()>200)return result;
            for(int i=0;i<sectors.length();i++){JSONObject sector=sectors.optJSONObject(i);if(sector==null||!sector.optBoolean("eligible"))continue;String theme=sector.optString("theme");JSONArray leaders=sector.optJSONArray("leaders");if(theme.isEmpty()||leaders==null||leaders.length()==0)continue;JSONObject lead=leaders.optJSONObject(0);if(lead==null)continue;String code=lead.optString("code");if(code.matches("[1-9][0-9]{3}"))themes.computeIfAbsent(code,k->new TreeSet<>()).add(theme);}
            for(Map.Entry<String,TreeSet<String>> e:themes.entrySet()){String primary=e.getValue().first();for(String name:e.getValue())if(!name.startsWith("官方｜")){primary=name;break;}result.put(e.getKey(),primary);}
        }catch(Exception ignored){}return result;
    }
    private final ConcurrentHashMap<String,Integer> scoutCounts=new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String,String> sectorByCode=new ConcurrentHashMap<>();
    private String countDay="";
    private void loadCounts()throws Exception{
        String today=day(now());if(today.equals(countDay))return;
        HashMap<String,Integer> restored=new HashMap<>();HashSet<String> seen=new HashSet<>();long start=dt(now()).toLocalDate().atStartOfDay(TZ).toEpochSecond();
        try(SQLiteDatabase db=history();Cursor cur=db.rawQuery("SELECT started_ts,payload FROM patrol_audit WHERE started_ts>=? AND started_ts<? AND payload LIKE '%ATTACK_SAMPLE%' AND payload LIKE '%SEED%'",new String[]{Long.toString(start),Long.toString(start+86400)})){
            while(cur.moveToNext())try{JSONObject payload=new JSONObject(cur.getString(1));if(!"ATTACK_SAMPLE".equals(payload.optString("type"))||!watchGroup.equals(payload.optString("watchlist_group",RADAR_GROUP)))continue;JSONArray rows=payload.optJSONArray("decisions");if(rows==null)continue;for(int i=0;i<rows.length();i++){JSONObject row=rows.optJSONObject(i),m=row==null?null:row.optJSONObject("metrics");if(m==null||!"SEED".equals(m.optString("stage")))continue;String code=row.optString("symbol").split("\\.",2)[0];if(seen.add(code+":"+row.optLong("attack_entered_ts",cur.getLong(0))))restored.put(code,restored.getOrDefault(code,0)+1);}}catch(Exception ignored){}
        }
        scoutCounts.clear();scoutCounts.putAll(restored);countDay=today;
    }
    private ArrayList<Member> members()throws Exception{
        if(!new File(DB).isFile()){
            if(Build.VERSION.SDK_INT>=30&&!Environment.isExternalStorageManager())throw new IOException("共用SQL無權讀取；啟動器點資料授權");
            throw new IOException("找不到 "+DB);
        }
        ArrayList<Member> out=new ArrayList<>();HashSet<String> seen=new HashSet<>();Map<String,String> radar=radarSectors();
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(DB,null,SQLiteDatabase.OPEN_READONLY|SQLiteDatabase.NO_LOCALIZED_COLLATORS);
            Cursor c=db.rawQuery("SELECT s.code,s.name,s.market,s.industry FROM watchlists w JOIN watchlist_items i ON w.id=i.group_id JOIN stocks s ON s.code=i.code WHERE w.name=? ORDER BY s.code",new String[]{watchGroup})){
            while(c.moveToNext()){
                String code=c.getString(0),name=c.getString(1),market=c.getString(2);
                if(code==null||!code.matches("[1-9][0-9]{3}")||name==null||name.trim().isEmpty()||!seen.add(code))throw new IOException(watchGroup+" SQL欄位不符");
                Member member=new Member(code,name,market==null?"":market);member.sector=radar.getOrDefault(code,industryName(c.getString(3)));sectorByCode.put(code,member.sector);out.add(member);
                if(out.size()>200)throw new IOException(watchGroup+" 超過200檔，停止巡邏");
            }
        }
        return out;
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
    private static BookSide side(List<String> a,boolean bid,double ref)throws JSONException{
        ArrayList<String> t=new ArrayList<>();for(String s:a){String n=norm(s);if(n.equals("量委買價")){t.add("量");t.add("委買價");}else if(n.equals("委賣價量")){t.add("委賣價");t.add("量");}else if(n.matches("小計[0-9]+")){t.add("小計");t.add(n.substring(2));}else if(n.matches("[0-9]+小計")){t.add(n.substring(0,n.length()-2));t.add("小計");}else t.add(s);}
        HashSet<String> hits=new HashSet<>();BookSide result=null;
        for(int i=0;i+1<t.size();i++){
            if(!norm(t.get(i)).equals(bid?"量":"委賣價")||!norm(t.get(i+1)).equals(bid?"委買價":"量"))continue;
            for(int j=i+2;j<Math.min(t.size(),i+18);j++)if(norm(t.get(j)).equals("小計"))for(boolean before:new boolean[]{true,false}){
                int k=before?j-1:j+1,end=before?j-1:j;if(k<i+2||k>=t.size())continue;Long total=qty(number(t.get(k)));if(total==null)continue;
                List<String> raw=t.subList(i+2,end);if(raw.size()==0&&total==0){hits.add("empty");result=new BookSide(0,new JSONArray());continue;}if(raw.size()!=10)continue;
                for(boolean interleaved:new boolean[]{true,false}){
                    long sum=0;double prev=0;boolean ok=true,empty=false;StringBuilder signature=new StringBuilder();JSONArray levels=new JSONArray();
                    for(int z=0;z<5;z++){
                        int first=interleaved?2*z:z,second=interleaved?2*z+1:z+5;
                        String ps=raw.get(bid?second:first),qs=raw.get(bid?first:second);Double price=number(ps);Long q=qty(number(qs));
                        if(ps.matches("[-—–]+")&&((q!=null&&q==0)||qs.matches("[-—–]+"))){empty=true;signature.append("0;");levels.put(new JSONObject().put("price",JSONObject.NULL).put("lots",0));continue;}
                        if(empty||price==null||price<ref*.7||price>ref*1.3||q==null||q<=0||prev>0&&(bid?price>=prev:price<=prev)){ok=false;break;}
                        sum+=q;prev=price;signature.append(price).append('/').append(q).append(';');levels.put(new JSONObject().put("price",price).put("lots",q));
                    }
                    if(ok&&sum==total){hits.add(signature.toString());result=new BookSide(total,levels);}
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
        if(!day(observed).equals(day(received))||!session(observed)||!session(received))throw new IOException("行情日期／交易時段待核");
        if(observed>received||received-observed>120)throw new IOException("報價時間差 "+(received-observed)+"秒");
        Quote q=new Quote();q.member=m;q.symbol=sym;q.url=url;q.price=price;q.ref=ref;q.lots=lots;q.observed=observed;q.received=received;q.exactSeconds=time.group(6)!=null;q.bids=side(a,true,ref);q.asks=side(a,false,ref);
        if(q.bids!=null&&q.asks!=null&&best(q.bids)>best(q.asks)){q.bids=null;q.asks=null;}
        q.bid=q.bids==null?null:q.bids.total;q.ask=q.asks==null?null:q.asks.total;
        Double hi=field(a,"最高",false),lo=field(a,"最低",false);
        if(hi==null)hi=field(a,"最高價",false);if(lo==null)lo=field(a,"最低價",false);
        if(hi!=null&&lo!=null&&Double.isFinite(ScoutRules.ScanFilter.amplitudePct(price,ref,hi,lo))){q.high=hi;q.low=lo;}
        return q;
    }
    private static byte[] readBounded(HttpURLConnection cn,long startedMs)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();try(InputStream in=cn.getInputStream()){byte[] buf=new byte[8192];int n;
            while(true){if(Thread.currentThread().isInterrupted()||!session(now())||SystemClock.elapsedRealtime()-startedMs>15000)throw new InterruptedIOException("HTTP deadline");n=in.read(buf);if(n<0)break;out.write(buf,0,n);if(out.size()>2000000)throw new IOException("HTML過大");}
        }return out.toByteArray();
    }
    private static String exchange(Member m){String market=m.market.toUpperCase(Locale.ROOT);return market.contains("TPEX")||market.contains("OTC")?"otc":market.contains("TWSE")||market.contains("TSE")?"tse":"";}
    private static String symbol(Member m){return m.code+("otc".equals(exchange(m))?".TWO":".TW");}
    // Reuse DaFuGui official MIS batch request convention for the screening layer.
    // Check actual date, time, identity, price and cumulative lots; no cached/stale quote substitutes.
    private static Map<String,Quote> misBatch(List<Member> members)throws Exception{
        HashMap<String,Member> expected=new HashMap<>();ArrayList<String> channels=new ArrayList<>();
        for(Member m:members){String ex=exchange(m);if(ex.isEmpty())continue;expected.put(ex+"_"+m.code,m);channels.add(ex+"_"+m.code+".tw");}
        if(channels.isEmpty())return Collections.emptyMap();
        String url="https://mis.twse.com.tw/stock/api/getStockInfo.jsp?ex_ch="+URLEncoder.encode(String.join("|",channels),"UTF-8")+"&json=1&delay=0&lang=zh_tw&_="+System.currentTimeMillis();
        HttpURLConnection cn=(HttpURLConnection)new URL(url).openConnection();
        try{
            cn.setInstanceFollowRedirects(false);cn.setConnectTimeout(4500);cn.setReadTimeout(5000);cn.setRequestProperty("User-Agent","Mozilla/5.0");cn.setRequestProperty("Referer","https://mis.twse.com.tw/stock/index.jsp");cn.setRequestProperty("Accept","application/json");cn.setRequestProperty("Cache-Control","no-cache");
            long started=SystemClock.elapsedRealtime();int http=cn.getResponseCode();if(http!=200)throw new IOException("MIS HTTP "+http);
            JSONObject root=new JSONObject(new String(readBounded(cn,started),java.nio.charset.StandardCharsets.UTF_8));long received=now();
            if(!"0000".equals(root.optString("rtcode")))throw new IOException("MIS 狀態碼 "+root.optString("rtcode"));
            JSONArray rows=root.getJSONArray("msgArray");HashMap<String,Quote> out=new HashMap<>();HashSet<String> seen=new HashSet<>();
            for(int i=0;i<rows.length();i++){JSONObject o=rows.optJSONObject(i);if(o==null)continue;String ex=o.optString("ex"),code=o.optString("c"),key=ex+"_"+code;Member m=expected.get(key);if(m==null)continue;
                if(!seen.add(key)){out.remove(code);continue;}
                try{
                    ScoutRules.MisScreen r=ScoutRules.misScreen(exchange(m),m.code,ex,code,o.optString("ch"),o.optString("d"),o.optString("t"),o.optLong("tlong",0),o.optString("z"),o.optString("y"),o.optString("v"),o.optString("h"),o.optString("l"),received);
                    if(r==null)continue;
                    Quote q=new Quote();q.member=m;q.symbol=symbol(m);q.url="https://tw.stock.yahoo.com/quote/"+q.symbol;q.quoteSource="MIS";q.price=r.price;q.ref=r.ref;q.lots=r.lots;q.observed=r.observed;q.received=received;q.exactSeconds=true;q.high=r.high;q.low=r.low;out.put(code,q);
                }catch(Exception invalid){/* Missing or inconsistent row remains pending; Yahoo retry below. */}
            }return out;
        }finally{cn.disconnect();}
    }
    private static Quote quote(Member m)throws Exception{
        if(!session(now())||Thread.currentThread().isInterrupted())throw new IOException("OFF_SESSION");
        String first="otc".equals(exchange(m))?"TWO":"TW";
        // DaFuGui R9.4.4 yahoofeed.cpp bare-code route with strict same-host redirect validation.
        Exception last=null;for(String route:new String[]{m.code,m.code+"."+first,m.code+"."+(first.equals("TW")?"TWO":"TW")}){
            if(!session(now())||Thread.currentThread().isInterrupted())throw new IOException("OFF_SESSION_OR_CANCELLED");
            String url="https://tw.stock.yahoo.com/quote/"+route;HttpURLConnection cn=null;long startedMs=SystemClock.elapsedRealtime();
            try{cn=(HttpURLConnection)new URL(url).openConnection();cn.setConnectTimeout(4500);cn.setReadTimeout(6000);cn.setRequestProperty("User-Agent","Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36");cn.setRequestProperty("Accept","text/html,application/xhtml+xml");cn.setRequestProperty("Accept-Language","zh-TW,zh;q=0.9,en;q=0.5");cn.setRequestProperty("Referer","https://tw.stock.yahoo.com/");cn.setRequestProperty("Cache-Control","no-cache");cn.setUseCaches(false);
                int http=cn.getResponseCode();if(http==429)throw new IOException("Yahoo 429");URL end=cn.getURL();if(http!=200||!"https".equals(end.getProtocol())||!"tw.stock.yahoo.com".equals(end.getHost())||!end.getPath().matches("/quote/"+m.code+"(?:\\.TW|\\.TWO)?/?"))throw new IOException("Yahoo HTTP "+http+"／代號路徑不符");
                String html=new String(readBounded(cn,startedMs),java.nio.charset.StandardCharsets.UTF_8);Matcher market=Pattern.compile("(?is)<title\\b[^>]*>(.*?)</title>").matcher(html);if(!market.find())throw new IOException("Yahoo 標題缺漏");
                Matcher ticker=Pattern.compile("(^|[^0-9A-Z])"+m.code+"\\.(TW|TWO)(?![0-9A-Z])",Pattern.CASE_INSENSITIVE).matcher(decode(market.group(1)));if(!ticker.find())throw new IOException("Yahoo 股票市場待核");String suffix=ticker.group(2).toUpperCase(Locale.ROOT);
                if(!exchange(m).isEmpty()&&!suffix.equals(first))throw new IOException("Yahoo SQL市場不符");
                String sym=m.code+"."+suffix;return parse(m,sym,"https://tw.stock.yahoo.com/quote/"+sym,html,now());
            }catch(Exception e){last=e;if(shortError(e).contains("429")||shortError(e).contains("報價時間差")||shortError(e).contains("行情日期"))break;}finally{if(cn!=null)cn.disconnect();}
        }throw last==null?new IOException("Yahoo 無報價"):last;
    }

    private static class Trade{long ts,lots;double price;}
    private static String tradeKey(String s){String n=norm(s);if(Arrays.asList("時間","成交時間").contains(n))return "t";if(Arrays.asList("成交","成交價","成交價格","價位","價格").contains(n))return "p";if(Arrays.asList("漲跌","漲跌元").contains(n))return "d";if(Arrays.asList("成交張數","成交量張","成交量","張數","彙整量","量整量","彙整張數").contains(n))return "q";return "";}
    private static TreeMap<Long,Trade> tradeRows(Quote q)throws Exception{
        if(!session(now())||Thread.currentThread().isInterrupted())throw new IOException("OFF_SESSION");
        String url=q.url+"/time-sales";HttpURLConnection cn=null;long startedMs=SystemClock.elapsedRealtime();
        try{cn=(HttpURLConnection)new URL(url).openConnection();cn.setConnectTimeout(4000);cn.setReadTimeout(5000);cn.setRequestProperty("User-Agent","Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36");cn.setRequestProperty("Accept","text/html,application/xhtml+xml");cn.setRequestProperty("Accept-Language","zh-TW,zh;q=0.9");
            int http=cn.getResponseCode();if(http!=200||!"tw.stock.yahoo.com".equals(cn.getURL().getHost())||!cn.getURL().getPath().matches("/quote/"+Pattern.quote(q.symbol)+"/time-sales/?"))throw new IOException("成交彙整HTTP "+http);
            String html=new String(readBounded(cn,startedMs),java.nio.charset.StandardCharsets.UTF_8);long received=now();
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
    private static Trade latestTrade(Quote q,Quote previous,long watermark,long lastVerifiedTrade,long entered,JSONObject evidence)throws Exception{
        TreeMap<Long,Trade> rows=tradeRows(q);Map.Entry<Long,Trade> match=rows.floorEntry(q.received);
        Trade latest=rows.lastEntry().getValue();
        evidence.put("latest_trade_ts",latest.ts).put("latest_trade_price",latest.price).put("match_cut_ts",q.received);
        if(previous==null||q.received<=previous.received||q.lots<=previous.lots)throw new IOException("NO_NEW_QUOTE_VOLUME");
        evidence.put("previous_received_ts",previous.received).put("cumulative_lots_delta",q.lots-previous.lots);
        if(match==null)throw new IOException("NO_TRADE_BEFORE_QUOTE_RECEIPT");
        Trade v=match.getValue();evidence.put("candidate_trade_ts",v.ts).put("candidate_trade_price",v.price).put("candidate_trade_lots",v.lots);
        String why=ScoutRules.tradeMatchReason(now(),q.observed,q.received,q.exactSeconds,v.ts,previous.received,watermark);
        if(!why.isEmpty())throw new IOException(why);
        if(v.ts<=lastVerifiedTrade||v.ts<entered)throw new IOException("NO_NEW_TRADE_TIMESTAMP");
        String priceMatch=ScoutRules.tradePriceMatch(v.price,q.price,best(q.bids),best(q.asks));
        if(priceMatch.isEmpty())throw new IOException("TRADE_QUOTE_PRICE_MISMATCH");
        evidence.put("price_match",priceMatch).put("receipt_lag_sec",Math.max(0,previous.received-v.ts));
        return v;
    }
    static HistoryActivity.Feed captureLive(Context context,String symbol,String source)throws Exception{
        if(symbol==null||!symbol.matches("[1-9][0-9]{3}\\.(TW|TWO)"))throw new IOException("請輸入上市櫃完整股票代號");
        String code=symbol.substring(0,4);
        try(ScoutPatrol reader=new ScoutPatrol(context,(summary,market,status,snapshot)->{})){
            Quote q=quote(new Member(code,code,symbol.endsWith(".TWO")?"TPEX":"TWSE"));
            if(!symbol.equals(q.symbol))throw new IOException("股票市場別不符："+q.symbol);
            HistoryActivity.Feed feed=reader.minuteFeed(q,source,now()+25);
            // Freeze the actual quote used in this live capture; quote_ref is yesterday close, not the sample price.
            feed.evidence.put("quote_ref",q.ref).put("quote_lots",q.lots)
                .put("quote_price",q.price).put("quote_ts",q.observed)
                .put("quote_received_ts",q.received).put("quote_time_precision",q.exactSeconds?"SECOND":"MINUTE");
            return feed;
        }
    }
    private static final class FeedFailure extends IOException{final JSONObject diagnostic;FeedFailure(String reason,JSONObject d){super(reason);diagnostic=d;}}
    private HistoryActivity.Feed minuteFeed(Quote q,String source,long deadline)throws Exception{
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
        catch(IOException e){verifyError=e.getMessage();try{match=PchomeMinute.verifyPrice(pc.ticks,recent,second);}catch(IOException priceError){
            JSONObject diag=new JSONObject().put("symbol",q.symbol).put("quote_date",day(q.observed)).put("received_date",d).put("pc_received_ts",pc.received).put("pc_date_field","ABSENT").put("chart_id",pc.chartId).put("unit_error",verifyError).put("price_error",priceError.getMessage()).put("raw_summary",pc.rawSummary).put("bucket_diagnostics",PchomeMinute.diagnostics(pc.ticks,recent,second));
            JSONArray sampleBars=new JSONArray();for(PchomeMinute.Bar b:PchomeMinute.aggregate(pc.ticks,second)){if(sampleBars.length()>=10)break;sampleBars.put(new JSONObject().put("minute",b.minute).put("o",b.o/100.0).put("h",b.h/100.0).put("l",b.l/100.0).put("c",b.c/100.0).put("raw_qty",b.raw));}diag.put("first_closed_bars",sampleBars);
            throw new FeedFailure("PC_PRICE_DATE_UNVERIFIED "+priceError.getMessage(),diag);
        }}
        TreeMap<Integer,PchomeMinute.Sample> cached=cacheSamples(q.symbol,d,recent);
        JSONArray bars=new JSONArray();int known=0;
        for(PchomeMinute.Bar b:PchomeMinute.aggregate(pc.ticks,second)){
            Long shares=null;
            if("PChome".equals(source)&&match.scale>0){
                // Canonical storage unit = shares; normalize the actual summed raw quantity only after unit corroboration.
                shares=match.scale==1000?b.raw:Math.multiplyExact(b.raw,1000L);
            }else if("Yahoo".equals(source)){
                Long lots=PchomeMinute.yahooMinute(cached,b.minute,match.mode);if(lots!=null)shares=Math.multiplyExact(lots,1000L);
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
    private static double best(BookSide s){JSONObject b=s==null?null:s.levels.optJSONObject(0);return b==null?Double.NaN:b.optDouble("price",Double.NaN);}
    private static double near(BookSide s){if(s==null||s.total<=0)return Double.NaN;long n=0;for(int i=0;i<2;i++){JSONObject b=s.levels.optJSONObject(i);if(b!=null)n+=b.optLong("lots");}return (double)n/s.total;}
    private static JSONObject bookEvidence(Quote q)throws JSONException{
        JSONObject o=new JSONObject().put("quote_ts",q.observed).put("quote_time_precision",q.exactSeconds?"SECOND":"MINUTE").put("received_ts",q.received).put("bid5",q.bid==null?JSONObject.NULL:q.bid).put("ask5",q.ask==null?JSONObject.NULL:q.ask);
        if(q.bids!=null)o.put("bids",q.bids.levels);if(q.asks!=null)o.put("asks",q.asks.levels);
        finite(o,"best_bid",best(q.bids));finite(o,"best_ask",best(q.asks));finite(o,"near_bid",near(q.bids));finite(o,"near_ask",near(q.asks));return o;
    }
    private static final class Attack {
        final Member member;final String symbol,route,source;final long entered,seedId,seedPivotTs;final double angle;
        final JSONArray samples=new JSONArray();final ArrayList<Double> prices=new ArrayList<>();final ArrayList<Long> totals=new ArrayList<>();
        Quote previous,previousBook;long lastTrade,lastCheck,lastActualCheckMs;double previousRate=Double.NaN,target=Double.NaN;volatile long lastProgress,eventId,lastQuoteProgress;volatile String lastWait="AWAIT_NEW_TRADE";volatile int viewTrades,viewMoves,viewDirection,viewStage=1;volatile double viewPrice;int direction;volatile boolean running;
        Attack(Quote q,String route,long seedId,long seedPivotTs,double angle,String source){member=q.member;symbol=q.symbol;this.route=route;this.seedId=seedId;this.seedPivotTs=seedPivotTs;this.angle=angle;this.source=source;entered=now();lastProgress=entered;lastQuoteProgress=entered;viewPrice=q.price;}
    }
    private final java.util.concurrent.ConcurrentHashMap<String,Attack> attacks=new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentHashMap<String,HistoryActivity.Feed> marketCache=new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentHashMap<String,ScoutRules.RoundLease> broadSymbols=new java.util.concurrent.ConcurrentHashMap<>();
    private synchronized boolean promote(Quote q,String route,long seedId,long seedPivotTs,double angle,String source,ScoutRules.RoundLease lease){
        if(!roundValid(lease)||!ScoutRules.turnObservationFresh(now(),q.observed,watermark,q.exactSeconds)||!reject(q,now()).isEmpty()||attacks.containsKey(q.symbol)||attacks.size()>=8)return false;
        Attack a=new Attack(q,route,seedId,seedPivotTs,angle,source);try{JSONObject seed=bookEvidence(q).put("stage","SEED").put("quote_price",q.price).put("cumulative_lots",q.lots);a.samples.put(seed);a.previousBook=q;persistAttack(a,"ATTACK_SAMPLE",seed);}catch(Exception ex){Log.e("DayTradeScout","Cannot freeze seed evidence",ex);return false;}if(!roundValid(lease))return false;attacks.put(q.symbol,a);scoutCounts.merge(a.member.code,1,Integer::sum);activeChanged();return true;
    }
    private static String pendingStatus(String reason){
        if(reason==null)return "等待核驗";
        if(reason.equals("PRICE_STALLED"))return "量增價平";
        if(reason.contains("VOLUME")||reason.contains("RECONCILIATION")||reason.contains("PC_VERIFY"))return "成交量待核";
        if(reason.contains("STRUCTURE")||reason.contains("BAR"))return "等待K線／結構";
        if(reason.contains("VOLUME")||reason.contains("RECONCILIATION")||reason.contains("PC_VERIFY"))return "成交量待核";
        if(reason.contains("TWO_SAME"))return "等待同向價格";
        if(reason.contains("TRADE")||reason.contains("QUOTE"))return "等待新成交";
        if(reason.contains("LOCAL_ROOM"))return "前拐點價差不足";
        if(reason.contains("BOOK_2X"))return "五檔未達2倍";
        if(reason.contains("PIVOT")||reason.contains("WAVE_SPEED"))return "雙拐點／速度待核";
        if(reason.contains("ROOM"))return "空間待核";
        return "觀察中";
    }
    private int[] attackCounts(long t){
        int pending=0,confirmed=0;
        if(session(t))for(Attack a:attacks.values())if(ScoutRules.attackAlive(t,a.entered,a.lastProgress,a.eventId>0)){if(a.eventId>0)confirmed++;else pending++;}
        return new int[]{pending,confirmed};
    }
    private void activeChanged(){
        handler.post(()->{
            if(closed)return;HashSet<Long> ids=new HashSet<>();ArrayList<String> pending=new ArrayList<>();long t=now();
            if(session(t))for(Attack a:attacks.values())if(ScoutRules.attackAlive(t,a.entered,a.lastProgress,a.eventId>0)){
                if(a.eventId>0){if(ScoutRules.alertMinute(minute(t)))ids.add(a.eventId);}
                else try{String reason=a.lastWait;int dir=a.viewDirection;String tone=reason.contains("PC_VERIFY")||reason.contains("VOLUME")||reason.contains("DATA_WAIT")||reason.contains("MISMATCH")||reason.contains("ROOM")?"wait":reason.contains("NO_NEW")||reason.equals("PRICE_STALLED")?"quiet":dir>0?"up":dir<0?"down":"gold";
                    pending.add(new JSONObject().put("code",a.member.code).put("symbol",a.symbol).put("name",a.member.name).put("sector",a.member.sector).put("count",scoutCounts.getOrDefault(a.member.code,0)).put("price",a.viewPrice).put("status",pendingStatus(reason)).put("reason",reason).put("trades",a.viewTrades).put("moves",a.viewMoves).put("stage",a.viewStage).put("direction",dir).put("tone",tone).put("expires",a.entered+ScoutRules.ATTACK_TTL_SEC).toString());
                }catch(JSONException ignored){}
            }
            Collections.sort(pending);listener.metadata(new HashMap<>(scoutCounts),new HashMap<>(sectorByCode));listener.pending(pending);listener.active(ids);
        });
    }
    private final Runnable attackTick=new Runnable(){public void run(){
        if(closed)return;handler.postDelayed(this,15000);long t=now();
        final int attackEpoch;
        synchronized(attackTuner){applyWorkers(domPool,attackTuner);attackEpoch=attackTuner.epoch();}
        int dueCount=0;
        for(Attack a:attacks.values())if(session(t)&&ScoutRules.attackAlive(t,a.entered,a.lastProgress,a.eventId>0)&&
            !a.running&&!broadSymbols.containsKey(a.member.code)&&t-a.lastCheck>=15)dueCount++;
        final int attackLoad=dueCount;
        for(Attack a:attacks.values()){
            if(!session(t)||!ScoutRules.attackAlive(t,a.entered,a.lastProgress,a.eventId>0)){
                if(!a.running){a.running=true;String why=!session(t)?"OFF_SESSION":ScoutRules.attackExit(t,a.entered,a.lastProgress,a.eventId>0);domPool.submit(()->{try{finishAttack(a,why);}finally{a.running=false;}});}continue;
            }
            if(a.running||broadSymbols.containsKey(a.member.code)||t-a.lastCheck<15)continue;
            a.running=true;a.lastCheck=t;
            final long queuedAt=SystemClock.elapsedRealtime();
            domPool.submit(()->{
                final long startedAt=SystemClock.elapsedRealtime();
                final long interval=a.lastActualCheckMs==0?-1:startedAt-a.lastActualCheckMs;
                a.lastActualCheckMs=startedAt;
                AttackProbe probe=new AttackProbe();
                boolean eligible=attackCurrent(a,now());
                try{attackSample(a,probe);}catch(Exception e){probe.quoteValid=false;a.lastWait="DATA_WAIT "+shortError(e);try{JSONObject failed=new JSONObject().put("stage","DATA_WAIT").put("reason",a.lastWait);a.samples.put(failed);persistAttack(a,"ATTACK_SAMPLE",failed);}catch(Exception ignored){Log.e("DayTradeScout","ATTACK diagnostic save failed",ignored);}}
                finally{
                    long elapsed=SystemClock.elapsedRealtime()-queuedAt;
                    try{
                        if(eligible&&!closed&&!Thread.currentThread().isInterrupted()&&session(now())&&filterCurrent()){
                            attackTuner.observe(attackEpoch,attackLoad,Math.max(1,elapsed),probe.quoteValid?1:0);
                            saveWorkers();
                            Log.i("ScoutPerf","ATTACK source="+a.source+" load="+attackLoad+" queue_ms="+(startedAt-queuedAt)+" total_ms="+elapsed+" interval_ms="+interval+" quote_age_sec="+probe.quoteAgeSec+" quote_valid="+probe.quoteValid+" "+attackTuner.summary());
                        }
                    }catch(RuntimeException e){Log.w("ScoutPerf","ATTACK timing unavailable",e);}
                    finally{a.running=false;activeChanged();}
                }
            });
        }
        activeChanged();
    }};
    private void persistAttack(Attack a,String type,JSONObject evidence)throws Exception{
        try(SQLiteDatabase db=history()){ContentValues v=new ContentValues();v.put("started_ts",a.entered);v.put("finished_ts",now());v.put("payload",new JSONObject().put("type",type).put("watchlist_group",watchGroup).put("volume_source",a.source).put("scheduler_revision",ScoutRules.SCHEDULER_REVISION).put("decisions",new JSONArray().put(new JSONObject().put("symbol",a.symbol).put("stock_name",a.member.name).put("sector",a.member.sector).put("reason",type).put("metrics",evidence).put("attack_entered_ts",a.entered).put("seed_id",a.seedId).put("attack_event_id",a.eventId))).toString());db.insertOrThrow("patrol_audit",null,v);}
    }
    private void finishAttack(Attack a,String why){
        if(!attacks.remove(a.symbol,a))return;
        try{JSONObject counts=new JSONObject();for(int i=0;i<a.samples.length();i++){JSONObject s=a.samples.optJSONObject(i);if(s==null)continue;String stage=s.optString("stage");if(!stage.isEmpty())counts.put(stage,counts.optInt(stage)+1);}
        JSONObject evidence=new JSONObject().put("route",a.route).put("state","EXIT").put("reason",why).put("seed_id",a.seedId).put("attack_event_id",a.eventId).put("sample_counts",counts).put("last_wait",a.lastWait).put("last_verified_trade_ts",a.lastTrade).put("last_quote_progress_ts",a.lastQuoteProgress).put("last_progress_ts",a.lastProgress).put("samples",a.samples);
            persistAttack(a,"ATTACK_EXIT",evidence);
        }catch(Exception e){Log.e("DayTradeScout","ATTACK證據保存待核 "+shortError(e),e);}activeChanged();
    }
    private boolean attackCurrent(Attack a,long t){return !closed&&!Thread.currentThread().isInterrupted()&&session(t)&&attacks.get(a.symbol)==a&&ScoutRules.attackAlive(t,a.entered,a.lastProgress,a.eventId>0)&&filterCurrent();}
    private void attackSample(Attack a,AttackProbe probe)throws Exception{
        if(!attackCurrent(a,now()))return;
        Quote q=quote(a.member);if(!attackCurrent(a,now())||!q.symbol.equals(a.symbol))return;
        a.viewPrice=q.price;
        JSONObject sample=bookEvidence(q).put("quote_price",q.price).put("cumulative_lots",q.lots);
        probe.quoteAgeSec=now()-q.observed;
        if(!ScoutRules.fresh(now(),q.observed,ScoutRules.TURN_QUOTE_MAX_SEC)){a.lastWait="QUOTE_STALE";return;}
        probe.quoteValid=true;
        String exclusion=reject(q,now());
        if(!exclusion.isEmpty()){
            a.lastWait=exclusion;
            JSONObject rejected=new JSONObject().put("stage","SCAN_FILTER").put("reason",exclusion).put("filter",filterEvidence(q,now()));
            a.samples.put(rejected);persistAttack(a,"ATTACK_SAMPLE",rejected);
            if(!"FILTER_QUOTE_INVALID".equals(exclusion)&&!"FILTER_AMPLITUDE_UNKNOWN".equals(exclusion))finishAttack(a,exclusion);
            return;
        }

        Quote priorBook=a.previousBook;
        if(priorBook!=null){finite(sample,"best_bid_change",ScoutRules.normalizedPriceChange(best(priorBook.bids),best(q.bids)));finite(sample,"best_ask_change",ScoutRules.normalizedPriceChange(best(priorBook.asks),best(q.asks)));}a.previousBook=q;
        if(priorBook!=null&&q.received>priorBook.received&&q.lots>priorBook.lots){a.lastQuoteProgress=q.received;if(a.eventId==0)a.lastProgress=q.received;}
        Trade tr;try{tr=latestTrade(q,priorBook,watermark,a.lastTrade,a.entered,sample);}catch(Exception ex){a.lastWait=shortError(ex);sample.put("stage","TRADE_WAIT").put("reason",a.lastWait);a.samples.put(sample);persistAttack(a,"ATTACK_SAMPLE",sample);return;}
        long cut=now();if(!attackCurrent(a,cut)||tr.ts<a.entered||!ScoutRules.tradeMatchReason(cut,q.observed,q.received,q.exactSeconds,tr.ts,priorBook.received,watermark).isEmpty())return;
        if(a.previous!=null&&(q.ref!=a.previous.ref||tr.ts<=a.lastTrade||q.lots<=a.previous.lots)){a.lastWait="NO_NEW_TRADE";sample.put("stage","NO_NEW_TRADE");a.samples.put(sample);persistAttack(a,"ATTACK_SAMPLE",sample);return;}
        int movement=a.previous==null?0:ScoutRules.priceDirection(a.prices.get(a.prices.size()-1),tr.price);
        sample.put("stage","TRADE_VERIFIED").put("trade_ts",tr.ts).put("trade_price",tr.price).put("trade_lots",tr.lots);
        if(a.previous!=null){double rate=ScoutRules.volumeRate(a.previous.lots,q.lots,a.previous.received,q.received);finite(sample,"lots_per_sec",rate);finite(sample,"recent_density_ratio",a.previousRate>0?rate/a.previousRate:Double.NaN);a.previousRate=rate;if(q.bid!=null&&q.ask!=null)sample.put("pattern",ScoutRules.bookPattern(q.bid,q.ask,movement,true));}
        a.samples.put(sample);persistAttack(a,"ATTACK_SAMPLE",sample);a.prices.add(tr.price);a.totals.add(q.lots);a.previous=q;a.lastTrade=tr.ts;
        if(a.eventId==0)a.lastProgress=Math.max(a.lastProgress,tr.ts);else if(movement==a.direction)a.lastProgress=tr.ts;
        if(a.eventId>0){if(movement==-a.direction)finishAttack(a,"DIRECTION_INVALIDATED");else if(room(q,a.direction)<2||!Double.isFinite(a.target)||a.direction*(a.target-q.price)/q.ref*100<ScoutRules.MIN_LOCAL_ROOM_PP)finishAttack(a,"ROOM_EXHAUSTED");else a.lastWait=movement==0?"PRICE_STALLED":"CONFIRMED_DIRECTION_PROGRESS";return;}
        int n=a.prices.size();a.viewPrice=tr.price;a.viewTrades=n;a.viewStage=2;a.viewMoves=0;a.viewDirection=0;
        if(n>=2&&movement!=0){a.viewMoves=1;a.viewDirection=movement;if(n>=3&&ScoutRules.priceDirection(a.prices.get(n-3),a.prices.get(n-2))==movement){a.viewMoves=2;a.viewStage=3;}}
        if(n<3){a.lastWait=movement==0&&n>1?"PRICE_STALLED":"WAIT_THREE_VERIFIED_TRADES";return;}
        int d=ScoutRules.priceDirection(a.prices.get(n-2),a.prices.get(n-1));
        if(d==0||ScoutRules.priceDirection(a.prices.get(n-3),a.prices.get(n-2))!=d){a.lastWait=d==0?"PRICE_STALLED":"WAIT_TWO_SAME_DIRECTION_MOVES";return;}
        int threshold=threshold(q,cut);if(q.lots<threshold||room(q,d)<2){a.lastWait=q.lots<threshold?"WAIT_MINIMUM_VOLUME":"WAIT_ROOM";return;}
        a.lastWait="WAIT_COMPLETED_1M_STRUCTURE";activeChanged();HistoryActivity.Feed stock;try{stock=minuteFeed(q,a.source,now()+15);}catch(FeedFailure ex){a.lastWait="PC_VERIFY_WAIT";JSONObject failed=new JSONObject().put("stage","PC_VERIFY_WAIT").put("reason",ex.getMessage()).put("diagnostic",ex.diagnostic);a.samples.put(failed);persistAttack(a,"ATTACK_SAMPLE",failed);return;}
        cut=now();if(!attackCurrent(a,cut)||!ScoutRules.tradeMatchReason(cut,q.observed,q.received,q.exactSeconds,tr.ts,priorBook.received,watermark).isEmpty())return;
        JSONArray sb=HistoryActivity.bands(HistoryActivity.slice(stock.bars,day(cut),stock.received,60));
        TreeMap<Long,JSONObject> s=map(sb);if(s.size()<2)return;
        long last=s.lastKey();JSONObject k=s.get(last),prev=s.get(last-60);
        if(prev==null||!ScoutRules.contextFresh(cut,last+60,60))return;
        int structure=ScoutRules.priceDirection(close(prev),close(k));
        double mid=k.optDouble("mid",Double.NaN),pm=prev.optDouble("mid",Double.NaN),upper=k.optDouble("upper",Double.NaN),lower=k.optDouble("lower",Double.NaN),pu=prev.optDouble("upper",Double.NaN),pl=prev.optDouble("lower",Double.NaN);
        if(Double.isFinite(mid)&&Double.isFinite(pm)&&upper>lower&&pu>pl){
            int trend=ScoutRules.priceDirection(pm,mid);double pb=(close(k)-lower)/(upper-lower),pb0=(close(prev)-pl)/(pu-pl);
            if(trend==-structure&&ScoutRules.priceDirection(pb0,pb)!=structure)structure=0;
        }
        if(!k.optBoolean("volume_verified")||!prev.optBoolean("volume_verified")||!Double.isFinite(vol(k))||!Double.isFinite(vol(prev))||vol(k)<=0||vol(prev)<=0){a.lastWait="WAIT_VERIFIED_BAR_VOLUME";return;}
        if("PChome".equals(a.source)){a.lastWait="WAIT_PCHOME_CUMULATIVE_RECONCILIATION";double cv=0;long expected=s.firstKey();for(JSONObject b:s.values()){if(time(b)!=expected||!b.optBoolean("volume_verified")||!Double.isFinite(vol(b)))return;expected+=60;cv+=vol(b);}if(minute(s.firstKey())!=540||cv<=0||cv/1000>q.lots*1.1||cv/1000<q.lots*.55)return;}
        int dir=ScoutRules.attackDirection(a.prices.get(n-3),a.prices.get(n-2),a.prices.get(n-1),a.totals.get(n-3),a.totals.get(n-2),a.totals.get(n-1),structure,threshold,q.lots,room(q,1),room(q,-1));
        if(dir==0){a.lastWait="WAIT_DIRECTION_STRUCTURE";return;}
        ScoutRules.Pivot[] pair=dualPivots(s,last,q.price);
        double entry=executableEntry(q,dir,tr.price);
        JSONObject wave=waveEvidence(pair,q,dir,entry,cut);
        String gate=wave.getString("gate");
        if(!"PASS".equals(gate)){a.lastWait=gate;JSONObject rejected=new JSONObject().put("stage","WAVE_GATE").put("wave",wave);a.samples.put(rejected);persistAttack(a,"ATTACK_SAMPLE",rejected);return;}
        // Re-check the very same dual-turn gate on the current verified trade, not just the old seed.
        double localRoom=ScoutRules.localRoom(pair[1],dir,entry,q.ref);
        a.viewStage=4;a.lastWait="WAIT_BB_STRUCTURE";activeChanged();
        HistoryActivity.Feed market=marketCache.get(q.symbol.endsWith(".TWO")?"^TWOII":"^TWII");
        if(market!=null&&(!day(market.received).equals(day(cut))||market.received>cut))market=null;
        JSONArray mb=market==null?new JSONArray():HistoryActivity.slice(market.bars,day(cut),market.received,300);TreeMap<Long,JSONObject> m=map(mb);
        double ta=turnScale(s,last,q.price),u=s.get(last-120)==null?close(prev)-prev.optDouble("o",close(prev)):close(prev)-close(s.get(last-120)),v=close(k)-close(prev),angle=ScoutRules.stockTurn(u,v,ta);
        JSONObject research=directionResearch(s,m,market,q,last,cut,u,v,ta,angle);
        // A market or RS divergence alone does not veto an independently verified attack.
        if(research.optBoolean("bb_slope_ready")&&research.optInt("bb_mid_vote")==-dir&&research.optInt("price_vote")==-dir&&ScoutRules.vote(research.optDouble("percent_b_change",Double.NaN),0)!=dir)return;
        research.put("confirmation_direction",dir).put("volume_baseline","recent intervals only; historical same-time baseline unavailable");
        JSONObject metrics=new JSONObject().put("route","ATTACK_CONFIRMED").put("alert_allowed",ScoutRules.alertMinute(minute(cut))).put("scheduler_revision",ScoutRules.SCHEDULER_REVISION).put("trigger_route",a.route).put("seed_id",a.seedId).put("pivot_ts",pair[0].ts).put("seed_pivot_ts",a.seedPivotTs>0?a.seedPivotTs:JSONObject.NULL).put("attack_entered_ts",a.entered).put("direction",dir).put("stock_name",q.member.name).put("sector",q.member.sector).put("scout_count",scoutCounts.getOrDefault(q.member.code,0)).put("stock_angle",pair[0].angle).put("confirmed_ts",cut).put("observed_ts",cut).put("feature_end_ts",last+60).put("reference_price",tr.price).put("reference_price_ts",tr.ts).put("quote_lots",q.lots).put("quote_ts",q.observed).put("quote_price",q.price).put("volume_unit_verified",true).put("room_pp",localRoom).put("limit_room_pp",room(q,dir)).put("scan_filter",filterEvidence(q,cut)).put("dual_pivot",wave).put("samples",a.samples).put("direction_research",research).put("data_quality",barDiagnostics(s,last,q,a.source,last)).put("bb_ready",bbDataReady(s,last)).put("bb_trigger_matched",bbDataReady(s,last)?bbCondition(s,last,dir):JSONObject.NULL).put("bb_trigger_direction",dir).put("bb_state",research.optString("bb_state")).put("bb_vote",research.opt("bb_vote"));
        Check x=new Check();x.quote=q;x.cut=cut;x.turnTime=cut;x.turnMetrics=metrics;
        x.turnOriginal=HistoryActivity.payload(sb,mb,stock,market,day(cut),"Scout LIVE ATTACK").put("baseline",q.ref).put("metrics",metrics).put("rule_version",ScoutRules.VERSION).put("direction",dir);
        long id=storeEvent(x,"ATTACK",q.symbol+":ATTACK:"+last,null,a);
        if(id<=0){finishAttack(a,"DUPLICATE_ATTACK");return;}
        a.eventId=id;a.direction=dir;a.target=pair[1].price;a.lastProgress=tr.ts;a.lastWait="ATTACK_CONFIRMED";
        final long observed=cut;
        activeChanged();handler.post(()->{if(!closed&&filterCurrent()&&session(now())&&ScoutRules.alertMinute(minute(observed))&&ScoutRules.alertMinute(minute(now()))&&attacks.get(a.symbol)==a&&ScoutRules.attackAlive(now(),a.entered,a.lastProgress,true))listener.turn(id,q.symbol,q.member.name,pair[0].angle,observed,q.lots,true,observed,tr.price,dir,2,tr.ts,a.route,a.source);});
    }
    private static double close(JSONObject b){return b.optDouble("c",Double.NaN);}
    private static double vol(JSONObject b){return b.optDouble("v",Double.NaN);}
    private static long time(JSONObject b){return b.optLong("t");}
    private static TreeMap<Long,JSONObject> map(JSONArray a){TreeMap<Long,JSONObject> r=new TreeMap<>();for(int i=0;i<a.length();i++){JSONObject b=a.optJSONObject(i);if(b!=null)r.put(time(b),b);}return r;}
    private static double tick(double p){return p<10?.01:p<50?.05:p<100?.1:p<500?.5:p<1000?1:5;}
    private static double room(Quote q,int dir){double upper=q.ref*1.1,lower=q.ref*.9;upper=Math.floor((upper+1e-8)/tick(upper))*tick(upper);lower=Math.ceil((lower-1e-8)/tick(lower))*tick(lower);return (dir>0?upper-q.price:q.price-lower)/q.ref*100;}
    private static double sum(TreeMap<Long,JSONObject> a,long end,int count){double s=0;for(int i=0;i<count;i++){JSONObject b=a.get(end-i*60);if(b==null||!Double.isFinite(vol(b))||vol(b)<0)return Double.NaN;s+=vol(b);}return s;}
    private static double atr(TreeMap<Long,JSONObject> a,long end){double s=0;for(int i=0;i<14;i++){JSONObject b=a.get(end-i*60),prev=a.get(end-(i+1)*60);if(b==null||prev==null)return Double.NaN;double h=b.optDouble("h"),l=b.optDouble("l"),p=close(prev);s+=Math.max(h-l,Math.max(Math.abs(h-p),Math.abs(l-p)));}return s/14;}
    private static double turnScale(TreeMap<Long,JSONObject> s,long end,double price){
        double full=atr(s,end);if(Double.isFinite(full)&&full>0)return full;
        double sum=0;int count=0;long first=s.firstKey();if(minute(end)>=555||minute(first)!=540)return Double.NaN;
        for(long t=first;t<=end;t+=60){JSONObject b=s.get(t);if(b==null)return Double.NaN;double hi=b.optDouble("h",Double.NaN),lo=b.optDouble("l",Double.NaN),prev=t==first?b.optDouble("o",Double.NaN):close(s.get(t-60));if(!Double.isFinite(hi)||!Double.isFinite(lo)||!Double.isFinite(prev)||hi<lo)return Double.NaN;sum+=Math.max(hi-lo,Math.max(Math.abs(hi-prev),Math.abs(lo-prev)));count++;}
        return ScoutRules.earlyScale(sum,count,tick(price));
    }
    private static ScoutRules.Pivot[] dualPivots(TreeMap<Long,JSONObject> s,long last,double price){
        ScoutRules.Pivot[] pair=new ScoutRules.Pivot[2];int found=0;
        for(long z=last;z>=last-ScoutRules.PIVOT_MAX_GAP_SEC-ScoutRules.PIVOT_FRESH_SEC&&found<2;z-=60){
            JSONObject b0=s.get(z-120),b1=s.get(z-60),b2=s.get(z);
            if(b0==null||b1==null||b2==null)break;
            double scale=turnScale(s,z,price);
            // If data/scale is unavailable, do not bridge the unknown pivot interval.
            if(!Double.isFinite(scale)||!Double.isFinite(close(b0))||!Double.isFinite(close(b1))||!Double.isFinite(close(b2)))break;
            ScoutRules.Pivot p=ScoutRules.reversal(z,close(b0),close(b1),close(b2),scale);
            if(p!=null)pair[found++]=p;
        }
        return pair; // newest, immediately preceding valid reversal
    }
    private static double executableEntry(Quote q,int dir,double matched){
        double bid=best(q.bids),ask=best(q.asks);
        if(!Double.isFinite(bid)||!Double.isFinite(ask)||bid<=0||ask<bid||!Double.isFinite(matched))return Double.NaN;
        return dir>0?Math.max(matched,ask):Math.min(matched,bid);
    }
    private static JSONObject pivotEvidence(ScoutRules.Pivot p)throws JSONException{
        if(p==null)return null;
        return new JSONObject().put("ts",p.ts).put("confirmed_ts",p.confirmed).put("price",p.price).put("angle",p.angle).put("atr",p.atr).put("direction",p.dir).put("incoming",p.incoming).put("outgoing",p.outgoing);
    }
    private static JSONObject waveEvidence(ScoutRules.Pivot[] pair,Quote q,int dir,double entry,long cut)throws JSONException{
        ScoutRules.Pivot current=pair[0],previous=pair[1];
        JSONObject w=new JSONObject().put("current",current==null?JSONObject.NULL:pivotEvidence(current)).put("previous",previous==null?JSONObject.NULL:pivotEvidence(previous))
            .put("direction",dir).put("checked_ts",cut).put("book",bookEvidence(q)).put("room_method","PREVIOUS_OPPOSITE_PIVOT").put("min_room_pp",ScoutRules.MIN_LOCAL_ROOM_PP);
        finite(w,"book_ratio",q.bid!=null&&q.ask!=null&&Math.min(q.bid,q.ask)>0?(double)Math.max(q.bid,q.ask)/Math.min(q.bid,q.ask):Double.NaN);
        finite(w,"entry_price",entry);finite(w,"local_room_pp",ScoutRules.localRoom(previous,dir,entry,q.ref));
        if(previous!=null&&current!=null){long elapsed=current.ts-previous.ts;w.put("elapsed_sec",elapsed);finite(w,"pivot_delta_price",current.price-previous.price);finite(w,"prior_wave_speed",elapsed>0?Math.abs(current.price-previous.price)/(elapsed/60.0):Double.NaN);finite(w,"current_wave_speed",Math.abs(current.outgoing));}
        String reason=ScoutRules.waveGate(previous,current,cut,dir,q.bid==null?-1:q.bid,q.ask==null?-1:q.ask,entry,q.ref);
        return w.put("gate",reason.isEmpty()?"PASS":reason);
    }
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
    private static boolean bbDataReady(TreeMap<Long,JSONObject> s,long end){
        JSONObject b=s.get(end);return b!=null&&contiguous(s,end,20)&&Double.isFinite(b.optDouble("mid",Double.NaN))&&Double.isFinite(b.optDouble("upper",Double.NaN))&&Double.isFinite(b.optDouble("lower",Double.NaN));
    }
    private static JSONArray missingWindow(TreeMap<Long,JSONObject> s,long first,long last){
        JSONArray missing=new JSONArray();for(long at=first;at<=last;at+=60)if(!s.containsKey(at))missing.put(clock(at));return missing;
    }
    private static JSONObject barDiagnostics(TreeMap<Long,JSONObject> s,long end,Quote q,String source,long atrEnd)throws JSONException{
        long open=dt(end).toLocalDate().atTime(9,0).atZone(TZ).toEpochSecond();
        int expected=(int)Math.max(0,(end-open)/60+1),present=0,verified=0;double cv=0;
        JSONArray missing=new JSONArray(),unverified=new JSONArray();
        for(long at=open;at<=end;at+=60){JSONObject b=s.get(at);if(b==null){missing.put(clock(at));continue;}
            present++;double v=vol(b);if(b.optBoolean("volume_verified")&&Double.isFinite(v)&&v>=0){verified++;cv+=v;}else unverified.put(clock(at));}
        double a=atr(s,atrEnd);boolean sessionPending=present!=expected||verified!=expected;
        boolean localPending=!Double.isFinite(verifiedSum(s,end))||!Double.isFinite(verifiedSum(s,end-300))||verifiedSum(s,end-300)<=0;
        boolean cumulativePending="PChome".equals(source)&&(cv<=0||cv/1000>q.lots*1.1||cv/1000<q.lots*.55);
        return new JSONObject().put("coverage_scope","SESSION_THROUGH_COMPLETED_BAR").put("completed_bar_ts",end+60).put("expected_bars",expected).put("present_bars",present).put("verified_volume_bars",verified)
            .put("missing_minutes_count",missing.length()).put("missing_minutes",missing).put("unverified_volume_minutes",unverified)
            .put("coverage_pct",expected>0?100.0*present/expected:JSONObject.NULL).put("volume_coverage_pct",expected>0?100.0*verified/expected:JSONObject.NULL)
            .put("session_volume_pending",sessionPending).put("local_volume_pending",localPending).put("cumulative_volume_pending",cumulativePending)
            .put("volume_pending","PChome".equals(source)?sessionPending||cumulativePending:localPending)
            .put("verified_lots",cv/1000).put("quote_lots",q.lots).put("quote_ts",q.observed).put("atr_end_ts",atrEnd+60).put("atr_ready",Double.isFinite(a)&&a>0)
            .put("atr_status",!Double.isFinite(a)?"MISSING_OR_INVALID_OHLC":a<=0?"ZERO_RANGE":"READY").put("atr_missing_minutes",missingWindow(s,Math.max(open,atrEnd-14*60),atrEnd))
            .put("bb_ready",bbDataReady(s,end)).put("bb_missing_minutes",missingWindow(s,Math.max(open,end-19*60),end));
    }
    private static JSONObject marketDiagnostics(HistoryActivity.Feed feed,TreeMap<Long,JSONObject> m,long cut,long featureEnd)throws JSONException{
        Map.Entry<Long,JSONObject> e=m.floorEntry(featureEnd-300);long node=e==null?0:e.getKey()+300;
        String why=feed==null?"SOURCE_UNAVAILABLE":feed.received>cut?"SOURCE_RECEIVED_AFTER_CUT":ScoutRules.contextReason(cut,node,300);
        return new JSONObject().put("market_node_ts",node>0?node:JSONObject.NULL).put("market_age_sec",node>0?cut-node:JSONObject.NULL)
            .put("market_max_age_ms",ScoutRules.MARKET_BAR_MAX_SEC*1000).put("market_context_fresh","OK".equals(why)).put("market_context_reason",why);
    }
    private static void merge(JSONObject dst,JSONObject src)throws JSONException{for(Iterator<String> it=src.keys();it.hasNext();){String key=it.next();dst.put(key,src.get(key));}}
    private static double verifiedSum(TreeMap<Long,JSONObject> s,long end){
        for(int i=0;i<5;i++){JSONObject b=s.get(end-i*60);if(b==null||!b.optBoolean("volume_verified"))return Double.NaN;}
        return sum(s,end,5);
    }
    // MSO-V R6 六大原則見 ScoutRules.java（2026-12-17）。
    // All features are restricted to the triggering completed candle, not later comparison data.
    // Score/coverage is signed weighted evidence, not a probability; missing fields are not votes.
    // Keep the legacy direction immutable; research is a separately stored hypothesis.
    private static JSONObject directionResearch(TreeMap<Long,JSONObject> s,TreeMap<Long,JSONObject> m,HistoryActivity.Feed market,Quote q,long z,long cut,double u,double v,double atr,double angle)throws JSONException{
        JSONObject out=new JSONObject().put("version","MSOV-R6-shadow-2").put("feature_end_ts",z+60).put("observed_ts",cut)
            .put("angle_sign",Double.isFinite(angle)?(angle>0?1:-1):0).put("turn_shape",ScoutRules.turnShape(u,v));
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
        out.put("bb_ready",bbDataReady(s,z)).put("bb_slope_ready",bbReady).put("bb_vote",bbReady?midVote:JSONObject.NULL);if(!bbReady)out.put("bb_state",bbDataReady(s,z)?"斜率待核":"資料待核");
        merge(out,marketDiagnostics(market,m,cut,z+60));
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
        out.put("dom_quote_ts",q.observed).put("book",bookEvidence(q));
        if(q.bid!=null&&q.ask!=null&&q.bid>=0&&q.ask>=0&&q.bid+q.ask>0){
            out.put("dom_bid5",q.bid).put("dom_ask5",q.ask);
            finite(out,"dom_imbalance_pct",100.0*(q.bid-q.ask)/(q.bid+q.ask));
        }
        int dir=ScoutRules.researchDirection(score,coverage,priceVote,midVote,bbReady);
        if(dir!=0&&room(q,dir)<2)dir=0;
        return out.put("score",score).put("research_coverage",coverage).put("research_direction",dir).put("bb_trigger_direction",dir).put("bb_trigger_matched",dir!=0&&bbDataReady(s,z)?bbCondition(s,z,dir):JSONObject.NULL).put("mode","AUXILIARY_EVIDENCE");
    }
    private Check analyse(Quote q,HistoryActivity.Feed market,long roundDeadline,String source,ScoutRules.RoundLease lease)throws Exception{
        requireRound(lease);
        Check x=new Check();x.quote=q;int threshold=threshold(q,now());if(threshold<0){x.reason="OFF_SESSION";return x;}
        if(q.bid!=null&&q.ask!=null)x.dom=ScoutRules.domLevel(q.bid,q.ask);
        if(!ScoutRules.turnObservationFresh(now(),q.observed,watermark,q.exactSeconds)){x.reason="QUOTE_STALE_OR_BEFORE_WATERMARK";return x;}
        String exclusion=reject(q,now());if(!exclusion.isEmpty()){x.reason=exclusion;return x;}
        x.room=Math.max(room(q,1),room(q,-1))>=2;
        if(!x.room){x.reason="NO_ROOM";return x;}
        if(now()>roundDeadline){x.reason="ROUND_TIMEOUT";return x;}
        HistoryActivity.Feed stock=minuteFeed(q,source,roundDeadline);
        requireRound(lease);long cut=now();String d=day(cut);if(!session(cut)||!day(q.observed).equals(d)||!ScoutRules.turnObservationFresh(cut,q.observed,watermark,q.exactSeconds)){x.reason="QUOTE_STALE_AFTER_FETCH";return x;}
        JSONArray raw=HistoryActivity.slice(stock.bars,d,stock.received,60),sb=HistoryActivity.bands(raw),mb=market==null?new JSONArray():HistoryActivity.slice(market.bars,d,market.received,300);
        TreeMap<Long,JSONObject> s=map(sb),m=map(mb);
        if(s.isEmpty()){x.reason="個股1分K缺資料";return x;}
        long last=s.lastKey();x.cut=cut;
        x.metrics=barDiagnostics(s,Math.max(last,Math.min((stock.received/60)*60-60,dt(cut).toLocalDate().atTime(13,29).atZone(TZ).toEpochSecond())),q,source,last-180);
        merge(x.metrics,marketDiagnostics(market,m,cut,cut));x.metrics.put("market_new_signal",false).put("stage","TURN_RESEARCH").put("alert_allowed",false);
        if(!ScoutRules.contextFresh(cut,last+60,60)){x.reason="1分K過期 "+(cut-last-60)+"秒";return x;}
        x.stockReady=true;
        // First examine stock independently, without requiring a market turn or verified chart-volume units.
        // Inspect each newly completed 1m bar within the alert freshness window. Freeze only data already available at observation.
        JSONObject newestSeed=null;long newestId=-1,newestPivot=0;double newestAngle=Double.NaN;
        for(long z=last-60;z<=last;z+=60){
            if(!roundValid(lease)||now()>roundDeadline||z+60<=watermark||!ScoutRules.contextFresh(cut,z+60,60))continue;
            JSONObject b0=s.get(z-120),b1=s.get(z-60),b2=s.get(z);
            if(b1==null||b2==null||b0==null&&minute(z-60)!=540)continue;
            double ta=turnScale(s,z,q.price),u=b0==null?close(b1)-b1.optDouble("o",Double.NaN):close(b1)-close(b0),v=close(b2)-close(b1),angle=ScoutRules.stockTurn(u,v,ta);
            if(!Double.isFinite(angle))continue;
            int direction=0;double remaining=Math.max(room(q,1),room(q,-1));
            x.turnTime=z+60;
            x.turnMetrics=new JSONObject().put("route","STOCK_TURN_OBSERVATION").put("stage","TURN_CANDIDATE").put("alert_allowed",false).put("scheduler_revision",ScoutRules.SCHEDULER_REVISION).put("turn_angle",angle).put("completed_bar_ts",z+60).put("stock_name",q.member.name).put("atr",ta).put("previous_move",u).put("current_move",v).put("pivot_ts",z).put("pivot_price",close(b1)).put("feature_price",close(b2)).put("feature_end_ts",z+60).put("observed_price",q.price).put("observed_price_ts",q.observed).put("scale_kind",minute(z)<555?"EARLY_PROVISIONAL":"ATR14").put("confirmed_ts",z+60).put("observed_ts",cut).put("room_pp",remaining).put("quote_lots",q.lots).put("quote_ts",q.observed).put("quote_price",q.price).put("quote_ref",q.ref).put("quote_url",q.url).put("volume_unit_verified",b2.optBoolean("volume_verified")).put("volume_source",source).put("note","個股拐角偵察提示；不代表交易方向已確認");
            JSONObject research=directionResearch(s,m,market,q,z,cut,u,v,ta,angle);
            x.turnMetrics.put("direction_research",research).put("turn_shape",research.optString("turn_shape")).put("research_direction",research.optInt("research_direction",0)).put("data_quality",barDiagnostics(s,z,q,source,z));
            x.turnOriginal=HistoryActivity.payload(sb,mb,stock,market,d,"Scout LIVE 股價拐點觀察").put("baseline",q.ref).put("metrics",x.turnMetrics).put("rule_version",ScoutRules.VERSION);
            long eventId=storeEvent(x,"TURN",q.symbol+":STOCK_TURN:"+x.turnTime,lease,null);boolean saved=eventId>0;x.turnSaved=saved;
            JSONObject auditTurn=new JSONObject(x.turnMetrics.toString()).put("event_id",eventId).put("saved",saved);
            if(saved){turnCount.incrementAndGet();auditTurn.put("promoted",false);if(u*v<0){newestSeed=auditTurn;newestId=eventId;newestPivot=z;newestAngle=angle;}}x.turns.put(auditTurn);
        }
        if(newestSeed!=null){
            ScoutRules.Pivot[] pair=dualPivots(s,last,q.price);
            int dir=pair[0]==null?0:pair[0].dir;
            JSONObject wave=waveEvidence(pair,q,dir,executableEntry(q,dir,q.price),cut);
            newestSeed.put("dual_pivot",wave);
            // R7.4.5: a fresh reversal seeds observation; wave gates remain mandatory at confirmation.
            newestSeed.put("entry_wave_gate",wave.optString("gate"));
            boolean promoted=promote(q,"TURN",newestId,newestPivot,newestAngle,source,lease);
            newestSeed.put("promoted",promoted).put("promotion_status",promoted?"ATTACK_OBSERVATION":"ADMISSION_REJECTED");
        }
        if(market==null||m.isEmpty()){x.reason="大盤5分K待核（個股已獨立檢查）";return x;}
        long mt=m.lastKey(),confirmed=mt+300;x.confirmed=confirmed;
        if(!ScoutRules.contextFresh(cut,confirmed,300)){x.reason="5分K過期 "+(cut-confirmed)+"秒";return x;}
        boolean newAlert=ScoutRules.newAlert(cut,last+60,confirmed,watermark);x.metrics.put("market_new_signal",newAlert).put("market_new_signal_max_age_ms",120000);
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
        if(!Double.isFinite(v1)||!Double.isFinite(v0)||v0<=0){x.reason=source+"成交量待核｜最近10分鐘未完整核合｜"+stock.evidence.optInt("volume_ready_bars")+"/"+stock.evidence.optInt("bar_count")+"根有量";return x;}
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
        x.metrics.put("market_angle",ScoutRules.angle(a,b)).put("previous_segment_pp",a).put("current_segment_pp",b).put("confirmed_ts",confirmed).put("stock_last_closed_ts",last+60).put("move1_atr",m1).put("move3_atr",m3).put("atr",atr).put("va5",va).put("delta_rs5_pp",rs).put("room_pp",rr).put("bb_ready",bbDataReady(s,last)).put("bb_trigger_matched",bb).put("bb_trigger_direction",dir).put("market_direction",dir).put("threshold_lots",threshold).put("quote_lots",q.lots).put("quote_ts",q.observed).put("quote_price",q.price).put("quote_ref",q.ref).put("quote_url",q.url).put("bid5",q.bid==null?JSONObject.NULL:q.bid).put("ask5",q.ask==null?JSONObject.NULL:q.ask).put("volume_source",source).put("v5_lots",v1/1000).put("previous_v5_lots",v0/1000);
        if(cur.has("market_amount_yi"))x.metrics.put("market_amount_yi",cur.getDouble("market_amount_yi"));if(cur.has("market_cumulative_yi"))x.metrics.put("market_cumulative_yi",cur.getDouble("market_cumulative_yi"));if(cur.has("market_amount_yi")&&prev.has("market_amount_yi")&&prev.optDouble("market_amount_yi")>0)x.metrics.put("market_amount_ratio",cur.getDouble("market_amount_yi")/prev.getDouble("market_amount_yi"));
        x.metrics.put("stock_age_sec",cut-last-60).put("market_age_sec",cut-confirmed).put("startup_watermark",watermark).put("market_context_fresh",ScoutRules.contextFresh(cut,confirmed,300)).put("market_attack",marketAttack);
        JSONObject latestResearch=x.turnMetrics==null?null:x.turnMetrics.optJSONObject("direction_research");
        if(latestResearch!=null&&latestResearch.optLong("feature_end_ts")==last+60)x.metrics.put("bb_state",latestResearch.optString("bb_state")).put("bb_vote",latestResearch.opt("bb_vote"));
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
        db.execSQL("CREATE TABLE IF NOT EXISTS patrol_audit(id INTEGER PRIMARY KEY,started_ts INTEGER NOT NULL,finished_ts INTEGER NOT NULL,payload TEXT NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS turn_relations(event_id INTEGER NOT NULL REFERENCES events(id),related_id INTEGER NOT NULL REFERENCES events(id),group_id TEXT NOT NULL,relation TEXT NOT NULL,PRIMARY KEY(event_id,related_id,relation))");
        return db;
        }catch(RuntimeException ex){db.close();throw ex;}
    }
    private static String turnGroup(SQLiteDatabase db,long id,String fallback){
        try(Cursor c=db.rawQuery("SELECT group_id FROM turn_relations WHERE event_id=? OR related_id=? ORDER BY rowid LIMIT 1",new String[]{Long.toString(id),Long.toString(id)})){return c.moveToFirst()?c.getString(0):fallback;}
    }
    private static void relation(SQLiteDatabase db,long id,long previous,String group,String kind){
        ContentValues v=new ContentValues();v.put("event_id",id);v.put("related_id",previous);v.put("group_id",group);v.put("relation",kind);
        db.insertWithOnConflict("turn_relations",null,v,SQLiteDatabase.CONFLICT_IGNORE);
    }
    private static double storedAngle(JSONObject m){return m==null?Double.NaN:m.optDouble("turn_angle",m.optDouble("stock_angle",Double.NaN));}
    private synchronized long storeEvent(Check x,String kind,String key,ScoutRules.RoundLease lease,Attack a)throws Exception{
        if(x.turnOriginal==null||x.turnTime<=0||!(a==null?roundValid(lease):attackCurrent(a,now())))return -1;
        key=scopedKey(key);x.turnOriginal.put("watchlist_group",watchGroup);x.turnMetrics.put("watchlist_group",watchGroup);
        try(SQLiteDatabase db=history()){
            db.beginTransaction();try{
                try(Cursor c=db.rawQuery("SELECT k.event_id,e.payload FROM patrol_keys k JOIN events e ON e.id=k.event_id WHERE k.key=?",new String[]{key})){
                    if(c.moveToFirst()){
                        if("TURN".equals(kind)){
                            long old=c.getLong(0);JSONObject prior=new JSONObject(c.getString(1)).optJSONObject("metrics");
                            double before=storedAngle(prior),after=storedAngle(x.turnMetrics);
                            if(Double.isFinite(before)&&Double.isFinite(after)&&before*after<0){
                                String group=turnGroup(db,old,x.quote.symbol+":"+x.turnTime);
                                x.turnMetrics.put("observation_state","CONFLICT").put("conflict_group_id",group).put("related_event_id",old);
                                relation(db,old,old,group,"CONFLICT");if(roundValid(lease))db.setTransactionSuccessful();
                            }
                        }
                        return -1;
                    }
                }
                long previous=-1;String group=null;
                if("TURN".equals(kind)){
                    x.turnMetrics.put("observation_state","OBSERVE");
                    try(Cursor c=db.rawQuery("SELECT k.event_id,e.payload FROM patrol_keys k JOIN events e ON e.id=k.event_id WHERE k.key=?",new String[]{scopedKey(x.quote.symbol+":STOCK_TURN:"+(x.turnTime-60))})){
                        if(c.moveToFirst()){
                            JSONObject prior=new JSONObject(c.getString(1)).optJSONObject("metrics");
                            if(ScoutRules.oppositeAdjacent(x.turnTime-60,x.turnTime,storedAngle(prior),storedAngle(x.turnMetrics))){
                                previous=c.getLong(0);group=turnGroup(db,previous,x.quote.symbol+":"+(x.turnTime-60));
                                x.turnMetrics.put("observation_state","OSCILLATION").put("conflict_group_id",group).put("related_event_id",previous);
                            }
                        }
                    }
                }
                ContentValues v=new ContentValues();v.put("kind",kind);v.put("symbol",x.quote.symbol);v.put("event_ts",x.cut);v.put("created_ts",now());v.put("payload",x.turnOriginal.toString());long id=db.insertOrThrow("events",null,v);
                if(group!=null)relation(db,id,previous,group,"OSCILLATION");
                ContentValues k=new ContentValues();k.put("key",key);k.put("event_id",id);db.insertOrThrow("patrol_keys",null,k);if(!(a==null?roundValid(lease):attackCurrent(a,now())))return -1;db.setTransactionSuccessful();return id;
            }finally{db.endTransaction();}
        }
    }
    private String waitingRow(Member m,String why)throws JSONException{return new JSONObject().put("code",m.code).put("symbol",symbol(m)).put("name",m.name).put("sector",m.sector).put("status","報價待核｜"+why).put("waiting",true).toString();}
    private String quoteRow(Quote q,String why)throws JSONException{
        JSONObject row=new JSONObject().put("code",q.member.code).put("symbol",q.symbol).put("name",q.member.name).put("sector",q.member.sector).put("status",why).put("lots",q.lots).put("quote_source",q.quoteSource);
        finite(row,"price",q.price);finite(row,"change_pct",ScoutRules.ScanFilter.changePct(q.price,q.ref));finite(row,"amplitude_pct",amplitude(q));return row.toString();
    }
    private void round(ScoutRules.RoundLease lease)throws Exception{
        requireRound(lease);
        final long roundStartMs=SystemClock.elapsedRealtime();final int scanEpoch=scanTuner.epoch(),scanWorkers=pool.getCorePoolSize();
        long began=now(),deadline=began+105;final String source=selectedSource(context);roundSource=source;total=valid=qualified=roomCount=analysed=unknown=domCount=domConfirmed=stockReady=0;turnCount.set(0);marketText="加權待核\n櫃買待核";
        ArrayList<Member> members=members();total=members.size();final int memberCount=total;handler.post(()->{if(!closed&&!lease.cancelled)listener.groupCount(memberCount);});if(members.isEmpty())throw new IOException(watchGroup+"群組無資料｜請在大富貴同步");loadCounts();JSONArray audit=new JSONArray();
        members.removeIf(member->{for(Attack a:attacks.values())if(a.member.code.equals(member.code)){try{audit.put(new JSONObject().put("symbol",a.symbol).put("stock_name",a.member.name).put("reason",a.eventId>0?"ATTACK_CONFIRMED":"ATTACK_PENDING").put("last_wait",a.lastWait));}catch(JSONException ignored){}return true;}return false;});HashMap<String,HistoryActivity.Feed> markets=new HashMap<>();
        ArrayList<Callable<Map<String,Quote>>> batches=new ArrayList<>();
        for(int i=0;i<members.size();i+=30){final List<Member> part=new ArrayList<>(members.subList(i,Math.min(i+30,members.size())));batches.add(()->{try{requireRound(lease);return misBatch(part);}catch(Exception ex){return Collections.emptyMap();}});}
        Map<String,Quote> screened=new HashMap<>();
        for(Future<Map<String,Quote>> f:pool.invokeAll(batches,15,TimeUnit.SECONDS))if(!f.isCancelled())screened.putAll(f.get());
        requireRound(lease);
        final long quoteStartMs=SystemClock.elapsedRealtime();
        int fallbackCount=0;
        for(Member m:members){Quote q=screened.get(m.code);if(q==null||"FILTER_AMPLITUDE_UNKNOWN".equals(reject(q,now())))fallbackCount++;}
        ArrayList<Callable<Quote>> tasks=new ArrayList<>();
        for(Member m:members)tasks.add(()->{try{requireRound(lease);Quote q=screened.get(m.code);
            if(q!=null&&(!"FILTER_AMPLITUDE_UNKNOWN".equals(reject(q,now()))))return q;
            return quote(m);
        }catch(Exception e){Quote q=screened.get(m.code);if(q!=null)return q;q=new Quote();q.member=m;q.symbol=symbol(m);q.error=shortError(e);return q;}});
        List<Future<Quote>> quotes=pool.invokeAll(tasks,Math.max(1,Math.min(35,deadline-now())),TimeUnit.SECONDS);
        final long quoteElapsedMs=SystemClock.elapsedRealtime()-quoteStartMs;
        ArrayList<Quote> candidates=new ArrayList<>();ArrayList<String> screeningRows=new ArrayList<>(),waitingRows=new ArrayList<>();requireRound(lease);
        int rejectedCount=0,filterUnknown=0,missingQuotes=0;
        for(int i=0;i<quotes.size();i++){
            Future<Quote> f=quotes.get(i);Member member=members.get(i);requireRound(lease);
            Quote q=f.isCancelled()?screened.get(member.code):f.get();String reason=q==null?"QUOTE_TIMEOUT":!q.error.isEmpty()?q.error:!ScoutRules.screenQuoteFresh(now(),q.observed)?"QUOTE_STALE":"";
            if(!reason.isEmpty()){unknown++;missingQuotes++;audit.put(new JSONObject().put("symbol",member.code).put("stock_name",member.name).put("reason",reason));waitingRows.add(waitingRow(member,reason));continue;}
            long filterCut=now();String exclusion=reject(q,filterCut);
            // Valid quote does not imply its amplitude is available or that it matches a rule.
            valid++;
            if("FILTER_QUOTE_INVALID".equals(exclusion)||"FILTER_AMPLITUDE_UNKNOWN".equals(exclusion)){unknown++;filterUnknown++;audit.put(new JSONObject().put("symbol",q.symbol).put("stock_name",q.member.name).put("reason",exclusion).put("scan_filter",filterEvidence(q,filterCut)));waitingRows.add(quoteRow(q,"振幅待核"));continue;}
            if(!exclusion.isEmpty()){rejectedCount++;audit.put(new JSONObject().put("symbol",q.symbol).put("stock_name",q.member.name).put("lots",q.lots).put("reason",exclusion).put("scan_filter",filterEvidence(q,filterCut)));continue;}
            qualified++;screeningRows.add(quoteRow(q,"符合｜等待拐點精查"));if(!attacks.containsKey(q.symbol))candidates.add(q);
        }
        final int validCount=valid,eligibleCount=qualified,failCount=rejectedCount,waitCount=missingQuotes+filterUnknown,activeCount=total-members.size();
        final ArrayList<String> firstRows=new ArrayList<>(screeningRows);if(eligibleCount==0&&waitCount>0)firstRows.addAll(waitingRows);
        handler.post(()->{if(!closed&&!lease.cancelled&&filterCurrent()){listener.filterCounts(validCount,eligibleCount,failCount,waitCount,activeCount);listener.tracking(firstRows);}});
        publish(lease,"行情 "+valid+"/"+total+"｜符合 "+qualified+"｜待核 "+waitCount+"｜進入精查",valid>0);
        HashSet<String> indexes=new HashSet<>();indexes.add("^TWII");indexes.add("^TWOII");for(Quote q:candidates)indexes.add(q.symbol.endsWith(".TWO")?"^TWOII":"^TWII");for(Attack a:attacks.values())indexes.add(a.symbol.endsWith(".TWO")?"^TWOII":"^TWII");
        ArrayList<String> ix=new ArrayList<>(indexes);java.util.concurrent.ConcurrentHashMap<String,String> marketErrors=new java.util.concurrent.ConcurrentHashMap<>();ArrayList<Callable<HistoryActivity.Feed>> idxTasks=new ArrayList<>();for(String sym:ix)idxTasks.add(()->{try{requireRound(lease);return HistoryActivity.fetch(sym,"5m");}catch(Exception e){marketErrors.put(sym,shortError(e));return null;}});
        List<Future<HistoryActivity.Feed>> idx=pool.invokeAll(idxTasks,Math.max(1,Math.min(20,deadline-now())),TimeUnit.SECONDS);
        requireRound(lease);for(int i=0;i<idx.size();i++)if(!idx.get(i).isCancelled()){HistoryActivity.Feed f=idx.get(i).get();if(f!=null){markets.put(ix.get(i),f);marketCache.put(ix.get(i),f);JSONArray a=HistoryActivity.slice(f.bars,day(now()),f.received,300);double ref=HistoryActivity.previous(f.bars,day(now()));if(a.length()>0&&Double.isFinite(ref)&&ref>0){JSONObject lastBar=a.optJSONObject(a.length()-1);String s=String.format(Locale.TAIWAN,"%+.2f%%",(close(lastBar)/ref-1)*100);if(a.length()>1){double prev=close(a.optJSONObject(a.length()-2));if(prev>0)s+=String.format(Locale.TAIWAN,"｜5分%+.2f%%",(close(lastBar)/prev-1)*100);}double amount=lastBar.optDouble("market_amount_yi",Double.NaN);if(Double.isFinite(amount))s+=String.format(Locale.TAIWAN,"｜%.1f億",amount);s+=" "+clock(time(lastBar)+300).substring(0,5);marketText=marketText.replace(ix.get(i).equals("^TWII")?"加權待核":"櫃買待核",(ix.get(i).equals("^TWII")?"加權 ":"櫃買 ")+s);}}}
        for(int i=0;i<idx.size();i++)if(idx.get(i).isCancelled())marketErrors.put(ix.get(i),"MIS_TIMEOUT");
        ArrayList<Callable<Check>> jobs=new ArrayList<>();for(Quote q:candidates)jobs.add(()->{boolean owned=false;try{requireRound(lease);if(broadSymbols.putIfAbsent(q.member.code,lease)!=null)throw new IOException("OLDER_WORKER_DRAINING");owned=true;if(attacks.containsKey(q.symbol))throw new IOException("ATTACK_ACTIVE");Quote live="Yahoo".equals(q.quoteSource)?q:quote(q.member);if(!live.symbol.equals(q.symbol))throw new IOException("精查市場不符");if(!reject(live,now()).isEmpty()){Check x=new Check();x.quote=q;x.reason="精查重新篩選："+reject(live,now());return x;}return analyse(live,markets.get(q.symbol.endsWith(".TWO")?"^TWOII":"^TWII"),deadline,source,lease);}catch(Exception e){Check x=new Check();x.quote=q;x.reason="精查待核 "+shortError(e);if(e instanceof FeedFailure)x.metrics=((FeedFailure)e).diagnostic;return x;}finally{if(owned)broadSymbols.remove(q.member.code,lease);}});
        final long analysisStartMs=SystemClock.elapsedRealtime();
        List<Future<Check>> results=pool.invokeAll(jobs,Math.max(1,deadline-now()),TimeUnit.SECONDS);
        final long analysisElapsedMs=SystemClock.elapsedRealtime()-analysisStartMs;
        int analysisDataReady=0,analysisTimeouts=0;
        requireRound(lease);for(int i=0;i<results.size();i++){
            Future<Check> f=results.get(i);if(f.isCancelled()){analysisTimeouts++;unknown++;audit.put(new JSONObject().put("symbol",candidates.get(i).symbol).put("stock_name",candidates.get(i).member.name).put("reason","ANALYSIS_TIMEOUT").put("filter_pass",true).put("lots",candidates.get(i).lots).put("scan_filter",filterEvidence(candidates.get(i),now())));continue;}
            Check x=f.get();if(x.stockReady||"NO_ROOM".equals(x.reason))analysisDataReady++;if(x.room)roomCount++;if(x.stockReady)stockReady++;if(x.analysed)analysed++;else if(!x.reason.equals("NO_ROOM"))unknown++;
            JSONObject a=new JSONObject().put("symbol",x.quote.symbol).put("stock_name",x.quote.member.name).put("lots",x.quote.lots).put("reason",x.reason).put("dom_watch",x.dom).put("filter_pass",!x.reason.startsWith("FILTER_")).put("scan_filter",filterEvidence(x.quote,now()));
            if(x.metrics!=null)a.put("metrics",x.metrics);
            if(x.turnMetrics!=null){a.put("turn",x.turnMetrics);a.put("turn_saved",x.turnSaved);a.put("turns",x.turns);}
            audit.put(a);
        }
        requireRound(lease);JSONObject failures=new JSONObject();for(int i=0;i<audit.length();i++){JSONObject item=audit.getJSONObject(i);String why=item.optString("reason"),key=why.contains("PC_PRICE_DATE_UNVERIFIED")?"PC_PRICE_DATE_UNVERIFIED":why.contains("交易日待核")?"DATE_UNVERIFIED":why.contains("無已完成1分K")||why.contains("1分K缺資料")?"NO_COMPLETED_1M":why.contains("報價時間差")||why.contains("QUOTE_STALE")?"QUOTE_STALE":why.contains("1分K過期")?"STOCK_BAR_STALE":"";if(!key.isEmpty())failures.put(key,failures.optInt(key)+1);}
        int[] ac=attackCounts(now());domConfirmed=ac[1];HashSet<String> oscillations=new HashSet<>(),conflicts=new HashSet<>();JSONObject marketContextErrors=new JSONObject();
        for(int i=0;i<audit.length();i++){JSONObject row=audit.getJSONObject(i),metrics=row.optJSONObject("metrics");if(metrics!=null&&metrics.has("market_context_fresh")&&!metrics.optBoolean("market_context_fresh"))marketContextErrors.put(row.optString("symbol"),metrics.optString("market_context_reason","UNKNOWN"));JSONArray ts=row.optJSONArray("turns");if(ts!=null)for(int j=0;j<ts.length();j++){JSONObject turn=ts.optJSONObject(j);if(turn==null)continue;String group=turn.optString("conflict_group_id");if(group.isEmpty())continue;if("CONFLICT".equals(turn.optString("observation_state")))conflicts.add(group);else if("OSCILLATION".equals(turn.optString("observation_state")))oscillations.add(group);}}
        activeChanged();
        requireRound(lease);
        int work=fallbackCount+candidates.size(),load=Math.max(fallbackCount,candidates.size());
        double quoteCoverage=members.isEmpty()?1:(double)valid/members.size();
        double analysisCoverage=candidates.isEmpty()?1:(double)analysisDataReady/candidates.size();
        double coverage=Math.min(quoteCoverage,analysisCoverage);
        double cost=work==0?0:(quoteElapsedMs+analysisElapsedMs)/(double)work;
        if(work>0)scanTuner.observe(scanEpoch,load,Math.max(1,cost),coverage);
        saveWorkers();
        JSONObject perf=new JSONObject().put("scan_workers",scanWorkers).put("scan_next_workers",scanTuner.size())
            .put("scan_proven_workers",scanTuner.proven()).put("scan_state",scanTuner.status())
            .put("attack_workers",domPool.getCorePoolSize()).put("attack_next_workers",attackTuner.size())
            .put("attack_proven_workers",attackTuner.proven()).put("attack_state",attackTuner.status())
            .put("round_ms",SystemClock.elapsedRealtime()-roundStartMs).put("quote_ms",quoteElapsedMs)
            .put("analysis_ms",analysisElapsedMs).put("fallback_count",fallbackCount).put("candidate_count",candidates.size())
            .put("analysis_timeouts",analysisTimeouts).put("quote_coverage",quoteCoverage)
            .put("analysis_data_coverage",analysisCoverage).put("cost_ms_per_work",cost);
        Log.i("ScoutPerf","SCAN source="+source+" "+perf.toString());
        try(SQLiteDatabase db=history()){ContentValues v=new ContentValues();v.put("started_ts",began);v.put("finished_ts",now());v.put("payload",new JSONObject().put("watchlist_group",watchGroup).put("total",total).put("valid",valid).put("qualified",qualified).put("filter_rejected",rejectedCount).put("filter_unknown",filterUnknown).put("quote_missing",missingQuotes).put("scan_filter",filterJson(scanFilter)).put("room",roomCount).put("analysed",analysed).put("stock_ready",stockReady).put("volume_source",source).put("turn_count",turnCount.get()).put("attack_pending",ac[0]).put("attack_confirmed",ac[1]).put("oscillation_groups",oscillations.size()).put("conflict_groups",conflicts.size()).put("unknown",unknown).put("failure_counts",failures).put("market_errors",new JSONObject(marketErrors)).put("market_context_errors",marketContextErrors).put("adaptive_performance",perf).put("decisions",audit).toString());db.insertOrThrow("patrol_audit",null,v);}
        // Presentation only: reuse completed audit, no additional network or SQL.
        final ArrayList<String> trackingRows=new ArrayList<>();
        for(int i=0;i<audit.length();i++){
            JSONObject row=audit.optJSONObject(i);if(row==null||!row.optBoolean("filter_pass"))continue;
            String symbol=row.optString("symbol"),code=symbol.split("\\.",2)[0];
            if(code.isEmpty())continue;
            JSONObject turn=row.optJSONObject("turn");
            JSONObject view=new JSONObject().put("code",code).put("symbol",symbol).put("name",row.optString("stock_name")).put("sector",sectorByCode.getOrDefault(code,"未分類")).put("status",row.optString("reason")).put("lots",row.opt("lots")==null?JSONObject.NULL:row.opt("lots"));
            JSONObject fv=row.optJSONObject("scan_filter");if(fv!=null){view.put("price",fv.opt("price")).put("change_pct",fv.opt("change_pct")).put("amplitude_pct",fv.opt("amplitude_pct")).put("quote_source",fv.opt("quote_source"));}
            if(turn!=null){view.put("angle",turn.opt("stock_angle")==null?JSONObject.NULL:turn.opt("stock_angle"));view.put("shape",turn.optString("turn_shape"));}
            trackingRows.add(view.toString());
        }
        if(eligibleCount==0&&waitCount>0)trackingRows.addAll(waitingRows);
        handler.post(()->{if(!closed&&!lease.cancelled&&filterCurrent())listener.tracking(trackingRows);});
        publish(lease,valid==0?"報價待核 "+waitCount+" 檔｜尚未完成篩選":qualified==0&&waitCount>0?"符合0｜仍有 "+waitCount+" 檔待核":qualified==0?"本輪符合 0 檔":unknown>0?"部分完成｜待核不等於無標的":analysed==0&&qualified>0?"資料待成熟｜動態偵察獨立運作":"本輪完成｜ATTACK "+attacks.size()+"檔",valid>0);
    }
    @Override public void close(){closed=true;ScoutRules.RoundLease lease=activeRound;if(lease!=null)lease.cancel();activeRound=null;++roundGeneration;Thread worker=roundWorker;if(worker!=null)worker.interrupt();handler.removeCallbacksAndMessages(null);controller.shutdownNow();pool.shutdownNow();domPool.shutdownNow();attacks.clear();marketCache.clear();}
}
