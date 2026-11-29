package dev.autowatcher.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.autowatcher.settings.SettingsService;
import dev.autowatcher.shared.http.RetryAfter;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Bot API exceptions exclude request URLs because those URLs contain the token. */
@Component
public class TelegramApi {
    private static final Logger log = LoggerFactory.getLogger(TelegramApi.class);
    private static final int DEFAULT_RETRY_SECONDS = 30;
    private final SettingsService settings;
    private final ObjectMapper json;
    private final HttpClient http;
    private final Object sendLock = new Object();
    private Instant nextSend = Instant.EPOCH;
    private volatile Instant cooldownUntil = Instant.EPOCH;

    @Autowired
    public TelegramApi(SettingsService settings, ObjectMapper json) {
        this(settings, json, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
    }

    TelegramApi(SettingsService settings, ObjectMapper json, HttpClient http) {
        this.settings = settings;
        this.json = json;
        this.http = http;
    }

    public JsonNode call(String method, Map<String, Object> payload) {
        String token = settings.get("telegram_token").orElseThrow(() -> new Failure("NOT_CONFIGURED", 60));
        if (!token.matches("[0-9]+:[A-Za-z0-9_-]{20,}")) throw new Failure("INVALID_TOKEN", 60);
        try {
            var request = HttpRequest.newBuilder(URI.create("https://api.telegram.org/bot" + token + "/" + method))
                .timeout(Duration.ofSeconds(30)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload))).build();
            if (!method.equals("getUpdates"))
                log.info("Telegram исходящий метод={} символов={}", method, Objects.toString(payload.get("text"), "").length());
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode body;
            try { body = json.readTree(response.body()); }
            catch (IOException e) {
                if (response.statusCode() != 200) throw failure(response, null);
                throw e;
            }
            if (response.statusCode() != 200 || body == null || !body.path("ok").asBoolean())
                throw failure(response, body);

            var result = body.path("result");
            if (!method.equals("getUpdates") || !result.isEmpty())
                log.info("Telegram метод={} HTTP={} message_id={} обновлений={}", method, response.statusCode(),
                    result.path("message_id").asText("-"), result.isArray() ? result.size() : 0);
            return result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Failure("INTERRUPTED", DEFAULT_RETRY_SECONDS);
        } catch (Failure e) {
            log.warn("Telegram метод={} ошибка={} пауза={} с", method, e.getMessage(), e.retrySeconds());
            throw e;
        } catch (IOException | RuntimeException e) {
            log.warn("Telegram метод={} сетевая ошибка={}", method, e.getClass().getSimpleName());
            throw new Failure("TELEGRAM_NETWORK_ERROR", DEFAULT_RETRY_SECONDS);
        }
    }

    public void send(String chatId, String message) {
        String text = message;
        if (text.codePointCount(0, text.length()) > 4000)
            text = text.substring(0, text.offsetByCodePoints(0, 3999)) + "…";
        sendMessage(Map.of("chat_id", chatId, "text", text, "link_preview_options", Map.of("is_disabled", true)));
    }

    public void sendCard(String chatId, String html, String button, URI url) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("chat_id", chatId);
        payload.put("text", html);
        payload.put("parse_mode", "HTML");
        payload.put("link_preview_options", Map.of("is_disabled", true));
        if (url != null && "https".equalsIgnoreCase(url.getScheme()) && url.getHost() != null
                && url.getUserInfo() == null && url.getPort() == -1) {
            payload.put("reply_markup", Map.of("inline_keyboard", List.of(List.of(
                Map.of("text", button, "url", url.toASCIIString())))));
        }
        sendMessage(payload);
    }

    public boolean isCoolingDown() { return cooldownUntil.isAfter(Instant.now()); }

    private void sendMessage(Map<String, Object> payload) {
        synchronized (sendLock) {
            Instant now = Instant.now();
            Duration cooldown = Duration.between(now, cooldownUntil);
            if (cooldown.isPositive()) {
                throw new Failure("TELEGRAM_429", (int) Math.min(Integer.MAX_VALUE, cooldown.toSeconds() + 1));
            }
            Duration wait = Duration.between(now, nextSend);
            if (wait.isPositive()) {
                try { Thread.sleep(wait); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new Failure("INTERRUPTED", DEFAULT_RETRY_SECONDS);
                }
            }
            nextSend = Instant.now().plusMillis(1100);
            try {
                call("sendMessage", payload);
            } catch (Failure e) {
                if ("TELEGRAM_429".equals(e.getMessage()))
                    cooldownUntil = Instant.now().plusSeconds(e.retrySeconds());
                throw e;
            }
        }
    }

    private static Failure failure(HttpResponse<String> response, JsonNode body) {
        int code = body == null ? response.statusCode() : body.path("error_code").asInt(response.statusCode());
        long header = RetryAfter.seconds(response.headers().firstValue("Retry-After").orElse(null),
            Instant.now(), DEFAULT_RETRY_SECONDS);
        long seconds = body == null ? header : body.path("parameters").path("retry_after").asLong(header);
        return new Failure("TELEGRAM_" + code, (int) Math.max(1, Math.min(Integer.MAX_VALUE, seconds)));
    }

    public static class Failure extends RuntimeException {
        private final int retrySeconds;

        public Failure(String code, int retrySeconds) {
            super(code);
            this.retrySeconds = retrySeconds;
        }

        public int retrySeconds() { return retrySeconds; }
    }
}
