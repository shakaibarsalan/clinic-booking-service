package dev.shakaib.booking;

import java.time.Duration;
import java.time.ZoneId;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("booking")
record BookingProperties(@DefaultValue("3m") Duration holdFor, @DefaultValue Map<String, Clinic> clinics) {

    /** The key itself is never stored, only its SHA-256. */
    record Clinic(ZoneId zone, String keySha256) {}
}
