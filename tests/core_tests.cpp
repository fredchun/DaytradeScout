#include <QCoreApplication>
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
    CHECK(minimumLots(at(13,30),true)==3000);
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
    q.recentVolumeExhausted=true;CHECK(screen(s,q,now,water,true).route=="EXCLUDED");
    q.recentVolumeExhausted=false;q.unitVerified=false;CHECK(screen(s,q,now,water,true).route=="UNAVAILABLE");
    q.unitVerified=true;
    ScanScheduler scheduler;scheduler.start();CHECK(scheduler.begin());CHECK(!scheduler.begin());scheduler.finish();CHECK(scheduler.begin());scheduler.finish();scheduler.stop();CHECK(!scheduler.begin());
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
