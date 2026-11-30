-- 'L' train countdown predictions collected every 2 minutes from the CTA Train Tracker locations API.
-- The Python model in predictor/ learns from these how far off countdowns usually are.
CREATE TABLE cta_train_observation (
    observed_at        timestamptz NOT NULL,
    route              text        NOT NULL,   -- red, blue, brn, g, org, p, pink, y
    run                text        NOT NULL,   -- train run number
    destination        text,
    next_station_id    text        NOT NULL,   -- Train Tracker station (map) id, e.g. 40350
    next_stop_id       text,                   -- platform id, the GTFS stop id without "cta:"
    predicted_arrival  timestamptz NOT NULL,
    is_approaching     boolean     NOT NULL,
    is_delayed         boolean     NOT NULL,
    lat                double precision,
    lon                double precision
);
CREATE INDEX cta_train_observation_time_idx ON cta_train_observation (observed_at);
CREATE INDEX cta_train_observation_run_idx ON cta_train_observation (route, run, next_station_id, observed_at);

-- Written by the Python trainer: expected extra minutes beyond the countdown, by platform, hour and weekday
CREATE TABLE cta_delay_forecast (
    route                   text     NOT NULL,
    stop_id                 text     NOT NULL,
    hour                    smallint NOT NULL,
    day_of_week             smallint NOT NULL,   -- 1 = Monday ... 7 = Sunday
    expected_extra_minutes  real     NOT NULL,
    samples                 integer  NOT NULL,
    trained_at              timestamptz NOT NULL,
    PRIMARY KEY (route, stop_id, hour, day_of_week)
);
