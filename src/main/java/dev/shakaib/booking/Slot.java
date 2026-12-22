package dev.shakaib.booking;

import java.time.Instant;

record Slot(long id, String clinic, String reason, Instant startsAt, int minutes) {}
