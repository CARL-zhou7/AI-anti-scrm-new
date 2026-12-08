package com.aiscam.antiscam.home.service;

import com.aiscam.antiscam.home.web.dto.NewsItem;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

@Component
public class HomeNewsFeed {
    private static final Logger log = LoggerFactory.getLogger(HomeNewsFeed.class);
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final URI TAIPEI = URI.create("https://police.gov.taipei/");
    private static final String TAIPEI_NEWS = "News.aspx?n=471D7CA98EADC7B6&sms=72544237BBE4C5F6&page=";
    private static final URI JCRB_HOME = URI.create("https://www.jcrb.com/");
    private static final List<URI> CHINANEWS_FEEDS = List.of(
            URI.create("https://www.chinanews.com.cn/rss/society.xml"),
            URI.create("https://www.chinanews.com.cn/rss/china.xml"),
            URI.create("https://www.chinanews.com.cn/rss/scroll-news.xml"));
    private static final Pattern FRAUD = Pattern.compile("詐騙|诈骗|詐欺|詐團|涉詐|涉诈|反詐|反诈|阻詐|攔詐|識詐|打詐|防[詐骗騙]|騙案|骗局|盜轉|假投資|假交友|假檢警|險遭詐|假客服|电诈|刷单|虚假投资|杀猪盘|受骗|骗子|诈捐|网恋");
    private static final Pattern UDN_ROW = Pattern.compile("""
            (?s)<div class="story-list__text">\\s*<h2>\\s*<a href="(https://udn\\.com/news/story/\\d+/\\d+)"[^>]*data-content_level="([^"]*)"[^>]*>([^<]+)</a>\\s*</h2>
            """.strip() + "(?:(?!<h2>).)*?<span class=\"story-list__view\"><i[^>]*></i>\\s*([\\d,]+)\\s*</span>"
            + "(?:(?!<h2>).)*?<time class=\"story-list__time\">(\\d{4}-\\d{2}-\\d{2})");
    private static final Pattern POLICE_ROW = Pattern.compile("""
            (?s)<a href="(News_Content\\.aspx\\?[^"<>]+)"[^>]*>([^<]+)</a></span></td>\\s*
            """.strip() + "<td[^>]*data-title=\"發布日期\"[^>]*><span>(\\d{3})-(\\d{2}-\\d{2})</span></td>\\s*"
            + "<td[^>]*data-title=\"發布機關\"[^>]*><span>([^<]+)</span>");
    private static final Pattern POLICE_LINK = Pattern.compile("News_Content\\.aspx\\?n=[0-9A-F]+&sms=[0-9A-F]+&s=[0-9A-F]+");
    private static final Pattern POLICE_VIEWS = Pattern.compile("id=\"hitcount\">\\s*([\\d,]+)\\s*</span>");
    private static final Pattern JCRB_ROW = Pattern.compile(
            "<a[^>]*href=\"([^\"]*t(20\\d{6})_\\d+\\.html)\"[^>]*>([^<]{4,180})</a>");
    private static final Pattern RSS_ITEM = Pattern.compile("(?s)<item>(.*?)</item>");
    private static final Pattern RSS_TITLE = Pattern.compile("(?s)<title>(.*?)</title>");
    private static final Pattern RSS_LINK = Pattern.compile("(?s)<link>(.*?)</link>");
    private static final Pattern RSS_DATE = Pattern.compile("(?s)<pubDate>(.*?)</pubDate>");
    private static final DateTimeFormatter RSS_DATE_FORMAT =
            DateTimeFormatter.ofPattern("EEE, d MMM yyyy HH:mm:ss Z", Locale.ENGLISH);

    private final Clock clock;
    private final Function<URI, String> fetch;
    private final boolean remoteEnabled;
    private final boolean legacySourcesEnabled;
    private final boolean domesticSourcesEnabled;
    private volatile List<RankedNews> udn = List.of();
    private volatile List<RankedNews> police = List.of();
    private volatile List<RankedNews> jcrb = List.of();
    private volatile List<RankedNews> chinanews = List.of();

    @Autowired
    public HomeNewsFeed(Clock clock,
                        @Value("${app.home.news.remote-enabled:true}") boolean remoteEnabled,
                        @Value("${app.home.news.legacy-sources-enabled:true}") boolean legacySourcesEnabled,
                        @Value("${app.home.news.domestic-sources-enabled:true}") boolean domesticSourcesEnabled) {
        this(clock, httpFetcher(), remoteEnabled, legacySourcesEnabled, domesticSourcesEnabled);
    }

