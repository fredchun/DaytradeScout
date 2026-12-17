package org.fred.daytradescout;

import java.util.*;

/**
 * TURN -> ATTACK research kernel. Direction, heat and coverage are distinct.
 * Fixed time windows, unique exchange observations, no absolute volume bonus.
 * All numeric thresholds are provisional, NOT validated trading probabilities.
 * Book imbalance is a snapshot proxy, not event-by-event OFI.
 */
final class AttackRules {
    static final int PERIOD=30, WINDOW=180, STALE=90;
    static final double ENTER_HEAT=1.3, EXIT_HEAT=.8, IMBALANCE=.25, MIN_MOVE_PP=.10;
    static final class Sample {
        final long time,lots,bid,ask;
        final double price;
        Sample(long t,long v,long b,long a,double p){time=t;lots=v;bid=b;ask=a;price=p;}
        double imbalance(){return bid+ask>0?(double)(bid-ask)/(bid+ask):Double.NaN;}
        boolean valid(){return time>0&&lots>=0&&bid>=0&&ask>=0&&bid+ask>0&&Double.isFinite(price)&&price>0;}
    }
    static final class Result {
        final int direction,preliminary,confidence,consistent,intervals;
        final double heat,move,imbalance;
        final boolean cool,conflict;
        Result(int d,int p,int confidence,int c,int n,double h,double m,double i,boolean low,boolean bad){direction=d;preliminary=p;this.confidence=confidence;consistent=c;intervals=n;heat=h;move=m;imbalance=i;cool=low;conflict=bad;}
    }
    static double speed(Sample a,Sample b){
        long dt=b.time-a.time,dv=b.lots-a.lots;
        return dt>=10&&dt<=180&&dv>=0?(double)dv/dt:Double.NaN;
    }
    static double median(Collection<Double> data){
        ArrayList<Double> xs=new ArrayList<>();
        for(double d:data)if(Double.isFinite(d)&&d>=0)xs.add(d);
        if(xs.size()<2)return Double.NaN;
        Collections.sort(xs);int n=xs.size();return n%2==0?(xs.get(n/2-1)+xs.get(n/2))/2:xs.get(n/2);
    }
    static boolean append(ArrayDeque<Sample> q,Sample s){
        if(!s.valid())return false;
        Sample p=q.peekLast();
        if(p!=null&&(s.time-p.time<10||s.lots<p.lots))return false;
        if(p!=null&&s.time-p.time>STALE)q.clear();
        q.addLast(s);while(!q.isEmpty()&&s.time-q.peekFirst().time>WINDOW)q.removeFirst();return true;
    }
    static Result evaluate(ArrayDeque<Sample> q,double baseline,int structure,double tick){
        ArrayList<Sample> xs=new ArrayList<>(q);
        if(xs.size()<2){boolean conflict=!xs.isEmpty()&&structure!=0&&xs.get(0).imbalance()*structure<=-IMBALANCE;int p=conflict?0:structure;return new Result(0,p,p==0?0:1,0,0,Double.NaN,0,Double.NaN,false,conflict);}
        Sample last=xs.get(xs.size()-1),first=last;
        for(int i=xs.size()-2;i>=0;i--){Sample p=xs.get(i);if(last.time-p.time>WINDOW)break;first=p;}
        int start=xs.indexOf(first),n=0,up=0,down=0;double im=0;
        for(int i=start+1;i<xs.size();i++){
            Sample a=xs.get(i-1),b=xs.get(i);double imbalance=b.imbalance(),rate=speed(a,b);
            if(!Double.isFinite(rate)||!Double.isFinite(imbalance))continue;
            n++;im+=imbalance;
            // Flat prices are not positive direction evidence; a stale quote cannot be repeated.
            if(rate>0&&imbalance>=IMBALANCE&&b.price>a.price)up++;
            if(rate>0&&imbalance<=-IMBALANCE&&b.price<a.price)down++;
        }
        double move=(last.price/first.price-1)*100;
        double rate=speed(first,last);
        double heat=Double.isFinite(baseline)&&baseline>0&&Double.isFinite(rate)?rate/baseline:Double.NaN;
        double avg=n==0?Double.NaN:im/n;
        int pd=Math.abs(move)>=MIN_MOVE_PP-1e-9&&Math.abs(last.price-first.price)>=tick-1e-9?(move>0?1:-1):0;
        boolean conflict=(pd>0&&avg<=-IMBALANCE)||(pd<0&&avg>=IMBALANCE)||(structure!=0&&pd!=0&&structure!=pd);
        int support=pd>0?up:pd<0?down:0;
        Sample previous=xs.get(xs.size()-2);
        boolean latestOpposite=pd!=0&&pd*(last.price-previous.price)<0;
        conflict=conflict||latestOpposite;
        int dir=n>=2&&last.time-first.time>=30&&pd!=0&&!conflict&&structure==pd&&support>=2&&support*3>=n*2&&pd*avg>=IMBALANCE&&heat>=ENTER_HEAT?pd:0;
        // D: preliminary hypothesis, independent of heat. C: evidence count, not a calibrated probability.
        // A single book snapshot is never sufficient; require either completed price structure
        // or actual price movement supported by book imbalance. Any clear contradiction vetoes D.
        int shortDir=Math.abs(last.price-first.price)>=tick-1e-9&&last.price!=first.price?(move>0?1:-1):0;
        boolean contradiction=conflict||(shortDir!=0&&shortDir*avg<=-IMBALANCE)||(shortDir!=0&&structure==-shortDir);
        if(structure!=0&&last.imbalance()*structure<=-IMBALANCE)contradiction=true;
        if(shortDir!=0&&(shortDir*(last.price-previous.price)<0||shortDir*last.imbalance()<=-IMBALANCE))contradiction=true;
        int preliminary=contradiction?0:shortDir!=0&&shortDir*avg>=IMBALANCE&&(shortDir>0?up:down)>=1?shortDir:structure;
        int confidence=preliminary==0?0:1;
        if(preliminary!=0&&shortDir==preliminary&&preliminary*avg>=IMBALANCE)confidence++;
        if(preliminary!=0&&structure==preliminary&&confidence>=2&&(preliminary>0?up:down)>=2)confidence++;
        if(contradiction)dir=0;
        return new Result(dir,preliminary,confidence,support,n,heat,move,avg,Double.isFinite(heat)&&heat<EXIT_HEAT,contradiction);
    }
}
