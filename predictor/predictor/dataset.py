"""Turns recorded Train Tracker countdowns into training examples.

Every 2 minutes the app records, for each train, its next station and predicted arrival time. For one train
heading to one station, the last prediction made just before it arrives is close to the real arrival time.
Each earlier prediction (made 3-20 minutes ahead) becomes one example:

    target = actual arrival - predicted arrival, in minutes  (positive = the train came later than promised)
"""

from __future__ import annotations

import pandas as pd

MIN_LEAD_MINUTES = 3
MAX_LEAD_MINUTES = 20
# The last prediction counts as the real arrival only if it was made this close to arriving
ARRIVAL_CERTAINTY_MINUTES = 2.0
ROUTES = ["red", "blue", "brn", "g", "org", "p", "pink", "y"]


def build_examples(observations: pd.DataFrame) -> pd.DataFrame:
    """One row per usable prediction.

    ``observations`` has the columns of the cta_train_observation table: observed_at, route, run,
    next_station_id, next_stop_id, predicted_arrival, is_approaching, is_delayed (times are timezone-aware).

    Returns columns: date, route, stop_id, hour, day_of_week (1 = Monday), lead_minutes, is_delayed, target_minutes.
    """
    columns = ["date", "route", "stop_id", "hour", "day_of_week", "lead_minutes", "is_delayed", "target_minutes"]
    if observations.empty:
        return pd.DataFrame(columns=columns)

    obs = observations.copy()
    obs["observed_at"] = pd.to_datetime(obs["observed_at"], utc=True).dt.tz_convert("America/Chicago")
    obs["predicted_arrival"] = pd.to_datetime(obs["predicted_arrival"], utc=True).dt.tz_convert("America/Chicago")
    obs["lead_minutes"] = (obs["predicted_arrival"] - obs["observed_at"]).dt.total_seconds() / 60
    obs = obs.sort_values("observed_at")

    # A train passes each station once per trip; a gap of more than 30 minutes means a new trip
    keys = ["route", "run", "next_station_id"]
    new_visit = obs.groupby(keys)["observed_at"].diff() > pd.Timedelta(minutes=30)
    obs["visit"] = new_visit.groupby([obs[k] for k in keys]).cumsum()

    rows = []
    for _, visit in obs.groupby(keys + ["visit"], sort=False):
        last = visit.iloc[-1]
        if not (last["is_approaching"] or last["lead_minutes"] <= ARRIVAL_CERTAINTY_MINUTES):
            continue  # never saw it arrive, so the real arrival time is unknown
        actual = last["predicted_arrival"]
        before = visit.iloc[:-1]   # the last reading is the "actual" time, not an example
        early = before[(before["lead_minutes"] >= MIN_LEAD_MINUTES) & (before["lead_minutes"] <= MAX_LEAD_MINUTES)]
        for _, row in early.iterrows():
            rows.append({
                "date": row["predicted_arrival"].date(),
                "route": row["route"],
                "stop_id": str(row["next_stop_id"] or row["next_station_id"]),
                "hour": int(row["predicted_arrival"].hour),
                "day_of_week": int(row["predicted_arrival"].isoweekday()),
                "lead_minutes": float(row["lead_minutes"]),
                "is_delayed": bool(row["is_delayed"]),
                "target_minutes": (actual - row["predicted_arrival"]).total_seconds() / 60,
            })
    return pd.DataFrame(rows, columns=columns)
