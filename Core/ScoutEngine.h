#pragma once
#include <QDateTime>
#include <QString>
#include <QVector>
#include <QTimer>
#include <QObject>
#include <QElapsedTimer>
#include <optional>
#include <functional>

namespace Scout {
inline constexpr qint64 TurnQuoteMaxAgeMs=120000;
inline constexpr qint64 StockBarMaxAgeMs=120000;
inline constexpr qint64 MarketBarMaxAgeMs=420000;
inline constexpr qint64 AttackTradeMaxAgeMs=30000;
struct Stock { QString market, symbol, name; };
struct Quote {
    QString market, symbol, source;
    qint64 observedMs=0, receivedMs=0;
    double price=0;
    std::optional<qint64> cumulativeLots;
    bool unitVerified=false, recentVolumeExhausted=false;
    bool recentVolumeKnown=false;
};
// A TURN decision is never an alert, including when route is NORMAL.
struct Decision {
    QString route, reason; int minimumLots=0;
    QString stage="TURN_SCREEN";
    bool alertAllowed=false;
    bool lowPriority=false;
};
int minimumLots(QDateTime now, bool verifiedTradingDay);
bool fresh(qint64 nowMs,qint64 evidenceMs,qint64 maxAgeMs);
Decision screen(const Stock&, const Quote&, QDateTime now, qint64 watermarkMs,
                bool verifiedTradingDay, qint64 turnMaxAgeMs=TurnQuoteMaxAgeMs);
class ScanScheduler final : public QObject {
    Q_OBJECT
public:
    using Clock=std::function<QDateTime()>;
    explicit ScanScheduler(QObject *parent=nullptr, Clock clock={}, int timeoutMs=105000);
    // Verified date must come from a trading-day authority; no weekday-only inference.
    bool start(const QDate &verifiedTradingDate);
    void stop();
    // 0 means not admitted. Every worker must carry its token and honor cancellation.
    quint64 begin();
    bool finish(quint64 generation);
    bool isCurrent(quint64 generation) const;
    qint64 watermark() const { return watermark_; }
    qint64 busySince() const { return busySince_; }
    bool running() const { return running_; }
signals:
    void scanRequested(quint64 generation);
    void scanCancelled(quint64 generation);
    void scanTimeout(quint64 generation);
private:
    bool inSession() const;
    void expire();
    Clock clock_;
    QTimer timer_, watchdog_, sessionGuard_;
    QElapsedTimer elapsed_;
    QDate verifiedDate_;
    int timeoutMs_;
    bool running_=false;
    quint64 generation_=0, active_=0;
    qint64 watermark_=0,busySince_=0;
};
}
