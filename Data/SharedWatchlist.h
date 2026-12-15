#pragma once
#include "Core/ScoutEngine.h"
namespace Scout {
struct Mapping { QString table, symbol, name, market; };
struct WatchlistResult { QVector<Stock> stocks; QString revision, error; };
class SharedWatchlist {
public:
    static WatchlistResult load(const QString &path,const Mapping &mapping);
};
}
