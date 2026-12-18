package org.fred.daytradescout;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.zip.GZIPInputStream;
import javax.net.ssl.*;

/** DaFuGui Msg42 -> Msg46 trade-history protocol. One isolated connection per stock.
 * The history packet has no date: corroborate with dated trades before treating as live.
 */
final class PchomeMinute {
    static final String HOST="stojw.pchome.com.tw", PATH="/WEBSOCKET?SUBSCRIBE=0*1&USER=dir&PASSWORD=password";
    static final String SOURCE="wss://"+HOST+":443/WEBSOCKET (Msg46)";
    private static final int MAX=16*1024*1024;
    static final class Tick {
        final int second,price; final long qty,sub;final int order;
        Tick(int s,int p,long q,long sub,int i){second=s;price=p;qty=q;this.sub=sub;order=i;}
    }
    static final class Sample {
        final int second,price;final long lots;
        Sample(int s,int p,long l){second=s;price=p;lots=l;}
    }
    static final class Bar {
        final int minute;int o,h,l,c;long raw;
        Bar(Tick t){minute=t.second/60;o=h=l=c=t.price;raw=t.qty;}
        void add(Tick t){h=Math.max(h,t.price);l=Math.min(l,t.price);c=t.price;raw=Math.addExact(raw,t.qty);}
    }
    static final class Snapshot {
        final List<Tick> ticks;final long received;final long chartId;final String rawSummary;
        Snapshot(List<Tick> t,long r,long id,String raw){ticks=t;received=r;chartId=id;rawSummary=raw;}
    }
    static final class Match {
        final int scale,mode,count;final long yahooLots,rawSum;
        Match(int s,int m,int c,long y,long r){scale=s;mode=m;count=c;yahooLots=y;rawSum=r;}
    }
    static int u8(byte[] a,int p){return a[p]&255;}
    static int u16(byte[] a,int p){return u8(a,p)|(u8(a,p+1)<<8);}
    static long u32(byte[] a,int p){return (long)u8(a,p)|((long)u8(a,p+1)<<8)|((long)u8(a,p+2)<<16)|((long)u8(a,p+3)<<24);}
    static List<Tick> decodeTicks(byte[] raw,int size)throws IOException{
        if(size<20||size>255||raw.length<size||raw.length%size!=0)throw new IOException("Msg46 record size mismatch");
        ArrayList<Tick> out=new ArrayList<>();
        for(int i=0;i<raw.length;i+=size){
            int h=u8(raw,i),m=u8(raw,i+1),s=u8(raw,i+2);long p=u32(raw,i+11),q=u32(raw,i+15);
            if(h<8||h>14||m>59||s>59||p<100||p>1000000||q>500000)continue;
            int second=h*3600+m*60+s;
            if(second<32400||second>=48600||q==0)continue;
            out.add(new Tick(second,(int)p,q,size>=25?u32(raw,i+21):0,i/size));
        }
        out.sort(Comparator.comparingInt((Tick a)->a.second).thenComparingLong(a->a.sub).thenComparingInt(a->a.order));
        if(out.isEmpty())throw new IOException("Msg46 no actual trade ticks");return out;
    }
    static List<Bar> aggregate(List<Tick> ticks,int cutoffSecond){
        TreeMap<Integer,Bar> out=new TreeMap<>();
        for(Tick t:ticks){if((t.second/60+1)*60>cutoffSecond)continue;Bar b=out.get(t.second/60);if(b==null)out.put(t.second/60,new Bar(t));else b.add(t);}
        return new ArrayList<>(out.values());
    }
    private static int bucket(int second,int mode){return mode==0?second/5*5:mode==1?(second/5+1)*5:((second+4)/5)*5;}
    static Match verify(List<Tick> ticks,List<Sample> samples,int receiptSecond)throws IOException{
        if(ticks.isEmpty()||samples.isEmpty())throw new IOException("無重疊成交");
        int latest=ticks.get(ticks.size()-1).second,first=ticks.get(0).second;
        if(receiptSecond<latest||receiptSecond-latest>120)throw new IOException("PChome最新成交過期 "+(receiptSecond-latest)+"秒");
        Match best=null;boolean scaleAmbiguous=false,modeAmbiguous=false;
        for(int mode=0;mode<3;mode++){
            TreeMap<Integer,long[]> bins=new TreeMap<>();
            for(Tick t:ticks){long[] a=bins.computeIfAbsent(bucket(t.second,mode),v->new long[2]);a[0]+=t.qty;a[1]=t.price;}
            for(int scale:new int[]{1,1000}){
                int count=0,bad=0;long sy=0,sr=0;HashSet<String> distinct=new HashSet<>();
                for(Sample s:samples){
                    if(s.second%5!=0||s.second<first+5||s.second>latest-5||receiptSecond-s.second>150)continue;
                    long[] b=bins.get(s.second);if(b==null||b[0]!=s.lots*scale||b[1]!=s.price){bad++;continue;}
                    count++;sy+=s.lots;sr+=b[0];distinct.add(s.price+":"+s.lots);
                }
                if(bad!=0||count<3||distinct.size()<2)continue;
                if(best==null||count>best.count){best=new Match(scale,mode,count,sy,sr);scaleAmbiguous=modeAmbiguous=false;}
                else if(count==best.count){if(best.scale!=scale)scaleAmbiguous=true;if(best.mode!=mode)modeAmbiguous=true;}
            }
        }
        if(best==null||scaleAmbiguous)throw new IOException("PChome/Yahoo成交時間、價格或量未核合");
        return new Match(best.scale,modeAmbiguous?-1:best.mode,best.count,best.yahooLots,best.rawSum);
    }
    // A dated, varying sequence of Yahoo prices can verify price context independently of unit matching.
    // A price-only match does NOT validate raw PChome quantities.
    static Match verifyPrice(List<Tick> ticks,List<Sample> samples,int receiptSecond)throws IOException{
        if(ticks.isEmpty()||samples.isEmpty())throw new IOException("無成交可核");
        int latest=ticks.get(ticks.size()-1).second,first=ticks.get(0).second;
        if(receiptSecond<latest||receiptSecond-latest>120)throw new IOException("PChome最新成交過期 "+(receiptSecond-latest)+"秒");
        Match best=null;boolean ambiguous=false;
        for(int mode=0;mode<3;mode++){
            HashMap<Integer,Integer> prices=new HashMap<>();for(Tick t:ticks)prices.put(bucket(t.second,mode),t.price);
            int count=0,bad=0;HashSet<Integer> distinct=new HashSet<>();
            for(Sample s:samples){
                if(s.second%5!=0||s.second<first+5||s.second>latest-5||receiptSecond-s.second>150)continue;
                Integer b=prices.get(s.second);if(b==null||b!=s.price){bad++;continue;}count++;distinct.add(s.price);
            }
            if(bad!=0||count<3||distinct.size()<2)continue;
            if(best==null||count>best.count){best=new Match(0,mode,count,0,0);ambiguous=false;}else if(count==best.count)ambiguous=true;
        }
        if(best==null)throw new IOException("PChome交易日期／價格待核");
        return new Match(0,ambiguous?-1:best.mode,best.count,0,0);
    }
    static Long yahooMinute(Map<Integer,Sample> samples,int minute,int mode){
        if(mode!=0&&mode!=1)return null;long sum=0;
        for(int j=0;j<12;j++){Sample s=samples.get(minute*60+5*j+(mode==1?5:0));if(s==null)return null;sum+=s.lots;}
        return sum;
    }
    private static String hex(byte[] a,int from,int to){StringBuilder s=new StringBuilder();for(int i=from;i<to;i++){int b=a[i]&255;s.append(Character.forDigit(b>>4,16)).append(Character.forDigit(b&15,16));}return s.toString();}
    // Diagnostic only: no acceptance thresholds changed; count the actual rejection causes.
    static String diagnostics(List<Tick> ticks,List<Sample> samples,int receiptSecond){
        if(ticks.isEmpty())return "PC_NO_TICKS";
        int first=ticks.get(0).second,last=ticks.get(ticks.size()-1).second;
        StringBuilder out=new StringBuilder("ticks=").append(ticks.size()).append(" first_s=").append(first).append(" last_s=").append(last).append(" received_s=").append(receiptSecond).append(" yahoo_samples=").append(samples.size());
        for(int mode=0;mode<3;mode++){
            TreeMap<Integer,long[]> bins=new TreeMap<>();for(Tick t:ticks){long[] b=bins.computeIfAbsent(bucket(t.second,mode),v->new long[2]);b[0]+=t.qty;b[1]=t.price;}
            int eligible=0,missing=0,priceBad=0,priceOK=0,qty1=0,qty1000=0;HashSet<Integer> distinct=new HashSet<>();StringBuilder examples=new StringBuilder();
            for(Sample s:samples){if(s.second%5!=0||s.second<first+5||s.second>last-5||receiptSecond-s.second>150)continue;eligible++;long[] b=bins.get(s.second);
                if(b==null){missing++;continue;}if(b[1]!=s.price){priceBad++;if(examples.length()<220)examples.append(" [").append(s.second).append(" PC=").append(b[1]).append('/').append(b[0]).append(" Y=").append(s.price).append('/').append(s.lots).append(']');continue;}
                priceOK++;distinct.add(s.price);if(b[0]==s.lots)qty1++;if(b[0]==s.lots*1000)qty1000++;
            }
            out.append(" mode=").append(mode).append(" eligible=").append(eligible).append(" missing=").append(missing).append(" price_bad=").append(priceBad).append(" price_ok=").append(priceOK).append(" distinct=").append(distinct.size()).append(" qty1=").append(qty1).append(" qty1000=").append(qty1000).append(examples);
        }return out.toString();
    }
    private static byte[] unzip(byte[] a,int from,int len)throws IOException{
        if(from<0||len<=0||from+len>a.length)throw new IOException("Msg46 gzip bounds");
        ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buf=new byte[32768];
        try(GZIPInputStream gz=new GZIPInputStream(new ByteArrayInputStream(a,from,len))){
            for(int n;(n=gz.read(buf))!=-1;){if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();if(out.size()+n>64*1024*1024)throw new IOException("Msg46 unzip limit");out.write(buf,0,n);}
        }return out.toByteArray();
    }
    private static int packetSize(byte[] a,int off)throws IOException{
        int left=a.length-off;if(left<3)return 0;int type=u8(a,off),sub=u8(a,off+1);
        if(type==255){switch(sub){case 0:return 3;case 1:case 3:return 5;case 2:return 8;case 4:return 6;default:return -1;}}
        if(type==7)return sub==1?86:-1;
        int header,lengthAt;
        if(type==254||type==16){header=14;lengthAt=6;}
        else if(type==9){header=6;lengthAt=2;}
        else if(type>=40||type==10){header=7;lengthAt=3;}
        else return -1;
        if(left<header)return 0;long n=u32(a,off+lengthAt);
        if(n>MAX)throw new IOException("PChome packet size limit");return header+(int)n;
    }
    private static final class Protocol {
        byte[] pending=new byte[0];long id=0;List<Tick> ticks;String rawSummary="";
        void feed(byte[] msg,Ws ws)throws Exception{
            if(msg.length+pending.length>2*MAX)throw new IOException("PChome receive limit");
            byte[] a=Arrays.copyOf(pending,pending.length+msg.length);System.arraycopy(msg,0,a,pending.length,msg.length);
            int pos=0;
            while(pos<a.length){
                int n=packetSize(a,pos);if(n==0||n>a.length-pos)break;if(n<0){pos++;continue;}
                int type=u8(a,pos),sub=u8(a,pos+1);
                if(type==42&&n>=11&&id==0){
                    long hi=u16(a,pos+7),lo=u16(a,pos+9),candidate=(hi<<16)|lo;
                    if(hi>0&&hi<=4096&&lo>0&&candidate>=1000&&candidate<=999999999){id=candidate;ws.text("addSUBSCRIBE:46*"+id+"\n");}
                }else if(type==46&&sub==1&&n>=20&&id!=0){
                    long chart=((long)u16(a,pos+7)<<16)|u16(a,pos+9);
                    if(chart==id){
                        int size=u8(a,pos+11),at=pos+16;long len=u32(a,pos+12);
                        if(size<=0||len<=0||len>n-16){
                            at=-1;for(int i=pos+7;i+1<pos+n;i++)if(u8(a,i)==31&&u8(a,i+1)==139){at=i;break;}
                            if(at<0)throw new IOException("Msg46 gzip signature absent");len=pos+n-at;if(size<=0)size=25;
                        }
                        byte[] raw=unzip(a,at,(int)len);rawSummary="packet_bytes="+n+" gzip_bytes="+len+" decoded_bytes="+raw.length+" record_size="+size+" date_field=ABSENT head_hex="+hex(raw,0,Math.min(raw.length,size*3))+" tail_hex="+hex(raw,Math.max(0,raw.length-size*3),raw.length);ticks=decodeTicks(raw,size);return;
                    }
                }pos+=n;
            }
            pending=Arrays.copyOfRange(a,pos,a.length);
        }
    }
    static Snapshot fetch(String code,long deadlineMs)throws Exception{
        if(!code.matches("[1-9][0-9]{3}"))throw new IOException("invalid PChome code");
        long deadline=Math.min(deadlineMs,System.currentTimeMillis()+15000);
        try(Ws ws=new Ws(code,deadline)){
            String[] queries={"addSUBSCRIBE:255*1\n","sendQUERY:57*31*"+code+"\n","addSUBSCRIBEX:42*"+code+"\n","sendQUERY:254*1*TAChart\n","sendQUERY:57*15*"+code+"\n","sendQUERY:57*31*"+code+"\n","sendQUERY:57*9*"+code+"\n","sendQUERY:57*30*"+code+"\n"};
            for(String q:queries){ws.text(q);Thread.sleep(180);}
            Protocol parser=new Protocol();
            while(System.currentTimeMillis()<deadline&&!Thread.currentThread().isInterrupted()){
                byte[] msg=ws.binary();parser.feed(msg,ws);if(parser.ticks!=null)return new Snapshot(parser.ticks,System.currentTimeMillis()/1000,parser.id,parser.rawSummary);
            }throw new IOException("PChome Msg46 timeout");
        }
    }
    /** Minimal RFC6455 TLS client: authenticated TLS, masked client frames, bounded fragmented messages. */
    private static final class Ws implements Closeable {
        final SSLSocket socket;final DataInputStream in;final OutputStream out;final long deadline;
        final SecureRandom random=new SecureRandom();
        Ws(String code,long end)throws Exception{
            deadline=end;Socket plain=new Socket();SSLSocket tls=null;
            try{
                plain.connect(new InetSocketAddress(HOST,443),remaining(5000));
                tls=(SSLSocket)((SSLSocketFactory)SSLSocketFactory.getDefault()).createSocket(plain,HOST,443,true);
                SSLParameters ssl=tls.getSSLParameters();ssl.setEndpointIdentificationAlgorithm("HTTPS");tls.setSSLParameters(ssl);
                tls.setSoTimeout(remaining(5000));tls.startHandshake();
                socket=tls;in=new DataInputStream(new BufferedInputStream(socket.getInputStream()));out=socket.getOutputStream();
                byte[] key=new byte[16];random.nextBytes(key);String k=Base64.getEncoder().encodeToString(key);
                String request="GET "+PATH+" HTTP/1.1\r\nHost: "+HOST+"\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: "+k+"\r\nSec-WebSocket-Version: 13\r\nOrigin: https://pchome.megatime.com.tw\r\nReferer: https://pchome.megatime.com.tw/stock/sto0/ock1/sid"+code+".html\r\nUser-Agent: Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/120.0 Safari/537.36\r\n\r\n";
                out.write(request.getBytes(StandardCharsets.US_ASCII));out.flush();
                ByteArrayOutputStream h=new ByteArrayOutputStream();int tail=0;
                while(h.size()<16384){socket.setSoTimeout(remaining(5000));int c=in.read();if(c<0)throw new EOFException("PChome WS handshake");h.write(c);tail=(tail<<8)|c;if(tail==0x0d0a0d0a)break;}
                String response=h.toString("US-ASCII");String[] lines=response.split("\r\n");
                if(lines.length==0||!lines[0].matches("HTTP/1\\.[01] 101(?: .*)?"))throw new IOException("PChome WS "+(lines.length==0?"empty":lines[0]));
                String accept=Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((k+"258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)));
                boolean ok=false;for(String line:lines){int colon=line.indexOf(':');if(colon>0&&line.substring(0,colon).equalsIgnoreCase("Sec-WebSocket-Accept")&&line.substring(colon+1).trim().equals(accept))ok=true;}
                if(!ok)throw new IOException("PChome WS accept mismatch");
            }catch(Exception e){try{if(tls!=null)tls.close();else plain.close();}catch(IOException ignored){}throw e;}
        }
        int remaining(int cap)throws IOException{long n=deadline-System.currentTimeMillis();if(n<=0||Thread.currentThread().isInterrupted())throw new InterruptedIOException("PChome deadline");return (int)Math.min(n,cap);}
        void text(String s)throws IOException{frame(1,s.getBytes(StandardCharsets.UTF_8));}
        void frame(int opcode,byte[] data)throws IOException{
            remaining(15000);out.write(128|opcode);int n=data.length;
            if(n<126)out.write(128|n);else if(n<=65535){out.write(254);out.write(n>>8);out.write(n);}else{out.write(255);for(int i=7;i>=0;i--)out.write((int)((long)n>>(8*i)));}
            byte[] mask=new byte[4];random.nextBytes(mask);out.write(mask);
            byte[] copy=data.clone();for(int i=0;i<n;i++)copy[i]^=mask[i%4];out.write(copy);out.flush();
        }
        byte[] binary()throws IOException{
            ByteArrayOutputStream assembled=null;int kind=0;
            for(;;){
                socket.setSoTimeout(remaining(15000));int a=in.readUnsignedByte(),b=in.readUnsignedByte();boolean fin=(a&128)!=0;int opcode=a&15;
                if((a&112)!=0||(b&128)!=0)throw new IOException("invalid WS frame");
                long n=b&127;if(n==126)n=in.readUnsignedShort();else if(n==127)n=in.readLong();
                if(n<0||n>MAX)throw new IOException("WS frame limit");
                if(opcode>=8&&(!fin||n>125))throw new IOException("invalid control frame");
                byte[] data=new byte[(int)n];in.readFully(data);
                if(opcode==8)throw new EOFException("PChome WS closed");
                if(opcode==9){frame(10,data);continue;}if(opcode==10)continue;
                if(opcode==1||opcode==2){if(assembled!=null)throw new IOException("WS unexpected new frame");kind=opcode;assembled=new ByteArrayOutputStream();}
                else if(opcode!=0||assembled==null)throw new IOException("WS continuation mismatch");
                if(assembled.size()+data.length>MAX)throw new IOException("WS message limit");assembled.write(data);
                if(fin){byte[] result=assembled.toByteArray();assembled=null;if(kind==2)return result;}
            }
        }
        @Override public void close()throws IOException{socket.close();}
    }
}
