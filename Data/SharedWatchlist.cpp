#include "Data/SharedWatchlist.h"
#include <QSqlDatabase>
#include <QSqlQuery>
#include <QSqlError>
#include <QFileInfo>
#include <QRegularExpression>
#include <QUuid>
#include <QSet>
#include <QJsonArray>
#include <QJsonDocument>
#include <QCryptographicHash>
namespace Scout {
WatchlistResult SharedWatchlist::load(const QString &path,const Mapping &m) {
    WatchlistResult r;
    const QRegularExpression identifier("^[A-Za-z_][A-Za-z0-9_]*$");
    for(const auto &id:{m.table,m.symbol,m.name,m.market}) {
        if(!identifier.match(id).hasMatch()){r.error="UNVERIFIED_MAPPING";return r;}
    }
    if(!QFileInfo(path).isFile()){r.error="SHARED_DATABASE_NOT_ACCESSIBLE";return r;}
    const auto conn=QUuid::createUuid().toString();
    {
        auto db=QSqlDatabase::addDatabase("QSQLITE",conn);
        db.setConnectOptions("QSQLITE_OPEN_READONLY;QSQLITE_BUSY_TIMEOUT=3000");
        db.setDatabaseName(path);
        if(!db.open()) r.error=db.lastError().text();
        else {
            QSqlQuery q(db);
            if(!q.exec("PRAGMA query_only=ON")) r.error=q.lastError().text();
            else {
                const auto sql=QString("SELECT %1,%2,%3 FROM %4 ORDER BY %3,%1").arg(m.symbol,m.name,m.market,m.table);
                if(!q.exec(sql)) r.error=q.lastError().text();
                else {
                    QSet<QString> seen; QJsonArray rows;
                    while(q.next()){
                        Stock s{q.value(2).toString().trimmed(),q.value(0).toString().trimmed(),q.value(1).toString().trimmed()};
                        if((s.market!="TWSE"&&s.market!="TPEX")||s.symbol.isEmpty()||s.name.isEmpty()){
                            r.error="INVALID_WATCHLIST_ROW";break;
                        }
                        auto key=s.market+"/"+s.symbol;
                        if(seen.contains(key)){r.error="DUPLICATE_WATCHLIST_ROW";break;}
                        seen.insert(key);r.stocks.append(s);rows.append(QJsonArray{s.market,s.symbol,s.name});
                    }
                    if(q.lastError().isValid()) r.error=q.lastError().text();
                    if(r.error.isEmpty()) r.revision=QString::fromLatin1(QCryptographicHash::hash(QJsonDocument(rows).toJson(QJsonDocument::Compact),QCryptographicHash::Sha256).toHex());
                }
            }
        }
    }
    QSqlDatabase::removeDatabase(conn);
    if(!r.error.isEmpty()){r.stocks.clear();r.revision.clear();}
    return r;
}
}
