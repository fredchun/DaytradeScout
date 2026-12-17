package org.fred.daytradescout;

import android.app.Activity;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.*;
import android.os.Bundle;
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
    private SQLiteDatabase db;
    private EditText symbol;
    private TextView info,status;
    private Spinner selector;
    private Chart chart;
    private final ArrayList<Event> events=new ArrayList<>();
    private Event event;
    private boolean busy,loading,whole;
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
        for(JSONObject b:rows(bars)){JSONObject x=new JSONObject(b.toString());w.add(num(x,"c"));if(w.size()>20)w.remove(0);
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
        // Permanent user rule: never fetch Yahoo individual-stock 1m, including fallback.
        if(interval.equals("1m"))throw new IOException("PChome 指定日期1分K待核，禁止Yahoo替代");
        return fetchYahoo(sym,interval);
    }
    // Permanent rule: PChome Msg46 only. Retrospective display is NOT verified evidence.
    // Msg46 has no trading date or confirmed quantity unit; never persist this as a scored verification.
    private static Feed pchomePreview(String sym,String d)throws Exception{
        if(!d.equals(day(now())))throw new IOException("PChome 無指定歷史日期，保留原始證據");
        PchomeMinute.Snapshot pc=PchomeMinute.fetch(sym.substring(0,sym.indexOf('.')),System.currentTimeMillis()+15000);
        if(!day(pc.received).equals(d))throw new IOException("跨日快照");
        long midnight=LocalDate.parse(d).atStartOfDay(TW).toEpochSecond();
        int cutoff=(int)Math.min(48600,pc.received-midnight);
        JSONArray bars=new JSONArray();
        for(PchomeMinute.Bar b:PchomeMinute.aggregate(pc.ticks,cutoff)){
            bars.put(new JSONObject().put("t",midnight+b.minute*60L).put("o",b.o/100.0).put("h",b.h/100.0).put("l",b.l/100.0).put("c",b.c/100.0).put("v",JSONObject.NULL).put("pchome_raw_qty",b.raw).put("volume_verified",false).put("date_verified",false));
        }
        if(bars.length()==0)throw new IOException("PChome 無已完成1分K");
        return new Feed(bars,PchomeMinute.SOURCE,pc.received);
    }
    private static Feed fetchYahoo(String sym,String interval)throws Exception{
        if(interval.equals("1m"))throw new IOException("禁止 Yahoo 個股1分K");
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
    private String inspectDetail="",inspectSymbol="",inspectSector="",inspectName="";
    private JSONObject inspectSnapshot;private TextView stockTitle;private long inspectEventId=-1;
    private static class Event{long id,cut;String kind,symbol,source="";JSONObject original,external,turnEval;}
    private static class Result{String kind,symbol,source,message;long cut,id;boolean copyVerification;JSONObject original,external;}
    private interface Work{Result run()throws Exception;}
    private int dp(float n){return Math.round(getResources().getDisplayMetrics().density*n);}
    private TextView label(String t,int size){TextView x=new TextView(this);x.setText(t);x.setTextSize(size);x.setTextColor(WHITE);x.setGravity(Gravity.CENTER_VERTICAL);return x;}
    private Button button(String s,Runnable f){Button b=new Button(this);b.setText(s);b.setAllCaps(false);b.setTextSize(13);b.setTextColor(GOLD);b.setBackgroundColor(0xff3b2d1d);b.setPadding(0,0,0,0);b.setMinWidth(0);b.setMinimumWidth(0);b.setOnClickListener(v->f.run());return b;}
    private void add(LinearLayout row,View v,float w){LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,dp(39),w);p.setMargins(dp(1),dp(1),dp(1),dp(1));row.addView(v,p);}
    @Override public void onCreate(Bundle state){
        super.onCreate(state);getWindow().setStatusBarColor(0xff080808);getWindow().setNavigationBarColor(0xff080808);
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(0xff0b0b0c);root.setPadding(dp(5),dp(3),dp(5),dp(3));
        if(android.os.Build.VERSION.SDK_INT>=35)root.setOnApplyWindowInsetsListener((v,insets)->{android.graphics.Insets z=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());v.setPadding(z.left+dp(5),z.top+dp(3),z.right+dp(5),z.bottom+dp(3));return insets;});
        LinearLayout header=new LinearLayout(this);stockTitle=label("歷史驗證 R5",16);stockTitle.setTextColor(GOLD);stockTitle.setSingleLine(true);stockTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);header.addView(stockTitle,new LinearLayout.LayoutParams(0,dp(36),1));add(header,button("拐點回溯",this::turnHistory),.44f);add(header,button("巡邏紀錄",this::audit),.36f);add(header,button("返回",this::finish),.25f);root.addView(header);
        LinearLayout top=new LinearLayout(this);symbol=new EditText(this);symbol.setSingleLine(true);symbol.setHint("股票代號");symbol.setHintTextColor(0xffb9ad96);symbol.setTextColor(WHITE);symbol.setTextSize(15);symbol.setBackgroundColor(0xff242424);add(top,symbol,1);add(top,button("取樣/今日",this::captureOrToday),1);add(top,button("PChome 核實",this::verify),1.1f);add(top,button("核實貼圖",this::shareVerificationImage),.95f);root.addView(top);
        selector=new Spinner(this);selector.setBackgroundColor(0xff3b2d1d);root.addView(selector,new LinearLayout.LayoutParams(-1,dp(38)));
        selector.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){public void onNothingSelected(android.widget.AdapterView<?> p){} public void onItemSelected(android.widget.AdapterView<?> p,View v,int pos,long id){if(!loading&&pos>=0&&pos<events.size())select(events.get(pos));}});
        info=label("尚無歷史｜輸入股票代號，收盤後按取樣/今日查詢真實1分K",13);info.setMinHeight(dp(56));info.setOnLongClickListener(v->{showDirectionResearch();return true;});root.addView(info,new LinearLayout.LayoutParams(-1,-2));
        chart=new Chart();root.addView(chart,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout bottom=new LinearLayout(this);add(bottom,button("前日回放",this::replay),1);add(bottom,button("30分 / 全日",()->{whole=!whole;chart.resetViewport();chart.invalidate();}),1);add(bottom,button("清游標",()->{cursor=null;chart.invalidate();}),1);add(bottom,button("CSV 匯出",this::export),1);root.addView(bottom);
        status=label("本機資料庫｜量暫按股÷1000",12);status.setMinHeight(dp(37));status.setMaxLines(3);root.addView(status,new LinearLayout.LayoutParams(-1,-2));setContentView(root);
        try{db=ScoutPatrol.openHistory(this);openRequested(getIntent());
        }catch(Exception e){status.setText("資料庫失敗："+e.getMessage());}
        if(state==null)offerMtk(getIntent().getStringExtra("mtk_handoff_symbol"));
    }
    @Override protected void onNewIntent(Intent i){
        super.onNewIntent(i);setIntent(i);
        if(db!=null)try{openRequested(i);}catch(Exception e){message("讀取失敗："+e.getMessage());}
        offerMtk(i.getStringExtra("mtk_handoff_symbol"));
    }
    private void message(String s){status.setText(s);}
    private void openRequested(Intent i)throws Exception{
        inspectSymbol=i.getStringExtra("inspect_symbol");if(inspectSymbol==null)inspectSymbol="";
        inspectDetail=i.getStringExtra("inspect_detail");if(inspectDetail==null)inspectDetail="";
        inspectSector=i.getStringExtra("inspect_sector");if(inspectSector==null)inspectSector="";
        inspectName=i.getStringExtra("inspect_name");if(inspectName==null)inspectName="";
        inspectSnapshot=null;try{String raw=i.getStringExtra("inspect_snapshot");if(raw!=null){JSONObject snap=new JSONObject(raw);if(inspectSymbol.equals(snap.optString("symbol")))inspectSnapshot=snap;}}catch(Exception ignored){}
        long id=i.getLongExtra("event_id",-1);inspectEventId=id;
        if(id>0||inspectSymbol.isEmpty()){refresh(id);return;}
        // Pending candidate is inspectable even when there is no historical ATTACK event.
        // Do not accidentally select a different stock's original event.
        loading=true;events.clear();selector.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_spinner_item,java.util.Collections.singletonList("人工研判｜"+inspectSymbol)));loading=false;
        event=null;cursor=null;lowerGeneration++;if(lowerTask!=null)lowerTask.cancel(true);lowerBars=new JSONArray();lowerEventId=-1;
        symbol.setText(inspectSymbol);stockTitle.setText(inspectSymbol.split("\\.",2)[0]+" "+inspectName);info.setText(inspectSymbol+" "+inspectName+"｜"+inspectSector+"\n"+snapshotLine(inspectSnapshot)+"\n取樣中；核實貼圖 可複製完整證據");chart.invalidate();
        message("人工研判取樣，不產生攻擊警訊");
        captureOrToday();
    }
    private void turnHistory(){
        if(db==null)return;
        TreeSet<String> days=new TreeSet<>(java.util.Collections.reverseOrder());
        try(Cursor c=db.rawQuery("SELECT event_ts FROM events WHERE kind='TURN' ORDER BY event_ts DESC",null)){while(c.moveToNext())days.add(day(c.getLong(0)));}catch(Exception ex){message("拐點回溯待核："+ex.getMessage());return;}
        if(days.isEmpty()){message("尚無拐點歷史");return;}
        final String[] dates=days.toArray(new String[0]);
        new android.app.AlertDialog.Builder(this).setTitle("拐點回溯｜選擇交易日").setItems(dates,(d,p)->turnHistoryDate(dates[p])).setNegativeButton("返回",null).show();
    }
    private static long barEnd(Event e){
        JSONObject m=e.original.optJSONObject("metrics");
        long t=m==null?0:m.optLong("bar_time",m.optLong("confirmed_ts",0));
        return t>0&&t%60==0&&t<=e.cut?t:0;
    }
    private static double barPrice(Event e){
        long end=barEnd(e);if(end==0)return Double.NaN;
        for(JSONObject bar:rows(arr(e.original,"stock")))if(time(bar)+60==end)return num(bar,"c");
        return Double.NaN;
    }
    private static String legacyState(Event e){
        JSONObject m=e.original.optJSONObject("metrics");
        if(m!=null&&"TURN-R4".equals(m.optString("event_schema")))return TurnIntegrity.PENDING;
        return TurnIntegrity.legacy(m==null?0:m.optInt("direction",e.original.optInt("direction",0)));
    }
    private void loadTurnEval(Event e)throws Exception{
        e.turnEval=null;if(!"TURN".equals(e.kind))return;
        try(Cursor c=db.rawQuery("SELECT payload FROM direction_eval WHERE event_id=?",new String[]{Long.toString(e.id)})){
            if(c.moveToFirst())e.turnEval=new JSONObject(c.getString(0));
        }
    }
    private void turnHistoryDate(String date){
        final SectorIndex sectors=SectorIndex.load();ArrayList<Event> raw=new ArrayList<>();
        try{
            long start=java.time.LocalDate.parse(date).atStartOfDay(TW).toEpochSecond();
            try(Cursor c=db.rawQuery("SELECT e.id,e.kind,e.symbol,e.event_ts,e.payload,d.payload FROM events e LEFT JOIN direction_eval d ON d.event_id=e.id WHERE e.kind='TURN' AND e.event_ts>=? AND e.event_ts<? ORDER BY e.id",new String[]{Long.toString(start),Long.toString(start+86400)})){
                while(c.moveToNext()){Event e=new Event();e.id=c.getLong(0);e.kind=c.getString(1);e.symbol=c.getString(2);e.cut=c.getLong(3);e.original=new JSONObject(c.getString(4));if(!c.isNull(5))e.turnEval=new JSONObject(c.getString(5));raw.add(e);}
            }
            if(raw.isEmpty()){message("指定日無拐點");return;}
            Map<String,ArrayList<Event>> groups=new LinkedHashMap<>();Map<String,String> scanStates=new HashMap<>();
            int unknownTime=0;
            for(Event e:raw){
                long end=barEnd(e);
                String key=end==0?"UNKNOWN:"+e.id:e.symbol+":"+end;if(end==0)unknownTime++;
                groups.computeIfAbsent(key,k->new ArrayList<>()).add(e);
                String scan=e.symbol+":"+e.cut;scanStates.merge(scan,legacyState(e),TurnIntegrity::merge);
            }
            ArrayList<Event> list=new ArrayList<>();Map<Long,String> states=new HashMap<>(),ids=new HashMap<>();
            int sameMerged=0,conflict=0,eligible=0,pending=0,scanConflict=0;
            for(String s:scanStates.values())if(TurnIntegrity.CONFLICT.equals(s))scanConflict++;
            for(ArrayList<Event> g:groups.values()){
                Event first=g.get(0);String old=TurnIntegrity.PENDING,eval=TurnIntegrity.PENDING;StringBuilder evidence=new StringBuilder();int sameDirectionRows=0;
                for(Event e:g){
                    String l=legacyState(e);old=TurnIntegrity.merge(old,l);
                    if(TurnIntegrity.direction(l)!=0)sameDirectionRows++;
                    if(e.turnEval!=null){eval=TurnIntegrity.merge(eval,e.turnEval.optString("state",TurnIntegrity.PENDING));first=e;}
                    if(evidence.length()>0)evidence.append(",");evidence.append("#").append(e.id);
                }
                String state=TurnIntegrity.CONFLICT.equals(old)||TurnIntegrity.CONFLICT.equals(eval)?TurnIntegrity.CONFLICT:barEnd(first)==0?TurnIntegrity.PENDING:eval;
                if(TurnIntegrity.CONFLICT.equals(state))conflict++;
                else if(TurnIntegrity.direction(state)!=0)eligible++;
                else pending++;
                if(g.size()>1&&!TurnIntegrity.CONFLICT.equals(old)&&sameDirectionRows>1)sameMerged+=sameDirectionRows-1;
                list.add(first);states.put(first.id,state);ids.put(first.id,evidence.toString());
            }
            list.sort((a,b)->{int cmp=sectors.compare(sectors.frozen(a.original,a.symbol),sectors.frozen(b.original,b.symbol));if(cmp==0)cmp=a.symbol.compareTo(b.symbol);return cmp!=0?cmp:Long.compare(barEnd(b),barEnd(a));});
            Map<String,Integer> count=new HashMap<>();for(Event e:list)count.put(e.symbol,count.getOrDefault(e.symbol,0)+1);
            ArrayList<String> labels=new ArrayList<>();
            for(Event e:list){
                JSONObject m=e.original.optJSONObject("metrics");String name=m==null?"":m.optString("stock_name");double angle=m==null?Double.NaN:m.optDouble("stock_angle");
                double price=barPrice(e);long end=barEnd(e),src=m==null?0:m.optLong("source_time",m.optLong("quote_ts",0));
                String shape=m==null?"待核":m.optString("turn_shape",ScoutRules.turnShape(m.optDouble("previous_move",Double.NaN),m.optDouble("current_move",Double.NaN)));
                String sector=sectors.frozen(e.original,e.symbol);boolean frozen=m!=null&&m.has("sector");
                labels.add(sector+(frozen?"":"（現行分類）")+"｜"+e.symbol+" "+name+"｜"+count.get(e.symbol)+"事件\nK完成 "+(end>0?dt(end).format(HMS):"待核")+"｜偵察 "+dt(e.cut).format(HMS)+"｜源 "+(src>0?dt(src).format(HMS):"待核")+"\n"+shape+" "+(Double.isFinite(angle)?String.format(Locale.TAIWAN,"%+.1f°",angle):"角度待核")+"｜K收 "+(Double.isFinite(price)?String.format(Locale.TAIWAN,"%.2f",price):"待核")+"｜"+states.get(e.id)+"｜"+ids.get(e.id));
            }
            String summary="原始 "+raw.size()+"｜K事件 "+(groups.size()-unknownTime)+"｜時間待核 "+unknownTime+"｜同向合併 "+sameMerged+"\n同K衝突 "+conflict+"｜有效研究方向 "+eligible+"｜待核 "+pending+"\n舊偵察分組 "+scanStates.size()+"｜原角度多空並列 "+scanConflict+"（非同K衝突）";
            final String report=date+" 拐點回溯｜R4唯讀重整\n"+summary+"\n舊版角度方向不納入方向驗證；原始紀錄未刪。\n\n"+String.join("\n\n",labels);
            android.app.AlertDialog dialog=new android.app.AlertDialog.Builder(this).setTitle(date+"｜拐點回溯").setItems(labels.toArray(new String[0]),(d,p)->{try{inspectSymbol=inspectDetail=inspectSector=inspectName="";inspectSnapshot=null;inspectEventId=-1;refresh(list.get(p).id);}catch(Exception ex){message("讀取失敗："+ex.getMessage());}}).setNeutralButton("Copy",(d,w)->copyText("拐點回溯",report,"已複製原始與重整統計")).setNegativeButton("返回",null).setPositiveButton("統計",(d,w)->new android.app.AlertDialog.Builder(this).setTitle("資料完整性").setMessage(summary+"\n舊版原始角度不計方向驗證。").setPositiveButton("返回",(a,b)->turnHistoryDate(date)).show()).create();dialog.show();
        }catch(Exception ex){message("拐點回溯待核："+ex.getMessage());}
    }
    private void refresh(long selected)throws Exception{
        loading=true;events.clear();ArrayList<String> names=new ArrayList<>();int pos=0;
        try(Cursor c=db.rawQuery("SELECT id,kind,symbol,event_ts,payload FROM events ORDER BY event_ts DESC,id DESC",null)){
            while(c.moveToNext()){Event e=new Event();e.id=c.getLong(0);e.kind=c.getString(1);e.symbol=c.getString(2);e.cut=c.getLong(3);e.original=new JSONObject(c.getString(4));
                if(e.id==selected)pos=events.size();events.add(e);names.add("#"+e.id+" | "+stamp(e.cut)+" | "+e.symbol+" | "+e.kind);}
        }
        final SectorIndex sectors=SectorIndex.load();events.sort((a,b)->{int group=sectors.compare(sectors.frozen(a.original,a.symbol),sectors.frozen(b.original,b.symbol));if(group!=0)return group;int stock=a.symbol.compareTo(b.symbol);if(stock!=0)return stock;long ta=a.original.optJSONObject("metrics")==null?a.cut:a.original.optJSONObject("metrics").optLong("confirmed_ts",a.cut);long tb=b.original.optJSONObject("metrics")==null?b.cut:b.original.optJSONObject("metrics").optLong("confirmed_ts",b.cut);int c=Long.compare(tb,ta);if(c==0)c=a.symbol.compareTo(b.symbol);return c!=0?c:Long.compare(b.id,a.id);});
        names.clear();pos=0;for(int k=0;k<events.size();k++){Event e=events.get(k);if(e.id==selected)pos=k;names.add(e.symbol+" "+stockName(e)+"｜"+sectors.frozen(e.original,e.symbol)+"｜#"+e.id+" | "+stamp(e.cut)+" | "+e.kind);}
        if(names.isEmpty())names.add("尚無歷史紀錄");
        ArrayAdapter<String> a=new ArrayAdapter<String>(this,android.R.layout.simple_spinner_item,names){@Override public View getView(int p,View v,android.view.ViewGroup g){TextView t=(TextView)super.getView(p,v,g);t.setTextColor(WHITE);t.setTextSize(12);return t;}};
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);selector.setAdapter(a);selector.setSelection(pos);loading=false;
        if(!events.isEmpty())select(events.get(pos));else{event=null;symbol.setText("");chart.invalidate();}
    }
    private void select(Event e){
        try(Cursor c=db.rawQuery("SELECT source,payload FROM checks WHERE event_id=? ORDER BY id DESC LIMIT 1",new String[]{Long.toString(e.id)})){
            e.external=null;e.source="";if(c.moveToFirst()){e.source=c.getString(0);e.external=new JSONObject(c.getString(1));}
            loadTurnEval(e);event=e;symbol.setText(e.kind.equals("DEMO")?"":e.symbol);stockTitle.setText(e.kind.equals("DEMO")?"模擬":e.symbol.split("\\.",2)[0]+" "+stockName(e));cursor=null;chart.resetViewport();updateInfo();chart.invalidate();loadLower(e,false);
        }catch(Exception ex){message("讀取失敗："+ex.getMessage());}
    }
    private void loadLower(Event e,boolean force){
        if(e==null)return;
        if(!force&&lowerEventId==e.id)return;
        lowerEventId=e.id;final long generation=++lowerGeneration;
        if(lowerTask!=null)lowerTask.cancel(true);
        lowerBars=arr(e.external,"stock");lowerLabel=lowerBars.length()>0?"已存1分K":"讀取1分K…";
        if(e.kind.equals("TURN")||e.kind.equals("ATTACK"))updateInfo();
        chart.invalidate();
        if(e.kind.equals("DEMO")||e.kind.equals("REPLAY")){lowerLabel=e.kind.equals("DEMO")?"模擬1分K":"回放1分K";return;}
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
            if(result==null&&d.equals(day(now()))){
                try{Feed preview=pchomePreview(sym,d);result=bands(preview.bars);label="PChome 快照 "+result.length()+"根｜日期／量待核";}
                catch(Exception ex){error=ex.getMessage();}
            }
            if(result==null&&error.isEmpty())error="PChome 指定日期行情待核";
            final JSONArray data=result;final String title=label;final String fail=error;
            runOnUiThread(()->{
                if(isDestroyed()||isFinishing()||generation!=lowerGeneration||event==null||event.id!=e.id)return;
                if(data!=null){lowerBars=data;lowerLabel=title;}
                else lowerLabel=lowerBars.length()>0?"已存1分K｜更新失敗":"1分K待核："+(fail==null?"來源暫無資料":fail);
                if(event.kind.equals("TURN")||event.kind.equals("ATTACK"))updateInfo();
                chart.invalidate();
            });
        });
    }
    // Direction is a hypothesis frozen at detection, never inferred from later comparison bars.
    private static String frozenTurnForecast(Event e){
        if("TURN".equals(e.kind)){
            if(e.turnEval==null)return "拐點證據｜方向待核（舊角度不驗證）";
            String state=e.turnEval.optString("state",TurnIntegrity.PENDING);
            return TurnIntegrity.LONG.equals(state)?"研究偏多（待驗）":TurnIntegrity.SHORT.equals(state)?"研究偏空（待驗）":TurnIntegrity.CONFLICT.equals(state)?"證據衝突｜不驗證":"方向待核";
        }
        JSONObject m=e.original.optJSONObject("metrics");
        int direction=m==null?0:m.optInt("direction",0);
        if(direction==0)direction=e.original.optInt("direction",0);
        return direction==1?"預估偏多（待驗）":direction==-1?"預估偏空（待驗）":"方向未判定";
    }
    // Price evidence uses completed frozen candles, not a simulated fill or a later quote.
    private static JSONObject research(Event e){
        if(e==null)return null;JSONObject m=e.original.optJSONObject("metrics");return m==null?null:m.optJSONObject("direction_research");
    }
    private static String dirText(int d){return d>0?"偏多":d<0?"偏空":"待核";}
    private static String researchLine(Event e){
        JSONObject r=research(e);if(r==null)return "";
        return "\n研究"+dirText(r.optInt("research_direction"))+" "+r.optInt("score")+"/"+r.optInt("coverage")+"｜BB "+r.optString("bb_state")+"｜長按詳情";
    }
    private static String researchNumber(JSONObject r,String key){double v=r.optDouble(key,Double.NaN);return Double.isFinite(v)?String.format(Locale.TAIWAN,"%+.3f",v):"待核";}
    private void showDirectionResearch(){
        if(event!=null&&"TURN".equals(event.kind)){JSONObject m=event.original.optJSONObject("metrics");String detail="原始事件 #"+event.id+"｜不可改寫\n"+(m==null?"無原始細項":m.toString())+"\n\n獨立方向評估\n"+(event.turnEval==null?"無R4有效評估；舊角度不作多空驗證":event.turnEval.toString());final String report=detail;new android.app.AlertDialog.Builder(this).setTitle("拐點與方向證據分離").setMessage(detail).setNeutralButton("Copy",(d,w)->copyText("拐點證據",report,"已複製原始及方向證據")).setPositiveButton("返回",null).show();return;}
        if(!inspectDetail.isEmpty()&&(event==null||inspectSymbol.equals(event.symbol))){final String detail=inspectSymbol+"｜"+inspectSector+"\n"+inspectDetail;new android.app.AlertDialog.Builder(this).setTitle("攻擊層判斷細項（非核定）").setMessage(detail).setNeutralButton("Copy",(d,w)->copyText("攻擊細項",detail,"已複製判斷證據")).setPositiveButton("返回",null).show();return;}
        if(event!=null&&event.kind.equals("ATTACK")){JSONObject m=event.original.optJSONObject("metrics");if(m!=null)new android.app.AlertDialog.Builder(this).setTitle("原始攻擊證據｜未改寫").setMessage(m.toString()).setPositiveButton("返回",null).show();return;}
        JSONObject r=research(event);if(r==null){message("此事件尚無新版平行研究資料；原始歷史保持不變");return;}
        StringBuilder t=new StringBuilder("原預估 "+dirText(r.optInt("legacy_direction"))+"｜平行研究 "+dirText(r.optInt("research_direction"))+"\n"+r.optString("turn_shape")+"｜分數 "+r.optInt("score")+"｜資料覆蓋 "+r.optInt("coverage")+"/100\n");
        String[][] fields={{"3分價格/ATR","price_move3_atr"},{"5分價格/ATR","price_move5_atr"},{"上軌斜率","bb_upper_slope"},{"中軌斜率","bb_mid_slope"},{"下軌斜率","bb_lower_slope"},{"上軌斜率變化","bb_upper_slope_change"},{"中軌斜率變化","bb_mid_slope_change"},{"下軌斜率變化","bb_lower_slope_change"},{"五檔失衡%（報價時）","dom_imbalance_pct"},{"帶寬%","bb_width_pct"},{"帶寬變化pp","bb_width_change_pp"},{"%B","percent_b"},{"%B變化","percent_b_change"},{"大盤5分pp","market_move5_pp"},{"大盤拐角","market_angle"},{"RS位置pp","rs_level_pp"},{"RS變化pp","delta_rs5_pp"},{"大盤成交額（億）","market_amount_yi"},{"累計成交額（億）","market_cumulative_yi"},{"大盤額比","market_amount_ratio"},{"個股VA5","stock_va5"}};
        for(String[] f:fields)t.append(f[0]).append("：").append(researchNumber(r,f[1])).append('\n');
        t.append("布林：").append(r.optString("bb_state")).append("\n\n固定時間驗證（首個達標完整1分收盤；非成交報酬）\n");
        JSONObject base=null;for(JSONObject b:rows(arr(event.original,"stock")))if(time(b)+60<=event.cut&&(base==null||time(b)>time(base)))base=b;
        double p=base==null?Double.NaN:num(base,"c");
        JSONArray verify=lowerEventId==event.id?lowerBars:arr(event.external,"stock");
        for(int n:new int[]{5,10,20}){
            long target=((event.cut+n*60+59)/60)*60;JSONObject hit=null;
            for(JSONObject b:rows(verify))if(time(b)+60==target&&target<=now()&&day(time(b)).equals(day(event.cut)))hit=b;
            t.append(n).append("分 ");
            if(hit==null||!Double.isFinite(p)||p<=0)t.append("待核");
            else{double change=(num(hit,"c")/p-1)*100;int old=r.optInt("legacy_direction"),next=r.optInt("research_direction");t.append(String.format(Locale.TAIWAN,"原始 %+.2f%%｜研究 ",old*change));t.append(next==0?"待核":String.format(Locale.TAIWAN,"%+.2f%%",next*change));}
            t.append('\n');
        }
        t.append("\n研究方向與原警報並行保存，不覆寫歷史，不自動下單。");
        TextView body=label(t.toString(),14);body.setPadding(dp(12),dp(8),dp(12),dp(8));body.setBackgroundColor(0xff171717);ScrollView scroll=new ScrollView(this);scroll.addView(body);new android.app.AlertDialog.Builder(this).setTitle("MSO-V 方向研究").setView(scroll).setPositiveButton("關閉",null).show();
    }
    private String turnR4Evidence(Event e){
        long end=barEnd(e);double close=barPrice(e);JSONObject m=e.original.optJSONObject("metrics");
        long source=m==null?0:m.optLong("source_time",m.optLong("quote_ts",0));
        String out="K完成 "+(end>0?dt(end).format(HMS):"待核")+"｜K收 "+(Double.isFinite(close)?price(close):"待核")+"\n偵察 "+dt(e.cut).format(HMS)+"｜報價源 "+(source>0?dt(source).format(HMS):"待核");
        if(e.turnEval==null)return out+"\n無獨立R4評估；舊角度不計方向正確率";
        JSONObject v=e.turnEval;int dir=TurnIntegrity.direction(v.optString("state",TurnIntegrity.PENDING));
        if(dir==0)return out+"\n"+v.optString("state")+"｜"+v.optString("reason")+"｜排除方向驗證";
        long evaluated=v.optLong("evaluated_at");double p=v.optDouble("reference_price",Double.NaN);
        if(evaluated<e.cut||!Double.isFinite(p)||p<=0||end==0)return out+"\n基準待核｜排除方向驗證";
        out+="\n評估 "+dt(evaluated).format(HMS)+"｜報價基準 "+price(p)+"（非成交）";
        JSONArray verify=lowerEventId==e.id?lowerBars:arr(e.external,"stock");
        TreeMap<Long,JSONObject> matched=new TreeMap<>();
        for(JSONObject b:rows(verify)){long t=time(b);if(t%60==0&&t+60<=now()&&day(t).equals(day(evaluated)))matched.put(t+60,b);}
        StringBuilder horizons=new StringBuilder();
        for(int n:new int[]{3,5,10,15,30}){
            long target=((evaluated+n*60+59)/60)*60;JSONObject hit=matched.get(target);
            double q=hit==null?Double.NaN:num(hit,"c");
            if(horizons.length()>0)horizons.append("｜");
            horizons.append(n).append("分 ").append(Double.isFinite(q)&&q>0?String.format(Locale.TAIWAN,"%+.2f%%",dir*(q/p-1)*100):"待核");
        }
        return out+"\n"+horizons+"\n首個達標整分收盤；方向價差未扣成本";
    }
    private String turnPriceEvidence(Event e){
        if("TURN".equals(e.kind))return turnR4Evidence(e);
        JSONObject base=null;
        for(JSONObject b:rows(arr(e.original,"stock")))if(time(b)+60<=e.cut&&Double.isFinite(num(b,"c"))&&num(b,"c")>0&&(base==null||time(b)>time(base)))base=b;
        JSONObject frozenMetrics=e.original.optJSONObject("metrics");
        double p=e.kind.equals("ATTACK")&&frozenMetrics!=null?frozenMetrics.optDouble("reference_price",Double.NaN):base==null?Double.NaN:num(base,"c");
        if(!Double.isFinite(p)||p<=0)return "\n預估基準價待核";
        String out="\n"+dt(e.cut).format(HMS)+" 基準 "+price(p)+"｜2張價金 "+String.format(Locale.TAIWAN,"%,.0f",p*2000);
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
    private void updateInfo(){
        if(event==null)return;
        if("TURN".equals(event.kind)){JSONObject m=event.original.optJSONObject("metrics");String shape=m==null?"待核":m.optString("turn_shape",ScoutRules.turnShape(m.optDouble("previous_move",Double.NaN),m.optDouble("current_move",Double.NaN)));info.setText(event.symbol+" "+stockName(event)+"｜"+frozenTurnForecast(event)+"｜"+shape+"\n"+turnR4Evidence(event)+"\n長按原始證據及方向評估");return;}
        if(event.kind.equals("MANUAL")){JSONObject e=event.original.optJSONObject("trade_evidence");JSONObject snap=selectionEvidence(event);info.setText(event.symbol+" "+stockName(event)+"｜人工研判，非警報\n"+snapshotLine(snap)+"\n"+(e==null?"人工取樣五檔待核":"人工取樣 買 "+e.optString("bid5","待核")+"／賣 "+e.optString("ask5","待核")+"｜報價 "+e.optString("quote_price","待核"))+"\n核實貼圖：複製完整證據");return;}
        JSONArray original=arr(event.original,"stock");String title=event.kind.equals("DEMO")?"純模擬":event.kind.equals("REPLAY")?"事後回放｜非當時警報":event.kind.startsWith("L")?"Scout "+event.kind+"｜原始警報":event.kind.equals("TURN")?frozenTurnForecast(event):event.kind.equals("ATTACK")?"攻擊方向已核｜"+frozenTurnForecast(event):"人工取樣｜非警報";
        if(event.external==null){JSONObject metrics=event.original.optJSONObject("metrics");if(event.kind.equals("ATTACK")&&metrics!=null){info.setText(event.symbol+" "+stockName(event)+"｜"+title+"\n連續五檔與成交價格核驗"+turnPriceEvidence(event)+"\n原始攻擊證據｜長按詳情");return;}if(event.kind.equals("TURN")&&metrics!=null){info.setText(title+"｜"+String.format(Locale.TAIWAN,"%+.1f°",metrics.optDouble("stock_angle"))+"\n拐點 "+dt(metrics.optLong("pivot_ts")).format(HMS)+"｜確認 "+dt(metrics.optLong("confirmed_ts")).format(HMS)+turnPriceEvidence(event)+researchLine(event));return;}if(metrics!=null&&"DOM_WATCH".equals(metrics.optString("route"))){info.setText(title+"｜五檔提前偵察\n三次複查證據已保存｜原始K線未取得，不補畫");return;}long age=original.length()==0?0:event.cut-time(original.optJSONObject(original.length()-1))-60;info.setText(title+"｜待核\n取樣落後 "+age+" 秒"+(age>120?"｜過期":""));return;}
        HashMap<Long,JSONObject> lookup=new HashMap<>();for(JSONObject b:rows(arr(event.external,"stock")))lookup.put(time(b),b);
        int same=0,diff=0,missing=0,vol=0;double ref=Double.NaN;
        for(JSONObject b:rows(original)){if(time(b)+60>event.cut)continue;ref=num(b,"c");JSONObject c=lookup.get(time(b));if(c==null){missing++;continue;}boolean ok=true;for(String k:new String[]{"o","h","l","c"})if(Math.abs(num(b,k)-num(c,k))>0.0001)ok=false;if(ok)same++;else diff++;if(Double.isFinite(num(b,"v"))&&Double.isFinite(num(c,"v"))&&num(b,"v")!=num(c,"v"))vol++;}
        StringBuilder out=new StringBuilder(title+"｜"+event.source+"\nOHLC 同"+same+" 異"+diff+" 缺"+missing+"｜量差"+vol+"\n");
        for(int n:new int[]{5,10,20}){JSONObject b=lookup.get(((event.cut+n*60)/60)*60-60);out.append(n).append("分 ").append(b!=null&&Double.isFinite(ref)?String.format(Locale.TAIWAN,"%+.2f%%",(num(b,"c")/ref-1)*100):"待").append("  ");}
        if(event.kind.equals("TURN")||event.kind.equals("ATTACK"))out.append(turnPriceEvidence(event)).append(researchLine(event));
        info.setText(out);
    }
    private void run(Work task){
        if(busy||db==null){message("已有查詢或資料庫未就緒");return;}busy=true;message("查詢 PChome…");
        worker.submit(()->{try{Result a=task.run();runOnUiThread(()->{if(isDestroyed()||isFinishing())return;busy=false;try{save(a);}catch(Exception e){message("保存失敗："+e.getMessage());}});}catch(Exception ex){runOnUiThread(()->{if(isDestroyed()||isFinishing())return;busy=false;message("待核："+ex.getMessage());});}});
    }
    private void save(Result a)throws Exception{
        long id=a.id;db.beginTransaction();
        try{
            if(a.original!=null){if(a.original.has("selection_evidence")&&a.original.optJSONObject("selection_evidence")==inspectSnapshot){inspectSnapshot=null;inspectEventId=-1;}ContentValues v=new ContentValues();v.put("kind",a.kind);v.put("symbol",a.symbol);v.put("event_ts",a.cut);v.put("created_ts",now());v.put("payload",a.original.toString());id=db.insertOrThrow("events",null,v);}
            if(a.external!=null){ContentValues v=new ContentValues();v.put("event_id",id);v.put("created_ts",now());v.put("source",a.source);v.put("payload",a.external.toString());db.insertOrThrow("checks",null,v);}
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        refresh(id);message(a.message);if(a.copyVerification&&event!=null&&event.id==id)shareVerificationImage();
    }
    private String input(){try{return normalized(symbol.getText().toString());}catch(Exception e){message(e.getMessage());return null;}}
    private void captureOrToday(){
        ZonedDateTime z=dt(now());int minute=z.getHour()*60+z.getMinute();
        if(z.getDayOfWeek().getValue()<=5&&minute>=540&&minute<810)capture();else todayReplay();
    }
    private void todayReplay(){
        if(event!=null){loadLower(event,true);return;}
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
        final JSONObject selected=inspectSnapshot!=null&&inspectEventId<=0&&sym.equals(inspectSnapshot.optString("symbol"))?inspectSnapshot:null;
        final String nm=selected==null?lookupName(sym):selected.optString("stock_name",lookupName(sym));
        run(()->{Feed s=ScoutPatrol.captureLive(this,sym,source),m=null;String error="";long cut=now();String d=day(cut);
            JSONArray stock=slice(bands(s.bars),d,s.received,60);
            if(stock.length()==0)throw new IOException("今日尚無完整1分K");
            long age=cut-time(stock.getJSONObject(stock.length()-1))-60;
            if(age<0||age>120)throw new IOException("即時取樣過期 "+age+" 秒，未保存為新事件");
            try{m=fetch(sym.endsWith(".TWO")?"^TWOII":"^TWII","5m");}catch(Exception ex){error=ex.getMessage();}
            cut=now();
            JSONArray market=m==null?new JSONArray():slice(m.bars,d,Math.min(m.received,cut),300);
            // If the independently requested market feed arrived later, do not call it original evidence.
            if(m!=null&&m.received>cut){market=new JSONArray();error="大盤收到時間晚於個股凍結";m=null;}
            Result a=new Result();a.kind="MANUAL";a.symbol=sym;a.cut=cut;a.original=payload(stock,market,s,m,d,"PChome K / "+source+"成交量") .put("market_error",error).put("baseline",s.evidence.getDouble("quote_ref")).put("stock_name",nm);if(selected!=null)a.original.put("selection_evidence",selected);a.message="即時人工取樣已凍結｜非警報"+(market.length()==0?"｜大盤待補":"")+"｜量 "+s.evidence.optInt("volume_ready_bars")+"/"+stock.length()+"根已核";return a;});
    }
    private void replay(){
        String sym=input();if(sym==null)return;
        run(()->{Feed m=fetchYahoo(sym.endsWith(".TWO")?"^TWOII":"^TWII","5m"),s=fetch(sym,"1m");TreeSet<String> dates=new TreeSet<>();for(JSONObject b:rows(m.bars))if(day(time(b)).compareTo(day(m.received))<0)dates.add(day(time(b)));if(dates.isEmpty())throw new IOException("沒有前一交易日");
            String d=dates.last();long cut=open(d)+1110;JSONArray all=bands(s.bars),original=slice(all,d,cut,60),market=slice(m.bars,d,cut,300);
            if(original.length()==0||market.length()==0)throw new IOException("前日資料不足");
            Result a=new Result();a.kind="REPLAY";a.symbol=sym;a.cut=cut;a.original=payload(original,market,s,m,d,"Yahoo retrospective");a.external=payload(slice(all,d,s.received,60),slice(m.bars,d,m.received,300),s,m,d,"Yahoo replay");a.source="Yahoo replay";a.message="前日真實分K回放｜事後重建，不是當時警報";return a;});
    }
    private void verify(){
        if(event==null){todayReplay();return;}if(!event.kind.equals("DEMO")){loadLower(event,true);return;}if(event.kind.equals("DEMO")){message("模擬不能用真實行情核實");return;}
        final long id=event.id;final String d=day(event.cut),sym=event.symbol;
        if(LocalDate.parse(d).isBefore(dt(now()).toLocalDate().minusDays(7))){message("超出近期查詢範圍，保留已存資料");return;}
        run(()->{String ix=sym.endsWith(".TWO")?"^TWOII":"^TWII";Feed m=d.equals(day(now()))?fetch(ix,"5m"):fetchYahoo(ix,"5m");TreeSet<String> dates=new TreeSet<>();for(JSONObject b:rows(m.bars))dates.add(day(time(b)));while(dates.size()>2)dates.pollFirst();if(!dates.contains(d))throw new IOException("不在最近兩個大盤交易日");
            Feed s=ScoutPatrol.captureLive(this,sym,"PChome");JSONArray stock=slice(bands(s.bars),d,s.received,60),market=slice(m.bars,d,m.received,300);if(stock.length()==0||market.length()==0)throw new IOException("指定日期資料不足");
            Result a=new Result();a.id=id;a.source="PChome 個股 / MIS 大盤";a.external=payload(stock,market,s,m,d,a.source);a.message="同源重查另存｜原始資料不變｜未來K線不混入上圖";a.copyVerification=true;return a;});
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

    private void audit(){
        if(db==null)return;StringBuilder out=new StringBuilder();
        try(Cursor c=db.rawQuery("SELECT started_ts,finished_ts,payload FROM patrol_audit ORDER BY id DESC LIMIT 3",null)){
            while(c.moveToNext()){JSONObject a=new JSONObject(c.getString(2));out.append(stamp(c.getLong(0))).append(" ～ ").append(dt(c.getLong(1)).format(HMS)).append('\n').append("龍頭 ").append(a.optInt("total")).append("｜有效 ").append(a.optInt("valid")).append("｜達量 ").append(a.optInt("qualified")).append("｜精查 ").append(a.optInt("analysed")).append('\n');
                out.append("成交量 ").append(a.optString("volume_source","舊版")).append("｜1分K ").append(a.optInt("stock_ready")).append("｜新拐點 ").append(a.optInt("turn_count")).append('\n');
                for(JSONObject item:rows(a.optJSONArray("decisions")==null?new JSONArray():a.optJSONArray("decisions"))){
                    out.append(item.optString("symbol")).append("  ").append(item.has("lots")?item.optLong("lots")+"張  ":"").append(item.optString("reason"));
                    JSONObject turn=item.optJSONObject("turn");if(turn!=null)out.append("｜個股拐角 ").append(String.format(Locale.TAIWAN,"%+.1f°",turn.optDouble("stock_angle"))).append(item.optBoolean("turn_saved")?" 已存":" 已記錄");
                    out.append('\n');
                }
                out.append('\n');
            }
            if(out.length()==0)out.append("本機尚無已保存巡邏紀錄。若曾卸載或清除App資料，舊紀錄可能已遺失。盤後仍可輸入股票代號查今日行情。");
        }catch(Exception e){out.append("尚無巡邏紀錄：").append(e.getMessage());}
        out.append("\n===== 攻擊層最近取樣／待核 =====\n");
        try(Cursor c=db.rawQuery("SELECT symbol,event_ts,state,payload FROM attack_journal ORDER BY id DESC LIMIT 100",null)){while(c.moveToNext()){JSONObject p=new JSONObject(c.getString(3));out.append(stamp(c.getLong(1))).append(" ").append(c.getString(0)).append(" ").append(c.getString(2)).append("｜").append(p.optString("reason","")).append("｜").append(p.toString()).append('\n');}}catch(Exception ex){out.append("攻擊日誌待核：").append(ex.getMessage());}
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
    private String lookupName(String sym){
        if(sym==null||sym.isEmpty())return "股名待核";
        String code=sym.split("\\.",2)[0];
        try(SQLiteDatabase names=SQLiteDatabase.openDatabase("/storage/emulated/0/Documents/DaFuGui/DaFuGui_Mobile.sqlite",null,SQLiteDatabase.OPEN_READONLY);
            Cursor c=names.rawQuery("SELECT name FROM stocks WHERE code=? OR code=? LIMIT 1",new String[]{code,sym})){
            if(c.moveToFirst()){String n=c.getString(0);if(n!=null&&!n.trim().isEmpty()&&!n.equals(code))return n;}
        }catch(Exception ignored){}
        return "股名待核";
    }
    private String stockName(Event e){
        JSONObject m=e.original.optJSONObject("metrics"),s=selectionEvidence(e);
        String name=m==null?"":m.optString("stock_name");
        if(name.isEmpty()&&s!=null)name=s.optString("stock_name");
        if(name.isEmpty())name=e.original.optString("stock_name");
        if(name.isEmpty()||name.equals(e.symbol.split("\\.",2)[0]))name=lookupName(e.symbol);
        return name;
    }
    private JSONObject selectionEvidence(Event e){
        JSONObject saved=e.original.optJSONObject("selection_evidence");
        if(saved!=null&&e.symbol.equals(saved.optString("symbol")))return saved;
        if(inspectSnapshot!=null&&inspectEventId==e.id&&e.symbol.equals(inspectSnapshot.optString("symbol")))return inspectSnapshot;
        return null;
    }
    private static String snapshotLine(JSONObject snap){
        if(snap==null)return "原候選方向證據：未保存／待核";
        int d=snap.optInt("direction");String dir=d>0?"偏多":d<0?"偏空":"方向不明";
        return (snap.optBoolean("confirmed")?"核定":"初判")+dir+"｜證據 "+snap.optInt("direction_evidence")+"/3｜熱 "+snap.optString("heat","待核")+"｜"+snap.optString("reason","待核");
    }
    private static String reportTime(long t){return t>0?stamp(t):"待核";}
    private static void reportBars(StringBuilder out,String label,JSONArray bars,long anchor,int width){
        out.append("\n").append(label).append("｜總 ").append(bars.length()).append(" 根\n");
        long start=anchor>0?anchor-width*60L:0,end=anchor>0?anchor+width*60L:Long.MAX_VALUE;
        out.append("時間 O/H/L/C｜量(股)｜BB上/中/下\n");int n=0;
        for(JSONObject b:rows(bars)){long t=time(b);if(t<start||t>end)continue;
            out.append(reportTime(t)).append(" ");
            for(String k:new String[]{"o","h","l","c"})out.append(b.optString(k,"待核")).append("/");
            out.append("｜").append(b.optBoolean("volume_verified")?b.optString("v","待核"):"待核").append("｜");
            for(String k:new String[]{"upper","mid","lower"})out.append(b.optString(k,"待核")).append("/");
            out.append('\n');n++;
        }if(n==0)out.append("此視窗無有效資料\n");
    }
    private void shareVerificationImage(){
        if(event==null||chart.getWidth()==0||chart.getHeight()==0){message("請先取得核實圖");return;}
        try{
            Event e=event;JSONObject snap=selectionEvidence(e),trade=e.original.optJSONObject("trade_evidence"),m=e.original.optJSONObject("metrics");
            String detail=e.symbol+" "+stockName(e)+"｜"+SectorIndex.load().frozen(e.original,e.symbol)+"\n事件 #"+e.id+"｜"+stamp(e.cut)+"\n"+info.getText()+"\n"+snapshotLine(snap);
            if(snap!=null)detail+="\n觀測 "+reportTime(snap.optLong("observed_ts"))+"｜參考價 "+snap.optString("reference_price","待核")+"｜累計張 "+snap.optString("cumulative_lots","待核")+"\n"+snap.optString("detail","");
            if(trade!=null)detail+="\n原始取樣："+trade.toString();
            if(m!=null)detail+="\n原始事件："+m.toString();
            if(e.turnEval!=null)detail+="\n方向評估："+e.turnEval.toString();
            int w=Math.max(chart.getWidth(),720),pad=24;
            android.text.TextPaint paint=new android.text.TextPaint(Paint.ANTI_ALIAS_FLAG);paint.setColor(WHITE);paint.setTextSize(26);
            android.text.StaticLayout layout=android.text.StaticLayout.Builder.obtain(detail,0,detail.length(),paint,w-pad*2).setBreakStrategy(0).build();
            int ch=Math.round(chart.getHeight()*(float)w/chart.getWidth()),h=layout.getHeight()+ch+pad*3;
            Bitmap b=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);Canvas cv=new Canvas(b);cv.drawColor(0xff101012);cv.save();cv.translate(pad,pad);layout.draw(cv);cv.restore();cv.save();cv.translate(0,layout.getHeight()+pad*2);cv.scale((float)w/chart.getWidth(),(float)ch/chart.getHeight());chart.draw(cv);cv.restore();
            ContentValues values=new ContentValues();values.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME,"Scout_"+e.symbol+"_"+now()+".png");values.put(android.provider.MediaStore.Images.Media.MIME_TYPE,"image/png");values.put(android.provider.MediaStore.Images.Media.RELATIVE_PATH,"Pictures/DayTradeScout");
            android.net.Uri uri=getContentResolver().insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values);if(uri==null)throw new IOException("無法建立圖片");
            try(OutputStream os=getContentResolver().openOutputStream(uri)){if(os==null||!b.compress(Bitmap.CompressFormat.PNG,100,os))throw new IOException("圖片寫入失敗");}finally{b.recycle();}
            Intent send=new Intent(Intent.ACTION_SEND);send.setType("image/png");send.putExtra(Intent.EXTRA_STREAM,uri);send.setClipData(ClipData.newUri(getContentResolver(),"核實圖",uri));send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);startActivity(Intent.createChooser(send,"分享核實圖"));
        }catch(Exception ex){message("核實圖產生失敗："+ex.getMessage());}
    }
    private void copyVerification(){
        if(event==null){
            if(inspectSnapshot!=null){copyText("核實證據",inspectSymbol+" "+inspectName+"\n"+snapshotLine(inspectSnapshot)+"\n"+inspectSnapshot.toString()+"\nK線尚未取得","已複製候選證據");return;}
            message("先選擇個股或歷史事件");return;
        }
        Event e=event;JSONObject snap=selectionEvidence(e),m=e.original.optJSONObject("metrics"),trade=e.original.optJSONObject("trade_evidence");
        StringBuilder out=new StringBuilder("DayTradeScout R5 核實資料｜").append(e.symbol).append(" ").append(stockName(e)).append("\n事件 #").append(e.id).append("｜").append(e.kind).append("｜").append(reportTime(e.cut)).append("\n");
        out.append("板塊：").append(SectorIndex.load().frozen(e.original,e.symbol)).append("\n");
        out.append("【上圖 原始凍結／不可改寫】\n").append("來源 ").append(e.original.optString("source","待核")).append("｜收到 ").append(reportTime(e.original.optLong("fetched_ts"))).append("\n");
        if(snap!=null){out.append("【當時浮窗方向】\n").append(snapshotLine(snap)).append("\n選取 ").append(reportTime(snap.optLong("selected_at"))).append("｜觀測 ").append(reportTime(snap.optLong("observed_ts"))).append("｜參考價 ").append(snap.optString("reference_price","待核")).append("｜累計張 ").append(snap.optString("cumulative_lots","待核")).append("\n").append(snap.optString("detail","")).append("\n");}
        else out.append("當時浮窗候選快照：未保存（不以後來資料補寫）\n");
        if(m!=null)out.append("原始事件證據：").append(m.toString()).append("\n");
        if(e.turnEval!=null)out.append("獨立方向評估：").append(e.turnEval.toString()).append("\n");
        if(trade!=null)out.append("原始取樣／五檔／量核驗：").append(trade.toString()).append("\n");
        JSONObject market=e.original.optJSONObject("market_evidence");if(market!=null)out.append("大盤原始證據：").append(market.toString()).append("\n");
        if("TURN".equals(e.kind))out.append(turnR4Evidence(e)).append("\n");
        else if("ATTACK".equals(e.kind))out.append(turnPriceEvidence(e)).append("\n");
        reportBars(out,"原始個股1分K",arr(e.original,"stock"),e.cut,20);
        out.append("\n原始大盤5分K（事件前20分）\n");
        for(JSONObject b:rows(arr(e.original,"market")))if(time(b)>=e.cut-20*60&&time(b)+300<=e.cut)out.append(reportTime(time(b)+300)).append(" 收 ").append(b.optString("c","待核")).append("｜成交額億 ").append(b.optString("market_amount_yi","待核")).append("\n");
        JSONArray compare=lowerEventId==e.id?lowerBars:arr(e.external,"stock");
        out.append("\n【下圖 核實／事後資料，與原始分離】\n").append(lowerEventId==e.id?lowerLabel:e.source).append("\n");
        if(e.external!=null){out.append("另存核實來源 ").append(e.source).append("｜收到 ").append(reportTime(e.external.optLong("fetched_ts"))).append("\n");reportBars(out,"另存核實1分K",arr(e.external,"stock"),e.cut,30);}
        reportBars(out,"畫面下圖1分K",compare,e.cut,30);
        if("MANUAL".equals(e.kind)&&snap==null)out.append("\n人工取樣非警報，不補造原多空理由。");
        copyText("當沖偵察機核實資料",out.toString(),"已複製股名、原始方向證據及核實資料");
    }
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
        StringBuilder b=new StringBuilder("\ufeffevent_id,kind,symbol,event_time,dataset,source,source_url,fetched_time,bar_time,open,high,low,close,volume_raw,stock_lots_estimate,bb_mid,bb_upper,bb_lower,volume_source,volume_verified,pchome_raw_qty,market_node_time,market_amount_yi,market_cumulative_yi,direction_research_json,attack_evidence_json\n");
        for(int i=0;i<2;i++){JSONObject p=i==0?event.original:event.external;if(p==null)continue;
            for(String series:new String[]{"stock","market"})for(JSONObject x:rows(arr(p,series))){
                b.append(event.id).append(',').append(csv(event.kind)).append(',').append(csv(event.symbol)).append(',').append(csv(stamp(event.cut))).append(',').append(csv((i==0?"original":"external")+"_"+series)).append(',').append(csv(p.optString("source",i==0?event.kind:event.source))).append(',').append(csv(p.optString(series.equals("stock")?"source_url":"market_url"))).append(',').append(csv(stamp(p.optLong(series.equals("stock")?"fetched_ts":"market_fetched_ts",event.cut)))).append(',').append(csv(stamp(time(x))));
                for(String k:new String[]{"o","h","l","c","v"})b.append(',').append(x.optString(k,""));b.append(',').append(series.equals("stock")&&Double.isFinite(num(x,"v"))?Double.toString(num(x,"v")/1000):"");for(String k:new String[]{"mid","upper","lower"})b.append(',').append(x.optString(k,""));b.append(',').append(csv(x.optString("volume_source",p.optString("source","")))).append(',').append(x.optString("volume_verified","")).append(',').append(x.optString("pchome_raw_qty",""));b.append(',').append(x.has("market_node_ts")?csv(stamp(x.optLong("market_node_ts"))):"").append(',').append(x.optString("market_amount_yi","")).append(',').append(x.optString("market_cumulative_yi",""));JSONObject rr=research(event);b.append(',').append(i==0&&series.equals("stock")&&rr!=null&&time(x)+60==rr.optLong("feature_end_ts")?csv(rr.toString()):"");JSONObject am=event.original.optJSONObject("metrics");b.append(',').append(i==0&&event.kind.equals("ATTACK")&&series.equals("stock")&&am!=null&&time(x)+60==am.optLong("structure_ts")?csv(am.toString()):"");b.append('\n');
            }}
        pendingCsv=b.toString().getBytes(StandardCharsets.UTF_8);pendingName="event_"+event.id+".csv";Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/csv").putExtra(Intent.EXTRA_TITLE,pendingName);try{startActivityForResult(i,EXPORT);}catch(Exception e){pendingCsv=null;message("無法開啟匯出選擇器");}
    }
    @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);if(request!=EXPORT)return;try{if(result==RESULT_OK&&data!=null&&pendingCsv!=null){try(OutputStream out=getContentResolver().openOutputStream(data.getData(),"wt")){if(out==null)throw new IOException("無法寫入");out.write(pendingCsv);}message("已匯出 "+pendingName);}}catch(Exception e){message("匯出失敗："+e.getMessage());}finally{pendingCsv=null;}}
    @Override protected void onDestroy(){lowerGeneration++;if(lowerTask!=null)lowerTask.cancel(true);lowerWorker.shutdownNow();worker.shutdownNow();if(db!=null)db.close();super.onDestroy();}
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
            JSONArray orig=arr(event.original,"stock"),ext=arr(event.external,"stock");
            boolean inView=false;for(JSONArray series:new JSONArray[]{orig,ext})for(JSONObject b:rows(series))if(time(b)>=start&&time(b)<=end)inView=true;
            if(!inView&&viewStart<0&&!whole&&orig.length()>0){long last=time(orig.optJSONObject(orig.length()-1));start=Math.max(op,Math.min(close-1800,last-1500));end=start+1800;}
            double lo=Double.POSITIVE_INFINITY,hi=Double.NEGATIVE_INFINITY,maxv=1;
            for(JSONArray a:new JSONArray[]{orig,ext})for(JSONObject b:rows(a))if(time(b)>=start&&time(b)<=end){for(String k:new String[]{"l","h","upper","lower"}){double n=num(b,k);if(Double.isFinite(n)){lo=Math.min(lo,n);hi=Math.max(hi,n);}}if(Double.isFinite(num(b,"v")))maxv=Math.max(maxv,num(b,"v"));}
            double stockBase=num(event.original,"baseline"),marketBase=num(event.original,"market_baseline");
            if(Double.isFinite(stockBase)&&Double.isFinite(marketBase)&&marketBase>0)for(JSONObject b:rows(arr(event.original,"market"))){long t=time(b)+300;double val=stockBase*num(b,"c")/marketBase;if(t>=start&&t<=end&&Double.isFinite(val)){lo=Math.min(lo,val);hi=Math.max(hi,val);}}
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
                    ArrayList<JSONObject> mm=rows(m);for(int i=2;i<mm.size();i++){JSONObject aa=mm.get(i-2),bb=mm.get(i-1),cc=mm.get(i);if(time(bb)-time(aa)!=300||time(cc)-time(bb)!=300)continue;double s1=(num(bb,"c")-num(aa,"c"))/mb*100,s2=(num(cc,"c")-num(bb,"c"))/mb*100;if(s1*s2>=0)continue;long pivot=time(bb)+300,confirmed=time(cc)+300;double val=base*num(bb,"c")/mb;if((j==0&&confirmed>event.cut)||pivot<start||pivot>end||val<lo||val>hi)continue;double angle=Math.toDegrees(Math.atan(s2/.1)-Math.atan(s1/.1));text(c,String.format(Locale.TAIWAN,"%+.0f°",angle),Math.min(right-dp(26),x(pivot)+dp(3)),y(val,lo,hi,top,bottom)-dp(5),BLUE,10);}
                }
                if(event.cut>=start&&event.cut<=end){float xx=x(event.cut);line(c,xx,top,xx,volEnd,GOLD,1.5f);text(c,dt(event.cut).format(HMS),Math.min(right-dp(48),Math.max(left,xx-dp(24))),top+dp(11),GOLD,10);}
                if(cursor!=null&&cursor>=start&&cursor<=end)line(c,x(cursor),top,x(cursor),volEnd,WHITE,1);
                if(selected!=null){for(JSONObject b:rows(a))if(time(b)<=time(selected))cumulative+=num(b,"v");text(c,dt(time(selected)).format(HM)+" C "+price(num(selected,"c"))+"  "+(cursor==null?"累計 "+lots(cumulative):"量 "+lots(num(selected,"v")))+"張",left,j*h+dp(29),WHITE,11);}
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
                }else if(a.length()==0)text(c,"尚無資料",left+dp(25),top+(bottom-top)/2,GRAY,13);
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
