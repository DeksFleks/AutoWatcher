package dev.autowatcher.search.domain;

import java.net.URI;

public enum SourceType {
    AVITO("Авито", "https://www.avito.ru/rossiya/avtomobili"),
    AUTO_RU("Авто.ру", "https://auto.ru/cars/used/"),
    DROM("Дром", "https://auto.drom.ru/"),
    AVTOMIR("Автомир", "https://avtomir.ru/used-cars/"),
    TTS("ТТС", "https://www.tts.ru/sprobegom/"),
    MAJOR("Major Expert", "https://www.major-expert.ru/cars/"),
    BORISHOF("БорисХоф", "https://borishof.ru/cars/used/"),
    MAXIMUM("Максимум", "https://maximum-auto.ru/in-stock/"),
    FAKE("Демо", null);

    private final String displayName;
    private final URI searchPage;

    SourceType(String displayName, String searchPage) {
        this.displayName = displayName;
        this.searchPage = searchPage == null ? null : URI.create(searchPage);
    }

    public String displayName() { return displayName; }
    public URI searchPage() { return searchPage; }
}
