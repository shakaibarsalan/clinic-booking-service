package dev.shakaib.booking;

import dev.shakaib.booking.BookingException.SlotTaken;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.LongStream;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Every change to a slot starts by locking its row, so two calls that want the same time wait for each other
 * and the second one sees what the first one did.
 */
@Service
class BookingService {

    private static final String APPOINTMENT = """
            SELECT a.id AS appointment_id, a.call_id, a.patient_name, a.phone, s.id, s.clinic, s.reason, s.starts_at, s.minutes
            FROM appointments a JOIN slots s ON s.id = a.slot_id
            WHERE a.status = 'booked' AND s.clinic = :clinic
            """;

    private final JdbcClient db;
    private final Clock clock;
    private final BookingProperties properties;

    BookingService(JdbcClient db, Clock clock, BookingProperties properties) {
        this.db = db;
        this.clock = clock;
        this.properties = properties;
    }

    record Hold(Slot slot, Instant expiresAt) {}

    record Booking(Appointment appointment, boolean isNew) {}

    List<Slot> openSlots(String clinic, String reason, Instant from, Instant to, int limit) {
        Instant now = clock.instant();
        return db.sql("""
                        SELECT s.id, s.clinic, s.reason, s.starts_at, s.minutes FROM slots s
                        WHERE s.clinic = :clinic AND s.reason = :reason AND s.starts_at >= :from AND s.starts_at < :to
                          AND NOT EXISTS (SELECT 1 FROM appointments a WHERE a.slot_id = s.id AND a.status = 'booked')
                          AND NOT EXISTS (SELECT 1 FROM holds h WHERE h.slot_id = s.id AND h.expires_at > :now)
                        ORDER BY s.starts_at LIMIT :limit
                        """)
                .param("clinic", clinic).param("reason", reason)
                .param("from", utc(from.isAfter(now) ? from : now)).param("to", utc(to))
                .param("now", utc(now)).param("limit", limit)
                .query(BookingService::slot).list();
    }

    /** Keeps a slot for one call. A call that holds another slot lets go of it. */
    @Transactional
    Hold hold(String clinic, long slotId, String callId) {
        Slot slot = lock(clinic, slotId);
        requireFree(slot, callId);
        Instant expiresAt = clock.instant().plus(properties.holdFor());
        db.sql("DELETE FROM holds WHERE slot_id = :slot").param("slot", slotId).update();  // ours, or run out
        db.sql("""
                        INSERT INTO holds (slot_id, call_id, expires_at) VALUES (:slot, :call, :expires)
                        ON CONFLICT (call_id) DO UPDATE SET slot_id = excluded.slot_id, expires_at = excluded.expires_at
                        """)
                .param("slot", slotId).param("call", callId).param("expires", utc(expiresAt)).update();
        return new Hold(slot, expiresAt);
    }

    /** Phone platforms send a request again when the answer is slow, so the same booking twice gives one appointment. */
    @Transactional
    Booking book(String clinic, long slotId, String callId, String patientName, String phone) {
        Slot slot = lock(clinic, slotId);
        Optional<Appointment> before = db.sql(APPOINTMENT + " AND a.slot_id = :slot AND a.call_id = :call")
                .param("clinic", clinic).param("slot", slotId).param("call", callId)
                .query(BookingService::appointment).optional();
        if (before.isPresent()) {
            Appointment a = before.get();
            if (a.patientName().equals(patientName) && a.phone().equals(phone)) {
                return new Booking(a, false);
            }
            throw new BookingException(HttpStatus.CONFLICT, "this call already booked that slot with other details",
                    "That time is already booked in this call. Shall I cancel it first?");
        }
        requireFree(slot, callId);
        UUID id = db.sql("INSERT INTO appointments (slot_id, call_id, patient_name, phone) VALUES (:slot, :call, :name, :phone) RETURNING id")
                .param("slot", slotId).param("call", callId).param("name", patientName).param("phone", phone)
                .query(UUID.class).single();
        db.sql("DELETE FROM holds WHERE slot_id = :slot OR call_id = :call").param("slot", slotId).param("call", callId).update();
        addEvent(id, "booked", slotId, callId);
        return new Booking(new Appointment(id, slot, callId, patientName, phone), true);
    }

