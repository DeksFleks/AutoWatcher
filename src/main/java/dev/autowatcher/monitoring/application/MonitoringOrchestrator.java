package dev.autowatcher.monitoring.application;

import dev.autowatcher.listing.domain.CarListing;
import dev.autowatcher.monitoring.domain.MonitoringRun;
import dev.autowatcher.search.application.SearchProfileService;
import dev.autowatcher.search.domain.*;
import dev.autowatcher.source.api.*;
import java.time.Instant;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class MonitoringOrchestrator {
    private static final int MAX_PAGES = 10;
    private static final Logger log = LoggerFactory.getLogger(MonitoringOrchestrator.class);
    private final SearchProfileService profiles;
    private final List<ListingSource> sources;
    private final ListingIngestionService ingestion;
    private final JdbcTemplate jdbc;
    private final ProfileMonitoringService configuration;

    public MonitoringOrchestrator(SearchProfileService profiles, List<ListingSource> sources,
                                  ListingIngestionService ingestion, JdbcTemplate jdbc, ProfileMonitoringService configuration) {
        this.profiles = profiles;
        this.sources = sources;
        this.ingestion = ingestion;
        this.jdbc = jdbc;
        this.configuration = configuration;
    }

    // One local process, one writer. No database transaction is held during source I/O.
    public synchronized List<MonitoringRun> check(UUID profileId) {
        SearchProfile profile = profiles.findById(profileId);
        if (!profile.enabled()) throw new IllegalArgumentException("Profile is disabled");
        List<MonitoringRun> runs = new ArrayList<>();
        for (SourceType type : profile.sources().stream().sorted().toList()) {
            UUID runId = UUID.randomUUID();
            Instant started = Instant.now();
            jdbc.update("""
                INSERT INTO monitoring_runs(id,profile_id,source,status,started_at)
                VALUES(?,?,?,'RUNNING',?)
                """, runId.toString(), profileId.toString(), type.name(), started.toString());
            String status = "SUCCEEDED";
            String error = null;
            int pagesRead = 0;
            int queued = 0;
            Set<String> listingIds = new HashSet<>();
            try {
                ListingSource source = sources.stream().filter(s -> s.type() == type).findFirst()
                    .orElseThrow(() -> new SourceException("Source is unavailable in this configuration"));
                log.info("Проверка {} профиль={} источник={} фильтр={}",runId,profileId,type,profile.criteria());
                var initialUrl = configuration.searchUrl(profileId, type);
                String cursor = null;
                Set<String> cursors = new HashSet<>();
                if (initialUrl != null) cursors.add(initialUrl.toString());
                for (int pageNumber = 0; pageNumber < MAX_PAGES; pageNumber++) {
                    var current = profiles.findById(profileId);
                    if (!current.enabled() || !current.sources().contains(type)
                            || !current.criteria().equals(profile.criteria())) {
                        throw new SourceException("FILTER_CHANGED: фильтр изменён во время проверки");
                    }
                    SearchPage page = source.search(new SourceQuery(profile.criteria(),
                        type == SourceType.FAKE ? 2 : 50, cursor, initialUrl));
                    if (page == null || page.listings() == null)
                        throw new SourceException("SOURCE_INVALID_PAGE: источник вернул некорректную страницу");
                    if (page.listings().stream().anyMatch(l -> l == null || l.source() != type))
                        throw new SourceException("SOURCE_INVALID_LISTING: в выдаче неверный идентификатор площадки");

                    var fresh = new LinkedHashMap<String, CarListing>();
                    for (var listing : page.listings()) {
                        if (!listingIds.contains(listing.externalId())) fresh.putIfAbsent(listing.externalId(), listing);
                    }
                    if (!page.listings().isEmpty() && fresh.isEmpty())
                        throw new SourceException("PAGINATION_REPEAT: площадка повторила предыдущие объявления");
                    queued += ingestion.ingest(profile, List.copyOf(fresh.values()));
                    listingIds.addAll(fresh.keySet());
                    pagesRead++;
                    log.info("Проверка {} страница={} карточек={} в очереди с начала проверки={}",
                        runId, pagesRead, fresh.size(), queued);
                    cursor = page.nextCursor();
                    if (cursor == null) break;
                    if (!cursors.add(cursor))
                        throw new SourceException("PAGINATION_REPEAT: площадка повторила ссылку на страницу");
                    if (pagesRead == MAX_PAGES)
                        throw new SourceException("PAGE_LIMIT: за одну проверку обработано до " + MAX_PAGES + " страниц");
                }
            } catch (RuntimeException e) {
                status = pagesRead == 0 ? "FAILED" : "PARTIAL";
                error = e instanceof SourceException || e instanceof IllegalArgumentException
                    ? e.getMessage() : "Ошибка проверки; см. журнал приложения";
                if (!(e instanceof SourceException || e instanceof IllegalArgumentException)) log.error("Внутренняя ошибка проверки "+runId,e);
                log.warn("Проверка {} источник={} статус={} причина={}", runId, type, status, error);
            }
            Instant finished = Instant.now();
            jdbc.update("""
                UPDATE monitoring_runs SET status=?,finished_at=?,error_message=?,pages_read=?,listings_seen=?,
                    notifications_queued=? WHERE id=?
                """, status, finished.toString(), error, pagesRead, listingIds.size(), queued, runId.toString());
            runs.add(new MonitoringRun(runId, profileId, type, status, started, finished, error,
                pagesRead, listingIds.size(), queued));
        }
        return List.copyOf(runs);
    }
}
