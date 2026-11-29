package dev.autowatcher.monitoring.application;

import dev.autowatcher.listing.application.MatchingService;
import dev.autowatcher.listing.domain.MatchResult;
import dev.autowatcher.listing.persistence.ListingRows;
import dev.autowatcher.search.application.SearchProfileService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.ColumnMapRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Service;

@Service
public class MonitoringQueryService {
    private final JdbcTemplate jdbc;
    private final SearchProfileService profiles;
    private final MatchingService matching;
    public MonitoringQueryService(JdbcTemplate jdbc, SearchProfileService profiles, MatchingService matching) {
        this.jdbc = jdbc;
        this.profiles = profiles;
        this.matching = matching;
    }
    public List<Map<String, Object>> runs(UUID id) {
        profiles.findById(id);
        return jdbc.queryForList("""
            SELECT * FROM monitoring_runs WHERE profile_id=? ORDER BY started_at DESC LIMIT 100
            """, id.toString());
    }
    public List<Map<String, Object>> results(UUID id) {
        return results(id, null);
    }
    public List<Map<String, Object>> results(UUID id, MatchResult filter) {
        var profile = profiles.findById(id);
        var mapper = new ColumnMapRowMapper();
        ResultSetExtractor<List<Map<String, Object>>> read = rs -> {
            List<Map<String, Object>> results = new ArrayList<>();
            while (results.size() < 200 && rs.next()) {
                var row = mapper.mapRow(rs, results.size());
                var listing = ListingRows.read(row);
                if (!profile.sources().contains(listing.source())) continue;
                MatchResult result = matching.match(profile.criteria(), listing);
                if (filter != null && filter != result) continue;
                row.put("result", result.name());
                results.add(row);
            }
            return results;
        };
        return jdbc.query("""
            SELECT l.*,m.checked_at FROM listing_matches m
            JOIN listings l ON l.id=m.listing_id WHERE m.profile_id=?
            AND l.url<>'https://example.invalid/expired'
            ORDER BY m.checked_at DESC,l.id
            """, read, id.toString());
    }
    public List<Map<String, Object>> outbox(UUID id) {
        profiles.findById(id);
        return jdbc.queryForList("""
            SELECT o.*,l.title,r.received_at AS test_received_at FROM notification_outbox o
            LEFT JOIN listings l ON l.id=o.listing_id
            LEFT JOIN test_notification_receipts r ON r.outbox_id=o.id
            WHERE o.profile_id=? ORDER BY o.next_attempt_at DESC,o.id LIMIT 200
            """, id.toString());
    }
}
