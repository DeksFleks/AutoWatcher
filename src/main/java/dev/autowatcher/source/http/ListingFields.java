package dev.autowatcher.source.http;

import java.math.BigDecimal;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.TextNode;

public final class ListingFields {
    private static final Pattern YEAR = Pattern.compile("(?<![\\d.,])(?:19[5-9]\\d|20\\d{2}|2100)(?!\\d|[.,]\\d)");
    private static final Pattern MILEAGE =
        Pattern.compile("(?<![\\d.,+-])(\\d{1,3}(?:\\h\\d{3})+|\\d+)\\h*км(?![\\p{L}/])",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern NUMBER = Pattern.compile("(?:\\d{1,3}(?:\\h\\d{3})+|\\d+)(?:[.,]\\d+)?");

    private ListingFields() {}

    public static String cardText(Element card) {
        // Jsoup text() can join adjacent inline spans without a boundary between year and mileage.
        return card.nodeStream(TextNode.class).map(TextNode::text).map(String::strip)
            .filter(text -> !text.isEmpty()).collect(Collectors.joining(" "));
    }

    public static Long longNumber(String text) {
        if (text == null) return null;
        String value = text.strip().replaceFirst("\\h*₽$", "");
        if (!NUMBER.matcher(value).matches()) return null;
        try { return new BigDecimal(value.replaceAll("\\h", "").replace(',', '.')).longValueExact(); }
        catch (ArithmeticException e) { return null; }
    }

    public static Integer intNumber(String text) {
        Long value = longNumber(text);
        return value == null || value > Integer.MAX_VALUE ? null : value.intValue();
    }

    public static Integer mileage(String text) {
        if (text == null) return null;
        var matcher = MILEAGE.matcher(text);
        return matcher.find() ? intNumber(matcher.group(1)) : null;
    }

    public static Integer year(String text) {
        if (text == null) return null;
        var matcher = YEAR.matcher(text);
        return matcher.find() ? Integer.valueOf(matcher.group()) : null;
    }
}
