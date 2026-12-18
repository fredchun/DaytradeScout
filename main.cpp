#include <QGuiApplication>
#include <QQmlApplicationEngine>
#include <QQmlContext>
#include <QStandardPaths>
#include "Data/ScoutRepository.h"
#ifdef Q_OS_ANDROID
#include <QJniObject>
#include <QCoreApplication>
#include <QVariant>
#endif
class OverlayBridge : public QObject {
    Q_OBJECT
public:
    using QObject::QObject;
    Q_INVOKABLE void openOverlay() {
#ifdef Q_OS_ANDROID
        QNativeInterface::QAndroidApplication::runOnAndroidMainThread([]() -> QVariant {
            auto ctx=QNativeInterface::QAndroidApplication::context();
            if(ctx.isValid()) ctx.callMethod<void>("openScoutOverlay");
            return {};
        });
#endif
    }
    Q_INVOKABLE void openDataAccess() {
#ifdef Q_OS_ANDROID
        QNativeInterface::QAndroidApplication::runOnAndroidMainThread([]() -> QVariant {
            auto ctx=QNativeInterface::QAndroidApplication::context();
            if(ctx.isValid()) ctx.callMethod<void>("openDataAccess");
            return {};
        });
#endif
    }
    Q_INVOKABLE void stopOverlay() {
#ifdef Q_OS_ANDROID
        QNativeInterface::QAndroidApplication::runOnAndroidMainThread([]() -> QVariant {
            auto ctx=QNativeInterface::QAndroidApplication::context();
            if(ctx.isValid()) ctx.callMethod<void>("stopScoutOverlay");
            return {};
        });
#endif
    }
};
int main(int argc,char **argv){
    QGuiApplication app(argc,argv);
    QCoreApplication::setOrganizationName("Fred");
    QCoreApplication::setApplicationName("DayTradeScout");
    QCoreApplication::setApplicationVersion(QStringLiteral(SCOUT_APP_VERSION));
    Scout::ScoutRepository repo;
    const auto path=QStandardPaths::writableLocation(QStandardPaths::AppDataLocation)+"/DayTradeScout.db";
    const bool ok=repo.open(path);
    OverlayBridge bridge;
    QQmlApplicationEngine engine;
    engine.rootContext()->setContextProperty("overlayBridge",&bridge);
    engine.rootContext()->setContextProperty("dbStatus",ok?QStringLiteral("獨立證據庫已就緒"):repo.error());
    engine.rootContext()->setContextProperty("dbPath",path);
    engine.loadFromModule("DayTradeScout","ScoutPanel");
    if(engine.rootObjects().isEmpty())return 1;
    return app.exec();
}

#include "main.moc"
