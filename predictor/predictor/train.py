"""Trains the delay model on collected countdowns and writes forecasts the app shows on trip cards.

Run it once the app has collected a few weeks of data (COLLECT_TRAIN_DATA=true and a Train Tracker key):

    python -m predictor.train --db postgresql://commuter:PASSWORD@localhost:5432/commuter

The model is compared with simply trusting the countdown (a prediction of 0 extra minutes) on the most
recent days, which it never trains on. Forecasts are written only if it does better.
"""

from __future__ import annotations

import argparse
from dataclasses import dataclass

import numpy as np
import pandas as pd
import torch
from torch import nn

from .dataset import build_examples
from .model import DelayModel, Vocabulary, features

# Forecasts describe a typical countdown seen this far ahead, with no delay flag
FORECAST_LEAD_MINUTES = 8.0


@dataclass
class Result:
    model: DelayModel
    vocab: Vocabulary
    model_mae: float
    baseline_mae: float

    @property
    def beats_baseline(self) -> bool:
        return self.model_mae < self.baseline_mae


def train(examples: pd.DataFrame, epochs: int = 40, validation_days: int = 7, seed: int = 7) -> Result:
    """Trains on all but the last ``validation_days`` distinct days and measures error on those."""
    torch.manual_seed(seed)
    dates = sorted(examples["date"].unique())
    if len(dates) > validation_days:
        valid_mask = examples["date"].isin(dates[-validation_days:])
    else:
        # Too few days to hold some back: check on a random fifth instead
        valid_mask = pd.Series(np.random.default_rng(seed).random(len(examples)) < 0.2, index=examples.index)
    train_df, valid_df = examples[~valid_mask], examples[valid_mask]

    vocab = Vocabulary(list(train_df["stop_id"]))
    model = DelayModel(len(vocab))
    optimizer = torch.optim.Adam(model.parameters(), lr=3e-3)
    loss_fn = nn.HuberLoss(delta=2.0)

    inputs = features(train_df, vocab)
    target = torch.tensor(train_df["target_minutes"].values, dtype=torch.float32)
    n = len(target)
    for _ in range(epochs):
        model.train()
        order = torch.randperm(n)
        for start in range(0, n, 512):
            batch = order[start:start + 512]
            optimizer.zero_grad()
            loss = loss_fn(model(*(x[batch] for x in inputs)), target[batch])
            loss.backward()
            optimizer.step()

    model.eval()
    with torch.no_grad():
        valid_target = torch.tensor(valid_df["target_minutes"].values, dtype=torch.float32)
        predicted = model(*features(valid_df, vocab))
        model_mae = float((predicted - valid_target).abs().mean()) if len(valid_df) else float("nan")
        baseline_mae = float(valid_target.abs().mean()) if len(valid_df) else float("nan")
    return Result(model, vocab, model_mae, baseline_mae)


def forecast_table(result: Result, examples: pd.DataFrame) -> pd.DataFrame:
    """Expected extra minutes for every (route, platform, hour, weekday) seen in the data."""
    groups = (examples.groupby(["route", "stop_id", "hour", "day_of_week"]).size()
              .reset_index(name="samples"))
    if groups.empty:
        return groups.assign(expected_extra_minutes=[])
    query = groups.assign(lead_minutes=FORECAST_LEAD_MINUTES, is_delayed=False)
    with torch.no_grad():
        groups["expected_extra_minutes"] = result.model(*features(query, result.vocab)).numpy().round(2)
    return groups


def load_observations(db: str, days: int) -> pd.DataFrame:
    import psycopg

    with psycopg.connect(db) as conn, conn.cursor() as cur:
        cur.execute("""
            SELECT observed_at, route, run, next_station_id, next_stop_id, predicted_arrival,
                   is_approaching, is_delayed
            FROM cta_train_observation
            WHERE observed_at > now() - make_interval(days => %s)
        """, (days,))
        cols = [c.name for c in cur.description]
        return pd.DataFrame(cur.fetchall(), columns=cols)


def save_forecasts(db: str, table: pd.DataFrame) -> None:
    import psycopg

    with psycopg.connect(db) as conn, conn.cursor() as cur:
        cur.execute("DELETE FROM cta_delay_forecast")
        cur.executemany("""
            INSERT INTO cta_delay_forecast (route, stop_id, hour, day_of_week, expected_extra_minutes, samples, trained_at)
            VALUES (%s, %s, %s, %s, %s, %s, now())
        """, [(r.route, r.stop_id, int(r.hour), int(r.day_of_week), float(r.expected_extra_minutes), int(r.samples))
              for r in table.itertuples()])


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--db", required=True, help="PostgreSQL URL of the app's database")
    parser.add_argument("--days", type=int, default=60, help="how many days of observations to use")
    parser.add_argument("--epochs", type=int, default=40)
    args = parser.parse_args()

    observations = load_observations(args.db, args.days)
    examples = build_examples(observations)
    if len(examples) < 1000:
        print(f"Only {len(examples)} examples so far; let the app collect more data first.")
        return
    result = train(examples, epochs=args.epochs)
    print(f"{len(examples)} examples · model error {result.model_mae:.2f} min · "
          f"trusting the countdown {result.baseline_mae:.2f} min")
    if not result.beats_baseline:
        print("The model isn't better than the countdown yet; forecasts not updated.")
        return
    table = forecast_table(result, examples)
    save_forecasts(args.db, table)
    print(f"Saved {len(table)} forecasts.")


if __name__ == "__main__":
    main()
