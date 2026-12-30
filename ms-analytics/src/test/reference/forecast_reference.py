# Reference values for the forecast strategies of ms-analytics, computed apart from the Java code (plain Python, no
# library): the tests of the Java implementation compare against the numbers this prints.
import math

Z80 = 1.2815515655446004


def moving_average(y, window=8):
    def mean_before(t):
        part = y[max(0, t - window):t]
        return sum(part) / len(part)
    errors = [y[t] - mean_before(t) for t in range(1, len(y))]
    deviation = math.sqrt(sum(e * e for e in errors) / len(errors)) if errors else 0.0
    return mean_before(len(y)), deviation


def holt(y, alpha, beta):
    level, trend = y[0], y[1] - y[0]
    sse, count = 0.0, 0
    for t in range(1, len(y)):
        error = y[t] - (level + trend)
        sse += error * error
        count += 1
        new_level = alpha * y[t] + (1 - alpha) * (level + trend)
        trend = beta * (new_level - level) + (1 - beta) * trend
        level = new_level
    return level, trend, sse, math.sqrt(sse / count)


def holt_best(y):
    best = None
    for a in range(1, 10):
        for b in range(1, 10):
            alpha, beta = a / 10.0, b / 10.0
            level, trend, sse, deviation = holt(y, alpha, beta)
            if best is None or sse < best[0]:
                best = (sse, alpha, beta, level, trend, deviation)
    return best


def holt_winters(y, m, alpha, beta, gamma):
    first = sum(y[0:m]) / m
    second = sum(y[m:2 * m]) / m
    level, trend = first, (second - first) / m
    season = [((y[i] - first) + (y[m + i] - second)) / 2 for i in range(m)]
    sse = 0.0
    for t in range(len(y)):
        s = season[t % m]
        error = y[t] - (level + trend + s)
        sse += error * error
        new_level = alpha * (y[t] - s) + (1 - alpha) * (level + trend)
        trend = beta * (new_level - level) + (1 - beta) * trend
        season[t % m] = gamma * (y[t] - new_level) + (1 - gamma) * s
        level = new_level
    return level, trend, season, sse, math.sqrt(sse / len(y))


def holt_winters_best(y, m):
    best = None
    for alpha in (0.1, 0.2, 0.3, 0.5):
        for beta in (0.01, 0.05, 0.1):
            for gamma in (0.1, 0.3, 0.5):
                level, trend, season, sse, deviation = holt_winters(y, m, alpha, beta, gamma)
                if best is None or sse < best[0]:
                    best = (sse, alpha, beta, gamma, level, trend, season, deviation)
    return best


def hw_forecast(n, m, level, trend, season, h):
    return level + h * trend + season[(n + h - 1) % m]


def interval(forecast, deviation, h):
    half = Z80 * deviation * math.sqrt(h)
    low = max(0.0, forecast - half)
    return max(0.0, forecast), low, max(low, forecast + half)


S1 = [12, 15, 14, 18, 20, 19, 23, 25, 24, 28, 30, 29]
S2 = [10, 14, 8, 25, 16, 22, 14, 35, 15, 27, 18, 40, 24, 30, 22, 49]   # four seasons of four

print("moving average S1:", moving_average(S1))
print("moving average of 3:", moving_average([4, 0, 5]))
print("holt S1 0.5 0.3:", holt(S1, 0.5, 0.3))
print("holt S1 best:", holt_best(S1))
sse, alpha, beta, level, trend, deviation = holt_best(S1)
print("holt S1 forecasts 1..4:", [level + h * trend for h in range(1, 5)])
print("holt S1 interval h=1,4:", interval(level + trend, deviation, 1), interval(level + 4 * trend, deviation, 4))
print("hw S2 0.3 0.1 0.2:", holt_winters(S2, 4, 0.3, 0.1, 0.2))
best = holt_winters_best(S2, 4)
print("hw S2 best:", best)
sse, alpha, beta, gamma, level, trend, season, deviation = best
print("hw S2 forecasts 1..6:", [hw_forecast(len(S2), 4, level, trend, season, h) for h in range(1, 7)])
falling = [9, 7, 6, 4, 3, 1, 1, 0, 0, 0, 0, 0]
sse, alpha, beta, level, trend, deviation = holt_best(falling)
print("holt falling best:", (alpha, beta, level, trend, deviation), [level + h * trend for h in range(1, 5)])


# Backtest with a rolling origin: the last 8 weeks, each one forecast one step ahead from the weeks before it.
def backtest(y, fit_and_forecast, weeks=8):
    rows = []
    for origin in range(len(y) - weeks, len(y)):
        forecast, deviation = fit_and_forecast(y[:origin])
        demand, low, high = interval(forecast, deviation, 1)
        rows.append((origin, demand, low, high, y[origin]))
    absolute = [abs(actual - demand) for (_, demand, _, _, actual) in rows]
    total = sum(actual for (*_, actual) in rows)
    wape = sum(absolute) / total if total > 0 else None
    parts = [abs(actual - demand) / actual for (_, demand, _, _, actual) in rows if actual > 0]
    mape = sum(parts) / len(parts) if parts else None
    skipped = sum(1 for (*_, actual) in rows if actual == 0)
    coverage = sum(1 for (_, _, low, high, actual) in rows if low <= actual <= high) / len(rows)
    return rows, mape, skipped, wape, coverage


