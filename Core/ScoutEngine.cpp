#include "Core/ScoutEngine.h"
#include <QTimeZone>
#include <cmath>
namespace Scout {
int minimumLots(QDateTime now, bool verifiedTradingDay) {
    if (!verifiedTradingDay || !now.isValid()) return -1;
    const auto t=now.toTimeZone(QTimeZone("Asia/Taipei"));
    if (t.date().dayOfWeek()>5 || t.time()<QTime(9,0) || t.time()>QTime(13,30)) return -1;
    return t.time()<QTime(9,5)?1000:3000;
}
Decision screen(const Stock &s,const Quote &q,QDateTime now,qint64 watermarkMs,
                bool verifiedTradingDay,qint64 maxAgeMs) {
    const int threshold=minimumLots(now,verifiedTradingDay);
    auto d=[&](QString route,QString reason){return Decision{route,reason,qMax(0,threshold)};};
    if(threshold<0) return d("EXCLUDED","OUTSIDE_VERIFIED_SESSION");
    const auto ms=now.toMSecsSinceEpoch();
    if(watermarkMs<=0 || q.observedMs<=watermarkMs) return d("UNAVAILABLE","BEFORE_STARTUP_WATERMARK");
    if((s.market!="TWSE" && s.market!="TPEX") || s.symbol.isEmpty() ||
       s.symbol!=q.symbol || s.market!=q.market || q.source.isEmpty() ||
       q.observedMs>q.receivedMs || q.receivedMs>ms || maxAgeMs<0 ||
       ms-q.observedMs>maxAgeMs || !std::isfinite(q.price) || q.price<=0)
        return d("UNAVAILABLE","INVALID_OR_STALE_QUOTE");
    if(!q.unitVerified || !q.cumulativeLots || *q.cumulativeLots<0)
        return d("UNAVAILABLE","VOLUME_UNIT_OR_VALUE_UNVERIFIED");
    if(*q.cumulativeLots<threshold) return d("EXCLUDED","BELOW_CUMULATIVE_VOLUME");
    if(!q.recentVolumeKnown) return d("UNAVAILABLE","RECENT_VOLUME_UNVERIFIED");
    if(q.recentVolumeExhausted) return d("EXCLUDED","RECENT_VOLUME_EXHAUSTED");
    return d("NORMAL","ELIGIBLE_FOR_ANALYSIS_NOT_ALERT");
}
ScanScheduler::ScanScheduler(QObject *p):QObject(p) {
    timer_.setInterval(120000);
    connect(&timer_,&QTimer::timeout,this,[this]{if(begin()) emit scanRequested();});
}
void ScanScheduler::start() {
    if(running_ || busy_) return;
    watermark_=QDateTime::currentMSecsSinceEpoch();
    running_=true; timer_.start();
}
void ScanScheduler::stop(){running_=false;timer_.stop();}
bool ScanScheduler::begin(){if(!running_||busy_)return false;busy_=true;return true;}
void ScanScheduler::finish(){busy_=false;}
}
