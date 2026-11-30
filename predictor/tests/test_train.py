import datetime as dt

import numpy as np
import pandas as pd

from predictor.train import forecast_table, train


def synthetic_examples(n=6000, seed=1):
    """Blue Line trains at platform A run 3 minutes behind the countdown during the morning rush; others don't."""
    rng = np.random.default_rng(seed)
    route = rng.choice(["blue", "red"], n)
    stop = rng.choice(["A", "B"], n)
    hour = rng.integers(0, 24, n)
    day = rng.integers(1, 8, n)
    rush = (route == "blue") & (stop == "A") & (hour >= 7) & (hour <= 9)
    target = np.where(rush, 3.0, 0.0) + rng.normal(0, 0.3, n)
    start = dt.date(2026, 11, 1)
    return pd.DataFrame({
        "date": [start + dt.timedelta(days=int(d)) for d in rng.integers(0, 21, n)],
        "route": route, "stop_id": stop, "hour": hour, "day_of_week": day,
        "lead_minutes": rng.uniform(3, 20, n), "is_delayed": rng.random(n) < 0.05,
        "target_minutes": target,
    })


def test_model_learns_the_rush_hour_lag_and_beats_trusting_the_countdown():
    examples = synthetic_examples()
    result = train(examples, epochs=30)

    assert result.beats_baseline
    assert result.model_mae < 0.6

    table = forecast_table(result, examples).set_index(["route", "stop_id", "hour", "day_of_week"])
    rush = table.loc[("blue", "A", 8, 2), "expected_extra_minutes"]
    quiet = table.loc[("red", "B", 8, 2), "expected_extra_minutes"]
    assert abs(rush - 3.0) < 1.0
    assert abs(quiet) < 1.0
    assert (table["samples"] > 0).all()
