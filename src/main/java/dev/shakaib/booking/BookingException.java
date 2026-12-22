package dev.shakaib.booking;

import org.springframework.http.HttpStatus;

/** Something the caller should hear about. {@code say} is a sentence the phone agent can read out as it is. */
class BookingException extends RuntimeException {

    final HttpStatus status;
    final String say;

    BookingException(HttpStatus status, String message, String say) {
        super(message);
        this.status = status;
        this.say = say;
    }

    static BookingException noSuchSlot() {
        return new BookingException(HttpStatus.NOT_FOUND, "no such slot", "I can't find that time. Let me look again.");
    }

    static BookingException noSuchAppointment() {
        return new BookingException(HttpStatus.NOT_FOUND, "no such appointment", "I can't find that appointment.");
    }

    /** Carries the slot, so that the answer can offer the next free ones. */
    static class SlotTaken extends BookingException {

        final transient Slot slot;

        SlotTaken(Slot slot) {
            super(HttpStatus.CONFLICT, "slot is taken", "I'm sorry, that time was just taken.");
            this.slot = slot;
        }
    }
}
