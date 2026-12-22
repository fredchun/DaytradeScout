package org.fred.daytradescout;

import android.app.Activity;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.*;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** R2 historical lab port. Manual observation/replay only; never manufactures a live warning. */
public final class HistoryActivity extends Activity {
    private static final int GOLD=0xffd6b77c, WHITE=0xffe8dfcf, GRAY=0xff999999, BLUE=0xff80baff, RED=0xffef5252, GREEN=0xff36a66c;
    private static final ZoneId TW=ZoneId.of("Asia/Taipei");
    private static final DateTimeFormatter STAMP=DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss",Locale.TAIWAN), HM=DateTimeFormatter.ofPattern("HH:mm"), HMS=DateTimeFormatter.ofPattern("HH:mm:ss");
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    // Separate read-only comparison feed; never edits the original event or checks table.
    private final ExecutorService lowerWorker=Executors.newSingleThreadExecutor();
    private java.util.concurrent.Future<?> lowerTask;
    private volatile long lowerGeneration=0;
    private long lowerEventId=-1;
    private JSONArray lowerBars=new JSONArray();
    private String lowerLabel="尚無資料";
    private final Handler lowerHandler=new Handler(Looper.getMainLooper());
    private boolean lowerVisible,lowerBusy;
    private long lowerLastAttemptMs;
    private static final long LOWER_POLL_MS=5000,LOWER_RETRY_MS=20000;
    private final Runnable lowerPoll=new Runnable(){@Override public void run(){
        if(!lowerVisible||isFinishing()||isDestroyed())return;
        Event e=event;
        if(lowerRefreshDue(e,now(),SystemClock.elapsedRealtime(),lowerBusy,lowerBars,lowerLastAttemptMs))loadLower(e,true);
        lowerHandler.postDelayed(this,LOWER_POLL_MS);
    }};
    private SQLiteDatabase db;
    private EditText symbol;
    private TextView info,status,stockTitle;
    private final Map<String,String> localStockNames=new HashMap<>();
    private Spinner selector;
    private Chart chart;
    private final ArrayList<Event> events=new ArrayList<>();
    private final ArrayList<Event> visibleEvents=new ArrayList<>(); // Filter only the review selector; global statistics still use all events.
    private String reviewScope="";
    private Event event;
    private boolean busy,loading,whole;
    private int eventOffset=0; // Manual launch uses a placeholder, not an unrelated historical event.
    private Long cursor;
    private byte[] pendingCsv;
    private String pendingName;
    private static final int EXPORT=901;
    private static long now(){return System.currentTimeMillis()/1000;}
    private static ZonedDateTime dt(long t){return Instant.ofEpochSecond(t).atZone(TW);}
    private static String day(long t){return dt(t).toLocalDate().toString();}
    private static String stamp(long t){return dt(t).format(STAMP);}
    private static long open(String d){return LocalDate.parse(d).atTime(9,0).atZone(TW).toEpochSecond();}
    private static long time(JSONObject b){return b.optLong("t");}
    private static double num(JSONObject b,String k){return b.optDouble(k,Double.NaN);}
    private static JSONArray arr(JSONObject p,String k){JSONArray a=p==null?null:p.optJSONArray(k);return a==null?new JSONArray():a;}
    private static ArrayList<JSONObject> rows(JSONArray a){ArrayList<JSONObject> out=new ArrayList<>();for(int i=0;i<a.length();i++){JSONObject b=a.optJSONObject(i);if(b!=null)out.add(b);}return out;}
    static JSONArray slice(JSONArray a,String d,long cutoff,int seconds){JSONArray out=new JSONArray();for(JSONObject b:rows(a))if(day(time(b)).equals(d)&&time(b)+seconds<=cutoff)out.put(b);return out;}
    private static boolean valid(JSONObject b){double o=num(b,"o"),h=num(b,"h"),l=num(b,"l"),c=num(b,"c"),v=num(b,"v");return Double.isFinite(o)&&Double.isFinite(h)&&Double.isFinite(l)&&Double.isFinite(c)&&Double.isFinite(v)&&l>0&&l<=Math.min(o,c)&&Math.max(o,c)<=h&&v>=0;}
    private static JSONObject bar(long t,double o,double h,double l,double c,double v)throws JSONException{return new JSONObject().put("t",t).put("o",o).put("h",h).put("l",l).put("c",c).put("v",v);}
    static JSONArray bands(JSONArray bars)throws JSONException{
        ArrayList<Double> w=new ArrayList<>();JSONArray out=new JSONArray();
        long prior=Long.MIN_VALUE;for(JSONObject b:rows(bars)){JSONObject x=new JSONObject(b.toString());long ts=time(x);if(prior!=Long.MIN_VALUE&&ts-prior!=60)w.clear();prior=ts;w.add(num(x,"c"));if(w.size()>20)w.remove(0);
            if(w.size()==20){double sum=0;for(double v:w)sum+=v;double m=sum/20,s=0;for(double v:w)s+=(v-m)*(v-m);s=Math.sqrt(s/20);x.put("mid",m).put("upper",m+2*s).put("lower",m-2*s);}out.put(x);}
        return out;
    }
    static double previous(JSONArray a,String d){double v=Double.NaN;for(JSONObject b:rows(a)){if(day(time(b)).equals(d)&&b.has("mis_previous_close"))return num(b,"mis_previous_close");if(day(time(b)).compareTo(d)<0)v=num(b,"c");}return v;}
    private static String normalized(String s){s=s.trim().toUpperCase(Locale.ROOT);if(s.matches("[0-9]{4,6}"))s+=".TW";if(!s.matches("[0-9]{4,6}(\\.TW|\\.TWO)"))throw new IllegalArgumentException("請輸入股票代號（上市.TW／上櫃.TWO）");return s;}
    private static String lots(double v){return Double.isFinite(v)?String.format(Locale.TAIWAN,"%,.1f",v/1000).replaceFirst("\\.0$",""):"待核";}
    private static String price(double v){return String.format(Locale.TAIWAN,"%.2f",v);}
    static final class Feed {JSONArray bars;String url;long received;JSONObject evidence;Feed(JSONArray b,String u,long t){bars=b;url=u;received=t;}}
    static Feed fetch(String sym,String interval)throws Exception{
        if(interval.equals("5m")&&(sym.equals("^TWII")||sym.equals("^TWOII")))return fetchMisIndex(sym);
        return fetchYahoo(sym,interval);
    }
    private static Feed fetchYahoo(String sym,String interval)throws Exception{
        String last="";int sec=interval.equals("5m")?300:60;
        for(String host:new String[]{"query1.finance.yahoo.com","query2.finance.yahoo.com"}){
            String url="https://"+host+"/v8/finance/chart/"+URLEncoder.encode(sym,"UTF-8")+"?range=5d&interval="+interval+"&includePrePost=false";
            HttpURLConnection cn=null;
            try{
                cn=(HttpURLConnection)new URL(url).openConnection();cn.setConnectTimeout(9000);cn.setReadTimeout(12000);cn.setRequestProperty("User-Agent","Mozilla/5.0");cn.setRequestProperty("Accept","application/json");
                int code=cn.getResponseCode();if(code==429)throw new IOException("HTTP 429 限流");if(code!=200)throw new IOException("HTTP "+code);
                ByteArrayOutputStream bytes=new ByteArrayOutputStream();try(InputStream in=cn.getInputStream()){byte[] buf=new byte[8192];int n;while((n=in.read(buf))!=-1){bytes.write(buf,0,n);if(bytes.size()>8000000)throw new IOException("資料過大");}}
                long received=now();JSONObject root=new JSONObject(bytes.toString("UTF-8")).getJSONObject("chart");JSONArray result=root.optJSONArray("result");if(result==null||result.length()==0)throw new IOException("Yahoo 無行情");
                JSONObject item=result.getJSONObject(0),meta=item.getJSONObject("meta");
                if(!sym.equalsIgnoreCase(meta.optString("symbol"))||!interval.equals(meta.optString("dataGranularity"))||!"Asia/Taipei".equals(meta.optString("exchangeTimezoneName")))throw new IOException("代碼／週期／時區不符");
                JSONArray ts=item.getJSONArray("timestamp");JSONObject q=item.getJSONObject("indicators").getJSONArray("quote").getJSONObject(0);
                TreeMap<Long,JSONObject> sorted=new TreeMap<>();
                for(int i=0;i<ts.length();i++)try{
                    long t=ts.getLong(i);ZonedDateTime z=dt(t);int m=z.getHour()*60+z.getMinute();
                    if(t%sec!=0||m<540||m>=810||t+sec>received||z.getDayOfWeek().getValue()>5)continue;
                    double v=q.optJSONArray("volume")==null?Double.NaN:q.getJSONArray("volume").optDouble(i,Double.NaN);
                    if(!Double.isFinite(v)&&(sym.equals("^TWII")||sym.equals("^TWOII")))v=0;
                    JSONObject b=bar(t,q.getJSONArray("open").getDouble(i),q.getJSONArray("high").getDouble(i),q.getJSONArray("low").getDouble(i),q.getJSONArray("close").getDouble(i),v);
                    if(valid(b))sorted.put(t,b);
                }catch(JSONException ignored){}
                JSONArray a=new JSONArray();for(JSONObject b:sorted.values())a.put(b);if(a.length()==0)throw new IOException("無已完成分K");
                return new Feed(a,url,received);
            }catch(Exception ex){last=host+" "+ex.getMessage();if(last.contains("429"))break;}finally{if(cn!=null)cn.disconnect();}
        }throw new IOException(last);
    }

