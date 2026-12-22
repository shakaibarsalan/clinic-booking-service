package dev.shakaib.booking;

import dev.shakaib.booking.BookingException.SlotTaken;
import dev.shakaib.booking.BookingService.Booking;
import dev.shakaib.booking.BookingService.Hold;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** What the phone agent calls while someone is on the line. Every answer has a {@code say} it can read out. */
@RestController
@RequestMapping("/clinics/{clinic}")
class BookingController {

    private static final DateTimeFormatter SPOKEN = DateTimeFormatter.ofPattern("EEEE, MMMM d 'at' h:mm a", Locale.US);
    private static final String PHONE = "\\+[1-9]\\d{7,14}";

    private final BookingService service;
    private final BookingProperties properties;
    private final Clock clock;

    BookingController(BookingService service, BookingProperties properties, Clock clock) {
        this.service = service;
        this.properties = properties;
        this.clock = clock;
    }

    record SlotRequest(@NotNull Long slotId, @NotBlank String callId) {}

    record BookRequest(@NotNull Long slotId, @NotBlank String callId, @NotBlank @Size(max = 100) String patientName,
            @NotNull @Pattern(regexp = PHONE) String phone) {}

    record SearchRequest(@NotNull @Pattern(regexp = PHONE) String phone) {}

    record CancelRequest(@NotBlank String callId) {}

    record SlotAnswer(long slotId, OffsetDateTime startsAt, int minutes, String say) {}

    record HoldAnswer(long slotId, OffsetDateTime expiresAt, String say) {}

    record AppointmentAnswer(UUID appointmentId, OffsetDateTime startsAt, String reason, String say) {}

    @GetMapping("/slots")
    List<SlotAnswer> slots(@PathVariable String clinic, @RequestParam String reason,
            @RequestParam(required = false) LocalDate from, @RequestParam(defaultValue = "3") int limit) {
        ZoneId zone = zone(clinic);
        Instant start = from == null ? clock.instant() : from.atStartOfDay(zone).toInstant();
        return open(clinic, reason, start, Math.clamp(limit, 1, 20));
    }

    @PostMapping("/holds")
    @ResponseStatus(HttpStatus.CREATED)
    HoldAnswer hold(@PathVariable String clinic, @Valid @RequestBody SlotRequest request) {
        Hold hold = service.hold(clinic, request.slotId(), request.callId());
        return new HoldAnswer(hold.slot().id(), hold.expiresAt().atZone(zone(clinic)).toOffsetDateTime(),
                "I can offer " + spoken(clinic, hold.slot()) + ". Shall I book it?");
    }

    @PostMapping("/appointments")
    ResponseEntity<AppointmentAnswer> book(@PathVariable String clinic, @Valid @RequestBody BookRequest request) {
        Booking booking = service.book(clinic, request.slotId(), request.callId(), request.patientName().strip(), request.phone());
        return ResponseEntity.status(booking.isNew() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(answer(clinic, booking.appointment(), "You're booked for "));
    }

    /** A POST, because a phone number in a URL would end up in access logs. */
    @PostMapping("/appointments/search")
    List<AppointmentAnswer> search(@PathVariable String clinic, @Valid @RequestBody SearchRequest request) {
        return service.upcoming(clinic, request.phone()).stream().map(a -> answer(clinic, a, "You have an appointment on ")).toList();
    }

    @PostMapping("/appointments/{id}/move")
    AppointmentAnswer move(@PathVariable String clinic, @PathVariable UUID id, @Valid @RequestBody SlotRequest request) {
        return answer(clinic, service.move(clinic, id, request.slotId(), request.callId()), "I've moved it to ");
    }

    @PostMapping("/appointments/{id}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void cancel(@PathVariable String clinic, @PathVariable UUID id, @Valid @RequestBody CancelRequest request) {
        service.cancel(clinic, id, request.callId());
    }

    /** Sends the next free times along, which saves the agent a second request while the caller waits. */
    @ExceptionHandler
    ResponseEntity<ProblemDetail> taken(SlotTaken e, @PathVariable String clinic) {
        ProblemDetail problem = Errors.problem(e);
        problem.setProperty("alternatives", open(clinic, e.slot.reason(), e.slot.startsAt(), 3));
        return ResponseEntity.status(e.status).body(problem);
    }

    private List<SlotAnswer> open(String clinic, String reason, Instant from, int limit) {
        return service.openSlots(clinic, reason, from, from.plus(Duration.ofDays(28)), limit).stream()
                .map(s -> new SlotAnswer(s.id(), s.startsAt().atZone(zone(clinic)).toOffsetDateTime(), s.minutes(), spoken(clinic, s)))
                .toList();
    }

    private AppointmentAnswer answer(String clinic, Appointment a, String intro) {
        return new AppointmentAnswer(a.id(), a.slot().startsAt().atZone(zone(clinic)).toOffsetDateTime(), a.slot().reason(),
                intro + spoken(clinic, a.slot()) + ".");
    }

    private String spoken(String clinic, Slot slot) {
        return SPOKEN.format(slot.startsAt().atZone(zone(clinic)));
    }

    private ZoneId zone(String clinic) {
        return properties.clinics().get(clinic).zone();
    }
}
