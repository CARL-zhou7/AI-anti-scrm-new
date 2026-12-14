package com.aiscam.antiscam.media;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import javax.net.ssl.SSLException;

/** Qwen-Audio-TTS HTTP MP3 synthesis; only the current sentence text is sent to the provider. */
public class QwenTtsClient implements TtsClient {
    private static final Duration VIDEO_SYNTHESIS_ATTEMPT = Duration.ofSeconds(30);
    private static final Duration VIDEO_DOWNLOAD_ATTEMPT = Duration.ofSeconds(30);
    private final URI endpoint;
    private final String model,apiKey;
    private final ObjectMapper mapper;
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
    public QwenTtsClient(String baseUrl,String model,String apiKey,ObjectMapper mapper) {
        this.endpoint=URI.create(baseUrl.replaceAll("/+$","")+"/api/v1/services/audio/tts/SpeechSynthesizer");
        this.model=model;this.apiKey=apiKey;this.mapper=mapper;
    }
    @Override public SynthesizedAudio synthesize(String voiceId,double speed,List<SentenceSegmenter.Segment> segments,Duration timeout) {
        return synthesize(voiceId, speed, segments, System.nanoTime() + timeout.toNanos(), null);
    }

    @Override
    public SynthesizedAudio synthesizeForVideo(String voiceId, double speed, List<SentenceSegmenter.Segment> segments,
                                               Duration timeout, long audioDeadlineNanos, BooleanSupplier leaseValid) {
        return synthesizeForVideo(voiceId, speed, segments, audioDeadlineNanos, leaseValid,
                VIDEO_SYNTHESIS_ATTEMPT, VIDEO_DOWNLOAD_ATTEMPT);
    }

    SynthesizedAudio synthesizeForVideo(String voiceId, double speed, List<SentenceSegmenter.Segment> segments,
                                        long deadline, BooleanSupplier leaseValid,
                                        Duration synthesisAttempt, Duration downloadAttempt) {
        return synthesize(voiceId, speed, segments, deadline, new VideoBudget(leaseValid, synthesisAttempt, downloadAttempt));
    }

