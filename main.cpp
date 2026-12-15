#include <QGuiApplication>
#include <QQmlApplicationEngine>
#include <QQmlContext>
#include <QStandardPaths>
#include "Data/ScoutRepository.h"
int main(int argc,char **argv){
    QGuiApplication app(argc,argv);
    QCoreApplication::setOrganizationName("Fred");
    QCoreApplication::setApplicationName("DayTradeScout");
    Scout::ScoutRepository repo;
    const auto path=QStandardPaths::writableLocation(QStandardPaths::AppDataLocation)+"/DayTradeScout.db";
    const bool ok=repo.open(path);
    QQmlApplicationEngine engine;
    engine.rootContext()->setContextProperty("dbStatus",ok?QStringLiteral("獨立證據庫已就緒"):repo.error());
    engine.rootContext()->setContextProperty("dbPath",path);
    engine.loadFromModule("DayTradeScout","ScoutPanel");
    if(engine.rootObjects().isEmpty())return 1;
    return app.exec();
}
