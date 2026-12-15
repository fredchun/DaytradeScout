#pragma once
#include <QDateTime>
#include <QString>
#include <QVector>
#include <QTimer>
#include <QObject>
#include <optional>
#include <functional>

namespace Scout {
struct Stock { QString market, symbol, name; };
struct Quote {
    QString market, symbol, source;
    qint64 observedMs=0, receivedMs=0;
    double price=0;
    std::optional<qint64> cumulativeLots;
    bool unitVerified=false, recentVolumeExhausted=false;
    bool recentVolumeKnown=false;
};
struct Decision { QString route, reason; int minimumLots=0; };
int minimumLots(QDateTime now, bool verifiedTradingDay);
Decision screen(const Stock&, const Quote&, QDateTime now, qint64 watermarkMs,
                bool verifiedTradingDay, qint64 maxAgeMs=120000);
class ScanScheduler final : public QObject {
    Q_OBJECT
public:
    explicit ScanScheduler(QObject *parent=nullptr);
    void start();
    void stop();
    bool begin();
    void finish();
    qint64 watermark() const { return watermark_; }
signals:
    void scanRequested();
private:
    QTimer timer_;
    bool running_=false, busy_=false;
    qint64 watermark_=0;
};
}