    List<Appointment> upcoming(String clinic, String phone) {
        return db.sql(APPOINTMENT + " AND a.phone = :phone AND s.starts_at > :now ORDER BY s.starts_at")
                .param("clinic", clinic).param("phone", phone).param("now", utc(clock.instant()))
                .query(BookingService::appointment).list();
    }

    /** One transaction: if the new time is taken, the old one is still there. */
    @Transactional
    Appointment move(String clinic, UUID id, long newSlotId, String callId) {
        Appointment a = lockAppointment(clinic, id);
        // Always in the same order. Otherwise two callers who want each other's times would wait forever.
        LongStream.of(a.slot().id(), newSlotId).distinct().sorted().forEach(slotId -> lock(clinic, slotId));
        if (a.slot().id() == newSlotId) {
            return a;
        }
        Slot slot = lock(clinic, newSlotId);
        requireFree(slot, callId);
        db.sql("UPDATE appointments SET slot_id = :slot WHERE id = :id").param("slot", newSlotId).param("id", id).update();
        db.sql("DELETE FROM holds WHERE slot_id = :slot").param("slot", newSlotId).update();
        addEvent(id, "moved", newSlotId, callId);
        return new Appointment(id, slot, a.callId(), a.patientName(), a.phone());
    }

    @Transactional
    void cancel(String clinic, UUID id, String callId) {
        Appointment a = lockAppointment(clinic, id);
        db.sql("UPDATE appointments SET status = 'cancelled' WHERE id = :id").param("id", id).update();
        addEvent(id, "cancelled", a.slot().id(), callId);
    }

    private Slot lock(String clinic, long slotId) {
        return db.sql("SELECT id, clinic, reason, starts_at, minutes FROM slots WHERE id = :id AND clinic = :clinic FOR UPDATE")
                .param("id", slotId).param("clinic", clinic)
                .query(BookingService::slot).optional().orElseThrow(BookingException::noSuchSlot);
    }

    private Appointment lockAppointment(String clinic, UUID id) {
        return db.sql(APPOINTMENT + " AND a.id = :id FOR UPDATE OF a").param("clinic", clinic).param("id", id)
                .query(BookingService::appointment).optional().orElseThrow(BookingException::noSuchAppointment);
    }

    private void requireFree(Slot slot, String callId) {
        boolean taken = db.sql("""
                        SELECT EXISTS (SELECT 1 FROM appointments WHERE slot_id = :slot AND status = 'booked')
                            OR EXISTS (SELECT 1 FROM holds WHERE slot_id = :slot AND call_id <> :call AND expires_at > :now)
                        """)
                .param("slot", slot.id()).param("call", callId).param("now", utc(clock.instant()))
                .query(Boolean.class).single();
        if (taken) {
            throw new SlotTaken(slot);
        }
        if (!slot.startsAt().isAfter(clock.instant())) {
            throw BookingException.noSuchSlot();
        }
    }

    private void addEvent(UUID appointment, String what, long slotId, String callId) {
        db.sql("INSERT INTO appointment_events (appointment_id, at, what, slot_id, call_id) VALUES (:id, :at, :what, :slot, :call)")
                .param("id", appointment).param("at", utc(clock.instant())).param("what", what)
                .param("slot", slotId).param("call", callId).update();
    }

    private static Slot slot(ResultSet rs, int row) throws SQLException {
        return new Slot(rs.getLong("id"), rs.getString("clinic"), rs.getString("reason"),
                rs.getObject("starts_at", OffsetDateTime.class).toInstant(), rs.getInt("minutes"));
    }

    private static Appointment appointment(ResultSet rs, int row) throws SQLException {
        return new Appointment(rs.getObject("appointment_id", UUID.class), slot(rs, row),
                rs.getString("call_id"), rs.getString("patient_name"), rs.getString("phone"));
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