def ma_fit(y):
    return moving_average(y)


def holt_fit(y):
    sse, alpha, beta, level, trend, deviation = holt_best(y)
    return level + trend, deviation


B1 = [12, 15, 14, 18, 20, 19, 23, 25, 24, 28, 30, 29, 0, 31, 35, 0, 36, 40, 38, 41]
for name, fit in (("moving average", ma_fit), ("holt", holt_fit)):
    rows, mape, skipped, wape, coverage = backtest(B1, fit)
    print("backtest B1", name, "mape", mape, "skipped", skipped, "wape", wape, "coverage", coverage)
    print("   rows", rows)

# A yearly pattern: 110 weeks of a level that grows half a unit a week, plus a pattern that repeats every 52 weeks.
Y52 = [100 + t // 2 + ((t % 52) * 7) % 13 - 6 for t in range(110)]
best = holt_winters_best(Y52, 52)
sse, alpha, beta, gamma, level, trend, season, deviation = best
print("hw Y52 best:", (alpha, beta, gamma, level, trend, deviation))
print("hw Y52 forecasts 1..8:", [hw_forecast(len(Y52), 52, level, trend, season, h) for h in range(1, 9)])
print("hw Y52 truth 1..8:", [100 + t // 2 + ((t % 52) * 7) % 13 - 6 for t in range(110, 118)])
print("holt Y52 forecasts 1..8:", (lambda b: [b[3] + h * b[4] for h in range(1, 9)])(holt_best(Y52)))


# The whole choice for one series: which method, its errors over the same backtest weeks and the next four weeks.
def hw_fit(y):
    sse, alpha, beta, gamma, level, trend, season, deviation = holt_winters_best(y, 52)
    return hw_forecast(len(y), 52, level, trend, season, 1), deviation


def forecaster(y):
    n = len(y)
    if n < 4:
        return "INSUFFICIENT_DATA"
    weeks = min(8, n - 4)
    results = {}
    if weeks > 0:
        results["MOVING_AVERAGE"] = backtest(y, ma_fit, weeks)
        if n >= 12:
            results["HOLT"] = backtest(y, holt_fit, weeks)
            if n - 8 >= 104:
                results["HOLT_WINTERS"] = backtest(y, hw_fit, weeks)
    best = "MOVING_AVERAGE"
    for name in ("HOLT", "HOLT_WINTERS"):
        if name in results:
            error = sum(abs(actual - demand) for (_, demand, _, _, actual) in results[name][0])
            best_error = sum(abs(actual - demand) for (_, demand, _, _, actual) in results[best][0])
            if error < best_error:
                best = name
    if best == "MOVING_AVERAGE":
        forecast, deviation = moving_average(y)
        ahead = [interval(forecast, deviation, h) for h in range(1, 5)]
    elif best == "HOLT":
        sse, alpha, beta, level, trend, deviation = holt_best(y)
        ahead = [interval(level + h * trend, deviation, h) for h in range(1, 5)]
    else:
        sse, alpha, beta, gamma, level, trend, season, deviation = holt_winters_best(y, 52)
        ahead = [interval(hw_forecast(n, 52, level, trend, season, h), deviation, h) for h in range(1, 5)]
    return best, weeks, {name: result[1:] for name, result in results.items()}, ahead


def yearly(t):
    return 100 + t // 2 + ((t % 52) * 7) % 13 - 6


print("forecaster B1:", forecaster(B1))
print("forecaster 4 weeks:", forecaster([4, 0, 5, 3]))
print("forecaster 11 linear:", forecaster([3 * t + 5 for t in range(11)]))
print("forecaster 12 linear:", forecaster([3 * t + 5 for t in range(12)]))
print("forecaster 111 yearly:", forecaster([yearly(t) for t in range(111)]))
print("forecaster 112 yearly:", forecaster([yearly(t) for t in range(112)]))
print("forecaster falling:", forecaster([9, 7, 6, 4, 3, 1, 1, 0, 0, 0, 0, 0, 0, 0]))
ZEROS = [5, 6, 4, 7, 5, 6, 0, 0, 0, 0, 0, 0, 0, 0]
print("backtest zeros:", backtest(ZEROS, ma_fit)[1:])


# The same with a season five times as strong: only now the seasonal method is worth its two years of history.
def strong(t):
    return 200 + t // 2 + 5 * (((t % 52) * 7) % 13 - 6)


print("forecaster 111 strong:", forecaster([strong(t) for t in range(111)]))
print("forecaster 112 strong:", forecaster([strong(t) for t in range(112)]))
print("forecaster 164 strong:", forecaster([strong(t) for t in range(164)]))