    // Same official MIS source verified on both markets by R8 phone diagnostic.
    // End-labelled minute observations; no synthetic open or final 13:30 point.
    private static JSONObject misJson(String url)throws Exception{
        HttpURLConnection cn=(HttpURLConnection)new URL(url).openConnection();
        try{
            cn.setInstanceFollowRedirects(false);cn.setConnectTimeout(6000);cn.setReadTimeout(8000);
            cn.setRequestProperty("User-Agent","Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36");
            cn.setRequestProperty("Referer","https://mis.twse.com.tw/stock/index.jsp");
            cn.setRequestProperty("Accept","application/json");cn.setRequestProperty("Cache-Control","no-cache");
            int status=cn.getResponseCode();if(status!=200)throw new IOException("MIS HTTP "+status);
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            try(InputStream in=cn.getInputStream()){byte[] buf=new byte[4096];int n;while((n=in.read(buf))!=-1){bytes.write(buf,0,n);if(bytes.size()>1048576)throw new IOException("MIS response too large");}}
            return new JSONObject(bytes.toString("UTF-8"));
        }finally{cn.disconnect();}
    }
    static Feed fetchMisIndex(String sym)throws Exception{
        String ex=sym.equals("^TWII")?"tse":"otc",code=ex.equals("tse")?"t00":"o00";
        String base="https://mis.twse.com.tw/stock/api/";
        String quoteUrl=base+"getStockInfo.jsp?ex_ch="+ex+"_"+code+".tw&json=1&delay=0&_="+System.currentTimeMillis();
        JSONArray quotes=misJson(quoteUrl).getJSONArray("msgArray");JSONObject q=null;
        for(JSONObject item:rows(quotes))if(ex.equals(item.optString("ex"))&&code.equals(item.optString("c"))){q=item;break;}
        if(q==null)throw new IOException("MIS index identity");
        LocalDate date=LocalDate.parse(q.getString("d"),DateTimeFormatter.BASIC_ISO_DATE);
        long quoteTime=date.atTime(LocalTime.parse(q.getString("t"))).atZone(TW).toEpochSecond();
        double ref=Double.parseDouble(q.getString("y").replace(",","")),last=Double.parseDouble(q.getString("z").replace(",",""));
        if(!Double.isFinite(ref)||ref<=0||!Double.isFinite(last)||last<=0)throw new IOException("MIS index price/reference");
        String url=base+"getChartOhlcStatis.jsp?ex="+ex+"&ch="+code+".tw&fqy=1&_="+System.currentTimeMillis();
        JSONObject chart=misJson(url);long received=now();String d=date.toString();long op=open(d),end=op+16200;
        JSONObject stats=chart.getJSONObject("staticObj");
        if(!date.equals(dt(received).toLocalDate())||quoteTime>received||quoteTime<op||!stats.optString("key").equals(ex+"_"+date.format(DateTimeFormatter.BASIC_ISO_DATE))||!chart.optString("ch").equals(code+".tw")||!chart.optString("rtmessage").equals("OK"))throw new IOException("MIS market/date/time mismatch");
        JSONArray raw=chart.getJSONArray("ohlcArray");TreeMap<Long,JSONObject> minutes=new TreeMap<>();JSONObject closing=null;
        double totalS=0;int amountRows=0;
        for(JSONObject r:rows(raw)){
            long ms=r.optLong("t",-1);if(ms<0||ms%60000!=0)continue;long t=ms/1000;
            double c=r.optDouble("c",Double.NaN),s=r.optDouble("s",Double.NaN);
            if(!Double.isFinite(c)||c<=0||!day(t).equals(d)||t>received||t>quoteTime)continue;
            if(t> end && t<=end+300 && !r.has("ts") && Math.abs(c-last)<0.00001 && t==quoteTime){
                if(closing!=null)throw new IOException("Duplicate MIS closing row");
                closing=new JSONObject(r.toString());if(Double.isFinite(s)&&s>=0){totalS+=s;amountRows++;}continue;
            }
            if(t<=op||t>end||!r.optString("ts").equals(dt(t).format(DateTimeFormatter.ofPattern("HHmmss"))))continue;
            if(minutes.put(t,r)!=null)throw new IOException("Duplicate MIS minute");
            if(Double.isFinite(s)&&s>=0){totalS+=s;amountRows++;}
        }
        JSONArray bars=new JSONArray();double running=0;boolean cumulative=true;
        for(long t=op+300;t<=Math.min(end,Math.min(received,quoteTime));t+=300){
            JSONObject tail=minutes.get(t);double amount=0,hi=Double.NEGATIVE_INFINITY,lo=Double.POSITIVE_INFINITY,first=Double.NaN;boolean complete=true,amountComplete=true;
            for(long k=t-240;k<=t;k+=60){JSONObject r=minutes.get(k);if(r==null){complete=false;amountComplete=false;continue;}double c=r.getDouble("c"),s=r.optDouble("s",Double.NaN);if(!Double.isFinite(first))first=c;hi=Math.max(hi,c);lo=Math.min(lo,c);if(!Double.isFinite(s)||s<0)amountComplete=false;else amount+=s;}
            if(!amountComplete)cumulative=false;else running+=amount;
            if(tail==null||!complete)continue;
            JSONObject row=bar(t-300,first,hi,lo,tail.getDouble("c"),0).put("mis_previous_close",ref).put("market_source","MIS minute close samples").put("market_node_ts",t).put("market_ohlc_kind","sampled_minute_closes_not_exchange_ohlc");
            if(amountComplete)row.put("market_amount_twd",amount*1000000).put("market_amount_yi",amount/100);
            if(cumulative)row.put("market_cumulative_yi",running/100);
            bars.put(row);
        }
        if(bars.length()==0)throw new IOException("MIS no complete 5-minute nodes");
        Feed f=new Feed(bars,url,received);
        JSONObject evidence=new JSONObject().put("source","TWSE MIS").put("quote_url",quoteUrl).put("quote_ts",quoteTime).put("quote_price",last).put("previous_close",ref).put("raw_count",raw.length()).put("accepted_minute_count",minutes.size()).put("amount_unit","s million TWD; R8 2026-12-16 full-session reconciliation").put("amount_rows",amountRows);
        if(closing!=null)evidence.put("closing_observation",closing);
        double tz=stats.optDouble("tz",Double.NaN);
        if(Double.isFinite(tz)&&tz>0)evidence.put("official_amount_twd",tz).put("accepted_amount_twd",totalS*1000000).put("amount_ratio",totalS*1000000/tz);
        f.evidence=evidence;return f;
    }

