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
    Q_INVOKABLE QString dashboardJson() const {
#ifdef Q_OS_ANDROID
        auto obj=QJniObject::callStaticObjectMethod<jstring>("org/fred/daytradescout/ScoutService","dashboardJson");
        if(obj.isValid())return obj.toString();
#endif
        return QStringLiteral("{}");
    }
    Q_INVOKABLE void startDashboard(){
#ifdef Q_OS_ANDROID
        QNativeInterface::QAndroidApplication::runOnAndroidMainThread([]()->QVariant{auto ctx=QNativeInterface::QAndroidApplication::context();if(ctx.isValid())ctx.callMethod<void>("startScoutDashboard");return {};});
#endif
    }
    Q_INVOKABLE void openHistory(qint64 id,const QString &symbol,bool mtk){
#ifdef Q_OS_ANDROID
        QNativeInterface::QAndroidApplication::runOnAndroidMainThread([id,symbol,mtk]()->QVariant{auto ctx=QNativeInterface::QAndroidApplication::context();auto code=QJniObject::fromString(symbol);if(ctx.isValid())ctx.callMethod<void>("openScoutHistory",jlong(id),code.object<jstring>(),jboolean(mtk));return {};});
#endif
    }
    Q_INVOKABLE void openReview(qint64 id,const QString &symbol){
#ifdef Q_OS_ANDROID
        QNativeInterface::QAndroidApplication::runOnAndroidMainThread([id,symbol]()->QVariant{auto ctx=QNativeInterface::QAndroidApplication::context();auto code=QJniObject::fromString(symbol);if(ctx.isValid())ctx.callMethod<void>("openScoutReview",jlong(id),code.object<jstring>());return {};});
#endif
    }
    Q_INVOKABLE bool autoObservation() const {
#ifdef Q_OS_ANDROID
        auto ctx=QNativeInterface::QAndroidApplication::context();
        if(ctx.isValid())return ctx.callMethod<jboolean>("scoutAutoObservation");
#endif
        return false;
    }
    Q_INVOKABLE void setAutoObservation(bool enabled){
#ifdef Q_OS_ANDROID
        QNativeInterface::QAndroidApplication::runOnAndroidMainThread([enabled]()->QVariant{auto ctx=QNativeInterface::QAndroidApplication::context();if(ctx.isValid())ctx.callMethod<void>("setScoutAutoObservation",jboolean(enabled));return {};});
#endif
    }
    Q_INVOKABLE void openObservation(const QString &symbol){
#ifdef Q_OS_ANDROID
        QNativeInterface::QAndroidApplication::runOnAndroidMainThread([symbol]()->QVariant{auto ctx=QNativeInterface::QAndroidApplication::context();auto code=QJniObject::fromString(symbol);if(ctx.isValid())ctx.callMethod<void>("openScoutObservation",code.object<jstring>());return {};});
#endif
    }
    Q_INVOKABLE void setWatchGroup(const QString &group){
#ifdef Q_OS_ANDROID
        QNativeInterface::QAndroidApplication::runOnAndroidMainThread([group]()->QVariant{auto ctx=QNativeInterface::QAndroidApplication::context();auto val=QJniObject::fromString(group);if(ctx.isValid())ctx.callMethod<void>("setScoutWatchGroup",val.object<jstring>());return {};});
#endif
    }
    Q_INVOKABLE QString scanFilterJson() const {
#ifdef Q_OS_ANDROID
        auto ctx=QNativeInterface::QAndroidApplication::context();
        if(ctx.isValid()){auto value=ctx.callObjectMethod<jstring>("scoutFilterJson");if(value.isValid())return value.toString();}
#endif
        return QStringLiteral("{}");
    }
    Q_INVOKABLE bool setScanFilterJson(const QString &json){
#ifdef Q_OS_ANDROID
        auto ctx=QNativeInterface::QAndroidApplication::context();
        auto value=QJniObject::fromString(json);
        if(ctx.isValid())return ctx.callMethod<jboolean>("setScoutFiltersJson",value.object<jstring>());
#endif
        Q_UNUSED(json);
        return false;
    }
    Q_INVOKABLE void setSource(const QString &source){
#ifdef Q_OS_ANDROID
        QNativeInterface::QAndroidApplication::runOnAndroidMainThread([source]()->QVariant{auto ctx=QNativeInterface::QAndroidApplication::context();auto val=QJniObject::fromString(source);if(ctx.isValid())ctx.callMethod<void>("setScoutSource",val.object<jstring>());return {};});
#endif
    }
    Q_INVOKABLE void cycleIconOpacity(){
#ifdef Q_OS_ANDROID
        QNativeInterface::QAndroidApplication::runOnAndroidMainThread([]()->QVariant{auto ctx=QNativeInterface::QAndroidApplication::context();if(ctx.isValid())ctx.callMethod<void>("cycleScoutIconOpacity");return {};});
#endif
    }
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
