-- City of Chicago bike routes (Data Portal dataset hvv9-38ut), used to measure how much of a
-- bike route runs on a bike lane.
CREATE TABLE bike_lane (
    id            serial PRIMARY KEY,
    street        text,
    kind          text    NOT NULL,   -- e.g. Protected Bike Lane, Buffered Bike Lane, Bike Lane, Neighborhood Greenway
    is_lane       boolean NOT NULL,   -- a real lane or greenway (not just shared-lane markings)
    is_protected  boolean NOT NULL,   -- protected or buffered from traffic
    geom          geography(MultiLineString, 4326) NOT NULL
);
CREATE INDEX bike_lane_geom_idx ON bike_lane USING gist (geom);

-- When each outside dataset was last refreshed
CREATE TABLE dataset_refresh (
    name          text PRIMARY KEY,
    refreshed_at  timestamptz NOT NULL,
    row_count     integer     NOT NULL
);
