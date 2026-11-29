package dev.autowatcher.listing.persistence;

import dev.autowatcher.listing.domain.CarListing;
import dev.autowatcher.search.domain.SourceType;
import java.net.URI;
import java.time.Instant;
import java.util.Map;

public final class ListingRows {
    private ListingRows() {}

    public static CarListing read(Map<String, Object> row) {
        Number price = (Number) row.get("price");
        return new CarListing(SourceType.valueOf((String) row.get("source")), (String) row.get("external_id"),
            URI.create((String) row.get("url")), (String) row.get("title"), (String) row.get("brand"),
            (String) row.get("model"), integer(row, "year"), price == null ? null : price.longValue(),
            integer(row, "mileage"), (String) row.get("region"), Instant.parse((String) row.get("last_seen_at")));
    }

    private static Integer integer(Map<String, Object> row, String column) {
        Number value = (Number) row.get(column);
        return value == null ? null : value.intValue();
    }
}