    HomeNewsFeed(Clock clock, Function<URI, String> fetch) {
        this(clock, fetch, true, true, false);
    }

    HomeNewsFeed(Clock clock, Function<URI, String> fetch, boolean remoteEnabled) {
        this(clock, fetch, remoteEnabled, true, true);
    }

    HomeNewsFeed(Clock clock, Function<URI, String> fetch, boolean remoteEnabled,
                 boolean legacySourcesEnabled, boolean domesticSourcesEnabled) {
        this.clock = clock;
        this.fetch = fetch;
        this.remoteEnabled = remoteEnabled;
        this.legacySourcesEnabled = legacySourcesEnabled;
        this.domesticSourcesEnabled = domesticSourcesEnabled;
    }

    @Bean
    ThreadPoolTaskScheduler newsScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("home-news-");
        return scheduler;
    }

    @Scheduled(scheduler = "newsScheduler", initialDelay = 1_000, fixedDelay = 600_000)
    void refresh() {
        if (!remoteEnabled) return;
        LocalDate today = today();
        if (legacySourcesEnabled) {
            udn = refreshSource("联合新闻网", udn, () -> fromUdn(today));
            police = refreshSource("台北市政府警察局", police, () -> fromPolice(today));
        }
        if (domesticSourcesEnabled) {
            jcrb = refreshSource("正义网", jcrb, () -> fromJcrb(today));
            chinanews = refreshSource("中国新闻网", chinanews, () -> fromChinanews(today));
        }
    }

    public List<NewsItem> topNews() {
        LocalDate today = today();
        var links = new HashSet<String>();
        return Stream.of(udn, police, jcrb, chinanews)
                .flatMap(List::stream)
                .filter(article -> inWindow(article.date(), today))
                .sorted(Comparator.comparingLong(RankedNews::views).reversed()
                        .thenComparing(RankedNews::date, Comparator.reverseOrder())
                        .thenComparing(article -> article.item().url()))
                .map(RankedNews::item)
                .filter(item -> links.add(item.url()))
                .limit(3)
                .toList();
    }

    private List<RankedNews> fromUdn(LocalDate today) {
        var articles = new ArrayList<RankedNews>();
        // shortcut: the public ranking has limited pagination, so this covers its available recent articles.
        for (int page = 1; page <= 8; page++) {
            String html = fetch.apply(URI.create("https://udn.com/rank/newest/2/6639/" + page));
            var rows = UDN_ROW.matcher(html);
            if (!rows.find()) {
                if (page == 1 || !html.contains("最新文章")) throw new IllegalStateException("missing article list");
                break;
            }
            boolean reachedOlderArticle = false;
            do {
                LocalDate date = LocalDate.parse(rows.group(5));
                reachedOlderArticle |= date.isBefore(today.minusDays(6));
                String title = HtmlUtils.htmlUnescape(rows.group(3)).strip();
                String url = rows.group(1);
                if (inWindow(date, today) && !title.isEmpty() && rows.group(2).equals("開放閱讀")
                        && (url.contains("/124490/") || FRAUD.matcher(title).find())) {
                    articles.add(article(title, "联合新闻网", date, url, rows.group(4)));
                }
            } while (rows.find());
            if (reachedOlderArticle) break;
        }
        return List.copyOf(articles);
    }

    private List<RankedNews> fromPolice(LocalDate today) {
        var articles = new ArrayList<RankedNews>();
        for (int page = 1; page <= 3; page++) {
            var rows = POLICE_ROW.matcher(fetch.apply(TAIPEI.resolve(TAIPEI_NEWS + page + "&PageSize=20")));
            if (!rows.find()) throw new IllegalStateException("missing police press releases");
            boolean reachedOlderArticle = false;
            do {
                LocalDate date = LocalDate.parse((1911 + Integer.parseInt(rows.group(3))) + "-" + rows.group(4));
                reachedOlderArticle |= date.isBefore(today.minusDays(6));
                String title = HtmlUtils.htmlUnescape(rows.group(2)).strip();
                String path = HtmlUtils.htmlUnescape(rows.group(1));
                if (inWindow(date, today) && FRAUD.matcher(title).find() && POLICE_LINK.matcher(path).matches()) {
                    URI url = TAIPEI.resolve(path);
                    var views = POLICE_VIEWS.matcher(fetch.apply(url));
                    if (views.find()) {
                        articles.add(article(title, HtmlUtils.htmlUnescape(rows.group(5)).strip(), date, url.toString(), views.group(1)));
                    }
                }
            } while (rows.find());
            if (reachedOlderArticle) break;
        }
        return List.copyOf(articles);
    }

    private List<RankedNews> fromJcrb(LocalDate today) {
        var rows = JCRB_ROW.matcher(fetch.apply(JCRB_HOME));
        var urls = new LinkedHashSet<String>();
        Map<String, String> titles = new HashMap<>();
        Map<String, LocalDate> dates = new HashMap<>();
        while (rows.find() && urls.size() < 20) {
            String title = HtmlUtils.htmlUnescape(rows.group(3)).strip();
            if (title.length() >= 4 && FRAUD.matcher(title).find()) {
                String url = JCRB_HOME.resolve(rows.group(1)).toString();
                urls.add(url);
                titles.put(url, title);
                dates.put(url, LocalDate.parse(rows.group(2), DateTimeFormatter.BASIC_ISO_DATE));
            }
        }
        var articles = new ArrayList<RankedNews>();
        for (String url : urls) {
            LocalDate date = dates.get(url);
            if (inWindow(date, today)) {
                articles.add(article(titles.get(url), "正义网", date, url, "0"));
            }
        }
        articles.sort(Comparator.comparing(RankedNews::date).reversed());
        return List.copyOf(articles.stream().limit(5).toList());
    }

    private List<RankedNews> fromChinanews(LocalDate today) {
        var articles = new ArrayList<RankedNews>();
        var seen = new HashSet<String>();
        for (URI feed : CHINANEWS_FEEDS) {
            try {
                var items = RSS_ITEM.matcher(fetch.apply(feed));
                while (items.find()) {
                    String block = items.group(1);
                    String title = rssText(RSS_TITLE, block);
                    String url = rssText(RSS_LINK, block);
                    LocalDate date = rssDate(rssText(RSS_DATE, block));
                    if (title.isEmpty() || url.isEmpty() || date == null
                            || !FRAUD.matcher(title).find() || !inWindow(date, today)) {
                        continue;
                    }
                    if (seen.add(url)) {
                        articles.add(article(title, "中国新闻网", date, url, "0"));
                    }
                }
            } catch (RuntimeException e) {
                log.debug("Unable to read Chinanews feed {}: {}", feed, e.getMessage());
            }
        }
        articles.sort(Comparator.comparing(RankedNews::date).reversed());
        return List.copyOf(articles.stream().limit(5).toList());
    }

    private static String rssText(Pattern pattern, String block) {
        Matcher matcher = pattern.matcher(block);
        if (!matcher.find()) return "";
        return HtmlUtils.htmlUnescape(matcher.group(1).replace("<![CDATA[", "").replace("]]>", "")).strip();
    }

    private static LocalDate rssDate(String raw) {
        if (raw.isEmpty()) return null;
        try {
            return ZonedDateTime.parse(raw, RSS_DATE_FORMAT).toLocalDate();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static List<RankedNews> refreshSource(String source, List<RankedNews> previous, Supplier<List<RankedNews>> loader) {
        try {
            return loader.get();
        } catch (RuntimeException e) {
            log.warn("Unable to refresh home news from {}: {}", source, e.getMessage());
            return previous;
        }
    }

    private LocalDate today() {
        return LocalDate.now(clock.withZone(SHANGHAI));
    }

    private static boolean inWindow(LocalDate date, LocalDate today) {
        return !date.isBefore(today.minusDays(6)) && !date.isAfter(today);
    }

    private static RankedNews article(String title, String source, LocalDate date, String url, String views) {
        return new RankedNews(new NewsItem(title, "反诈新闻", source, date.toString(), url), date,
                Long.parseLong(views.replace(",", "")));
    }

    private static Function<URI, String> httpFetcher() {
        HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(4)).build();
        return url -> {
            var request = HttpRequest.newBuilder(url)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36")
                    .header("Accept-Language", "zh-CN,zh;q=0.9")
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .timeout(Duration.ofSeconds(8)).GET().build();
            try {
                var response = http.send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() != 200) throw new IOException("HTTP " + response.statusCode());
                return response.body();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted", e);
            }
        };
    }

    private record RankedNews(NewsItem item, LocalDate date, long views) {}
}
