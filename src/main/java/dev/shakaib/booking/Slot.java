package dev.shakaib.booking;

import java.time.Instant;

record Slot(long id, String reason, Instant startsAt, int minutes) {}
