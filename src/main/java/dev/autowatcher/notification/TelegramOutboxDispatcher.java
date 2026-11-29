package dev.autowatcher.notification;

import dev.autowatcher.listing.application.MatchingService;
import dev.autowatcher.listing.domain.MatchResult;
import dev.autowatcher.listing.persistence.ListingRows;
import dev.autowatcher.search.application.ProfileNotFoundException;
import dev.autowatcher.search.application.SearchProfileService;
import dev.autowatcher.settings.SettingsService;
import dev.autowatcher.telegram.TelegramApi;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class TelegramOutboxDispatcher {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(TelegramOutboxDispatcher.class);
    private final JdbcTemplate jdbc;
    private final SettingsService settings;
    private final TelegramApi api;
    private final SearchProfileService profiles;
    private final MatchingService matching;
    private String lastPause;

    public TelegramOutboxDispatcher(JdbcTemplate jdbc, SettingsService settings, TelegramApi api,
                                    SearchProfileService profiles, MatchingService matching) {
        this.jdbc = jdbc;
        this.settings = settings;
        this.api = api;
        this.profiles = profiles;
        this.matching = matching;
    }
    public void sendTest() {
        String owner = settings.get("telegram_owner").orElseThrow(() ->
            new IllegalArgumentException("Сначала отправь команду привязки боту в личном чате."));
        try {
            var sample = TelegramListingCard.sample();
            api.sendCard(owner, sample.html(), sample.button(), sample.url());
        } catch (TelegramApi.Failure e) {
            throw new IllegalArgumentException(switch (e.getMessage()) {
                case "TELEGRAM_401" -> "Telegram отклонил токен. Проверь его в настройках.";
                case "TELEGRAM_403" -> "Telegram запретил отправку. Проверь, что бот разблокирован.";
                case "TELEGRAM_429" -> "Telegram ограничил отправку. Повтори через " + e.retrySeconds() + " с.";
                default -> "Не удалось подтвердить отправку: " + e.getMessage();
            });
        }
    }
    /** At-least-once delivery. A crash after Telegram accepts but before ACK can repeat a message. */
    public synchronized int dispatch() {
        String owner = settings.get("telegram_owner", null);
        String token = settings.get("telegram_token", "");
        String pause = token.isEmpty() ? "нет токена" : owner == null ? "чат не привязан" : null;
        if (pause!=null) {
            if (!pause.equals(lastPause)) log.info("Очередь Telegram ожидает: {}",pause);
            lastPause=pause;
            return 0;
        }
        lastPause = null;
        if (api.isCoolingDown()) return 0;

        var events = jdbc.queryForList("""
            SELECT l.*,o.id AS event_id,o.profile_id,o.attempts FROM notification_outbox o
            JOIN listings l ON l.id=o.listing_id JOIN search_profiles p ON p.id=o.profile_id
            WHERE o.channel='TELEGRAM' AND o.status='PENDING' AND o.next_attempt_at<=? AND p.enabled=1
            ORDER BY o.next_attempt_at,o.id LIMIT 8
            """, Instant.now().toString());
        int delivered = 0;
        for (var event : events) {
            if (!token.equals(settings.get("telegram_token", "")) || !owner.equals(settings.get("telegram_owner", "")))
                break;
            String id = event.get("event_id").toString();
            int attempts = ((Number) event.get("attempts")).intValue() + 1;
            var listing = ListingRows.read(event);
            try {
                var profile = profiles.findById(UUID.fromString(event.get("profile_id").toString()));
                if (!profile.enabled()) continue;
                if (!profile.sources().contains(listing.source())
                        || matching.match(profile.criteria(), listing) != MatchResult.MATCH) {
                    jdbc.update("""
                        UPDATE notification_outbox SET status='SKIPPED',error_code='FILTER_CHANGED'
                        WHERE id=? AND status='PENDING'
                        """, id);
                    log.info("Telegram событие={} пропущено: объявление больше не соответствует фильтру", id);
                    continue;
                }
                var card = TelegramListingCard.listing(listing, profile.name());
                log.info("Отправка события={} профиль={} карточка={} попытка={}",
                    id, profile.id(), listing.externalId(), attempts);
                api.sendCard(owner, card.html(), card.button(), card.url());
                jdbc.update("""
                    UPDATE notification_outbox SET status='DELIVERED',delivered_at=?,attempts=?,error_code=NULL
                    WHERE id=? AND status='PENDING'
                    """, Instant.now().toString(), attempts, id);
                log.info("Telegram подтвердил событие={}", id);
                delivered++;
            } catch (ProfileNotFoundException ignored) {
                // Deleting a profile also removes its queued events.
            } catch (TelegramApi.Failure e) {
                String status = attempts >= 10 ? "DEAD" : "PENDING";
                log.warn("Событие={} попытка={} ошибка={} статус={}", id, attempts, e.getMessage(), status);
                jdbc.update("""
                    UPDATE notification_outbox SET status=?,attempts=?,error_code=?,next_attempt_at=?
                    WHERE id=? AND status='PENDING'
                    """, status, attempts, e.getMessage(),
                    Instant.now().plusSeconds(Math.max(e.retrySeconds(), Math.min(3600, 30L << Math.min(attempts, 7)))).toString(), id);
                if (Set.of("TELEGRAM_401", "TELEGRAM_403", "TELEGRAM_429", "TELEGRAM_NETWORK_ERROR", "INTERRUPTED")
                        .contains(e.getMessage())) break;
            }
        }
        return delivered;
    }
    public void retry(UUID profileId) {
        jdbc.update("""
            UPDATE notification_outbox SET status='PENDING',attempts=0,next_attempt_at=?,error_code=NULL
            WHERE profile_id=? AND channel='TELEGRAM' AND status='DEAD'
            """,Instant.now().toString(),profileId.toString());
    }
}