    static JSONObject payload(JSONArray stock,JSONArray market,Feed s,Feed m,String d,String label)throws JSONException{
        JSONObject p=new JSONObject().put("stock",stock).put("market",market).put("source",label)
            .put("source_url",s==null?"":s.url).put("market_url",m==null?"":m.url)
            .put("fetched_ts",s==null?now():s.received).put("market_fetched_ts",m==null?now():m.received);
        if(s!=null){double v=previous(s.bars,d);if(Double.isFinite(v))p.put("baseline",v);if(s.evidence!=null)p.put("trade_evidence",s.evidence);}
        if(m!=null){double v=previous(m.bars,d);if(Double.isFinite(v))p.put("market_baseline",v);if(m.evidence!=null)p.put("market_evidence",m.evidence);}
        return p;
    }
    private static class Event{long id,cut;String kind,symbol,name="",source="",group="",relation="";JSONObject original,external;}
    private static class Result{String kind,symbol,source,message;long cut,id;JSONObject original,external;}
    private interface Work{Result run()throws Exception;}
    private String appVersion(){try{return "R"+getPackageManager().getPackageInfo(getPackageName(),0).versionName;}catch(Exception ex){return "版本待核";}}
    private int dp(float n){return Math.round(getResources().getDisplayMetrics().density*n);}
    private TextView label(String t,int size){TextView x=new TextView(this);x.setText(t);x.setTextSize(size);x.setTextColor(WHITE);x.setGravity(Gravity.CENTER_VERTICAL);return x;}
    private Button button(String s,Runnable f){Button b=new Button(this);b.setText(s);b.setAllCaps(false);b.setTextSize(13);b.setTextColor(GOLD);b.setBackgroundColor(0xff3b2d1d);b.setPadding(0,0,0,0);b.setMinWidth(0);b.setMinimumWidth(0);b.setOnClickListener(v->f.run());return b;}
    private void add(LinearLayout row,View v,float w){LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,dp(39),w);p.setMargins(dp(1),dp(1),dp(1),dp(1));row.addView(v,p);}
    @Override public void onCreate(Bundle state){
        super.onCreate(state);getWindow().setStatusBarColor(0xff080808);getWindow().setNavigationBarColor(0xff080808);
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(0xff0b0b0c);root.setPadding(dp(5),dp(3),dp(5),dp(3));
        if(android.os.Build.VERSION.SDK_INT>=35)root.setOnApplyWindowInsetsListener((v,insets)->{android.graphics.Insets z=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());v.setPadding(z.left+dp(5),z.top+dp(3),z.right+dp(5),z.bottom+dp(3));return insets;});
        LinearLayout header=new LinearLayout(this);TextView title=label("歷史驗證｜"+appVersion(),16);title.setTextColor(GOLD);header.addView(title,new LinearLayout.LayoutParams(0,dp(36),1));add(header,button("確認統計",this::confirmedStats),.42f);add(header,button("巡邏紀錄",this::audit),.42f);add(header,button("返回",this::finish),.25f);root.addView(header);
        LinearLayout top=new LinearLayout(this);symbol=new EditText(this);symbol.setSingleLine(true);symbol.setHint("股票代號");symbol.setHintTextColor(0xffb9ad96);symbol.setTextColor(WHITE);symbol.setTextSize(15);symbol.setBackgroundColor(0xff242424);add(top,symbol,1);add(top,button("取樣/今日",this::captureOrToday),1);add(top,button("Yahoo 核實",this::verify),1.1f);add(top,button("模擬",this::demo),.8f);root.addView(top);
        selector=new Spinner(this);selector.setBackgroundColor(0xff3b2d1d);root.addView(selector,new LinearLayout.LayoutParams(-1,dp(48)));
        selector.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){public void onNothingSelected(android.widget.AdapterView<?> p){} public void onItemSelected(android.widget.AdapterView<?> p,View v,int pos,long id){int index=pos-eventOffset;if(!loading&&pos==selector.getSelectedItemPosition()&&index>=0&&index<visibleEvents.size())select(visibleEvents.get(index));}});
        stockTitle=label("",18);stockTitle.setTextColor(GOLD);stockTitle.setVisibility(View.GONE);root.addView(stockTitle,new LinearLayout.LayoutParams(-1,-2));
        info=label("尚無歷史｜輸入股票代號，收盤後按取樣/今日查詢真實1分K",13);info.setMinHeight(dp(56));info.setOnLongClickListener(v->{showDirectionResearch();return true;});root.addView(info,new LinearLayout.LayoutParams(-1,-2));
        chart=new Chart();root.addView(chart,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout bottom=new LinearLayout(this);add(bottom,button("前日回放",this::replay),1);add(bottom,button("30分 / 全日",()->{whole=!whole;chart.resetViewport();chart.invalidate();}),1);add(bottom,button("清游標",()->{cursor=null;chart.invalidate();}),1);add(bottom,button("CSV 匯出",this::export),1);root.addView(bottom);
        status=label("本機資料庫｜量暫按股÷1000",12);status.setMinHeight(dp(37));status.setMaxLines(3);root.addView(status,new LinearLayout.LayoutParams(-1,-2));setContentView(root);
        try{db=ScoutPatrol.openHistory(this);openRequested(getIntent(),state==null);
        }catch(Exception e){status.setText("資料庫失敗："+e.getMessage());}
        if(state==null)offerMtk(getIntent().getStringExtra("mtk_handoff_symbol"));
    }
    @Override protected void onNewIntent(Intent i){
        super.onNewIntent(i);setIntent(i);
        if(db!=null)try{openRequested(i,true);}catch(Exception e){message("讀取失敗："+e.getMessage());}
    }
    private void openRequested(Intent i,boolean autoQuery)throws Exception{
        String manual=i.getStringExtra("manual_symbol"),requested=i.getStringExtra("review_symbol");long id=i.getLongExtra("event_id",-1);
        reviewScope="";
        if(requested!=null&&!requested.trim().isEmpty()){
            String scope=requested.trim().toUpperCase(Locale.ROOT);
            if(!scope.matches("[0-9]{4,6}(\\.TW|\\.TWO)?")){
                reviewScope=scope;refresh(id);message("複盤代號格式待核");return;
            }
            reviewScope=scope;refresh(id);return;
        }
        if(id>0||manual==null||manual.isEmpty()){refresh(id);return;}
        // Explicit user request: fetch current chart; never promote a pending attack or reuse another stock.
        String sym=normalized(manual);
        refresh(-1,sym);
        if(autoQuery)captureOrToday();else message("點取樣/今日重新查詢");
    }
    private void message(String s){status.setText(s);}
    private void loadStockNames(){
        localStockNames.clear();
        try(SQLiteDatabase source=SQLiteDatabase.openDatabase("/storage/emulated/0/Documents/DaFuGui/DaFuGui_Mobile.sqlite",null,SQLiteDatabase.OPEN_READONLY|SQLiteDatabase.NO_LOCALIZED_COLLATORS);
            Cursor c=source.rawQuery("SELECT code,name FROM stocks",null)){
            while(c.moveToNext()){String code=c.getString(0),name=c.getString(1);if(code!=null&&name!=null&&!name.trim().isEmpty())localStockNames.put(code.trim(),name.trim());}
        }catch(Exception ignored){/* Frozen name remains authoritative even without shared DB permission. */}
    }
    private static String recordedName(JSONObject p){
        if(p==null)return "";JSONObject m=p.optJSONObject("metrics");
        String n=p.optString("stock_name","").trim();if(m!=null&&!m.optString("stock_name","").trim().isEmpty())n=m.optString("stock_name").trim();
        JSONObject turn=p.optJSONObject("turn");if(n.isEmpty()&&turn!=null)n=turn.optString("stock_name","").trim();
        return n;
    }
    private String stockName(String code,JSONObject p){
        if("DEMO".equals(code))return "模擬";
        String n=recordedName(p);if(!n.isEmpty())return n;
        String plain=code==null?"":code.split("\\.",2)[0];
        return localStockNames.getOrDefault(plain,"股名待核");
    }
    private String eventLabel(Event e){return e.symbol+" "+e.name+"｜"+e.kind+(e.relation.isEmpty()?"":" "+(e.relation.equals("CONFLICT")?"衝突":"震盪"))+"\n#"+e.id+" "+stamp(e.cut);}
    private static boolean reviewMatches(String scope,String stock){
        if(scope==null||scope.isEmpty())return true;
        if(stock==null||!scope.matches("[0-9]{4,6}(\\.TW|\\.TWO)?"))return false;
        if(scope.contains("."))return scope.equals(stock);
        return stock.equals(scope)||stock.equals(scope+".TW")||stock.equals(scope+".TWO");
    }
    private static int reviewPosition(List<Event> rows,long selected){
        if(selected<=0)return rows.isEmpty()?-1:0;
        for(int k=0;k<rows.size();k++)if(rows.get(k).id==selected)return k;
        return -1; // An explicit ID is never replaced by the newest unrelated record.
    }
    private void showEmptyReview(String stock,String note){
        ++lowerGeneration;if(lowerTask!=null)lowerTask.cancel(true);lowerBusy=false;lowerLastAttemptMs=0;lowerEventId=-1;lowerBars=new JSONArray();lowerLabel="尚無資料";
        event=null;cursor=null;symbol.setText(stock);stockTitle.setText(stock.isEmpty()?"":stock+"  "+stockName(stock,null));stockTitle.setVisibility(stock.isEmpty()?View.GONE:View.VISIBLE);
        info.setText(note);chart.resetViewport();chart.invalidate();
    }
    private void refresh(long selected)throws Exception{refresh(selected,null);}
    private void refresh(long selected,String manual)throws Exception{
        loadStockNames();
        loading=true;events.clear();visibleEvents.clear();ArrayList<String> names=new ArrayList<>();int pos=0;
        try(Cursor c=db.rawQuery("SELECT id,kind,symbol,event_ts,payload FROM events ORDER BY event_ts DESC,id DESC",null)){
            while(c.moveToNext()){Event e=new Event();e.id=c.getLong(0);e.kind=c.getString(1);e.symbol=c.getString(2);e.cut=c.getLong(3);e.original=new JSONObject(c.getString(4));e.name=stockName(e.symbol,e.original);
                events.add(e);}
        }
        Map<Long,Event> byId=new HashMap<>();for(Event e:events)byId.put(e.id,e);
        try(Cursor c=db.rawQuery("SELECT event_id,related_id,group_id,relation FROM turn_relations ORDER BY CASE relation WHEN 'CONFLICT' THEN 1 ELSE 0 END",null)){while(c.moveToNext()){for(long id:new long[]{c.getLong(0),c.getLong(1)}){Event e=byId.get(id);if(e!=null){e.group=c.getString(2);e.relation=c.getString(3);}}}}catch(Exception ignored){}
        events.sort((a,b)->{long ta=a.original.optJSONObject("metrics")==null?a.cut:a.original.optJSONObject("metrics").optLong("confirmed_ts",a.cut);long tb=b.original.optJSONObject("metrics")==null?b.cut:b.original.optJSONObject("metrics").optLong("confirmed_ts",b.cut);int c=Long.compare(tb,ta);if(c==0)c=a.symbol.compareTo(b.symbol);return c!=0?c:Long.compare(b.id,a.id);});
        for(Event e:events)if(reviewMatches(reviewScope,e.symbol))visibleEvents.add(e);
        pos=reviewPosition(visibleEvents,selected);
        boolean placeholder=manual!=null||pos<0;
        String placeholderText=manual!=null?"人工查圖｜"+manual+"（非警報）":selected>0?"指定紀錄 #"+selected+" 待核":reviewScope.isEmpty()?"尚無歷史紀錄":reviewScope+"｜尚無複盤紀錄";
        eventOffset=placeholder?1:0;
        if(placeholder){names.add(placeholderText);pos=0;}
        else for(Event e:visibleEvents)names.add(eventLabel(e));
        ArrayAdapter<String> a=new ArrayAdapter<String>(this,android.R.layout.simple_spinner_item,names){@Override public View getView(int p,View v,android.view.ViewGroup g){TextView t=(TextView)super.getView(p,v,g);t.setTextColor(WHITE);t.setTextSize(13);t.setSingleLine(false);t.setMaxLines(2);return t;}
            @Override public View getDropDownView(int p,View v,android.view.ViewGroup g){TextView t=(TextView)super.getDropDownView(p,v,g);t.setSingleLine(false);t.setMaxLines(2);t.setTextSize(15);return t;}};
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);selector.setAdapter(a);selector.setSelection(pos);selector.setEnabled(!placeholder);loading=false;
        if(manual!=null)showEmptyReview(manual,"人工查圖｜非警報｜不代表攻擊成立");
        else if(placeholder)showEmptyReview(reviewScope,selected>0?"指定事件不存在或股票不符｜不替換其他紀錄":reviewScope.isEmpty()?"尚無歷史｜輸入股票代號查詢": "此股尚無複盤紀錄｜點取樣/今日查詢");
        else select(visibleEvents.get(pos));
    }
    private void select(Event e){
        try(Cursor c=db.rawQuery("SELECT source,payload FROM checks WHERE event_id=? ORDER BY id DESC LIMIT 1",new String[]{Long.toString(e.id)})){
            e.external=null;e.source="";if(c.moveToFirst()){e.source=c.getString(0);e.external=new JSONObject(c.getString(1));}
            event=e;stockTitle.setText(e.symbol+"  "+e.name);stockTitle.setVisibility(View.VISIBLE);symbol.setText(e.kind.equals("DEMO")?"":e.symbol);cursor=null;chart.resetViewport();updateInfo();chart.invalidate();loadLower(e,false);
        }catch(Exception ex){showEmptyReview(e.symbol,"指定紀錄讀取失敗｜不替換其他股票");message("讀取失敗："+ex.getMessage());}
    }
    // One minute candle is live after it has closed, not an unfinished price guess.
    private static long expectedLowerEnd(Event e,long ts){
        if(e==null||"DEMO".equals(e.kind)||"REPLAY".equals(e.kind)||e.cut>ts||!day(e.cut).equals(day(ts)))return 0;
        ZonedDateTime z=dt(ts);int minute=z.getHour()*60+z.getMinute();
        // Allow a short post-close catch-up for the last completed candle; the ordinary historical route labels its source.
        if(z.getDayOfWeek().getValue()>5||minute<540||minute>=813)return 0;
        long op=open(day(ts)),expected=Math.min(op+270*60,((ts-5)/60)*60);
        return expected>=op+60?expected:0;
    }
    private static long latestLowerEnd(JSONArray bars){
        long last=0;for(JSONObject b:rows(bars))if(time(b)>0&&Double.isFinite(num(b,"c"))&&num(b,"c")>0)last=Math.max(last,time(b)+60);
        return last;
    }
    private static boolean lowerRefreshDue(Event e,long ts,long elapsed,boolean busy,JSONArray bars,long lastAttempt){
        long expected=expectedLowerEnd(e,ts);
        return expected>0&&!busy&&latestLowerEnd(bars)<expected&&elapsed-lastAttempt>=LOWER_RETRY_MS;
    }
    private static String lowerTime(JSONArray bars){long t=latestLowerEnd(bars);return t>0?dt(t).format(HM):"待核";}
    private void loadLower(Event e,boolean force){
        if(e==null||isFinishing()||isDestroyed())return;
        boolean same=lowerEventId==e.id;
        if(same&&(!force||lowerBusy))return; // Never queue overlapping requests for one selected stock.
        if(!same){
            ++lowerGeneration;if(lowerTask!=null)lowerTask.cancel(true);lowerBusy=false;
            lowerEventId=e.id;lowerBars=arr(e.external,"stock");lowerLastAttemptMs=0;
        }
        if(e.kind.equals("DEMO")||e.kind.equals("REPLAY")){
            lowerLabel=e.kind.equals("DEMO")?"模擬1分K":"回放1分K";chart.invalidate();return;
        }
        final long generation=++lowerGeneration;lowerBusy=true;lowerLastAttemptMs=SystemClock.elapsedRealtime();
        lowerLabel=lowerBars.length()>0?"更新中｜截至 "+lowerTime(lowerBars):"讀取1分K…";
        if(directionalEvent(e))updateInfo();
        chart.invalidate();
        final String sym=e.symbol,d=day(e.cut),source=ScoutPatrol.selectedSource(this);
        lowerTask=lowerWorker.submit(()->{
            if(generation!=lowerGeneration||Thread.currentThread().isInterrupted())return;
            JSONArray result=null;String label="";String error="";
            long t=now();ZonedDateTime z=dt(t);int minute=z.getHour()*60+z.getMinute();
            if(d.equals(day(t))&&z.getDayOfWeek().getValue()<=5&&minute>=540&&minute<810){
                try{
                    Feed feed=ScoutPatrol.captureLive(this,sym,source);
                    result=bands(slice(feed.bars,d,feed.received,60));
                    if(result.length()==0)throw new IOException("無已完成1分K");
                    long age=now()-time(result.getJSONObject(result.length()-1))-60;
                    if(age<0||age>120)throw new IOException("即時行情過期 "+age+"秒");
                    label="PChome 1分K｜"+source+"量";
                }catch(Exception ex){result=null;error=ex.getMessage();}
            }
            if(generation!=lowerGeneration||Thread.currentThread().isInterrupted())return;
            // Retry a transient cross-source mismatch once, without relaxing verification.
            if(result==null&&error!=null&&error.contains("PC_PRICE_DATE_UNVERIFIED")&&d.equals(day(now()))&&minute>=540&&minute<810){
                try{
                    Thread.sleep(1500);
                    if(generation!=lowerGeneration||Thread.currentThread().isInterrupted())return;
                    Feed feed=ScoutPatrol.captureLive(this,sym,source);
                    JSONArray retry=bands(slice(feed.bars,d,feed.received,60));
                    if(retry.length()==0)throw new IOException("無已完成1分K");
                    long age=now()-time(retry.getJSONObject(retry.length()-1))-60;
                    if(age<0||age>120)throw new IOException("即時行情過期 "+age+"秒");
                    result=retry;label="PChome 1分K｜"+source+"量";
                }catch(InterruptedException ex){Thread.currentThread().interrupt();return;}
                catch(Exception ex){error=ex.getMessage();}
            }
            if(result==null&&!(d.equals(day(t))&&z.getDayOfWeek().getValue()<=5&&minute>=540&&minute<810)){
                try{
                    Feed feed=fetch(sym,"1m");
                    result=slice(bands(feed.bars),d,feed.received,60);
                    if(result.length()==0)throw new IOException("指定交易日無1分K");
                    long age=now()-time(result.getJSONObject(result.length()-1))-60;
                    label="Yahoo 1分K"+(d.equals(day(now()))&&age>120?"｜延遲 "+Math.max(1,age/60)+"分":"｜歷史");
                }catch(Exception ex){result=null;error=ex.getMessage();}
            }
            final JSONArray data=result;final String title=label;final String fail=error;
            runOnUiThread(()->{
                if(isDestroyed()||isFinishing()||generation!=lowerGeneration||event==null||event.id!=e.id)return;
                lowerBusy=false;
                if(data!=null&&latestLowerEnd(data)>=latestLowerEnd(lowerBars)){lowerBars=data;lowerLabel=title+"｜截至 "+lowerTime(data);}
                else lowerLabel=lowerBars.length()>0?"截至 "+lowerTime(lowerBars)+"｜更新待核（保留）":"1分K待核｜點標題重試："+(fail==null||fail.isEmpty()?"來源暫無資料":fail);
                if(directionalEvent(event))updateInfo();
                chart.invalidate();
            });
        });
    }
    // Direction is a hypothesis frozen at detection, never inferred from later comparison bars.
    private static boolean directionalEvent(Event e){return e.kind.equals("TURN")||e.kind.equals("ATTACK");}
    private static String frozenTurnForecast(Event e){
        JSONObject m=e.original.optJSONObject("metrics");
        int direction=m==null?0:m.optInt("direction",0);
        if(direction==0)direction=e.original.optInt("direction",0);
        if(e.kind.equals("ATTACK"))return direction==1?"核驗偏多":direction==-1?"核驗偏空":"方向待核";
        if(ScoutRules.VERSION.equals(e.original.optString("rule_version")))return "拐點觀察｜未確認方向";
        return direction==1?"R6舊預估偏多（待驗）":direction==-1?"R6舊預估偏空（待驗）":"方向未判定";
    }
    // Price evidence uses completed frozen candles, not a simulated fill or a later quote.
    private static JSONObject research(Event e){
        if(e==null)return null;JSONObject m=e.original.optJSONObject("metrics");return m==null?null:m.optJSONObject("direction_research");
    }
    private static String dirText(int d){return d>0?"偏多":d<0?"偏空":"待核";}
    private static String researchLine(Event e){
        JSONObject r=research(e);if(r==null)return "";
        return "\n輔助研究"+dirText(r.optInt("research_direction"))+" "+r.optInt("score")+"/"+r.optInt("research_coverage",r.optInt("coverage"))+"｜BB "+r.optString("bb_state")+"｜長按詳情";
    }
    private static String researchNumber(JSONObject r,String key){double v=r.optDouble(key,Double.NaN);return Double.isFinite(v)?String.format(Locale.TAIWAN,"%+.3f",v):"待核";}
    private void showDirectionResearch(){
        JSONObject r=research(event);if(r==null){message("此事件尚無新版平行研究資料；原始歷史保持不變");return;}
        JSONObject fm=event.original.optJSONObject("metrics");String name=event.name;boolean newEvent=ScoutRules.VERSION.equals(event.original.optString("rule_version"));
        StringBuilder t=new StringBuilder(event.symbol+" "+name+"｜"+stamp(event.cut)+"\n"+frozenTurnForecast(event)+"｜"+(newEvent?"輔助研究 ":"平行研究 ")+dirText(r.optInt("research_direction"))+"\n"+r.optString("turn_shape")+"｜分數 "+r.optInt("score")+"｜資料覆蓋 "+r.optInt("research_coverage",r.optInt("coverage"))+"/100\n");
        String[][] fields={{"3分價格/ATR","price_move3_atr"},{"5分價格/ATR","price_move5_atr"},{"上軌斜率","bb_upper_slope"},{"中軌斜率","bb_mid_slope"},{"下軌斜率","bb_lower_slope"},{"上軌斜率變化","bb_upper_slope_change"},{"中軌斜率變化","bb_mid_slope_change"},{"下軌斜率變化","bb_lower_slope_change"},{"五檔失衡%（報價時）","dom_imbalance_pct"},{"帶寬%","bb_width_pct"},{"帶寬變化pp","bb_width_change_pp"},{"%B","percent_b"},{"%B變化","percent_b_change"},{"大盤5分pp","market_move5_pp"},{"大盤拐角","market_angle"},{"RS位置pp","rs_level_pp"},{"RS變化pp","delta_rs5_pp"},{"大盤成交額（億）","market_amount_yi"},{"累計成交額（億）","market_cumulative_yi"},{"大盤額比","market_amount_ratio"},{"個股VA5","stock_va5"}};
        for(String[] f:fields)t.append(f[0]).append("：").append(researchNumber(r,f[1])).append('\n');
        t.append("布林：").append(r.optString("bb_state")).append("\n\n固定時間驗證（首個達標完整1分收盤；非成交報酬）\n");
        JSONObject base=null;for(JSONObject b:rows(arr(event.original,"stock")))if(time(b)+60<=event.cut&&(base==null||time(b)>time(base)))base=b;
        double p=eventReference(event,base);
        JSONArray verify=lowerEventId==event.id?lowerBars:arr(event.external,"stock");
        for(int n:ScoutRules.VERIFY_MINUTES){
            long target=ScoutRules.verifyEnd(event.cut,n);JSONObject hit=null;
            for(JSONObject b:rows(verify))if(time(b)+60==target&&target<=now()&&day(time(b)).equals(day(event.cut)))hit=b;
            t.append(n).append("分 ");
            if(hit==null||!Double.isFinite(p)||p<=0)t.append("待核");
            else{double change=(num(hit,"c")/p-1)*100;int old=event.kind.equals("ATTACK")?event.original.optInt("direction"):newEvent?0:r.optInt("legacy_direction"),next=r.optInt("research_direction");t.append(old==0?"原始 待核｜研究 ":String.format(Locale.TAIWAN,"原始 %+.2f%%｜研究 ",old*change));t.append(next==0?"待核":String.format(Locale.TAIWAN,"%+.2f%%",next*change));}
            t.append('\n');
        }
        t.append("\n原始凍結證據：\n").append(fm==null?"待核":fm.toString());
        TextView body=label(t.toString(),14);body.setPadding(dp(12),dp(8),dp(12),dp(8));body.setBackgroundColor(0xff171717);ScrollView scroll=new ScrollView(this);scroll.addView(body);body.setTextIsSelectable(true);new android.app.AlertDialog.Builder(this).setTitle("MSO-V 方向研究").setView(scroll).setNeutralButton("複製證據",(dialog,which)->copyText("MSO-V",t.toString(),"已複製完整證據")).setPositiveButton("關閉",null).show();
    }
    private static double eventReference(Event e,JSONObject base){JSONObject m=e.original.optJSONObject("metrics");double p=m==null?Double.NaN:m.optDouble("reference_price",Double.NaN);return Double.isFinite(p)&&p>0?p:base==null?Double.NaN:num(base,"c");}
    private String turnPriceEvidence(Event e){
        JSONObject base=null;
        for(JSONObject b:rows(arr(e.original,"stock")))if(time(b)+60<=e.cut&&Double.isFinite(num(b,"c"))&&num(b,"c")>0&&(base==null||time(b)>time(base)))base=b;
        if(base==null)return "\n預估基準價待核";
        double p=eventReference(e,base);
        JSONObject frozen=e.original.optJSONObject("metrics");long priceTs=frozen==null?0:frozen.optLong("reference_price_ts",0);
        String out="\n"+(priceTs>0&&priceTs<=e.cut&&day(priceTs).equals(day(e.cut))?dt(priceTs).format(HMS)+" 成交基準 ":dt(e.cut).format(HMS)+" 基準 ")+price(p)+"｜2張價金 "+String.format(Locale.TAIWAN,"%,.0f",p*2000);
        JSONArray verify=lowerEventId==e.id?lowerBars:arr(e.external,"stock");
        JSONObject m=e.original.optJSONObject("metrics");int dir=m==null?0:m.optInt("direction",0);if(dir==0)dir=e.original.optInt("direction",0);
        // Exclude the candle containing the alert: its intraminute extremes may predate detection.
        long first=((e.cut+59)/60)*60,cutoff=now();
        TreeMap<Long,JSONObject> observed=new TreeMap<>();
        for(JSONObject b:rows(verify)){
            long t=time(b);double c=num(b,"c");
            if(t>=first&&t%60==0&&t+60<=cutoff&&day(t).equals(day(e.cut))&&Double.isFinite(c)&&c>0)observed.put(t,b);
        }
        if(observed.isEmpty())return out+"\n後續價格待核";
        JSONObject last=observed.lastEntry().getValue();long asOf=time(last)+60,elapsed=asOf-e.cut;
        double q=num(last,"c"),delta=q-p;
        out+="\n"+dt(asOf).format(HMS)+" 驗 "+price(q)+"｜"+String.format(Locale.TAIWAN,"%+.2f (%+.2f%%)",delta,100*delta/p)+"｜"+elapsed/60+"分"+elapsed%60+"秒";
        if(dir!=1&&dir!=-1)return out;
        out+="\n2張方向毛差 "+String.format(Locale.TAIWAN,"%+,.0f",dir*delta*2000)+"元（未扣費）";
        double mfe=0,mae=0;int extremes=0;
        for(JSONObject b:observed.values()){
            double h=num(b,"h"),l=num(b,"l"),c=num(b,"c");
            if(!Double.isFinite(h)||!Double.isFinite(l)||l<=0||l>c||c>h)continue;
            double favorable=dir==1?h-p:p-l,adverse=dir==1?l-p:p-h;
            mfe=Math.max(mfe,favorable);mae=Math.min(mae,adverse);extremes++;
        }
        if(extremes==0)return out+"\n有利／不利價差待核";
        long expected=(asOf-first)/60;
        out+="\n最大有利 "+String.format(Locale.TAIWAN,"%+.2f",mfe)+"｜不利 "+String.format(Locale.TAIWAN,"%+.2f",mae)+"元"+(extremes<expected?"（缺K）":"");
        return out;
    }
    private String eventTimes(Event e){
        JSONObject m=e.original.optJSONObject("metrics");if(m==null)return "";
        long pivot=m.optLong("pivot_ts",0),confirmed=m.optLong("confirmed_ts",e.cut);
        if(e.kind.equals("ATTACK")){
            long seed=m.optLong("seed_id",-1);
            if(pivot<=0&&seed>0)for(Event old:events)if(old.id==seed&&old.symbol.equals(e.symbol)&&old.kind.equals("TURN")){
                JSONObject sm=old.original.optJSONObject("metrics");if(sm!=null)pivot=sm.optLong("pivot_ts",0);break;
            }
            String trigger="DOM_WATCH".equals(m.optString("trigger_route"))?"五檔入池":pivot>0&&day(pivot).equals(day(e.cut))&&pivot<=e.cut?"種子拐點 "+dt(pivot).format(HMS):"種子拐點待核";
            return "\n"+trigger+"｜確認 "+dt(confirmed>0?confirmed:e.cut).format(HMS);
        }
        return "\n拐點 "+(pivot>0&&day(pivot).equals(day(e.cut))&&pivot<=e.cut?dt(pivot).format(HMS):"待核")+"｜拐點成立 "+dt(confirmed>0?confirmed:e.cut).format(HMS);
    }
    private String eventAngle(Event e,JSONObject m){
        double a=m.optDouble("turn_angle",m.optDouble("stock_angle",Double.NaN));
        return (e.kind.equals("ATTACK")?"｜種子角 ":"｜個股角 ")+(Double.isFinite(a)?String.format(Locale.TAIWAN,"%+.1f°",a):"待核");
    }
    // The manual price must come only from the frozen original quote, never from later verification or yesterday close.
    private static JSONObject manualQuote(Event e){
        if(e==null||!"MANUAL".equals(e.kind))return null;
        JSONObject q=e.original.optJSONObject("trade_evidence");if(q==null)return null;
        double price=q.optDouble("quote_price",Double.NaN);long ts=q.optLong("quote_ts"),received=q.optLong("quote_received_ts");
        String precision=q.optString("quote_time_precision");
        if(!Double.isFinite(price)||price<=0||ts<=0||received<ts||received>e.cut||received-ts>120||!day(ts).equals(day(e.cut)))return null;
        if(!"SECOND".equals(precision)&&!"MINUTE".equals(precision))return null;
        if(!("https://tw.stock.yahoo.com/quote/"+e.symbol).equals(q.optString("quote_source")))return null;
        return q;
    }
    private static String manualQuoteLine(Event e){
        JSONObject q=manualQuote(e);
        if(q!=null){long ts=q.optLong("quote_ts");boolean second="SECOND".equals(q.optString("quote_time_precision"));
            return "取樣報價 "+price(q.optDouble("quote_price"))+" 元｜"+dt(ts).format(second?HMS:HM)+(second?"":"（僅分）")+(e.cut-ts>120?"｜報價較舊":"");}
        JSONObject last=null;for(JSONObject b:rows(arr(e.original,"stock")))if(time(b)+60<=e.cut&&day(time(b)).equals(day(e.cut))&&Double.isFinite(num(b,"c"))&&num(b,"c")>0&&(last==null||time(b)>time(last)))last=b;
        return "取樣報價未記錄"+(last==null?"":"\n"+dt(time(last)+60).format(HM)+" 完整1分K收 "+price(num(last,"c"))+" 元（非取樣價）");
    }
    private void updateInfo(){
        if(event==null)return;
        JSONArray original=arr(event.original,"stock");String title=event.kind.equals("DEMO")?"純模擬":event.kind.equals("REPLAY")?"事後回放｜非當時警報":event.kind.startsWith("L")?"Scout "+event.kind+"｜原始警報":directionalEvent(event)?frozenTurnForecast(event):"人工取樣｜非警報";
        if(event.external==null){JSONObject metrics=event.original.optJSONObject("metrics");if(directionalEvent(event)&&metrics!=null){info.setText(title+eventAngle(event,metrics)+eventTimes(event)+turnPriceEvidence(event)+researchLine(event));return;}if(metrics!=null&&"DOM_WATCH".equals(metrics.optString("route"))){info.setText(title+"｜五檔提前偵察\n三次複查證據已保存｜原始K線未取得，不補畫");return;}long age=original.length()==0?0:event.cut-time(original.optJSONObject(original.length()-1))-60;if("MANUAL".equals(event.kind))info.setText(title+"｜K落後 "+age+"秒"+(age>120?"｜過期":"")+"\n"+manualQuoteLine(event));else info.setText(title+"｜待核\n取樣落後 "+age+" 秒"+(age>120?"｜過期":""));return;}
        HashMap<Long,JSONObject> lookup=new HashMap<>();for(JSONObject b:rows(arr(event.external,"stock")))lookup.put(time(b),b);
        int same=0,diff=0,missing=0,vol=0;double ref=Double.NaN;
        for(JSONObject b:rows(original)){if(time(b)+60>event.cut)continue;ref=num(b,"c");JSONObject c=lookup.get(time(b));if(c==null){missing++;continue;}boolean ok=true;for(String k:new String[]{"o","h","l","c"})if(Math.abs(num(b,k)-num(c,k))>0.0001)ok=false;if(ok)same++;else diff++;if(Double.isFinite(num(b,"v"))&&Double.isFinite(num(c,"v"))&&num(b,"v")!=num(c,"v"))vol++;}
        StringBuilder out=new StringBuilder(title+"｜"+event.source+"\n");
        if("MANUAL".equals(event.kind))out.append(manualQuoteLine(event)).append("\n");
        out.append("OHLC 同").append(same).append(" 異").append(diff).append(" 缺").append(missing).append("｜量差").append(vol).append("\n");
        JSONObject em=event.original.optJSONObject("metrics");if(em!=null&&em.optDouble("reference_price",0)>0)ref=em.optDouble("reference_price");
        if("MANUAL".equals(event.kind)){JSONObject q=manualQuote(event);ref=q==null?Double.NaN:q.optDouble("quote_price",Double.NaN);}
        for(int n:ScoutRules.VERIFY_MINUTES){long end=ScoutRules.verifyEnd(event.cut,n);JSONObject b=lookup.get(end-60);out.append(n).append("分 ").append(b!=null&&end<=now()&&day(time(b)).equals(day(event.cut))&&Double.isFinite(ref)&&ref>0?String.format(Locale.TAIWAN,"%+.2f%%",(num(b,"c")/ref-1)*100):"待").append("  ");}
        if(directionalEvent(event))out.append(eventTimes(event)).append(turnPriceEvidence(event)).append(researchLine(event));
        info.setText(out);
    }
    private void run(Work task){
        if(busy||db==null){message("已有查詢或資料庫未就緒");return;}busy=true;message("查詢行情中…");
        worker.submit(()->{try{Result a=task.run();runOnUiThread(()->{if(isDestroyed()||isFinishing())return;busy=false;try{save(a);}catch(Exception e){message("保存失敗："+e.getMessage());}});}catch(Exception ex){runOnUiThread(()->{if(isDestroyed()||isFinishing())return;busy=false;message("待核："+ex.getMessage());});}});
    }
    private void save(Result a)throws Exception{
        long id=a.id;db.beginTransaction();
        try{
            if(a.original!=null){ContentValues v=new ContentValues();v.put("kind",a.kind);v.put("symbol",a.symbol);v.put("event_ts",a.cut);v.put("created_ts",now());v.put("payload",a.original.toString());id=db.insertOrThrow("events",null,v);}
            if(a.external!=null){ContentValues v=new ContentValues();v.put("event_id",id);v.put("created_ts",now());v.put("source",a.source);v.put("payload",a.external.toString());db.insertOrThrow("checks",null,v);}
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        if(a.original!=null&&!reviewScope.isEmpty())reviewScope="DEMO".equals(a.kind)?"":a.symbol;
        refresh(a.original==null&&event!=null?event.id:id);message(a.message);
    }
    private String input(){try{String raw=symbol.getText().toString().trim();if(!reviewScope.isEmpty()&&reviewScope.equals(raw)&&raw.matches("[0-9]{4,6}"))throw new IllegalArgumentException("市場別待核，請補上市.TW／上櫃.TWO");return normalized(raw);}catch(Exception e){message(e.getMessage());return null;}}
    private void captureOrToday(){
        ZonedDateTime z=dt(now());int minute=z.getHour()*60+z.getMinute();
        if(z.getDayOfWeek().getValue()<=5&&minute>=540&&minute<810)capture();else todayReplay();
    }
    private void todayReplay(){
        String sym=input();if(sym==null)return;
        final String d=day(now());
        run(()->{Feed s=fetch(sym,"1m"),m=null;String error="";
            JSONArray stock=slice(bands(s.bars),d,s.received,60);
            if(stock.length()==0)throw new IOException(d+" 無已完成1分K；休市或來源缺資料，請用前日回放");
            try{m=fetch(sym.endsWith(".TWO")?"^TWOII":"^TWII","5m");}catch(Exception ex){error=ex.getMessage();}
            long cut=Math.min(s.received,open(d)+270*60);
            JSONArray market=m==null?new JSONArray():slice(m.bars,d,cut,300);
            Result a=new Result();a.kind="REPLAY";a.symbol=sym;a.cut=cut;
            a.original=payload(stock,market,s,m,d,"Yahoo retrospective today").put("market_error",error);
            a.external=payload(stock,market,s,m,d,"Yahoo retrospective today");a.source="Yahoo 個股 / MIS 大盤 今日回放";
            a.message="今日真實行情｜事後回放，非盤中警報"+(market.length()==0?"｜大盤待核":"");return a;});
        whole=true;
    }
    private void capture(){
        String sym=input();if(sym==null)return;
        final String source=ScoutPatrol.selectedSource(this);
        run(()->{Feed m=null;String error="";try{m=fetch(sym.endsWith(".TWO")?"^TWOII":"^TWII","5m");}catch(Exception ex){error=ex.getMessage();}Feed s=ScoutPatrol.captureLive(this,sym,source);long cut=now();String d=day(cut);
            JSONArray stock=slice(bands(s.bars),d,s.received,60);
            if(stock.length()==0)throw new IOException("今日尚無完整1分K");
            long age=cut-time(stock.getJSONObject(stock.length()-1))-60;
            if(age<0||age>120)throw new IOException("即時取樣過期 "+age+" 秒，未保存為新事件");
            JSONArray market=m==null?new JSONArray():slice(m.bars,d,Math.min(m.received,cut),300);
            // If the independently requested market feed arrived later, do not call it original evidence.
            if(m!=null&&m.received>cut){market=new JSONArray();error="大盤收到時間晚於個股凍結";m=null;}
            Result a=new Result();a.kind="MANUAL";a.symbol=sym;a.cut=cut;a.original=payload(stock,market,s,m,d,"PChome K / "+source+"成交量").put("market_error",error).put("baseline",s.evidence.getDouble("quote_ref"));a.message="即時人工取樣已凍結｜非警報"+(market.length()==0?"｜大盤待補":"")+"｜量 "+s.evidence.optInt("volume_ready_bars")+"/"+stock.length()+"根已核";return a;});
    }
    private void replay(){
        String sym=input();if(sym==null)return;
        run(()->{Feed m=fetchYahoo(sym.endsWith(".TWO")?"^TWOII":"^TWII","5m"),s=fetch(sym,"1m");TreeSet<String> dates=new TreeSet<>();for(JSONObject b:rows(m.bars))if(day(time(b)).compareTo(day(m.received))<0)dates.add(day(time(b)));if(dates.isEmpty())throw new IOException("沒有前一交易日");
            String d=dates.last();long cut=open(d)+1110;JSONArray all=bands(s.bars),original=slice(all,d,cut,60),market=slice(m.bars,d,cut,300);
            if(original.length()==0||market.length()==0)throw new IOException("前日資料不足");
            Result a=new Result();a.kind="REPLAY";a.symbol=sym;a.cut=cut;a.original=payload(original,market,s,m,d,"Yahoo retrospective");a.external=payload(slice(all,d,s.received,60),slice(m.bars,d,m.received,300),s,m,d,"Yahoo replay");a.source="Yahoo replay";a.message="前日真實分K回放｜事後重建，不是當時警報";return a;});
    }
    private void verify(){
        if(event==null){captureOrToday();return;}if(event.kind.equals("DEMO")){message("模擬不能用真實行情核實");return;}
        final long id=event.id;final String d=day(event.cut),sym=event.symbol;
        if(LocalDate.parse(d).isBefore(dt(now()).toLocalDate().minusDays(7))){message("超出近期查詢範圍，保留已存資料");return;}
        run(()->{String ix=sym.endsWith(".TWO")?"^TWOII":"^TWII";Feed m=d.equals(day(now()))?fetch(ix,"5m"):fetchYahoo(ix,"5m");TreeSet<String> dates=new TreeSet<>();for(JSONObject b:rows(m.bars))dates.add(day(time(b)));while(dates.size()>2)dates.pollFirst();if(!dates.contains(d))throw new IOException("不在最近兩個大盤交易日");
            ZonedDateTime local=dt(now());int mm=local.getHour()*60+local.getMinute();boolean live=d.equals(day(now()))&&local.getDayOfWeek().getValue()<=5&&mm>=540&&mm<810;Feed s=live?ScoutPatrol.captureLive(this,sym,ScoutPatrol.selectedSource(this)):fetch(sym,"1m");JSONArray stock=slice(bands(s.bars),d,s.received,60),market=slice(m.bars,d,m.received,300);if(stock.length()==0||market.length()==0)throw new IOException("指定日期資料不足");
            Result a=new Result();a.id=id;a.source=live?"PChome 個股 / MIS 大盤":d.equals(day(now()))?"Yahoo 個股 / MIS 大盤":"Yahoo 歷史";a.external=payload(stock,market,s,m,d,a.source);a.message="同源重查另存｜原始資料不變｜未來K線不混入上圖";return a;});
    }
    private void demo(){
        if(busy||db==null)return;
        try{ZonedDateTime z=dt(now()).withHour(9).withMinute(0).withSecond(0).withNano(0);while(z.getDayOfWeek().getValue()>5||z.toEpochSecond()+3600>now())z=z.minusDays(1);
            long op=z.toEpochSecond(),cut=op+1110;String d=day(op);JSONArray all=new JSONArray(),market=new JSONArray();long prev=op-86400+4*3600;
            for(int i=-25;i<45;i++){double c=60+(i<12?-i*.14:-1.68+(i-12)*.23)+.1*Math.sin(i*1.9),o=c+.11*Math.cos(i);all.put(bar(i<0?prev+(i+25)*60:op+i*60,o,Math.max(o,c)+.13,Math.min(o,c)-.13,c,1000*Math.max(1,40+i*5+(i%3)*13)));}
            for(int i=0;i<9;i++){double c=23000-Math.abs(i-2)*18;market.put(bar(op+i*300,c,c+10,c-10,c,0));}all=bands(all);
            Result a=new Result();a.kind="DEMO";a.symbol="DEMO";a.cut=cut;a.source="DEMO";a.original=payload(slice(all,d,cut,60),slice(market,d,cut,300),null,null,d,"DEMO").put("baseline",60).put("market_baseline",23000);a.external=payload(slice(all,d,op+270*60,60),market,null,null,d,"DEMO");a.message="純模擬｜非真實行情或警報";save(a);
        }catch(Exception e){message("模擬失敗："+e.getMessage());}
    }

    private void confirmedStats(){
        int n=0;int[] win=new int[ScoutRules.VERIFY_MINUTES.length],loss=win.clone(),flat=win.clone(),pending=win.clone();
        for(Event e:events){
            if(!"ATTACK".equals(e.kind)||!day(e.cut).equals(day(now())))continue;
            JSONObject m=e.original.optJSONObject("metrics");if(m==null||!"ATTACK_CONFIRMED".equals(m.optString("route")))continue;
            int dir=m.optInt("direction");double ref=m.optDouble("reference_price",Double.NaN);
            if((dir!=1&&dir!=-1)||!Double.isFinite(ref)||ref<=0)continue;n++;
            JSONArray later=new JSONArray();
            try(Cursor c=db.rawQuery("SELECT payload FROM checks WHERE event_id=? ORDER BY id DESC LIMIT 1",new String[]{Long.toString(e.id)})){if(c.moveToFirst())later=arr(new JSONObject(c.getString(0)),"stock");}catch(Exception ignored){}
            for(int i=0;i<ScoutRules.VERIFY_MINUTES.length;i++){
                long target=ScoutRules.verifyEnd(e.cut,ScoutRules.VERIFY_MINUTES[i]);JSONObject hit=null;
                for(JSONObject b:rows(later))if(time(b)+60==target&&day(time(b)).equals(day(e.cut))&&target<=now()&&Double.isFinite(num(b,"c"))&&num(b,"c")>0)hit=b;
                if(hit==null){pending[i]++;continue;}int sign=ScoutRules.priceDirection(ref,num(hit,"c"))*dir;
                if(sign>0)win[i]++;else if(sign<0)loss[i]++;else flat[i]++;
            }
        }
        StringBuilder out=new StringBuilder("今日 ATTACK_CONFIRMED "+n+"筆｜TURN／震盪／PENDING 排除\n以凍結基準價比較後續完整1分收盤；非成交損益。未保存核實行情列待核。\n\n");
        for(int i=0;i<win.length;i++){int checked=win[i]+loss[i]+flat[i];out.append(ScoutRules.VERIFY_MINUTES[i]).append("分｜對 ").append(win[i]).append(" 錯 ").append(loss[i]).append(" 平 ").append(flat[i]).append(" 待核 ").append(pending[i]).append("｜勝率 ").append(checked==0?"待核":String.format(Locale.TAIWAN,"%.1f%%",100.0*win[i]/checked)).append('\n');}
        String report=out.toString();TextView v=label(report,14);v.setPadding(dp(12),dp(8),dp(12),dp(8));v.setTextIsSelectable(true);
        new android.app.AlertDialog.Builder(this).setTitle("確認事件方向驗證").setView(v).setNeutralButton("複製",(dlg,which)->copyText("確認統計",report,"已複製")).setPositiveButton("關閉",null).show();
    }
    private void audit(){
        if(db==null)return;loadStockNames();StringBuilder out=new StringBuilder();
        try(Cursor c=db.rawQuery("SELECT started_ts,finished_ts,payload FROM patrol_audit WHERE payload NOT LIKE '%\"type\":\"ATTACK_SAMPLE\"%' ORDER BY id DESC LIMIT 3",null)){
            while(c.moveToNext()){JSONObject a=new JSONObject(c.getString(2));out.append(stamp(c.getLong(0))).append(" ～ ").append(dt(c.getLong(1)).format(HMS)).append('\n');
                if("ATTACK_EXIT".equals(a.optString("type")))out.append("攻擊層退出｜成交量 ").append(a.optString("volume_source","未記錄")).append('\n');else {out.append("龍頭 ").append(a.optInt("total")).append("｜有效 ").append(a.optInt("valid")).append("｜達量 ").append(a.optInt("qualified")).append("｜精查 ").append(a.optInt("analysed")).append('\n');
                out.append("成交量 ").append(a.optString("volume_source","舊版")).append("｜1分K ").append(a.optInt("stock_ready")).append("｜新拐點 ").append(a.optInt("turn_count")).append('\n');if(a.has("attack_pending"))out.append("攻擊觀察 ").append(a.optInt("attack_pending")).append("｜已確認 ").append(a.optInt("attack_confirmed")).append("｜震盪群組 ").append(a.optInt("oscillation_groups")).append("｜衝突群組 ").append(a.optInt("conflict_groups")).append('\n');if(a.has("market_context_errors"))out.append("大盤背景待核 ").append(a.optJSONObject("market_context_errors")).append('\n');if(a.has("failure_counts"))out.append("資料失敗統計 ").append(a.optJSONObject("failure_counts")).append('\n');if(a.has("market_errors"))out.append("大盤來源待核 ").append(a.optJSONObject("market_errors")).append('\n');}
                for(JSONObject item:rows(a.optJSONArray("decisions")==null?new JSONArray():a.optJSONArray("decisions"))){
                    out.append(item.optString("symbol")).append(" ").append(stockName(item.optString("symbol"),item)).append("  ").append(item.has("lots")?item.optLong("lots")+"張  ":"").append(item.optString("reason"));
                    JSONObject turn=item.optJSONObject("turn");if(turn!=null)out.append("｜個股拐角 ").append(String.format(Locale.TAIWAN,"%+.1f°",turn.optDouble("turn_angle",turn.optDouble("stock_angle",Double.NaN)))).append(item.optBoolean("turn_saved")?" 已存":" 已記錄");
                    if(item.has("turns"))out.append("｜完整拐點 ").append(item.optJSONArray("turns"));
                    if(item.has("metrics"))out.append("｜證據 ").append(item.optJSONObject("metrics"));
                    out.append('\n');
                }
                out.append('\n');
            }
            if(out.length()==0)out.append("本機尚無已保存巡邏紀錄。若曾卸載或清除App資料，舊紀錄可能已遺失。盤後仍可輸入股票代號查今日行情。");
        }catch(Exception e){out.append("尚無巡邏紀錄：").append(e.getMessage());}
        final String report=out.toString();
        TextView t=label(report,14);t.setPadding(dp(12),dp(8),dp(12),dp(8));t.setTextColor(0xffeeeeee);t.setBackgroundColor(0xff171717);t.setTextIsSelectable(true);ScrollView scroll=new ScrollView(this);scroll.addView(t);
        android.app.AlertDialog dialog=new android.app.AlertDialog.Builder(this).setTitle("最近3輪｜逐檔判定").setView(scroll).setNeutralButton("複製全部",null).setPositiveButton("關閉",null).create();
        dialog.show();
        dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->copyText("當沖偵察機｜最近3輪巡邏",report,"已複製最近3輪完整紀錄"));
    }
    private boolean copyText(String label,String value,String notice){
        try{
            android.content.ClipboardManager cb=(android.content.ClipboardManager)getSystemService(Context.CLIPBOARD_SERVICE);
            if(cb==null)throw new IllegalStateException("clipboard unavailable");
            cb.setPrimaryClip(ClipData.newPlainText(label,value));
            Toast.makeText(this,notice,Toast.LENGTH_SHORT).show();return true;
        }catch(Exception ex){Toast.makeText(this,"複製失敗",Toast.LENGTH_SHORT).show();return false;}
    }
    // Foreground activity owns clipboard handoff. No undocumented stock intent or order automation.
    private void offerMtk(String requested){
        if(requested==null||!requested.matches("[0-9]{4,6}\\.(TW|TWO)"))return;
        final String code=requested.split("\\.",2)[0];
        new android.app.AlertDialog.Builder(this).setTitle("三竹個股交接｜"+code)
            .setMessage("目前未驗證三竹個股直達協定。複製純股票代號後可開啟三竹，在個股搜尋欄貼上；請自行核對股票與下單。")
            .setNeutralButton("只複製代號",(d,w)->copyText("股票代號",code,"已複製 "+code))
            .setNegativeButton("取消",null)
            .setPositiveButton("複製並開啟",(d,w)->{
                if(!copyText("股票代號",code,"已複製 "+code+"，請在三竹貼上搜尋"))return;
                try{
                    Intent launch=getPackageManager().getLaunchIntentForPackage("com.mtk");
                    if(launch==null){Toast.makeText(this,"未找到三竹股市；代號已複製",Toast.LENGTH_LONG).show();return;}
                    startActivity(launch);
                }catch(Exception ex){Toast.makeText(this,"三竹開啟失敗；代號已複製",Toast.LENGTH_LONG).show();}
            }).show();
    }
    private static String csv(String s){return "\""+s.replace("\"","\"\"")+"\"";}
    private void export(){
        if(event==null){message("先選歷史");return;}
        StringBuilder b=new StringBuilder("\ufeffevent_id,kind,symbol,stock_name,event_time,dataset,source,source_url,fetched_time,bar_time,open,high,low,close,volume_raw,stock_lots_estimate,bb_mid,bb_upper,bb_lower,volume_source,volume_verified,pchome_raw_qty,market_node_time,market_amount_yi,market_cumulative_yi,direction_research_json,manual_quote_price,manual_quote_time,manual_quote_precision,manual_quote_received_time,manual_quote_source\n");
        JSONObject frozenManualQuote=manualQuote(event);
        for(int i=0;i<2;i++){JSONObject p=i==0?event.original:event.external;if(p==null)continue;
            for(String series:new String[]{"stock","market"})for(JSONObject x:rows(arr(p,series))){
                b.append(event.id).append(',').append(csv(event.kind)).append(',').append(csv(event.symbol)).append(',').append(csv(event.name)).append(',').append(csv(stamp(event.cut))).append(',').append(csv((i==0?"original":"external")+"_"+series)).append(',').append(csv(p.optString("source",i==0?event.kind:event.source))).append(',').append(csv(p.optString(series.equals("stock")?"source_url":"market_url"))).append(',').append(csv(stamp(p.optLong(series.equals("stock")?"fetched_ts":"market_fetched_ts",event.cut)))).append(',').append(csv(stamp(time(x))));
                for(String k:new String[]{"o","h","l","c","v"})b.append(',').append(x.optString(k,""));b.append(',').append(series.equals("stock")&&Double.isFinite(num(x,"v"))?Double.toString(num(x,"v")/1000):"");for(String k:new String[]{"mid","upper","lower"})b.append(',').append(x.optString(k,""));b.append(',').append(csv(x.optString("volume_source",p.optString("source","")))).append(',').append(x.optString("volume_verified","")).append(',').append(x.optString("pchome_raw_qty",""));b.append(',').append(x.has("market_node_ts")?csv(stamp(x.optLong("market_node_ts"))):"").append(',').append(x.optString("market_amount_yi","")).append(',').append(x.optString("market_cumulative_yi",""));JSONObject rr=research(event);b.append(',').append(i==0&&series.equals("stock")&&rr!=null&&time(x)+60==rr.optLong("feature_end_ts")?csv(rr.toString()):"");
                if(frozenManualQuote==null)b.append(",,,,,");else b.append(',').append(frozenManualQuote.optDouble("quote_price")).append(',').append(csv(stamp(frozenManualQuote.optLong("quote_ts")))).append(',').append(csv(frozenManualQuote.optString("quote_time_precision"))).append(',').append(csv(stamp(frozenManualQuote.optLong("quote_received_ts")))).append(',').append(csv(frozenManualQuote.optString("quote_source")));
                b.append('\n');
            }}
        pendingCsv=b.toString().getBytes(StandardCharsets.UTF_8);pendingName="event_"+event.id+"_"+event.symbol+"_"+event.name.replaceAll("[^\\p{L}\\p{N}._-]","_")+".csv";Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/csv").putExtra(Intent.EXTRA_TITLE,pendingName);try{startActivityForResult(i,EXPORT);}catch(Exception e){pendingCsv=null;message("無法開啟匯出選擇器");}
    }
    @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);if(request!=EXPORT)return;try{if(result==RESULT_OK&&data!=null&&pendingCsv!=null){try(OutputStream out=getContentResolver().openOutputStream(data.getData(),"wt")){if(out==null)throw new IOException("無法寫入");out.write(pendingCsv);}message("已匯出 "+pendingName);}}catch(Exception e){message("匯出失敗："+e.getMessage());}finally{pendingCsv=null;}}
    @Override protected void onResume(){super.onResume();ScoutService.setDashboardVisible(true);lowerVisible=true;lowerHandler.removeCallbacks(lowerPoll);lowerHandler.post(lowerPoll);}
    @Override protected void onPause(){lowerVisible=false;lowerHandler.removeCallbacks(lowerPoll);ScoutService.setDashboardVisible(false);super.onPause();}
    @Override protected void onDestroy(){lowerVisible=false;lowerHandler.removeCallbacks(lowerPoll);lowerGeneration++;if(lowerTask!=null)lowerTask.cancel(true);lowerWorker.shutdownNow();worker.shutdownNow();if(db!=null)db.close();super.onDestroy();}
    private final class Chart extends View{
        private long lowerStart,lowerEnd;
        private long viewStart=-1,viewSpan=1800;
        private float downX,downY,lastTouchX,pinchDistance,pinchFocus;
        private double panStart;
        private boolean dragged,pinching,hadPinch,headerTap;
        private int pointerId=-1;
        void resetViewport(){viewStart=-1;}
        private void setWindow(double first,long span){long op=open(day(event.cut));viewSpan=Math.max(300,Math.min(16200,span));viewStart=Math.max(op,Math.min(op+16200-viewSpan,Math.round(first/60.0)*60));whole=viewSpan==16200;invalidate();}
        private float fraction(float px){return Math.max(0,Math.min(1,(px-left)/Math.max(1,right-left)));}
        private void selectCursor(float px){cursor=((start+Math.round(fraction(px)*(end-start)))/60)*60;invalidate();}
        final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);long start,end;float left,right;
        Chart(){super(HistoryActivity.this);setLayerType(View.LAYER_TYPE_SOFTWARE,null);}
        private float x(long t){return left+(right-left)*(t-start)/(float)Math.max(60,end-start);}
        private float y(double v,double lo,double hi,float top,float bottom){return bottom-(float)((v-lo)/(hi-lo))*(bottom-top);}
        private void line(Canvas c,float x,float y,float xx,float yy,int color,float width){p.setColor(color);p.setStrokeWidth(dp(width));c.drawLine(x,y,xx,yy,p);}
        private void text(Canvas c,String t,float x,float y,int color,int size){p.setColor(color);p.setTextSize(dp(size));c.drawText(t,x,y,p);}
        private void rect(Canvas c,float l,float t,float r,float b,int color){p.setColor(color);c.drawRect(l,t,r,b,p);}
        @Override protected void onDraw(Canvas c){super.onDraw(c);c.drawColor(0xff101012);if(event==null){text(c,"尚無資料",dp(12),dp(30),GRAY,14);return;}
            long op=open(day(event.cut)),close=op+270*60;start=viewStart>=0?viewStart:whole?op:Math.max(op,Math.min(close-1800,(event.cut/60)*60-1200));end=viewStart>=0?start+viewSpan:whole?close:start+1800;left=dp(8);right=getWidth()-dp(53);if(right<=left)return;
            JSONArray orig=arr(event.original,"stock"),ext=arr(event.external,"stock"),comparison=lowerEventId==event.id?lowerBars:ext;
            // Keep the two charts on the same time axis and include new bars in the default window.
            // Explicit panning/zooming stays in the user's control; 30分/全日 restores the automatic view.
            if(viewStart<0&&!whole&&!"DEMO".equals(event.kind)&&!"REPLAY".equals(event.kind)&&day(event.cut).equals(day(now())))end=Math.min(close,Math.max(end,latestLowerEnd(comparison)+60));
            boolean inView=false;for(JSONArray series:new JSONArray[]{orig,ext,comparison})for(JSONObject b:rows(series))if(time(b)>=start&&time(b)<=end)inView=true;
            if(!inView&&viewStart<0&&!whole&&orig.length()>0){long last=time(orig.optJSONObject(orig.length()-1));start=Math.max(op,Math.min(close-1800,last-1500));end=start+1800;}
            double lo=Double.POSITIVE_INFINITY,hi=Double.NEGATIVE_INFINITY,maxv=1;
            for(JSONArray a:new JSONArray[]{orig,ext})for(JSONObject b:rows(a))if(time(b)>=start&&time(b)<=end){for(String k:new String[]{"l","h","upper","lower"}){double n=num(b,k);if(Double.isFinite(n)){lo=Math.min(lo,n);hi=Math.max(hi,n);}}if(Double.isFinite(num(b,"v")))maxv=Math.max(maxv,num(b,"v"));}
            double stockBase=num(event.original,"baseline"),marketBase=num(event.original,"market_baseline");
            if(Double.isFinite(stockBase)&&Double.isFinite(marketBase)&&marketBase>0)for(JSONObject b:rows(arr(event.original,"market"))){long t=time(b)+300;double val=stockBase*num(b,"c")/marketBase;if(t>=start&&t<=end&&Double.isFinite(val)){lo=Math.min(lo,val);hi=Math.max(hi,val);}}
            // A later window may contain only post-sample comparison bars. Do not suppress the bottom chart.
            if(!Double.isFinite(lo)||!Double.isFinite(hi))for(JSONObject b:rows(comparison))if(time(b)>=start&&time(b)<=end){for(String k:new String[]{"l","h","upper","lower"}){double n=num(b,k);if(Double.isFinite(n)){lo=Math.min(lo,n);hi=Math.max(hi,n);}}if(Double.isFinite(num(b,"v")))maxv=Math.max(maxv,num(b,"v"));}
            if(!Double.isFinite(lo)||!Double.isFinite(hi)){text(c,"本時段無行情｜左右拖移",left,dp(32),GRAY,13);return;}double pad=Math.max(.01,(hi-lo)*.08);lo-=pad;hi+=pad;float h=getHeight()/2f;
            // Preserve the frozen chart; compare at identical absolute timestamps, with no time shifting.
            long originalStart=start,originalEnd=end;double originalLo=lo,originalHi=hi,originalMaxv=maxv;
            for(int j=0;j<2;j++){
                float top=j*h+dp(36),bottom=(j+1)*h-dp(45),volEnd=(j+1)*h-dp(19),volStart=bottom+dp(3);if(bottom<=top||volEnd<=volStart)continue;
                JSONArray a=j==0?orig:(lowerEventId==event.id?lowerBars:ext),m=j==0?arr(event.original,"market"):new JSONArray();
                String title=j==0?(event.kind.equals("REPLAY")?"01 事後回放｜非原始警報":"01 原始凍結 / ORIGINAL"):"02 "+lowerLabel;
                if(j==1){
                    start=originalStart;end=originalEnd;
                    if(a.length()>0){
                        // Lower panel uses precisely the same session window as the upper panel.
                        double l=Double.POSITIVE_INFINITY,u=Double.NEGATIVE_INFINITY,vmax=1;
                        for(JSONObject b:rows(a))if(time(b)>=start&&time(b)<=end){
                            for(String key:new String[]{"l","h","upper","lower"}){double v=num(b,key);if(Double.isFinite(v)){l=Math.min(l,v);u=Math.max(u,v);}}
                            double v=num(b,"v");if(Double.isFinite(v))vmax=Math.max(vmax,v);
                        }
                        if(Double.isFinite(l)&&Double.isFinite(u)){double p=Math.max(.01,(u-l)*.08);lo=l-p;hi=u+p;maxv=vmax;}
                    }
                    lowerStart=start;lowerEnd=end;
                }
                if(j==0){JSONObject amountRow=null;for(JSONObject z:rows(m))if(time(z)+300<= (cursor==null?end:Math.min(cursor,end)))amountRow=z;if(amountRow!=null&&amountRow.has("market_amount_yi"))title+="｜"+dt(time(amountRow)+300).format(HM)+" 額 "+String.format(Locale.TAIWAN,"%.2f億",num(amountRow,"market_amount_yi"));}text(c,title,left,j*h+dp(14),GOLD,13);
                for(int k=0;k<=2;k++){float yy=top+(bottom-top)*k/2;line(c,left,yy,right,yy,0xff303030,1);text(c,price(hi-(hi-lo)*k/2),right+dp(3),yy+dp(4),GRAY,10);}
                for(int k=0;k<5;k++){long t=start+(end-start)*k/4;float xx=x(t);line(c,xx,top,xx,volEnd,0xff242428,1);text(c,dt(t).format(HM),Math.max(0,xx-dp(15)),(j+1)*h-dp(4),GRAY,9);}
                float bw=Math.max(dp(1),Math.min(dp(8),(right-left)*60/(end-start)*.65f));JSONObject selected=null;double cumulative=0;
                for(String key:new String[]{"upper","mid","lower"}){JSONObject prev=null;for(JSONObject b:rows(a)){long t=time(b);if(t<start||t>end||!Double.isFinite(num(b,key))){prev=null;continue;}if(prev!=null&&t-time(prev)==60)line(c,x(time(prev)),y(num(prev,key),lo,hi,top,bottom),x(t),y(num(b,key),lo,hi,top,bottom),key.equals("mid")?0xffa88b54:GOLD,1.5f);prev=b;}}
                for(JSONObject b:rows(a)){long t=time(b);if(t<start||t>end)continue;float xx=x(t);int color=num(b,"c")>=num(b,"o")?RED:GREEN;float o=y(num(b,"o"),lo,hi,top,bottom),cl=y(num(b,"c"),lo,hi,top,bottom);line(c,xx,y(num(b,"h"),lo,hi,top,bottom),xx,y(num(b,"l"),lo,hi,top,bottom),color,1);rect(c,xx-bw/2,Math.min(o,cl),xx+bw/2,Math.max(Math.min(o,cl)+1,Math.max(o,cl)),color);if(Double.isFinite(num(b,"v")))rect(c,xx-bw/2,volEnd-(volEnd-volStart)*(float)(num(b,"v")/maxv),xx+bw/2,volEnd,color);
                    if(cursor==null||cursor==t)selected=b;
                }
                double base=num(event.original,"baseline"),mb=num(event.original,"market_baseline");
                if(Double.isFinite(base)&&Double.isFinite(mb)&&mb>0){
                    JSONObject last=null;for(JSONObject b:rows(m)){long t=time(b)+300;double v=base*num(b,"c")/mb;if(t<start||t>end||v<lo||v>hi){last=null;continue;}float yy=y(v,lo,hi,top,bottom);if(last!=null&&time(b)-time(last)==300)line(c,x(time(last)+300),y(base*num(last,"c")/mb,lo,hi,top,bottom),x(t),yy,BLUE,2);p.setColor(BLUE);c.drawCircle(x(t),yy,dp(2),p);last=b;}
                    ArrayList<JSONObject> mm=rows(m);for(int i=2;i<mm.size();i++){JSONObject aa=mm.get(i-2),bb=mm.get(i-1),cc=mm.get(i);if(time(bb)-time(aa)!=300||time(cc)-time(bb)!=300)continue;double s1=(num(bb,"c")-num(aa,"c"))/mb*100,s2=(num(cc,"c")-num(bb,"c"))/mb*100;if(s1*s2>=0)continue;long pivot=time(bb)+300,confirmed=time(cc)+300;double val=base*num(bb,"c")/mb;if((j==0&&confirmed>event.cut)||pivot<start||pivot>end||val<lo||val>hi)continue;double angle=Math.toDegrees(Math.atan(s2/.1)-Math.atan(s1/.1));text(c,String.format(Locale.TAIWAN,"大盤%+.0f°",angle),Math.min(right-dp(26),x(pivot)+dp(3)),y(val,lo,hi,top,bottom)-dp(5),BLUE,10);}
                }
                if(event.cut>=start&&event.cut<=end){float xx=x(event.cut);line(c,xx,top,xx,volEnd,GOLD,1.5f);text(c,dt(event.cut).format(HMS),Math.min(right-dp(48),Math.max(left,xx-dp(24))),top+dp(11),GOLD,10);}
                if(cursor!=null&&cursor>=start&&cursor<=end)line(c,x(cursor),top,x(cursor),volEnd,WHITE,1);
                if(selected!=null){for(JSONObject b:rows(a))if(time(b)<=time(selected))cumulative+=num(b,"v");text(c,dt(time(selected)+(j==1?60:0)).format(HM)+(j==1?" 收 ":" C ")+price(num(selected,"c"))+"  "+(cursor==null?"累計 "+lots(cumulative):"量 "+lots(num(selected,"v")))+"張",left,j*h+dp(29),WHITE,11);}
                if(j==1){
                    boolean visible=false;for(JSONObject b:rows(a))if(time(b)>=start&&time(b)<end){visible=true;break;}
                    if(!visible){
                        String note=a.length()==0?"尚無1分K｜點標題重試":"本時段尚無行情｜點標題更新";
                        text(c,note,left+dp(8),top+(bottom-top)/2,GRAY,12);
                    }else if(a.length()>0){
                        long latest=time(a.optJSONObject(a.length()-1))+60;
                        if(latest<event.cut&&latest<end){
                            float tx=Math.max(left,Math.min(right-dp(110),x(Math.max(start,latest))+dp(6)));
                            text(c,"後續行情待補",tx,top+dp(26),GRAY,11);
                        }
                    }
                }else if(selected==null){boolean visibleOriginal=false;for(JSONObject b:rows(a))if(time(b)>=start&&time(b)<=end){visibleOriginal=true;break;}if(!visibleOriginal)text(c,"本時段無原始K線（取樣凍結）",left+dp(8),top+(bottom-top)/2,GRAY,12);}
            }
            start=originalStart;end=originalEnd;
        }
        @Override public boolean onTouchEvent(android.view.MotionEvent e){
            if(event==null||right<=left)return false;
            int action=e.getActionMasked();
            if(action==MotionEvent.ACTION_DOWN){
                getParent().requestDisallowInterceptTouchEvent(true);
                pointerId=e.getPointerId(0);downX=lastTouchX=e.getX();downY=e.getY();panStart=start;
                dragged=false;pinching=false;hadPinch=false;
                headerTap=downY>=getHeight()/2f&&downY<getHeight()/2f+dp(20);
                return true;
            }
            if(action==MotionEvent.ACTION_POINTER_DOWN&&e.getPointerCount()>=2){
                pinching=hadPinch=true;headerTap=false;
                pinchDistance=Math.max(dp(12),(float)Math.hypot(e.getX(0)-e.getX(1),e.getY(0)-e.getY(1)));
                pinchFocus=(e.getX(0)+e.getX(1))/2f;
                if(viewStart<0){viewStart=start;viewSpan=end-start;}
                return true;
            }
            if(action==MotionEvent.ACTION_MOVE){
                if(pinching&&e.getPointerCount()>=2){
                    float distance=Math.max(dp(12),(float)Math.hypot(e.getX(0)-e.getX(1),e.getY(0)-e.getY(1)));
                    float focus=(e.getX(0)+e.getX(1))/2f;
                    long oldSpan=viewSpan;
                    double anchor=viewStart+fraction(pinchFocus)*oldSpan;
                    long span=Math.max(300,Math.min(16200,Math.round(oldSpan*pinchDistance/distance/60.0)*60));
                    setWindow(anchor-fraction(focus)*span,span);
                    // Keep tiny scale changes accumulated until a minute-sized zoom step is reached.
                    if(span!=oldSpan){pinchDistance=distance;pinchFocus=focus;}
                    return true;
                }
                if(hadPinch)return true;
                int idx=e.findPointerIndex(pointerId);if(idx<0)return true;
                float px=e.getX(idx);
                if(!dragged&&Math.abs(px-downX)>dp(7)){dragged=true;headerTap=false;viewSpan=end-start;}
                if(dragged)setWindow(panStart-(px-downX)/Math.max(1,right-left)*viewSpan,viewSpan);
                lastTouchX=px;return true;
            }
            if(action==MotionEvent.ACTION_POINTER_UP){pinching=false;return true;}
            if(action==MotionEvent.ACTION_UP){
                getParent().requestDisallowInterceptTouchEvent(false);
                if(!dragged&&!hadPinch){if(headerTap&&Math.abs(e.getY()-downY)<dp(7))loadLower(event,true);else selectCursor(e.getX());performClick();}
                return true;
            }
            if(action==MotionEvent.ACTION_CANCEL){getParent().requestDisallowInterceptTouchEvent(false);pinching=false;return true;}
            return true;
        }
        @Override public boolean performClick(){super.performClick();return true;}
    }
}
