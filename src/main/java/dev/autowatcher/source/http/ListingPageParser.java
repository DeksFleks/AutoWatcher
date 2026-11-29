package dev.autowatcher.source.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.autowatcher.listing.domain.CarListing;
import dev.autowatcher.search.domain.SourceType;
import dev.autowatcher.source.api.SearchPage;
import dev.autowatcher.source.api.SourceException;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.springframework.stereotype.Component;
import static dev.autowatcher.source.http.ListingFields.*;

@Component
public class ListingPageParser {
    private static final Pattern EXTERNAL_ID = Pattern.compile("(?:_|/)([0-9]{5,})(?:-[a-zA-Z0-9]+)?/?$");
    private static final Set<String> VEHICLES = Set.of("Car", "Vehicle", "Product");

    private final ObjectMapper json;

    public ListingPageParser(ObjectMapper json) { this.json = json; }

    public SearchPage parse(String html, URI pageUrl, SourceType type) {
        var doc = Jsoup.parse(html, pageUrl.toString());
        Map<String, CarListing> found = new LinkedHashMap<>();
        for (Element script : doc.select("script[type=application/ld+json]")) {
            try {
                visit(json.readTree(script.data()), pageUrl, type, found);
            } catch (IOException ignored) { /* A malformed metadata block need not invalidate the HTML cards. */ }
        }

        String cards = type == SourceType.AVITO
            ? "[data-marker=item]" : ".ListingItem, [data-seo=listing-item]";
        for (Element card : doc.select(cards)) {
            CarListing listing = parseCard(card, pageUrl, type);
            if (listing != null) {
                found.merge(listing.externalId(), listing, ListingPageParser::fillMissing);
            }
        }

        if (found.isEmpty()) {
            String text = doc.text().toLowerCase(Locale.ROOT);
            if (text.contains("сайт не предназначен для вашего региона")) {
                throw new SourceException("REGION_RESTRICTED: площадка ограничила доступ из этого региона");
            }
            if (!text.contains("ничего не найдено") && !text.contains("объявлений не найдено")
                    && !text.contains("нет объявлений")) {
                throw new SourceException("MARKUP_CHANGED: объявления не распознаны. Проверь страницу площадки.");
            }
        }

        String next = ListingPagination.next(doc, pageUrl, type == SourceType.AVITO ? "p" : "page");
        return new SearchPage(List.copyOf(found.values()), next);
    }

    private CarListing parseCard(Element card, URI base, SourceType type) {
        boolean avito = type == SourceType.AVITO;
        Element heading = avito ? card.selectFirst("[data-marker=item-title]") : null;
        Element link = avito ? avitoLink(card, heading)
            : card.selectFirst("a.ListingItemTitle__link[href], a[data-seo=listing-item-title][href], a[href*=/sale/]");
        if (link == null) return null;
        URI url = safeResolve(base, link.attr("href"), type);
        if (url == null) return null;
        String title = cardText(heading == null ? link : heading);
        if (title.isBlank()) title = link.attr("title").strip();
        if (title.isBlank()) return null;

        Element price = card.selectFirst(avito
            ? "[itemprop=price], [data-marker=item-price]" : ".ListingItemPrice__content, [class*=ListingItemUniversalPrice__title-]");
        Long rubles = longNumber(elementValue(price));
        Element yearElement = card.selectFirst("[itemprop=vehicleModelDate], [itemprop=productionDate], [data-marker=item-year], "
            + "[class*=ListingItem__year], [class*=ListingItemYear]");
        Integer year = yearElement == null ? year(title) : year(elementValue(yearElement));
        Element odometer = card.selectFirst("[itemprop=mileageFromOdometer] [itemprop=value], "
            + "[itemprop=mileageFromOdometer][content], [data-marker=item-mileage], "
            + "[class*=ListingItem__kmAge], [class*=ListingItemKmAge]");
        Integer km = odometer == null ? mileage(cardText(card)) : first(mileage(elementValue(odometer)),
            intNumber(elementValue(odometer)));

        String brand = elementValue(card.selectFirst("[itemprop=brand] [itemprop=name], [itemprop=brand]"));
        String model = elementValue(card.selectFirst("[itemprop=model] [itemprop=name], [itemprop=model]"));
        if (!avito) {
            // Auto.ru uses brand/model slugs on canonical sale URLs.
            String[] parts = url.getPath().split("/");
            if (parts.length >= 7 && parts[3].equals("sale")) {
                brand = first(brand, parts[4].replace('_', ' '));
                model = first(model, parts[5].replace('_', ' '));
            }
        }
        String region = elementValue(card.selectFirst(avito
            ? "[itemprop=addressLocality], [data-marker=item-address]"
            : "[itemprop=addressLocality], .MetroListPlace__regionName"));

        return new CarListing(type, externalId(url), url, title, brand, model, year, rubles, km, region, Instant.now());
    }

