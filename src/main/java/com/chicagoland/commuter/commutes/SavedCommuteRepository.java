package com.chicagoland.commuter.commutes;

import com.chicagoland.commuter.places.Place;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Time;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Saved commutes and devices in the database. */
@Repository
public class SavedCommuteRepository {

    private final JdbcTemplate jdbc;

    public SavedCommuteRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Records that a device used the app, creating it the first time. */
    public void touchDevice(UUID deviceId) {
        jdbc.update("""
                INSERT INTO device (device_id) VALUES (?)
                ON CONFLICT (device_id) DO UPDATE SET last_seen = now()
                """, deviceId);
    }

    public long save(SavedCommute c) {
        touchDevice(c.deviceId());
        return jdbc.queryForObject("""
                INSERT INTO saved_commute (device_id, name, from_label, from_detail, from_lat, from_lon, from_stop_id,
                    from_kind, to_label, to_detail, to_lat, to_lon, to_stop_id, to_kind, alert_enabled, alert_days,
                    usual_departure, notify_minutes)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                RETURNING id
                """, Long.class, c.deviceId(), c.name(),
                c.from().label(), c.from().detail(), c.from().lat(), c.from().lon(), c.from().stopId(), c.from().kind().name(),
                c.to().label(), c.to().detail(), c.to().lat(), c.to().lon(), c.to().stopId(), c.to().kind().name(),
                c.alertEnabled(), SavedCommute.toMask(c.alertDays()),
                c.usualDeparture() == null ? null : Time.valueOf(c.usualDeparture()), c.notifyMinutes());
    }

    /** Changes a saved trip's name and reminder settings (only the device that saved it can). */
    public void update(SavedCommute c) {
        jdbc.update("""
                UPDATE saved_commute SET name = ?, alert_enabled = ?, alert_days = ?, usual_departure = ?,
                    notify_minutes = ?
                WHERE id = ? AND device_id = ?
                """, c.name(), c.alertEnabled(), SavedCommute.toMask(c.alertDays()),
                c.usualDeparture() == null ? null : Time.valueOf(c.usualDeparture()), c.notifyMinutes(),
                c.id(), c.deviceId());
    }

    public List<SavedCommute> forDevice(UUID deviceId) {
        return jdbc.query("SELECT * FROM saved_commute WHERE device_id = ? ORDER BY id", this::map, deviceId);
    }

    public Optional<SavedCommute> find(long id, UUID deviceId) {
        return jdbc.query("SELECT * FROM saved_commute WHERE id = ? AND device_id = ?", this::map, id, deviceId)
                .stream().findFirst();
    }

    public void delete(long id, UUID deviceId) {
        jdbc.update("DELETE FROM saved_commute WHERE id = ? AND device_id = ?", id, deviceId);
    }

    /** Commutes with reminders turned on, on devices that can receive notifications. */
    public List<SavedCommute> withAlerts() {
        return jdbc.query("""
                SELECT c.* FROM saved_commute c
                WHERE c.alert_enabled AND c.usual_departure IS NOT NULL
                  AND EXISTS (SELECT 1 FROM push_subscription p WHERE p.device_id = c.device_id)
                """, this::map);
    }

    public void markNotified(long id, LocalDate day) {
        jdbc.update("UPDATE saved_commute SET last_notified_on = ? WHERE id = ?", Date.valueOf(day), id);
    }

    private SavedCommute map(ResultSet rs, int row) throws SQLException {
        Time departure = rs.getTime("usual_departure");
        Date notified = rs.getDate("last_notified_on");
        return new SavedCommute(rs.getLong("id"), rs.getObject("device_id", UUID.class), rs.getString("name"),
                place(rs, "from_"), place(rs, "to_"), rs.getBoolean("alert_enabled"),
                SavedCommute.fromMask(rs.getInt("alert_days")),
                departure == null ? null : departure.toLocalTime(), rs.getInt("notify_minutes"),
                notified == null ? null : notified.toLocalDate());
    }

    private static Place place(ResultSet rs, String prefix) throws SQLException {
        return new Place(rs.getString(prefix + "label"), rs.getString(prefix + "detail"), rs.getDouble(prefix + "lat"),
                rs.getDouble(prefix + "lon"), rs.getString(prefix + "stop_id"),
                Place.Kind.valueOf(rs.getString(prefix + "kind")));
    }
}
