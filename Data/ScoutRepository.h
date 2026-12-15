#pragma once
#include "Core/ScoutEngine.h"
#include <QSqlDatabase>
namespace Scout {
class ScoutRepository {
public:
    ScoutRepository();
    ~ScoutRepository();
    ScoutRepository(const ScoutRepository&)=delete;
    ScoutRepository& operator=(const ScoutRepository&)=delete;
    bool open(const QString &path);
    QString error() const {return error_;}
    qint64 startRun(const QString &date,qint64 startedMs,const QString &mode,const QString &revision);
    bool appendDecision(qint64 scanId,const Stock&,const Quote&,const Decision&);
    bool finishRun(qint64 scanId,qint64 finishedMs,const QString &status,const QString &note={});
private:
    QString connection_,error_;
    QSqlDatabase db_;
    bool fail(const QString&);
};
}
