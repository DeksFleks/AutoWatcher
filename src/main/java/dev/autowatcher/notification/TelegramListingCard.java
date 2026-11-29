package dev.autowatcher.notification;

import dev.autowatcher.listing.domain.CarListing;
import dev.autowatcher.search.domain.SourceType;
import java.net.URI;
import java.text.NumberFormat;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Locale;

record TelegramListingCard(String html, String button, URI url) {
    static TelegramListingCard listing(CarListing listing, String profileName) {
        return format(listing, profileName, false);
    }

    static TelegramListingCard sample() {
        var listing = new CarListing(SourceType.AUTO_RU, "sample", SourceType.AUTO_RU.searchPage(),
            "Ford Focus III", "Ford", "Focus", 2019, 1290000L, 48200, "Самара", Instant.EPOCH);
        return format(listing, "Ford до 50 000 км", true);
    }

    private static TelegramListingCard format(CarListing listing, String profileName, boolean sample) {
        StringBuilder text = new StringBuilder(sample ? "🧪 <b>Тест AutoWatcher</b>\n" : "🚘 <b>Новое объявление</b>\n");
        text.append("<b>").append(escape(listing.title(), 160)).append("</b>\n");
        if (listing.price() == null) text.append("Цена не указана");
        else text.append("<b>").append(number(listing.price())).append(" ₽</b>");
        text.append("\n\n");

        var details = new ArrayList<String>();
        if (listing.year() != null) details.add(listing.year() + " г.");
        if (listing.mileage() != null) details.add(number(listing.mileage()) + " км");
        if (!details.isEmpty()) text.append("🛣 ").append(String.join(" · ", details)).append("\n");
        if (listing.region() != null && !listing.region().isBlank())
            text.append("📍 ").append(escape(listing.region(), 100)).append("\n");
        text.append("<i>").append(listing.source().displayName()).append(" · «")
            .append(escape(profileName, 100)).append("»</i>");
        if (sample) text.append("\n\nБот подключён. Это пример карточки.");

        return new TelegramListingCard(text.toString(),
            sample ? "Открыть Авто.ру ↗" : "Открыть объявление ↗", listing.url());
    }

    private static String escape(String value, int maxLength) {
        String singleLine = value.replaceAll("[\\p{Cc}\\s]+", " ").strip();
        int length = singleLine.codePointCount(0, singleLine.length());
        if (length > maxLength) singleLine = singleLine.substring(0, singleLine.offsetByCodePoints(0, maxLength)) + "…";
        return singleLine.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String number(Number value) {
        return NumberFormat.getIntegerInstance(Locale.forLanguageTag("ru-RU")).format(value);
    }
}
