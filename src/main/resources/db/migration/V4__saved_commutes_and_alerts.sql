-- A phone or browser using the app. Identified by a random id kept in a cookie (no sign-up needed).
CREATE TABLE device (
    device_id   uuid PRIMARY KEY,
    created_at  timestamptz NOT NULL DEFAULT now(),
    last_seen   timestamptz NOT NULL DEFAULT now()
);

-- A trip someone saved, optionally with a leave-by reminder
CREATE TABLE saved_commute (
    id                 bigserial PRIMARY KEY,
    device_id          uuid    NOT NULL REFERENCES device ON DELETE CASCADE,
    name               text    NOT NULL,
    from_label         text    NOT NULL,
    from_detail        text,
    from_lat           double precision NOT NULL,
    from_lon           double precision NOT NULL,
    from_stop_id       text,
    from_kind          text    NOT NULL,
    to_label           text    NOT NULL,
    to_detail          text,
    to_lat             double precision NOT NULL,
    to_lon             double precision NOT NULL,
    to_stop_id         text,
    to_kind            text    NOT NULL,
    alert_enabled      boolean NOT NULL DEFAULT false,
    alert_days         smallint NOT NULL DEFAULT 31,   -- bit 0 = Monday ... bit 6 = Sunday (31 = weekdays)
    usual_departure    time,                           -- "I usually leave around"
    notify_minutes     smallint NOT NULL DEFAULT 10,   -- remind this many minutes before leaving
    last_notified_on   date,
    created_at         timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX saved_commute_device_idx ON saved_commute (device_id);

-- Where to send push notifications for a device (one per browser that allowed notifications)
CREATE TABLE push_subscription (
    id          bigserial PRIMARY KEY,
    device_id   uuid NOT NULL REFERENCES device ON DELETE CASCADE,
    endpoint    text NOT NULL UNIQUE,
    p256dh      text NOT NULL,
    auth        text NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now()
);

-- Small app-wide values, such as the key pair that signs push notifications
CREATE TABLE app_setting (
    name   text PRIMARY KEY,
    value  text NOT NULL
);
