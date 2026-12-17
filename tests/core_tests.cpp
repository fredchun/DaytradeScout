#include <QCoreApplication>
#include <QEventLoop>
#include <QTimeZone>
#include <QTemporaryDir>
#include <QSqlQuery>
#include <QSqlDatabase>
#include <QFile>
#include <QCryptographicHash>
#include <iostream>
#include "Core/ScoutEngine.h"
#include "Data/ScoutRepository.h"
#include "Data/SharedWatchlist.h"
using namespace Scout;
#define CHECK(x) do{if(!(x)){std::cerr<<"FAIL line "<<__LINE__<<": "<<#x<<"\n";return 1;}}while(0)
int main(int argc,char **argv){
    QCoreApplication app(argc,argv);
    auto at=[](int h,int m){return QDateTime(QDate(2026,12,15),QTime(h,m),QTimeZone("Asia/Taipei"));};
    CHECK(minimumLots(at(8,59),true)==-1);
    CHECK(minimumLots(at(9,0),true)==1000);
    CHECK(minimumLots(at(9,4),true)==1000);
    CHECK(minimumLots(at(9,5),true)==3000);
    CHECK(minimumLots(at(9,30),true)==3000);
    CHECK(minimumLots(at(13,29),true)==3000);
    CHECK(minimumLots(at(13,30),true)==-1);
    CHECK(minimumLots(at(13,31),true)==-1);
    CHECK(minimumLots(at(9,0),false)==-1);
    Stock s{"TWSE","TEST","Fixture"};
    Quote q; q.market=s.market;q.symbol=s.symbol;q.source="SIM";q.price=100;q.cumulativeLots=999;
    q.unitVerified=true;q.recentVolumeKnown=true;
    auto now=at(9,4);q.observedMs=now.toMSecsSinceEpoch()-1000;q.receivedMs=q.observedMs+500;
    auto water=q.observedMs-1;
    CHECK(screen(s,q,now,water,true).reason=="BELOW_CUMULATIVE_VOLUME");
    q.cumulativeLots=1000;
    CHECK(screen(s,q,now,water,true).route=="NORMAL");
    CHECK(screen(s,q,now,q.observedMs,true).route=="UNAVAILABLE");
    q.recentVolumeExhausted=true;auto paused=screen(s,q,now,water,true);CHECK(paused.route=="NORMAL"&&paused.lowPriority&&!paused.alertAllowed&&paused.stage=="TURN_CANDIDATE");
    q.recentVolumeExhausted=false;q.unitVerified=false;CHECK(screen(s,q,now,water,true).route=="UNAVAILABLE");
    q.unitVerified=true;
    CHECK(!screen(s,q,now,water,true).alertAllowed);
    CHECK(screen(s,q,now,water,true).stage=="TURN_CANDIDATE");
    CHECK(fresh(121000,1000,StockBarMaxAgeMs)&&!fresh(121001,1000,StockBarMaxAgeMs));
    CHECK(fresh(421000,1000,MarketBarMaxAgeMs)&&!fresh(421001,1000,MarketBarMaxAgeMs));
    CHECK(fresh(31000,1000,AttackTradeMaxAgeMs)&&!fresh(31001,1000,AttackTradeMaxAgeMs));
    CHECK(!fresh(1000,1001,TurnQuoteMaxAgeMs));
    CHECK(screen(s,q,now,water,true,500).route=="UNAVAILABLE");
    auto simulated=at(8,59);
    ScanScheduler scheduler(nullptr,[&]{return simulated;},20);
    CHECK(!scheduler.start(simulated.date()));
    simulated=at(9,4);CHECK(!scheduler.start(QDate()));CHECK(!scheduler.start(simulated.date().addDays(-1)));
    CHECK(scheduler.start(simulated.date()));
    quint64 cancelled=0,timedOut=0;
    QObject::connect(&scheduler,&ScanScheduler::scanCancelled,[&](quint64 id){cancelled=id;});
    QObject::connect(&scheduler,&ScanScheduler::scanTimeout,[&](quint64 id){timedOut=id;});
    auto first=scheduler.begin();CHECK(first&&scheduler.isCurrent(first)&&scheduler.busySince()>0);
    CHECK(!scheduler.begin());CHECK(scheduler.finish(first));CHECK(!scheduler.finish(first));
    auto second=scheduler.begin();CHECK(second!=first);scheduler.stop();
    CHECK(cancelled==second&&!scheduler.running()&&!scheduler.isCurrent(second)&&!scheduler.begin());
    CHECK(scheduler.start(simulated.date()));auto third=scheduler.begin();CHECK(third!=second);
    CHECK(!scheduler.finish(second)&&scheduler.isCurrent(third));
    QEventLoop loop;QObject::connect(&scheduler,&ScanScheduler::scanTimeout,&loop,&QEventLoop::quit);
    QTimer::singleShot(1000,&loop,&QEventLoop::quit);loop.exec();
    CHECK(timedOut==third&&cancelled==third&&!scheduler.isCurrent(third)&&scheduler.busySince()==0);
    auto fourth=scheduler.begin();CHECK(fourth&&fourth!=third&&!scheduler.finish(third));
    simulated=at(13,30);CHECK(!scheduler.isCurrent(fourth)&&!scheduler.begin()&&!scheduler.running());
    CHECK(!scheduler.start(simulated.date()));
    simulated=QDateTime(QDate(2026,12,19),QTime(10,0),QTimeZone("Asia/Taipei"));CHECK(!scheduler.start(simulated.date()));
    QTemporaryDir tmp;CHECK(tmp.isValid());
    const auto path=tmp.filePath("shared.db");
    {
        auto db=QSqlDatabase::addDatabase("QSQLITE","fixture");db.setDatabaseName(path);CHECK(db.open());
        QSqlQuery sql(db);CHECK(sql.exec("CREATE TABLE leaders(code TEXT,name TEXT,market TEXT)"));CHECK(sql.exec("INSERT INTO leaders VALUES('TEST','Fixture','TWSE')"));
    }
    QSqlDatabase::removeDatabase("fixture");
    auto hash=[&](){QFile f(path);if(!f.open(QIODevice::ReadOnly))return QByteArray();return QCryptographicHash::hash(f.readAll(),QCryptographicHash::Sha256);};
    const auto before=hash();CHECK(!before.isEmpty());
    auto list=SharedWatchlist::load(path,{"leaders","code","name","market"});
    CHECK(list.error.isEmpty());CHECK(list.stocks.size()==1);CHECK(list.revision.size()==64);CHECK(hash()==before);
    CHECK(!SharedWatchlist::load(path,{"unknown","code","name","market"}).error.isEmpty());CHECK(hash()==before);
    {
        ScoutRepository repo;CHECK(repo.open(tmp.filePath("DayTradeScout.db")));
        auto run=repo.startRun("2026-12-15",now.toMSecsSinceEpoch(),"SIM",list.revision);CHECK(run>0);
        CHECK(repo.appendDecision(run,s,q,screen(s,q,now,water,true)));
        CHECK(!repo.appendDecision(run,s,q,screen(s,q,now,water,true)));
        CHECK(repo.finishRun(run,now.toMSecsSinceEpoch(),"OK"));
        CHECK(!repo.finishRun(run,now.toMSecsSinceEpoch(),"OK"));
    }
    {ScoutRepository repo;CHECK(repo.open(tmp.filePath("DayTradeScout.db")));}
    std::cout<<"Core offline tests passed (SIM only)\n";return 0;
}