    private Element avitoLink(Element card, Element title) {
        if (title != null) {
            Element enclosing = title.closest("a[href]");
            if (enclosing != null && card.getAllElements().contains(enclosing)) return enclosing;
            Element nested = title.selectFirst("a[href]");
            if (nested != null) return nested;
        }
        return card.selectFirst("a[itemprop=url][href]");
    }

    private void visit(JsonNode node, URI base, SourceType type, Map<String, CarListing> found) {
        if (node == null) return;
        if (node.isObject() && node.has("offers")) {
            JsonNode kind = node.path("@type");
            if (VEHICLES.contains(kind.asText()) || kind.isArray() && java.util.stream.StreamSupport
                    .stream(kind.spliterator(), false).anyMatch(value -> VEHICLES.contains(value.asText()))) {
                CarListing listing = structuredListing(node, base, type);
                if (listing != null) found.merge(listing.externalId(), listing, ListingPageParser::fillMissing);
            }
        }
        if (node.isContainerNode()) node.forEach(child -> visit(child, base, type, found));
    }

    private CarListing structuredListing(JsonNode node, URI base, SourceType type) {
        JsonNode offer = node.path("offers");
        if (offer.isArray()) offer = offer.path(0);
        URI url = safeResolve(base, node.path("url").asText(offer.path("url").asText("")), type);
        String title = node.path("name").asText("").strip();
        if (url == null || title.isBlank()) return null;

        String currency = offer.path("priceCurrency").asText("RUB").toUpperCase(Locale.ROOT);
        Long price = Set.of("RUB", "RUR").contains(currency) ? longNumber(offer.path("price").asText()) : null;
        JsonNode mileage = node.path("mileageFromOdometer");
        String unit = mileage.path("unitCode").asText(mileage.path("unitText").asText("KMT")).toLowerCase(Locale.ROOT);
        Integer km = Set.of("kmt", "km", "км").contains(unit) ? intNumber(mileage.path("value").asText()) : null;
        String region = scalar(offer.path("availableAtOrFrom").path("address").path("addressLocality"));
        return new CarListing(type, externalId(url), url, title, scalar(node.path("brand")), scalar(node.path("model")),
            year(node.path("vehicleModelDate").asText(node.path("productionDate").asText(""))),
            price, km, region, Instant.now());
    }

    private static CarListing fillMissing(CarListing primary, CarListing fallback) {
        return new CarListing(primary.source(), primary.externalId(), primary.url(), primary.title(),
            first(primary.brand(), fallback.brand()), first(primary.model(), fallback.model()),
            first(primary.year(), fallback.year()), first(primary.price(), fallback.price()),
            first(primary.mileage(), fallback.mileage()), first(primary.region(), fallback.region()), primary.observedAt());
    }

    private static <T> T first(T value, T fallback) { return value == null ? fallback : value; }

    private static String elementValue(Element element) {
        if (element == null) return null;
        String value = (element.hasAttr("content") ? element.attr("content") : element.text()).strip();
        return value.isBlank() ? null : value;
    }

    private static String scalar(JsonNode node) {
        String value = (node.isTextual() ? node.asText() : node.path("name").asText("")).strip();
        return value.isBlank() ? null : value;
    }

    private static URI safeResolve(URI base, String value, SourceType type) {
        if (value.isBlank()) return null;
        try {
            URI url = base.resolve(value);
            PublicPageClient.validateHost(url);
            if (type == SourceType.AVITO && !url.getHost().endsWith("avito.ru")
                    || type == SourceType.AUTO_RU && !url.getHost().endsWith("auto.ru")) return null;
            if (url.getPath().isBlank() || url.getPath().equals("/")) return null;
            return new URI(url.getScheme(), null, url.getHost(), -1, url.getPath(), null, null);
        } catch (IllegalArgumentException | SourceException | URISyntaxException e) {
            return null;
        }
    }

    private static String externalId(URI uri) {
        var matcher = EXTERNAL_ID.matcher(uri.getPath());
        return matcher.find() ? matcher.group(1) : uri.getPath();
    }

}