    private SynthesizedAudio synthesize(String voiceId, double speed, List<SentenceSegmenter.Segment> segments,
                                        long deadline, VideoBudget video) {
        if(segments.isEmpty()) throw new TtsException("No TTS segments");
        var audio=new ByteArrayOutputStream();var durations=new ArrayList<Long>();
        int rate=0,channels=0;long samples=0,previousMs=0;
        int segmentNo = 0;
        String stage = "synthesis";
        try {
            for(var segment:segments) {
                segmentNo++;
                stage = "synthesis";
                byte[] json=mapper.writeValueAsBytes(Map.of("model",model,"input",Map.of("text",segment.text(),"voice",voiceId,"format","mp3","sample_rate",22050,"rate",speed)));
                var request=HttpRequest.newBuilder(endpoint).header("Authorization","Bearer "+apiKey)
                        .header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofByteArray(json));
                var response=mapper.readTree(callOperation(request, deadline, video, video == null ? null : video.synthesisAttempt()));
                if(!"stop".equals(response.path("output").path("finish_reason").asText())) throw new TtsException("Qwen synthesis incomplete");
                URI url=validateAudioUrl(URI.create(response.path("output").path("audio").path("url").asText()));
                stage = "download";
                byte[] bytes = callOperation(HttpRequest.newBuilder(url).GET(), deadline, video,
                        video == null ? null : video.downloadAttempt());
                stage = "audio_validation";
                var mp3=Mp3Frames.read(bytes);
                if(rate==0){rate=mp3.sampleRate();channels=mp3.channels();}
                else if(rate!=mp3.sampleRate()||channels!=mp3.channels()) throw new TtsException("Inconsistent MP3 segment format");
                audio.writeBytes(mp3.frames());samples+=mp3.samples();
                long totalMs=Math.round(samples*1000.0/rate);durations.add(totalMs-previousMs);previousMs=totalMs;
            }
            return TtsClient.assemble(audio.toByteArray(),segments,durations);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (video != null) throw new VideoTtsException(stage, segmentNo, "interrupted");
            throw new TtsException("Qwen synthesis interrupted");
        } catch (Exception e) {
            if (video != null) throw new VideoTtsException(stage, segmentNo, videoFailure(e, deadline));
            if (e instanceof TtsException failure) throw failure;
            throw new TtsException("Qwen synthesis failed ("+e.getClass().getSimpleName()+")");
        }
    }

    private byte[] callOperation(HttpRequest.Builder request, long deadline, VideoBudget video, Duration attemptLimit)
            throws InterruptedException, ExecutionException, TimeoutException {
        if (video == null) return call(request.timeout(remaining(deadline)).build(), deadline, null);
        for (int attempt = 1; ; attempt++) {
            video.checkActive();
            long now = System.nanoTime();
            long left = deadline - now;
            if (left <= 0) throw new TimeoutException();
            long limit = Math.min(left, attemptLimit.toNanos());
            try {
                return call(request.timeout(Duration.ofNanos(limit)).build(), now + limit, video);
            } catch (ExecutionException | TimeoutException | HttpFailure e) {
                if (attempt == 2 || !isRetryable(e)) throw e;
            }
        }
    }

    private byte[] call(HttpRequest request, long deadline, VideoBudget video)
            throws InterruptedException, ExecutionException, TimeoutException {
        var future=http.sendAsync(request,HttpResponse.BodyHandlers.ofByteArray());
        try {
            var response = video == null
                    ? future.get(remaining(deadline).toNanos(), TimeUnit.NANOSECONDS)
                    : awaitVideoResponse(future, deadline, video);
            if(response.statusCode()!=200) {
                throw new HttpFailure(response.statusCode(), video == null ? legacyErrorDetails(response.body()) : "");
            }
            if(response.body().length==0||response.body().length>10*1024*1024) throw new TtsException("Invalid Qwen response size");
            return response.body();
        } finally { if(!future.isDone())future.cancel(true); }
    }

    private static HttpResponse<byte[]> awaitVideoResponse(
            CompletableFuture<HttpResponse<byte[]>> future, long deadline, VideoBudget video)
            throws InterruptedException, ExecutionException, TimeoutException {
        long poll = TimeUnit.SECONDS.toNanos(1);
        while (true) {
            video.checkActive();
            long left = deadline - System.nanoTime();
            if (left <= 0) throw new TimeoutException();
            try {
                var response = future.get(Math.min(left, poll), TimeUnit.NANOSECONDS);
                video.checkActive();
                return response;
            } catch (TimeoutException e) {
                if (left <= poll) throw e;
            }
        }
    }

    private String legacyErrorDetails(byte[] body) {
        String details = "";
        try {
            var error = mapper.readTree(body);
            for (String field : List.of("code", "request_id")) {
                String value = error.path(field).asText("");
                if (value.matches("[A-Za-z0-9_.-]{1,128}")) details += " " + field + "=" + value;
            }
        } catch (Exception ignored) { /* Non-JSON errors still report the HTTP status. */ }
        return details;
    }

    private static boolean isRetryable(Exception failure) {
        if (failure instanceof HttpFailure httpFailure) {
            return switch (httpFailure.status) {
                case 408, 429, 500, 502, 503, 504 -> true;
                default -> false;
            };
        }
        Throwable cause = failure instanceof ExecutionException ? failure.getCause() : failure;
        return cause instanceof TimeoutException || (cause instanceof IOException && !(cause instanceof SSLException));
    }

    private static String videoFailure(Exception failure, long deadline) {
        if (failure instanceof HttpFailure httpFailure) return "http_" + httpFailure.status;
        if (failure instanceof CancellationException) return "cancelled";
        Throwable cause = failure instanceof ExecutionException ? failure.getCause() : failure;
        if (cause instanceof TimeoutException || cause instanceof HttpTimeoutException) {
            return deadline - System.nanoTime() <= 0 ? "audio_deadline" : "timeout";
        }
        if (cause instanceof SSLException) return "tls";
        if (failure instanceof ExecutionException && cause instanceof IOException) return "network";
        return "invalid_response";
    }

    private record VideoBudget(BooleanSupplier leaseValid, Duration synthesisAttempt, Duration downloadAttempt) {
        void checkActive() throws InterruptedException {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            if (!leaseValid.getAsBoolean()) throw new CancellationException();
        }
    }

    private static final class HttpFailure extends TtsException {
        private final int status;

        HttpFailure(int status, String details) {
            super("Qwen HTTP request failed: " + status + details);
            this.status = status;
        }
    }

    private static Duration remaining(long deadline) {
        long nanos=deadline-System.nanoTime();if(nanos<=0)throw new TtsException("Qwen synthesis timed out");return Duration.ofNanos(nanos);
    }
    URI validateAudioUrl(URI url) {
        String host=url.getHost();
        boolean provider=("https".equals(url.getScheme())||"http".equals(url.getScheme()))&&host!=null&&host.endsWith(".aliyuncs.com");
        boolean local="http".equals(endpoint.getScheme())&&("127.0.0.1".equals(endpoint.getHost())||"localhost".equals(endpoint.getHost()))
                &&"http".equals(url.getScheme())&&endpoint.getHost().equals(host)&&endpoint.getPort()==url.getPort();
        if(url.getUserInfo()!=null||(!provider&&!local))throw new TtsException("Invalid Qwen audio URL");
        // Qwen can return an HTTP OSS URL; keep its signature bytes and download over HTTPS.
        return provider&&"http".equals(url.getScheme())?URI.create("https"+url.toString().substring(4)):url;
    }
}
