package dev.autowatcher.source.http;

import dev.autowatcher.source.api.SourceException;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PublicPageClientTest {
    @SuppressWarnings("unchecked")
    @Test void rateLimitIsReportedAndSubsequentChecksWaitWithoutAnotherRequest() throws Exception {
        HttpClient http=mock(HttpClient.class);
        HttpResponse<InputStream> robots=mock(HttpResponse.class);
        when(robots.statusCode()).thenReturn(200);
        when(robots.body()).thenReturn(new ByteArrayInputStream("User-agent: *\nAllow: /".getBytes(StandardCharsets.UTF_8)));
        HttpResponse<InputStream> limited=mock(HttpResponse.class);
        when(limited.statusCode()).thenReturn(429);
        when(limited.body()).thenReturn(new ByteArrayInputStream(new byte[0]));
        when(limited.headers()).thenReturn(HttpHeaders.of(Map.of("Retry-After",List.of("120")),(k,v)->true));
        when(http.send(any(HttpRequest.class),ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any())).thenReturn(robots,limited);
        var client = new PublicPageClient(http, Clock.fixed(Instant.parse("2026-11-29T12:00:00Z"), ZoneOffset.UTC), Duration.ZERO);
        URI uri=URI.create("https://www.avito.ru/rossiya/avtomobili");
        assertTrue(assertThrows(SourceException.class,()->client.get(uri)).getMessage().contains("2026-11-29T12:02:00Z"));
        assertTrue(assertThrows(SourceException.class,()->client.get(uri)).getMessage().contains("SOURCE_COOLDOWN"));
        verify(http,times(2)).send(any(HttpRequest.class),ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any());
    }
    @SuppressWarnings("unchecked")
    @Test void normalCaptchaScriptDoesNotBlockCatalogButChallengeDoes() throws Exception {
        HttpClient http = mock(HttpClient.class);
        var now = Instant.parse("2026-11-29T12:00:00Z");
        var client = new PublicPageClient(http, Clock.fixed(now, ZoneOffset.UTC), Duration.ZERO);
        var robots = response("User-agent: *\nAllow: /");
        var catalog = response("<script src='/smartcaptcha.js'></script>"
            + "<div data-seo='listing-item'><a href='/sale/1'>Ford</a></div>");
        var challenge = response("<form action='/captcha'><p>Подтвердите, что вы не робот</p></form>");
        when(http.send(any(HttpRequest.class), ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any()))
            .thenReturn(robots, catalog, challenge);
        URI uri = URI.create("https://auto.ru/cars/used/");
        assertTrue(client.get(uri).html().contains("Ford"));
        assertTrue(assertThrows(SourceException.class, () -> client.get(uri)).getMessage().startsWith("CAPTCHA_REQUIRED"));
        assertTrue(assertThrows(SourceException.class, () -> client.get(uri)).getMessage().startsWith("SOURCE_COOLDOWN"));
        verify(http, times(3)).send(any(HttpRequest.class), ArgumentMatchers.<HttpResponse.BodyHandler<InputStream>>any());
    }

    @SuppressWarnings("unchecked")
    private HttpResponse<InputStream> response(String html) {
        HttpResponse<InputStream> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn(new ByteArrayInputStream(html.getBytes(StandardCharsets.UTF_8)));
        return response;
    }

    @Test void nonPlatformAndCredentialUrlsAreRejected() {
        assertThrows(SourceException.class,()->PublicPageClient.validateHost(URI.create("http://auto.ru/cars")));
        assertThrows(SourceException.class,()->PublicPageClient.validateHost(URI.create("https://auto.ru.evil.test/")));
        assertThrows(SourceException.class,()->PublicPageClient.validateHost(URI.create("https://user@auto.ru/")));
    }
}
