package com.aiscam.antiscam.media;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
class QwenTtsClientTest {
    private HttpServer server;private String base;private final ObjectMapper json=new ObjectMapper();
    private final AtomicInteger calls=new AtomicInteger();private volatile byte[] audio;
    private volatile int status=200;private volatile String audioUrl;private volatile long delay;
    private volatile String errorBody;
    private volatile int stallChunk;
    private volatile int unavailableSynthesisCall;
    private final Map<Integer, AtomicInteger> downloads = new ConcurrentHashMap<>();
    private final CountDownLatch downloadStalled = new CountDownLatch(1);
    private final CountDownLatch releaseDownload = new CountDownLatch(1);
    @BeforeEach void start() throws Exception {
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);base="http://127.0.0.1:"+server.getAddress().getPort();
        audio=frames(3);server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/api/v1/services/audio/tts/SpeechSynthesizer",exchange->{
            int chunk = calls.incrementAndGet();var request=json.readTree(exchange.getRequestBody());
            assertEquals("Bearer test-only-key",exchange.getRequestHeaders().getFirst("Authorization"));
            assertEquals("qwen-audio-3.1-tts-flash",request.path("model").asText());
            assertEquals("mp3",request.path("input").path("format").asText());
            assertEquals(1.1,request.path("input").path("rate").asDouble());
            try { Thread.sleep(delay); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            String url = audioUrl == null ? base + "/audio/" + chunk + "?Signature=mock%2B" + chunk : audioUrl;
            var body=errorBody==null?json.writeValueAsBytes(Map.of("output",Map.of("finish_reason","stop","audio",Map.of("url",url))))
                    :errorBody.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(chunk == unavailableSynthesisCall ? 503 : status,body.length);
            exchange.getResponseBody().write(body);exchange.close();
        });
        server.createContext("/audio/", exchange -> {
            try (exchange) {
                assertNull(exchange.getRequestHeaders().getFirst("Authorization"));
                int chunk = Integer.parseInt(exchange.getRequestURI().getPath().substring("/audio/".length()));
                assertEquals("Signature=mock%2B" + chunk, exchange.getRequestURI().getRawQuery());
                int attempt = downloads.computeIfAbsent(chunk, ignored -> new AtomicInteger()).incrementAndGet();
                byte[] body = audio.clone();
                if (body.length == 3 * 104) body[10] = (byte) chunk;
                exchange.sendResponseHeaders(200, body.length);
                if (chunk == stallChunk && attempt == 1) {
                    exchange.getResponseBody().write(body, 0, 1);
                    exchange.getResponseBody().flush();
                    downloadStalled.countDown();
                    try { releaseDownload.await(); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                    exchange.getResponseBody().write(body, 1, body.length - 1);
                } else {
                    exchange.getResponseBody().write(body);
                }
            }
        });
        server.start();
    }
    @AfterEach void stop() { releaseDownload.countDown(); server.stop(0); }
    private QwenTtsClient client() { return new QwenTtsClient(base,"qwen-audio-3.1-tts-flash","test-only-key",json); }
    @Test void trailingQuotationAndBracketPunctuationDoesNotBecomeASeparateSynthesisRequest() {
        String text="爸，我刚让护士用她手机拨通了妈的电话，您听——（背景音：喂？老公？）";
        var segments=SentenceSegmenter.split(text);
        assertEquals(text,segments.stream().map(SentenceSegmenter.Segment::text).collect(java.util.stream.Collectors.joining()));
        assertTrue(segments.stream().allMatch(s->s.text().codePoints().anyMatch(Character::isLetterOrDigit)));
        assertEquals(text.codePointCount(0,text.length()),segments.getLast().charEnd());
        for(int i=1;i<segments.size();i++) assertEquals(segments.get(i-1).charEnd(),segments.get(i).charStart());
        assertDoesNotThrow(()->client().synthesize("test-voice",1.1,segments,Duration.ofSeconds(3)));
        assertEquals(segments.size(),calls.get());
    }
    @Test void providerErrorKeepsOnlySafeErrorCodeAndRequestId() {
        status=400;errorBody="{\"code\":\"InvalidParameter\",\"request_id\":\"test-request-123\",\"message\":\"PRIVATE_TEXT test-only-key\"}";
        var error=assertThrows(TtsClient.TtsException.class,()->client().synthesize("test-voice",1.1,SentenceSegmenter.split("你好。"),Duration.ofSeconds(3)));
        assertTrue(error.getMessage().contains("InvalidParameter"));
        assertTrue(error.getMessage().contains("test-request-123"));
        assertFalse(error.getMessage().contains("PRIVATE_TEXT"));assertFalse(error.getMessage().contains("test-only-key"));
        status=429;errorBody="not json";
        assertTrue(assertThrows(TtsClient.TtsException.class,()->client().synthesize("test-voice",1.1,SentenceSegmenter.split("你好。"),Duration.ofSeconds(3))).getMessage().contains("429"));
    }
    @Test void upgradesProviderHttpUrlToHttpsWithoutChangingSignedQuery() {
        var source=java.net.URI.create("http://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/audio.mp3?Expires=123&Signature=a%2Bb%2Fc%3D");
        var expected=java.net.URI.create("https://dashscope-result-bj.oss-cn-beijing.aliyuncs.com/audio.mp3?Expires=123&Signature=a%2Bb%2Fc%3D");
        assertEquals(expected,client().validateAudioUrl(source));
        assertEquals(expected,client().validateAudioUrl(expected));
        assertEquals(java.net.URI.create(base+"/audio"),client().validateAudioUrl(java.net.URI.create(base+"/audio")));
        for(String unsafe:List.of("http://example.com/audio", "https://aliyuncs.com.example.com/audio",
                "http://user@dashscope-result-bj.oss-cn-beijing.aliyuncs.com/audio")) {
            assertThrows(TtsClient.TtsException.class,()->client().validateAudioUrl(java.net.URI.create(unsafe)));
        }
    }
    static byte[] frames(int count) {byte[] bytes=new byte[count*104];for(int i=0;i<count;i++){bytes[i*104]=(byte)255;bytes[i*104+1]=(byte)251;bytes[i*104+2]=16;bytes[i*104+3]=(byte)192;}return bytes;}
    @Test void joinsRealMp3FramesAndMatchesEachSentenceToItsAudioDuration() {
        var segments=SentenceSegmenter.split("你好，下一句。");var result=client().synthesize("test-voice",1.1,segments,Duration.ofSeconds(3));
        assertEquals(2,calls.get());assertEquals(6*104,result.mp3().length);assertEquals(2,result.segments().size());
        assertEquals(78,result.segments().getFirst().endMs());assertEquals(78,result.segments().get(1).startMs());
        assertEquals(157,result.totalMs());assertEquals(segments.get(1).charEnd(),result.segments().get(1).charEnd());
    }
    @Test void rejectsHttpFailureNonMp3TruncatedAudioAndUnsafeDownloadUrl() {
        var segments=SentenceSegmenter.split("你好。");
        status=401;assertThrows(TtsClient.TtsException.class,()->client().synthesize("test-voice",1.1,segments,Duration.ofSeconds(2)));
        status=200;audio="RIFF-not-mp3".getBytes();assertThrows(TtsClient.TtsException.class,()->client().synthesize("test-voice",1.1,segments,Duration.ofSeconds(2)));
        audio=java.util.Arrays.copyOf(frames(3),200);assertThrows(TtsClient.TtsException.class,()->client().synthesize("test-voice",1.1,segments,Duration.ofSeconds(2)));
        audioUrl="file:///private";assertThrows(TtsClient.TtsException.class,()->client().synthesize("test-voice",1.1,segments,Duration.ofSeconds(2)));
    }
    @Test void timeoutFailsWithoutReturningPartialAudio() {
        delay=200;assertThrows(TtsClient.TtsException.class,()->client().synthesize("test-voice",1.1,SentenceSegmenter.split("你好。"),Duration.ofMillis(30)));
    }

    @Test void videoRetriesOnlyTheStalledThirdDownloadUsingTheSameSignedUrl() {
        stallChunk = 3;
        var segments = SentenceSegmenter.split("First, second, third.");
        var result = client().synthesizeForVideo("test-voice", 1.1, segments, deadline(Duration.ofSeconds(5)),
                () -> true, Duration.ofSeconds(2), Duration.ofMillis(350));
        assertEquals(3, calls.get());
        assertEquals(List.of(1, 1, 2), List.of(downloads.get(1).get(), downloads.get(2).get(), downloads.get(3).get()));
        assertEquals(9 * 104, result.mp3().length);
        assertEquals(1, result.mp3()[10]);
        assertEquals(2, result.mp3()[3 * 104 + 10]);
        assertEquals(3, result.mp3()[6 * 104 + 10]);
        assertEquals(segments.getLast().charEnd(), result.segments().getLast().charEnd());
    }

    @Test void videoRetriesOnlyTheUnavailableSynthesis() {
        unavailableSynthesisCall = 2;
        var result = client().synthesizeForVideo("test-voice", 1.1, SentenceSegmenter.split("First, second."),
                Duration.ofMillis(1), deadline(Duration.ofSeconds(5)), () -> true);
        assertEquals(3, calls.get());
        assertEquals(java.util.Set.of(1, 3), downloads.keySet());
        assertEquals(1, downloads.get(1).get());
        assertEquals(1, downloads.get(3).get());
        assertEquals(6 * 104, result.mp3().length);
    }

    @Test void videoDoesNotRetryPermanentRejectionOrExposeTheResponse() {
        status = 403;
        errorBody = "{\"message\":\"mock transcript\",\"url\":\"signed-url\",\"code\":\"test-only-key\"}";
        var error = assertThrows(TtsClient.VideoTtsException.class, () -> client().synthesizeForVideo(
                "test-voice", 1.1, SentenceSegmenter.split("First."), Duration.ofSeconds(3),
                deadline(Duration.ofSeconds(5)), () -> true));
        assertEquals("stage=synthesis segment=1 category=http_403", error.getMessage());
        assertNull(error.getCause());
        assertEquals(1, calls.get());
        assertTrue(downloads.isEmpty());
    }

    @Test void videoOverallDeadlineCapsDownloadAndPreventsRetry() {
        stallChunk = 1;
        var error = assertTimeoutPreemptively(Duration.ofSeconds(4), () ->
                assertThrows(TtsClient.VideoTtsException.class, () -> client().synthesizeForVideo(
                        "test-voice", 1.1, SentenceSegmenter.split("First."), deadline(Duration.ofSeconds(1)),
                        () -> true, Duration.ofSeconds(3), Duration.ofSeconds(3))));
        assertEquals("stage=download segment=1 category=audio_deadline", error.getMessage());
        assertEquals(1, calls.get());
        assertEquals(1, downloads.get(1).get());
    }

    @Test void videoStopsAfterTwoTransientFailures() {
        status = 503;
        var error = assertThrows(TtsClient.VideoTtsException.class, () -> client().synthesizeForVideo(
                "test-voice", 1.1, SentenceSegmenter.split("First."), Duration.ofSeconds(3),
                deadline(Duration.ofSeconds(5)), () -> true));
        assertEquals("stage=synthesis segment=1 category=http_503", error.getMessage());
        assertEquals(2, calls.get());
        assertTrue(downloads.isEmpty());
    }

    @Test void videoInterruptCancelsTheDownloadWithoutRetry() throws Exception {
        stallChunk = 1;
        var result = new FutureTask<>(() -> {
            var error = assertThrows(TtsClient.VideoTtsException.class, () -> client().synthesizeForVideo(
                    "test-voice", 1.1, SentenceSegmenter.split("First."), Duration.ofSeconds(3),
                    deadline(Duration.ofSeconds(10)), () -> true));
            assertTrue(Thread.currentThread().isInterrupted());
            return error.getMessage();
        });
        Thread worker = Thread.ofVirtual().start(result);
        try {
            assertTrue(downloadStalled.await(3, TimeUnit.SECONDS));
            worker.interrupt();
            assertEquals("stage=download segment=1 category=interrupted", result.get(3, TimeUnit.SECONDS));
            assertEquals(1, downloads.get(1).get());
        } finally {
            worker.interrupt();
        }
    }

    @Test void videoLeaseLossCancelsTheDownloadWithoutRetry() throws Exception {
        stallChunk = 1;
        var valid = new AtomicBoolean(true);
        var result = new FutureTask<>(() -> assertThrows(TtsClient.VideoTtsException.class, () -> client()
                .synthesizeForVideo("test-voice", 1.1, SentenceSegmenter.split("First."), Duration.ofSeconds(3),
                        deadline(Duration.ofSeconds(10)), valid::get)).getMessage());
        Thread worker = Thread.ofVirtual().start(result);
        try {
            assertTrue(downloadStalled.await(3, TimeUnit.SECONDS));
            valid.set(false);
            assertEquals("stage=download segment=1 category=cancelled", result.get(3, TimeUnit.SECONDS));
            assertEquals(1, downloads.get(1).get());
        } finally {
            worker.interrupt();
        }
    }

    @Test void legacyUsesOneSharedDeadlineAcrossChunks() {
        delay = 700;
        var segments = SentenceSegmenter.split("First, second.");
        assertThrows(TtsClient.TtsException.class,
                () -> client().synthesize("test-voice", 1.1, segments, Duration.ofMillis(1150)));
        assertEquals(2, calls.get());
        assertEquals(java.util.Set.of(1), downloads.keySet());
    }

    @Test void legacyDoesNotRetryTransientHttpFailure() {
        unavailableSynthesisCall = 1;
        var error = assertThrows(TtsClient.TtsException.class, () -> client().synthesize(
                "test-voice", 1.1, SentenceSegmenter.split("First."), Duration.ofSeconds(3)));
        assertTrue(error.getMessage().contains("503"));
        assertEquals(1, calls.get());
        assertTrue(downloads.isEmpty());
    }

    private static long deadline(Duration duration) {
        return System.nanoTime() + duration.toNanos();
    }
}
