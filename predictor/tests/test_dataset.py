import pandas as pd

from predictor.dataset import build_examples


def obs(time, predicted, approaching=False, run="101", station="40350", delayed=False):
    return {
        "observed_at": pd.Timestamp(f"2026-12-01 {time}", tz="America/Chicago"),
        "route": "blue", "run": run, "next_station_id": station, "next_stop_id": "30069",
        "predicted_arrival": pd.Timestamp(f"2026-12-01 {predicted}", tz="America/Chicago"),
        "is_approaching": approaching, "is_delayed": delayed,
    }


def test_each_early_countdown_becomes_an_example_against_the_real_arrival():
    rows = [
        obs("08:00", "08:10"),            # 10 min ahead, said 8:10
        obs("08:02", "08:11"),
        obs("08:04", "08:12"),
        obs("08:06", "08:12:30"),
        obs("08:08", "08:13"),
        obs("08:10", "08:13"),            # 3 min ahead
        obs("08:12", "08:13", approaching=True),   # arriving: 8:13 is the real time
    ]
    examples = build_examples(pd.DataFrame(rows))

    assert list(examples["target_minutes"].round(2)) == [3.0, 2.0, 1.0, 0.5, 0.0, 0.0]
    assert list(examples["lead_minutes"].round(1)) == [10.0, 9.0, 8.0, 6.5, 5.0, 3.0]
    first = examples.iloc[0]
    assert (first["route"], first["stop_id"], first["hour"], first["day_of_week"]) == ("blue", "30069", 8, 2)


def test_trains_never_seen_arriving_are_skipped():
    rows = [obs("08:00", "08:10"), obs("08:02", "08:11")]   # disappears 9 minutes out
    assert build_examples(pd.DataFrame(rows)).empty


def test_a_later_trip_through_the_same_station_is_a_separate_visit():
    rows = [
        obs("08:00", "08:06"), obs("08:05", "08:07", approaching=True),
        obs("09:00", "09:06"), obs("09:05", "09:09", approaching=True),
    ]
    examples = build_examples(pd.DataFrame(rows))
    assert list(examples["target_minutes"].round(2)) == [1.0, 3.0]


def test_no_observations_gives_no_examples():
    assert build_examples(pd.DataFrame()).empty
