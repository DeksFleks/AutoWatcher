package dev.autowatcher.source.catalog;

import dev.autowatcher.listing.domain.CarListing;
import dev.autowatcher.search.domain.SourceType;
import dev.autowatcher.source.api.ListingSource;
import dev.autowatcher.source.api.SearchPage;
import dev.autowatcher.source.api.SourceCapabilities;
import dev.autowatcher.source.api.SourceException;
import dev.autowatcher.source.api.SourceQuery;
import dev.autowatcher.source.http.ListingFields;
import dev.autowatcher.source.http.ListingPagination;
import dev.autowatcher.source.http.PublicPageClient;
import java.net.URI;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class CatalogSources {
    @Bean ListingSource dromSource(PublicPageClient client) {
        return new Catalog(client, SourceType.DROM, "[data-ftid=bulls-list_bull]", "a[href*=\".html\"]",
            "[data-ftid=bull_title], h3", "[data-ftid=bull_price]");
    }
    @Bean ListingSource avtomirSource(PublicPageClient client) {
        return new Catalog(client, SourceType.AVTOMIR, ".card_big", "a.card__name",
            ".card__name", ".card__price-num");
    }
    @Bean ListingSource ttsSource(PublicPageClient client) {
        return new Catalog(client, SourceType.TTS, "a.preview-card_auto[href*=detail.php]", "",
            ".descriprion-model, .description-model", ".now-price-text > span:first-child");
    }
    @Bean ListingSource majorSource(PublicPageClient client) {
        return new Catalog(client, SourceType.MAJOR, "a.car-card[href]", "",
            ".car-card__title", "meta[itemprop=price]");
    }
    @Bean ListingSource borishofSource(PublicPageClient client) {
        return new Catalog(client, SourceType.BORISHOF, "a.catalog__item[href*=/cars/used/auto-]", "",
            ".catalog-item__title", ".catalog-item__price_new");
    }
    @Bean ListingSource maximumSource(PublicPageClient client) {
        return new Catalog(client, SourceType.MAXIMUM, "a[class*=CarCard_root__][href]", "",
            "[class*=CarCard_title__]", "[class*=CarCard_priceValue__]");
    }

    record Catalog(PublicPageClient client, SourceType type, String cards, String links, String titles,
                   String prices) implements ListingSource {
        private static final Pattern DROM_PATH = Pattern.compile("/(?:[^/]+/)+(\\d+)\\.html/?");

        @Override public SourceCapabilities capabilities() { return new SourceCapabilities(Set.of()); }

        @Override public SearchPage search(SourceQuery query) {
            URI url = query.cursor() == null ? type.searchPage() : URI.create(query.cursor());
            if (!type.searchPage().getHost().equals(url.getHost()))
                throw new SourceException("INVALID_SOURCE_URL: неверная площадка");
            var response = client.get(url);
            return parse(response.html(), response.url());
        }

        SearchPage parse(String html, URI page) {
            var doc = Jsoup.parse(html, page.toString());
            var found = new LinkedHashMap<String, CarListing>();
            for (Element card : doc.select(cards)) {
                Element link = links.isEmpty() || card.is("a[href]") ? card : card.selectFirst(links);
                Element heading = card.selectFirst(titles);
                if (link == null || heading == null || heading.text().isBlank()) continue;
                URI url = listingUrl(page, link.attr("href"));
                if (url == null) continue;
                String title = heading.ownText().isBlank() ? heading.text() : heading.ownText();
                String vehicle = title.split(",", 2)[0].strip();
                String[] words = vehicle.split("\\s+", 2);
                String brand = field(card, "[itemprop=brand] [itemprop=name], [itemprop=brand]");
                String model = field(card, "[itemprop=model] [itemprop=name], [itemprop=model]");
                String details = ListingFields.cardText(card);
                String id = url.getRawQuery() == null ? url.getPath() : url.getPath() + "?" + url.getRawQuery();
                found.putIfAbsent(id, new CarListing(type, id, url, title, brand == null ? words[0] : brand,
                    model == null && words.length > 1 ? words[1] : model, ListingFields.year(details),
                    ListingFields.longNumber(field(card, prices)), ListingFields.mileage(details),
                    location(card), Instant.now()));
            }

            String content = doc.text().toLowerCase(Locale.ROOT);
            if (found.isEmpty() && !content.contains("ничего не найдено")
                    && !content.contains("автомобили не найдены") && !content.contains("нет объявлений")
                    && !content.contains("не найдено ни одного объявления")) {
                throw new SourceException("MARKUP_CHANGED: карточки каталога не распознаны");
            }
            return new SearchPage(List.copyOf(found.values()),
                type == SourceType.DROM ? ListingPagination.next(doc, page, "page") : null);
        }

        private URI listingUrl(URI page, String href) {
            if (href.isBlank() || href.startsWith("#")) return null;
            URI url;
            try { url = page.resolve(href.split("#", 2)[0]); }
            catch (IllegalArgumentException e) { return null; }
            if (!"https".equals(url.getScheme()) || url.getHost() == null || url.getUserInfo() != null
                    || url.getPort() != -1 || url.equals(page)) return null;
            if (type == SourceType.DROM) {
                // Regional Drom links are shown to the user. The crawler still fetches only auto.drom.ru.
                if (!url.getHost().matches("(?:[a-z0-9-]+\\.)?drom\\.ru")
                        || !DROM_PATH.matcher(url.getPath()).matches()) return null;
            } else if (!page.getHost().equals(url.getHost())) {
                return null;
            }
            return url;
        }

        private String location(Element card) {
            String locality = field(card, "[itemprop=addressLocality], [data-ftid=bull_location], [data-ftid=bull_city]");
            if (locality != null) return locality;
            if (type == SourceType.TTS) {
                String address = field(card, ".description-address");
                if (address == null) return null;
                int comma = address.indexOf(',');
                return comma > 0 ? address.substring(0, comma).strip() : null;
            }
            if (type == SourceType.BORISHOF) {
                String dealer = field(card, ".catalog-item__location-label");
                if (dealer != null && dealer.endsWith(" Москва")) return "Москва";
            }
            return null;
        }

        private static String field(Element card, String selector) {
            Element element = card.selectFirst(selector);
            if (element == null) return null;
            String value = element.hasAttr("content") ? element.attr("content") : element.text();
            return value.isBlank() ? null : value.strip();
        }

    }
}
