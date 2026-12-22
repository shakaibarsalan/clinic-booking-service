package dev.shakaib.booking;

import java.util.UUID;

record Appointment(UUID id, Slot slot, String callId, String patientName, String phone) {

    /** Without the patient's details, so that logging an appointment by accident gives nothing away. */
    @Override
    public String toString() {
        return "Appointment[" + id + ", slot " + slot.id() + "]";
    }
}
