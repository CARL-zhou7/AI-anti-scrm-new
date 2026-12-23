package com.aiscam.antiscam.volunteer.submission;

import com.aiscam.antiscam.auth.domain.UserRole;
import com.aiscam.antiscam.auth.web.dto.Account;
import com.aiscam.antiscam.common.error.ApiException;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;

@Service
public class VoiceTranscriptService {
    public record TranscriptView(String transcriptId, String status, Instant expiresAt, String text, String errorCode) {}

    private static final long MAX_BYTES = 10L * 1024 * 1024;
    private static final String OPERATION = "POST /voice-transcripts";
    private final SubmissionAccess access;
    private final VoiceTranscriptRepository transcripts;
    private final VoiceAudioStore store;

    VoiceTranscriptService(SubmissionAccess access, VoiceTranscriptRepository transcripts, VoiceAudioStore store) {
        this.access = access;
        this.transcripts = transcripts;
        this.store = store;
    }

    @Transactional
    public TranscriptView upload(Account account, MultipartHttpServletRequest request) {
        Map<String, MultipartFile> files = request.getFileMap();
        Map<String, String[]> parameters = request.getParameterMap();
        if (!files.keySet().equals(Set.of("audio")) || !parameters.keySet().equals(Set.of("purpose", "requestKey"))) {
            throw invalid("请上传一个音频，并只提交 purpose 和 requestKey");
        }
        MultipartFile audio = files.get("audio");
        String purpose = single(parameters, "purpose");
        String requestKey = single(parameters, "requestKey").toLowerCase(Locale.ROOT);
        if (!Set.of("SUBMISSION", "REVERSE", "DISCUSSION", "CHAT").contains(purpose)
                || !requestKey.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw invalid("请检查录音用途和请求编号");
        }
        if (account.role() == UserRole.ADMIN && !"REVERSE".equals(purpose)) throw ApiException.notFound();
        long owner = access.account(account, true, "DISCUSSION".equals(purpose), true);
        String mime = AudioDuration.mime(audio.getContentType());
        if (audio.isEmpty()) throw invalid("音频文件为空");
        if (audio.getSize() > MAX_BYTES) throw tooLarge();
        byte[] bytes;
        try {
            bytes = audio.getBytes();
        } catch (Exception ex) {
            throw invalid("音频文件读取失败");
        }
        if (bytes.length == 0) throw invalid("音频文件为空");
        if (bytes.length > MAX_BYTES) throw tooLarge();
        AudioDuration.checkDuration(mime, bytes);
        byte[] hash = fingerprint(purpose, bytes);
        String actor = "USER:" + owner;
        var receipt = transcripts.receipt(actor, OPERATION, requestKey);
        if (receipt.isPresent()) {
            if (!MessageDigest.isEqual(hash, receipt.get().hash())) {
                throw new ApiException(409, "IDEMPOTENCY_CONFLICT", "该请求编号已用于其他录音");
            }
            return transcripts.find(receipt.get().transcriptId()).map(this::view).orElseThrow(ApiException::notFound);
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        String ref = store.store(bytes, AudioDuration.extension(mime));
        long id = transcripts.create(owner, purpose, ref, mime, bytes.length, now.plus(24, ChronoUnit.HOURS),
                actor, OPERATION, requestKey, hash, now);
        return transcripts.find(id).map(this::view).orElseThrow(ApiException::notFound);
    }

    @Transactional
    public TranscriptView get(Account account, String id) {
        long owner = access.account(account, false, false, true);
        long transcriptId = parse(id);
        var row = transcripts.find(transcriptId).filter(value -> value.ownerId() == owner)
                .orElseThrow(ApiException::notFound);
        if (account.role() == UserRole.ADMIN && !"REVERSE".equals(row.purpose())) throw ApiException.notFound();
        if (row.expiresAt().isBefore(Instant.now())) {
            transcripts.expired(transcriptId, Instant.now());
            throw new ApiException(409, "RESOURCE_EXPIRED", "语音转写草稿已过期，请重新录制或改用文字");
        }
        if ("EXPIRED".equals(row.status())) {
            throw new ApiException(409, "RESOURCE_EXPIRED", "语音转写草稿已过期，请重新录制或改用文字");
        }
        return view(row);
    }

    /** Called before a text submission is stored: only the owner's ready, unexpired submission draft is usable. */
    @Transactional
    public void requireUsable(long owner, long transcriptId) {
        var row = transcripts.find(transcriptId).filter(value -> value.ownerId() == owner)
                .orElseThrow(() -> invalid("语音转写不存在或不属于当前账户"));
        if (!"SUBMISSION".equals(row.purpose())) throw invalid("该录音不能用于案例投稿");
        if (row.expiresAt().isBefore(Instant.now())) {
            transcripts.expired(transcriptId, Instant.now());
            throw new ApiException(409, "RESOURCE_EXPIRED", "语音转写草稿已过期，请重新录制或改用文字");
        }
        if (!"READY".equals(row.status()) || row.text() == null || row.text().isBlank()) {
            throw invalid("语音转写尚未就绪，请稍后重试或改用文字投稿");
        }
    }

    TranscriptView view(VoiceTranscriptRepository.Row row) {
        return new TranscriptView(Long.toString(row.id()), row.status(), row.expiresAt(),
                "READY".equals(row.status()) ? row.text() : null,
                "FAILED".equals(row.status()) ? row.errorCode() : null);
    }

    private static String single(Map<String, String[]> parameters, String name) {
        String[] values = parameters.get(name);
        if (values == null || values.length != 1 || values[0] == null || values[0].isBlank()) {
            throw invalid("请检查录音用途和请求编号");
        }
        return values[0].strip();
    }

    private static byte[] fingerprint(String purpose, byte[] audio) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(purpose.getBytes(StandardCharsets.US_ASCII));
            digest.update((byte) 0);
            digest.update(VoiceAudioStore.hash(audio).getBytes(StandardCharsets.US_ASCII));
            return digest.digest();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    static long parse(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,19}")) throw ApiException.notFound();
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ex) {
            throw ApiException.notFound();
        }
    }

    private static ApiException invalid(String message) {
        return new ApiException(422, "VALIDATION_FAILED", message);
    }

    private static ApiException tooLarge() {
        return new ApiException(413, "FILE_TOO_LARGE", "音频超过 10 MiB 上限");
    }
}
