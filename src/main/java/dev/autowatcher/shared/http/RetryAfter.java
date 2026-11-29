package dev.autowatcher.shared.http;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

public final class RetryAfter {
    private RetryAfter() {}

    public static long seconds(String header, Instant now, long defaultSeconds) {
        if (header == null || header.isBlank()) return defaultSeconds;
        String value = header.strip();
        try {
            return Math.max(0, Long.parseLong(value));
        } catch (NumberFormatException ignored) {
            try {
                Instant deadline = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
                Duration remaining = Duration.between(now, deadline);
                return remaining.isPositive() ? remaining.toSeconds() + (remaining.getNano() == 0 ? 0 : 1) : 0;
            } catch (DateTimeException e) {
                return defaultSeconds;
            }
        }
    }
}
