#include "Core/ScoutEngine.h"
#include <QTimeZone>
#include <cmath>
#include <utility>
namespace Scout {
static QDateTime taipei(QDateTime t){return t.toTimeZone(QTimeZone("Asia/Taipei"));}
int minimumLots(QDateTime now, bool verifiedTradingDay) {
    if (!verifiedTradingDay || !now.isValid()) return -1;
    const auto t=taipei(now);
    if (t.date().dayOfWeek()>5 || t.time()<QTime(9,0) || t.time()>=QTime(13,30)) return -1;
    return t.time()<QTime(9,5)?1000:3000;
}
bool fresh(qint64 nowMs,qint64 evidenceMs,qint64 maxAgeMs){
    return evidenceMs>0&&nowMs>=evidenceMs&&maxAgeMs>=0&&nowMs-evidenceMs<=maxAgeMs;
}
Decision screen(const Stock &s,const Quote &q,QDateTime now,qint64 watermarkMs,
                bool verifiedTradingDay,qint64 turnMaxAgeMs) {
    const int threshold=minimumLots(now,verifiedTradingDay);
    auto d=[&](QString route,QString reason){return Decision{route,reason,qMax(0,threshold)};};
    if(threshold<0) return d("EXCLUDED","OUTSIDE_VERIFIED_SESSION");
    const auto ms=now.toMSecsSinceEpoch();
    if(watermarkMs<=0 || q.observedMs<=watermarkMs) return d("UNAVAILABLE","BEFORE_STARTUP_WATERMARK");
    const auto observed=taipei(QDateTime::fromMSecsSinceEpoch(q.observedMs));
    if((s.market!="TWSE" && s.market!="TPEX") || s.symbol.isEmpty() ||
       s.symbol!=q.symbol || s.market!=q.market || q.source.isEmpty() ||
       q.observedMs>q.receivedMs || q.receivedMs>ms ||
       !fresh(ms,q.observedMs,qMin(turnMaxAgeMs,TurnQuoteMaxAgeMs)) ||
       observed.date()!=taipei(now).date() || minimumLots(observed,true)<0 ||
       !std::isfinite(q.price) || q.price<=0)
        return d("UNAVAILABLE","INVALID_OR_STALE_QUOTE");
    if(!q.unitVerified || !q.cumulativeLots || *q.cumulativeLots<0)
        return d("UNAVAILABLE","VOLUME_UNIT_OR_VALUE_UNVERIFIED");
    if(*q.cumulativeLots<threshold) return d("EXCLUDED","BELOW_CUMULATIVE_VOLUME");
    if(!q.recentVolumeKnown) return d("UNAVAILABLE","RECENT_VOLUME_UNVERIFIED");
    Decision eligible=d("NORMAL",q.recentVolumeExhausted?"RECENT_VOLUME_PAUSED_OBSERVE_ONLY":"ELIGIBLE_FOR_ANALYSIS_NOT_ALERT");
    eligible.stage="TURN_CANDIDATE";
    eligible.lowPriority=q.recentVolumeExhausted;
    return eligible;
}
ScanScheduler::ScanScheduler(QObject *p, Clock clock,int timeoutMs):QObject(p),
    clock_(clock?std::move(clock):Clock([]{return QDateTime::currentDateTime();})),
    timeoutMs_(qBound(1,timeoutMs,119000)) {
    timer_.setInterval(120000);
    watchdog_.setSingleShot(true);watchdog_.setTimerType(Qt::PreciseTimer);
    sessionGuard_.setInterval(1000);
    connect(&timer_,&QTimer::timeout,this,[this]{const auto token=begin();if(token)emit scanRequested(token);});
    connect(&watchdog_,&QTimer::timeout,this,&ScanScheduler::expire);
    connect(&sessionGuard_,&QTimer::timeout,this,[this]{if(running_&&!inSession())stop();});
}
bool ScanScheduler::inSession() const {
    const auto t=clock_();return t.isValid()&&verifiedDate_.isValid()&&taipei(t).date()==verifiedDate_&&minimumLots(t,true)>0;
}
bool ScanScheduler::start(const QDate &verifiedTradingDate) {
    if(running_){if(verifiedDate_==verifiedTradingDate&&inSession())return true;stop();}
    verifiedDate_=verifiedTradingDate;
    if(!inSession())return false;
    watermark_=clock_().toMSecsSinceEpoch();
    running_=true;timer_.start();sessionGuard_.start();return true;
}
void ScanScheduler::stop(){
    const auto old=active_;running_=false;active_=0;busySince_=0;++generation_;
    timer_.stop();watchdog_.stop();sessionGuard_.stop();elapsed_.invalidate();
    if(old)emit scanCancelled(old);
}
quint64 ScanScheduler::begin(){
    if(!running_)return 0;
    if(!inSession()){stop();return 0;}
    if(active_){if(elapsed_.hasExpired(timeoutMs_))expire();else return 0;}
    if(!running_||!inSession()||active_)return 0;
    active_=++generation_;busySince_=clock_().toMSecsSinceEpoch();
    elapsed_.start();watchdog_.start(timeoutMs_);return active_;
}
bool ScanScheduler::isCurrent(quint64 token) const{
    return running_&&token!=0&&token==active_&&inSession()&&elapsed_.isValid()&&!elapsed_.hasExpired(timeoutMs_);
}
bool ScanScheduler::finish(quint64 token){
    if(!isCurrent(token))return false;
    active_=0;busySince_=0;watchdog_.stop();elapsed_.invalidate();return true;
}
void ScanScheduler::expire(){
    const auto old=active_;if(!old)return;
    active_=0;busySince_=0;++generation_;watchdog_.stop();elapsed_.invalidate();
    emit scanCancelled(old);emit scanTimeout(old);
}
}
