package com.aiscam.antiscam.home.service;

import com.aiscam.antiscam.home.web.dto.NewsItem;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class HomeNewsFeedTest {
    @Test
    void skipsRemoteFetchesWhenTheHomeNewsRefreshIsDisabled() {
        var fetched = new AtomicBoolean();
        var feed = new HomeNewsFeed(Clock.fixed(Instant.parse("2026-11-30T16:30:00Z"), ZoneOffset.UTC), url -> {
            fetched.set(true);
            return "";
        }, false);

        feed.refresh();

        assertEquals(false, fetched.get());
        assertEquals(List.of(), feed.topNews());
    }

    @Test
    void usesMainlandNewsFeedsWhenTheOverseasSourcesAreDisabled() {
        var feed = new HomeNewsFeed(Clock.fixed(Instant.parse("2026-12-08T10:00:00Z"), ZoneOffset.UTC), url -> {
            return switch (url.getHost()) {
                case "www.chinanews.com.cn" -> """
                        <rss><channel>
                          <item>
                            <title>买入45根内存条价值76万元 “爽快买家”背后暗藏诈骗链条</title>
                            <link>https://www.chinanews.com.cn/sh/2026/12-08/10744931.shtml</link>
                            <pubDate>Tue, 8 Dec 2026 16:28:56 +0800</pubDate>
                          </item>
                          <item>
                            <title>普通社会新闻一则</title>
                            <link>https://www.chinanews.com.cn/sh/2026/12-08/10744932.shtml</link>
                            <pubDate>Tue, 8 Dec 2026 16:00:00 +0800</pubDate>
                          </item>
                        </channel></rss>
                        """;
                case "www.jcrb.com" -> """
                        <a href="./livenews/2026/202612/t20261208_1070399.html" target="_blank">诈骗团伙按剧本“速攻” 七日织就网恋骗局</a>
                        """;
                default -> throw new AssertionError("unexpected request: " + url);
            };
        }, true, false, true);

        feed.refresh();

        assertEquals(2, feed.topNews().size());
        assertEquals(java.util.Set.of("正义网", "中国新闻网"),
                feed.topNews().stream().map(NewsItem::source).collect(java.util.stream.Collectors.toSet()));
        assertEquals(true, feed.topNews().stream().anyMatch(item ->
                item.url().equals("https://www.jcrb.com/livenews/2026/202612/t20261208_1070399.html")));
    }

    @Test
    void ranksRecentOpenArticlesAcrossSourcesAndRetainsTheLastSuccessfulResultsOnFailure() {
        var policeViews = new AtomicInteger(1400);
        var failUdn = new AtomicBoolean();
        var feed = new HomeNewsFeed(Clock.fixed(Instant.parse("2026-11-30T16:30:00Z"), ZoneOffset.UTC), url -> {
            if (url.getHost().equals("udn.com")) {
                if (failUdn.get()) throw new IllegalStateException("source down");
                return udnRow(1001, "假投資&amp;交友詐騙", "開放閱讀", "2026-12-01", "1,200")
                        + udnRow(1001, "重複文章", "開放閱讀", "2026-12-01", "1,200")
                        + udnRow(1002, "攔阻詐騙", "開放閱讀", "2026-11-25", "900")
                        + udnRow(1003, "付費新聞", "會員閱讀", "2026-11-30", "9999")
                        + udnRow(1004, "舊聞", "開放閱讀", "2026-11-24", "9999");
            }
            if (url.getPath().equals("/News.aspx")) {
                return policeRow("假客服詐騙", "115-11-30", "CC") + policeRow("舊的假客服詐騙", "115-11-24", "DD");
            }
            assertEquals("https://police.gov.taipei/News_Content.aspx?n=AA&sms=BB&s=CC", url.toString());
            return "<span>點閱數：<span id=\"hitcount\">" + policeViews.get() + "</span></span>";
        });

        feed.refresh();
        assertEquals(List.of("假客服詐騙", "假投資&交友詐騙", "攔阻詐騙"), feed.topNews().stream().map(NewsItem::title).toList());
        assertEquals("2026-11-30", feed.topNews().getFirst().publishedAt());
        failUdn.set(true);
        policeViews.set(800);
        feed.refresh();
        assertEquals(List.of("假投資&交友詐騙", "攔阻詐騙", "假客服詐騙"), feed.topNews().stream().map(NewsItem::title).toList());
    }

    private static String udnRow(int id, String title, String access, String date, String views) {
        return """
                <div class="story-list__text">
                    <h2><a href="https://udn.com/news/story/124490/%d" data-content_level="%s">%s</a></h2>
                    <p>文章摘要</p>
                    <div class="story-list__info">
                        <span class="story-list__view"><i class="i-eye-3"></i>%s</span>
                        <time class="story-list__time">%s 09:00</time>
                    </div>
                </div>
                """.formatted(id, access, title, views, date);
    }

    private static String policeRow(String title, String date, String id) {
        return """
                <tr>
                    <td><span><a href="News_Content.aspx?n=AA&amp;sms=BB&amp;s=%s">%s</a></span></td>
                    <td data-title="發布日期"><span>%s</span></td>
                    <td data-title="發布機關"><span>臺北市政府警察局</span></td>
                </tr>
                """.formatted(id, title, date);
    }
}
