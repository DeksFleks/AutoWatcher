package dev.autowatcher.source.http;

import dev.autowatcher.source.api.SourceException;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

public final class ListingPagination {
    private static final String NEXT_LINKS = "[rel~=next][href], a[data-marker=pagination-button/next][href], "
        + "a.ListingPagination__next[href], [class*=ListingPagination] a[class*=next][href], "
        + "a[data-ftid*=pagination_next][href], a.pagination__next[href]";
    private static final String NUMBERED_LINKS = "[class*=ListingPagination] a[href], [data-seo*=pagination] a[href], "
        + "[data-marker=pagination-button] a[href], a[data-marker^=pagination-button/][href], "
        + "[data-ftid*=pagination] a[href]";

    private ListingPagination() {}

    public static String next(Document doc, URI current, String pageParameter) {
        for (Element link : doc.select(NEXT_LINKS)) {
            URI candidate = resolve(current, link, pageParameter);
            if (candidate != null) return candidate.toString();
        }

        int nextPage = Math.max(1, pageNumber(current, pageParameter)) + 1;
        for (Element link : doc.select(NUMBERED_LINKS)) {
            URI candidate = resolve(current, link, pageParameter);
            if (candidate != null && pageNumber(candidate, pageParameter) == nextPage) {
                return candidate.toString();
            }
        }
        return null;
    }

    private static URI resolve(URI current, Element link, String pageParameter) {
        if (link.closest("[aria-disabled=true], [disabled]") != null) return null;
        String href = link.attr("href").strip();
        if (href.isEmpty() || href.startsWith("#")) return null;
        try {
            String target = href.startsWith("?") ? current.toString().split("[?#]", 2)[0] + href : href;
            URI candidate = current.resolve(target);
            PublicPageClient.validateHost(candidate);
            if (!candidate.getHost().equals(current.getHost())) return null;

            String query = candidate.getRawQuery();
            if (candidate.getPath().equals(current.getPath()) && current.getRawQuery() != null
                    && params(query).size() == 1 && params(query).getFirst().startsWith(pageParameter + "=")) {
                // Some widgets give page-only links. Keep the search criteria from the current URL.
                List<String> preserved = params(current.getRawQuery()).stream()
                    .filter(param -> !param.startsWith(pageParameter + "=")).toList();
                if (!preserved.isEmpty()) query = String.join("&", preserved) + "&" + query;
            }
            URI result = URI.create("https://" + candidate.getHost() + candidate.getRawPath()
                + (query == null ? "" : "?" + query));
            if (result.equals(current)) return null;
            int candidatePage = pageNumber(result, pageParameter);
            return candidatePage > 0 && candidatePage <= pageNumber(current, pageParameter) ? null : result;
        } catch (IllegalArgumentException | SourceException e) {
            return null;
        }
    }

    private static List<String> params(String query) {
        return query == null ? List.of() : Arrays.asList(query.split("&"));
    }

    private static int pageNumber(URI uri, String parameter) {
        String prefix = parameter + "=";
        for (String part : params(uri.getRawQuery())) {
            if (!part.startsWith(prefix)) continue;
            try { return Integer.parseInt(part.substring(prefix.length())); }
            catch (NumberFormatException e) { return 0; }
        }
        return 0;
    }
}
