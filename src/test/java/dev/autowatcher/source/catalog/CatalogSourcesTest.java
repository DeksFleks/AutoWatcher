package dev.autowatcher.source.catalog;

import dev.autowatcher.search.domain.SourceType;
import dev.autowatcher.source.api.SourceException;
import java.net.URI;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CatalogSourcesTest {
    private final CatalogSources.Catalog drom = (CatalogSources.Catalog) new CatalogSources().dromSource(null);

    @Test void dromRecognizesRegionalListingLinkAndDoesNotCombineYearAndMileage() {
        String html = """
            <a data-ftid="bulls-list_bull" href="https://samara.drom.ru/ford/focus/12345678.html">
              <span data-ftid="bull_title">Ford Focus, 2019</span><span>49 900 км</span>
              <span data-ftid="bull_price">1 290 000 ₽</span>
              <span data-ftid="bull_city">Самара</span>
            </a>
            <a data-ftid="bulls-list_bull" href="https://drom.ru.example.org/ford/focus/87654321.html">
              <span data-ftid="bull_title">Ford Focus, 2019</span>
            </a>
            <a rel="next" href="?page=2">Дальше</a>
            """;
        var page = drom.parse(html, SourceType.DROM.searchPage());
        assertEquals(1, page.listings().size());
        var listing = page.listings().getFirst();
        assertEquals("samara.drom.ru", listing.url().getHost());
        assertEquals(49900, listing.mileage());
        assertEquals(1290000L, listing.price());
        assertEquals("Самара", listing.region());
        assertEquals("https://auto.drom.ru/?page=2", page.nextCursor());
    }

    @Test void dealerCatalogsUseCityOnlyWhenTheListingShowsIt() {
        var tts = (CatalogSources.Catalog) new CatalogSources().ttsSource(null);
        var borishof = (CatalogSources.Catalog) new CatalogSources().borishofSource(null);
        String ttsHtml = """
            <a class="preview-card_auto" href="/sprobegom/detail.php?ID=12345">
              <h3 class="descriprion-model">Hyundai Sonata</h3>
              <div class="description-address">Чебоксары, ул. Марпосадское шоссе, 29/1</div>
            </a>
            """;
        String borishofHtml = """
            <a class="catalog__item" href="/cars/used/auto-123/">
              <h3 class="catalog-item__title">Toyota Highlander</h3>
              <div class="catalog-item__location-label">БорисХоф Внуково Москва</div>
            </a>
            <a class="catalog__item" href="/cars/used/auto-124/">
              <h3 class="catalog-item__title">Tank 500</h3>
              <div class="catalog-item__location-label">UMO БорисХоф</div>
            </a>
            """;
        assertEquals("Чебоксары", tts.parse(ttsHtml, SourceType.TTS.searchPage()).listings().getFirst().region());
        var listings = borishof.parse(borishofHtml, SourceType.BORISHOF.searchPage()).listings();
        assertEquals("Москва", listings.getFirst().region());
        assertNull(listings.getLast().region());
    }

    @Test void distinguishesEmptyCatalogFromUnrecognizedMarkup() {
        var page = URI.create("https://auto.drom.ru/");
        assertTrue(drom.parse("<p>Нет объявлений</p>", page).listings().isEmpty());
        assertThrows(SourceException.class, () -> drom.parse("<p>Выберите город</p>", page));
    }
}
