package dev.autowatcher.source.http;

import dev.autowatcher.shared.http.RetryAfter;
import dev.autowatcher.source.api.SourceException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jsoup.Jsoup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class PublicPageClient {
    private static final Logger log = LoggerFactory.getLogger(PublicPageClient.class);
    private static final int MAX_BYTES = 5 * 1024 * 1024;
    private static final Duration REQUEST_SPACING = Duration.ofSeconds(5);
    private static final Set<String> HOSTS = Set.of("avito.ru", "www.avito.ru", "auto.ru", "www.auto.ru",
        "auto.drom.ru", "avtomir.ru", "www.tts.ru", "www.major-expert.ru", "borishof.ru", "maximum-auto.ru");

    private final HttpClient client;
    private final Clock clock;
    private final Duration spacing;
    private final Map<String, Instant> nextAllowed = new HashMap<>();
    private final Map<String, Integer> rateLimits = new HashMap<>();
    private final Map<String, CachedRobots> robots = new HashMap<>();

    public PublicPageClient() {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER).build(), Clock.systemUTC(), REQUEST_SPACING);
    }

    PublicPageClient(HttpClient client, Clock clock, Duration spacing) {
        this.client = client;
        this.clock = clock;
        this.spacing = spacing;
    }

    public record Page(URI url, String html) {}
    private record CachedRobots(String text, Instant expires) {}

    public synchronized Page get(URI uri) {
        validateHost(uri);
        try {
            return getPage(uri, 0);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SourceException("INTERRUPTED: проверка остановлена");
        } catch (IOException e) {
            log.warn("Сетевая ошибка площадки {}: {}", uri.getHost(), e.getClass().getSimpleName());
            throw new SourceException("NETWORK_ERROR: не удалось загрузить страницу");
        }
    }

    private Page getPage(URI uri, int redirects) throws IOException, InterruptedException {
        String host = uri.getHost();
        CachedRobots policy = robots.get(host);
        if (policy == null || !policy.expires().isAfter(clock.instant())) {
            URI robotsUrl = URI.create("https://" + host + "/robots.txt");
            String text = read(robotsUrl, true, 0).html();
            policy = new CachedRobots(text, clock.instant().plusSeconds(3600));
            robots.put(host, policy);
        }
        if (!RobotsPolicy.allows(policy.text(), uri))
            throw new SourceException("ROBOTS_DENIED: правила площадки запрещают автоматический доступ к странице");
        return read(uri, false, redirects);
    }

    private void awaitRequestSlot(String site) throws InterruptedException {
        Instant now = clock.instant();
        Instant next = nextAllowed.getOrDefault(site, Instant.EPOCH);
        Duration remaining = Duration.between(now, next);
        if (remaining.compareTo(spacing) > 0)
            throw new SourceException("SOURCE_COOLDOWN: следующая попытка после " + next);
        if (remaining.isPositive()) Thread.sleep(remaining);
        nextAllowed.put(site, clock.instant().plus(spacing));
    }

    private Page read(URI uri, boolean robotsRequest, int redirects) throws IOException, InterruptedException {
        String host = uri.getHost();
        String site = site(host);
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20))
            .header("User-Agent", "AutoWatcher/0.2 (+local personal listing monitor)")
            .header("Accept", robotsRequest ? "text/plain" : "text/html,application/xhtml+xml").GET().build();
        awaitRequestSlot(site);
        log.info("GET {}{} robots={}", host, uri.getPath(), robotsRequest);

        var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream body = response.body()) {
            int status = response.statusCode();
            HttpHeaders headers = response.headers();
            String retryAfter = header(headers, "Retry-After");
            String contentType = header(headers, "Content-Type");
            log.info("HTTP {} {}{} тип={} Retry-After={}", status, host, uri.getPath(), contentType, retryAfter);

            if (robotsRequest && status == 404) return new Page(uri, "");
            if (Set.of(301, 302, 303, 307, 308).contains(status)) {
                String location = header(headers, "Location");
                URI next = location == null || location.isBlank() ? null : uri.resolve(location);
                if (next != null && next.getPath() != null
                        && next.getPath().toLowerCase(Locale.ROOT).contains("captcha")) {
                    throw unavailable(site, "CAPTCHA_REQUIRED: площадка требует ручную проверку доступа", 900);
                }
                if (robotsRequest || next == null || !site.equals(site(next.getHost())) || redirects >= 3
                        || next.equals(uri)) {
                    throw new SourceException("SOURCE_REDIRECT: площадка перенаправила на другую страницу");
                }
                validateHost(next);
                body.close();
                return getPage(next, redirects + 1);
            }
            if (status == 429 || status == 401 || status == 403 || status == 503 && retryAfter != null) {
                long pause = RetryAfter.seconds(retryAfter, clock.instant(), 300);
                if (status == 429 && retryAfter == null) {
                    int failures = rateLimits.merge(site, 1, (old, one) -> Math.min(5, old + one));
                    pause = Math.min(3600, 300L << (failures - 1));
                }
                String code = status == 429 ? "RATE_LIMITED" : status == 503 ? "SOURCE_BUSY" : "ACCESS_BLOCKED";
                throw unavailable(site, code + ": HTTP " + status, Math.max(60, pause));
            }
            if (status != 200) throw new SourceException("SOURCE_HTTP_" + status + ": страница недоступна");

            byte[] bytes = body.readNBytes(MAX_BYTES + 1);
            log.info("Прочитано {} байт от {}", bytes.length, host);
            if (bytes.length > MAX_BYTES) throw new SourceException("SOURCE_RESPONSE_TOO_LARGE: ответ больше 5 МБ");
            String text = !robotsRequest && host.equals("auto.drom.ru")
                ? Jsoup.parse(new ByteArrayInputStream(bytes),
                    contentType != null && contentType.toLowerCase(Locale.ROOT).contains("windows-1251")
                        ? "windows-1251" : null, uri.toString()).outerHtml()
                : new String(bytes, StandardCharsets.UTF_8);
            if (robotsRequest && text.stripLeading().startsWith("<"))
                throw new SourceException("ROBOTS_UNAVAILABLE: площадка вернула HTML вместо robots.txt");
            if (!robotsRequest) {
                checkPageAccess(text, site);
                rateLimits.remove(site);
            }
            return new Page(uri, text);
        } catch (IllegalArgumentException e) {
            throw new SourceException("SOURCE_REDIRECT: площадка вернула некорректную ссылку");
        }
    }

    private void checkPageAccess(String text, String site) {
        String lower = text.toLowerCase(Locale.ROOT);
        if (!lower.contains("captcha") && !lower.contains("доступ временно ограничен")
                && !lower.contains("вы не робот") && !lower.contains("сайт не предназначен для вашего региона")) return;

        var doc = Jsoup.parse(text);
        String visible = doc.text().toLowerCase(Locale.ROOT);
        if (visible.contains("сайт не предназначен для вашего региона"))
            throw unavailable(site, "REGION_RESTRICTED: площадка ограничила доступ из этого региона", 1800);
        boolean actualListings = doc.selectFirst(
            "[data-marker=item] a[href], .ListingItem a[href], [data-seo=listing-item] a[href], "
                + ".card_big a.card__name[href^=/used-cars/]") != null;
        if (!actualListings && (visible.contains("доступ временно ограничен") || visible.contains("вы не робот")
                || doc.selectFirst("form[action*=captcha], [id*=captcha-container], [class*=captcha-container], "
                    + "[class*=SmartCaptcha], [class*=CheckboxCaptcha]") != null)) {
            throw unavailable(site, "CAPTCHA_REQUIRED: площадка требует ручную проверку доступа", 900);
        }
    }

    private SourceException unavailable(String site, String reason, long seconds) {
        Instant resume;
        try { resume = clock.instant().plusSeconds(seconds); }
        catch (DateTimeException | ArithmeticException e) { resume = Instant.MAX; }
        nextAllowed.put(site, resume);
        return new SourceException(reason + ". Следующая попытка после " + resume);
    }

    private static String header(HttpHeaders headers, String name) {
        return headers == null ? null : headers.firstValue(name).orElse(null);
    }

    private static String site(String host) {
        return host == null ? "" : host.replaceFirst("^www\\.", "");
    }

    public static void validateHost(URI uri) {
        if (uri == null || !"https".equalsIgnoreCase(uri.getScheme()) || uri.getUserInfo() != null
                || uri.getPort() != -1 || uri.getHost() == null || !HOSTS.contains(uri.getHost()))
            throw new SourceException("INVALID_SOURCE_URL: нужна HTTPS-ссылка выбранной площадки");
    }
}
