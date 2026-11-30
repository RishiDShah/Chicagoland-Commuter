"""A small neural network that predicts how many minutes later (or earlier) a train arrives than its countdown."""

from __future__ import annotations

import math

import numpy as np
import pandas as pd
import torch
from torch import nn

from .dataset import ROUTES


class Vocabulary:
    """Maps platform ids to numbers for the embedding layer; index 0 is "unknown"."""

    def __init__(self, stops: list[str]):
        self.index = {s: i + 1 for i, s in enumerate(sorted(set(stops)))}

    def __len__(self) -> int:
        return len(self.index) + 1

    def encode(self, stops) -> torch.Tensor:
        return torch.tensor([self.index.get(str(s), 0) for s in stops], dtype=torch.long)


class DelayModel(nn.Module):
    """Line, platform and weekday are learned embeddings; time of day goes in as a point on a circle."""

    def __init__(self, n_stops: int, hidden: int = 64):
        super().__init__()
        self.route = nn.Embedding(len(ROUTES) + 1, 4)
        self.stop = nn.Embedding(n_stops, 8)
        self.day = nn.Embedding(8, 3)
        self.mlp = nn.Sequential(
            nn.Linear(4 + 8 + 3 + 4, hidden),
            nn.ReLU(),
            nn.Linear(hidden, hidden),
            nn.ReLU(),
            nn.Linear(hidden, 1),
        )

    def forward(self, route, stop, day, numeric):
        x = torch.cat([self.route(route), self.stop(stop), self.day(day), numeric], dim=1)
        return self.mlp(x).squeeze(1)


def features(df: pd.DataFrame, vocab: Vocabulary) -> tuple[torch.Tensor, ...]:
    """Turns example rows into model inputs."""
    route = torch.tensor([ROUTES.index(r) + 1 if r in ROUTES else 0 for r in df["route"]], dtype=torch.long)
    stop = vocab.encode(df["stop_id"])
    day = torch.tensor(df["day_of_week"].astype(int).values, dtype=torch.long)
    angle = df["hour"].astype(float).values * (2 * math.pi / 24)
    numeric = torch.tensor(np.stack([
        np.sin(angle),
        np.cos(angle),
        df["lead_minutes"].astype(float).values / 10.0,
        df["is_delayed"].astype(float).values,
    ], axis=1), dtype=torch.float32)
    return route, stop, day, numeric
