#include "Data/ScoutRepository.h"
#include <QSqlQuery>
#include <QSqlError>
#include <QFile>
#include <QFileInfo>
#include <QDir>
#include <QUuid>
#include <QJsonDocument>
#include <QJsonObject>
#include <QVariant>
#include <cmath>
namespace Scout {
ScoutRepository::ScoutRepository():connection_(QUuid::createUuid().toString()){}
ScoutRepository::~ScoutRepository(){db_.close();db_=QSqlDatabase();QSqlDatabase::removeDatabase(connection_);}
bool ScoutRepository::fail(const QString &e){error_=e;return false;}
bool ScoutRepository::open(const QString &path){
    if(db_.isValid())return fail("ALREADY_OPEN");
    const QFileInfo fi(path);
    if(fi.fileName()!="DayTradeScout.db")return fail("REFUSE_NON_SCOUT_DATABASE");
    if(!QDir().mkpath(fi.absolutePath()))return fail("CANNOT_CREATE_SCOUT_DIRECTORY");
    const bool exists=fi.exists();
    db_=QSqlDatabase::addDatabase("QSQLITE",connection_);
    db_.setDatabaseName(fi.absoluteFilePath());
    if(!db_.open())return fail(db_.lastError().text());
    QSqlQuery q(db_);
    if(exists){
        if(!q.exec("SELECT value FROM schema_meta WHERE key='schema_version'")||!q.next()||q.value(0).toString()!="1")
            return fail("UNKNOWN_EXISTING_DATABASE_VERSION");
        q.finish();
        for(const QString &s:{"PRAGMA foreign_keys=ON","PRAGMA busy_timeout=3000"})
            if(!q.exec(s))return fail(q.lastError().text());
    }else{
        QFile f(":/SQL/schema_v1.sql");
        if(!f.open(QIODevice::ReadOnly))return fail("SCHEMA_MISSING");
        QString stmt;
        while(!f.atEnd()){
            auto line=QString::fromUtf8(f.readLine()).trimmed();
            if(line.isEmpty()||line.startsWith("--"))continue;
            stmt+=line+"\n";
            if(line.endsWith(';')){
                if(!q.exec(stmt)){const auto e=q.lastError().text();db_.rollback();return fail(e);}
                stmt.clear();
            }
        }
        if(!stmt.trimmed().isEmpty())return fail("INCOMPLETE_SCHEMA");
    }
    if(!q.exec("INSERT OR IGNORE INTO strategy_versions(created_ms,label,config_json,status) VALUES("+QString::number(QDateTime::currentMSecsSinceEpoch())+",'R1.0','{\"scan_interval_seconds\":120,\"early_lots\":1000,\"regular_lots\":3000,\"quote_max_age_ms\":120000}','RESEARCH')"))return fail(q.lastError().text());
    return true;
}
qint64 ScoutRepository::startRun(const QString &date,qint64 ms,const QString &mode,const QString &rev){
    QSqlQuery q(db_);
    q.prepare("INSERT INTO scan_runs(session_date,started_ms,version_id,mode,watchlist_revision,status) SELECT ?,?,version_id,?,?,'RUNNING' FROM strategy_versions WHERE label='R1.0'");
    q.addBindValue(date);q.addBindValue(ms);q.addBindValue(mode);q.addBindValue(rev);
    if(!q.exec()||q.numRowsAffected()!=1){fail(q.lastError().text());return -1;}return q.lastInsertId().toLongLong();
}
bool ScoutRepository::appendDecision(qint64 id,const Stock &s,const Quote &v,const Decision &d){
    QSqlQuery q(db_);
    q.prepare("INSERT INTO scan_decisions(scan_id,market,symbol,name_at_scan,observed_ms,received_ms,price,cumulative_lots,minimum_lots,route,reason_json) VALUES(?,?,?,?,?,?,?,?,?,?,?)");
    q.addBindValue(id);q.addBindValue(s.market);q.addBindValue(s.symbol);q.addBindValue(s.name);
    q.addBindValue(v.observedMs>0?QVariant(v.observedMs):QVariant());
    q.addBindValue(v.receivedMs>0?QVariant(v.receivedMs):QVariant());
    q.addBindValue(std::isfinite(v.price)&&v.price>0?QVariant(v.price):QVariant());
    q.addBindValue(v.unitVerified&&v.cumulativeLots&&*v.cumulativeLots>=0?QVariant(*v.cumulativeLots):QVariant());
    q.addBindValue(d.minimumLots);q.addBindValue(d.route);
    q.addBindValue(QString::fromUtf8(QJsonDocument(QJsonObject{{"reason",d.reason},{"source",v.source},{"stage",d.stage},{"alert_allowed",false},{"low_priority",d.lowPriority}}).toJson(QJsonDocument::Compact)));
    return q.exec()||fail(q.lastError().text());
}
bool ScoutRepository::finishRun(qint64 id,qint64 ms,const QString &status,const QString &note){
    if(status!="OK"&&status!="PARTIAL"&&status!="FAILED"&&status!="SKIPPED")return fail("INVALID_RUN_STATUS");
    QSqlQuery q(db_);
    q.prepare("UPDATE scan_runs SET finished_ms=?,status=?,note=? WHERE scan_id=? AND status='RUNNING' AND started_ms<=?");
    q.addBindValue(ms);q.addBindValue(status);q.addBindValue(note);q.addBindValue(id);q.addBindValue(ms);
    return (q.exec()&&q.numRowsAffected()==1)||fail(q.lastError().text());
}
}
