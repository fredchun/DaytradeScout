package org.fred.daytradescout;
import java.util.*;
public class PchomeMinuteTest {
 static void c(boolean v){if(!v)throw new AssertionError();}
 static void put(byte[] a,int p,long v){for(int i=0;i<4;i++)a[p+i]=(byte)(v>>(8*i));}
 public static void main(String[] args)throws Exception{
  byte[] raw=new byte[25*6];
  int[] seconds={0,1,6,11,16,61};int[] prices={10000,10050,10100,10000,10150,10200};int[] qty={1000,2000,4000,6000,8000,9000};
  for(int i=0;i<seconds.length;i++){int p=i*25;raw[p]=9;raw[p+1]=(byte)(seconds[i]/60);raw[p+2]=(byte)(seconds[i]%60);put(raw,p+11,prices[i]);put(raw,p+15,qty[i]);}
  List<PchomeMinute.Tick> ticks=PchomeMinute.decodeTicks(raw,25);
  List<PchomeMinute.Bar> bars=PchomeMinute.aggregate(ticks,32460);
  c(bars.size()==1&&bars.get(0).raw==21000&&bars.get(0).o==10000&&bars.get(0).c==10150&&bars.get(0).h==10150&&bars.get(0).l==10000);
  List<PchomeMinute.Sample> samples=Arrays.asList(new PchomeMinute.Sample(32405,10100,4),new PchomeMinute.Sample(32410,10000,6),new PchomeMinute.Sample(32415,10150,8));
  PchomeMinute.Match m=PchomeMinute.verify(ticks,samples,32463);c(m.scale==1000&&m.mode==0&&m.count==3&&m.yahooLots==18);
  boolean refused=false;try{PchomeMinute.verify(ticks,Arrays.asList(new PchomeMinute.Sample(32405,10100,3),samples.get(1),samples.get(2)),32463);}catch(java.io.IOException e){refused=true;}c(refused);
  Map<Integer,PchomeMinute.Sample> map=new HashMap<>();for(int i=0;i<12;i++)map.put(32400+i*5,new PchomeMinute.Sample(32400+i*5,10000,i+1));c(PchomeMinute.yahooMinute(map,540,0)==78);map.remove(32405);c(PchomeMinute.yahooMinute(map,540,0)==null);c(PchomeMinute.yahooMinute(map,540,2)==null);
  String diag=PchomeMinute.diagnostics(ticks,samples,32463);c(diag.contains("price_ok=3")&&diag.contains("qty1000=3"));
  c(PchomeMinute.diagnostics(ticks,Collections.emptyList(),32463).contains("eligible=0"));
  System.out.println("PChome raw trade sums, closed bars, cross-check, Yahoo coverage PASS");
 }
}
