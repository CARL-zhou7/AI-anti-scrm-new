package com.aiscam.antiscam.chat;

import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;

@Component
class ChatCallMaintenance {
    private static final Logger log = LoggerFactory.getLogger(ChatCallMaintenance.class);
    private final ChatCalls calls;
    private final ChatRtcProvider provider;

    ChatCallMaintenance(ChatCalls calls, ChatRtcProvider provider) {
        this.calls = calls;
        this.provider = provider;
    }

    @Bean("chatCallScheduler")
    static ThreadPoolTaskScheduler scheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("chat-call-");
        return scheduler;
    }

    @Scheduled(scheduler = "chatCallScheduler", fixedDelay = 1500)
    void reconcile() {
        for (long id : calls.live()) {
            try {
                var probe = calls.advance(id);
                if (probe == null) continue;
                Set<String> online;
                try { online = provider.online(probe.room(), probe.recording()); }
                catch (ChatRtcProvider.Unavailable exception) { online = null; }
                calls.observed(probe, online);
            } catch (RuntimeException error) {
                log.warn("Call reconciliation failed for call {} ({})", id, error.getClass().getSimpleName());
            }
        }
    }

    @Scheduled(scheduler = "chatCallScheduler", fixedDelay = 1800)
    void closeRooms() {
        if (!provider.enabled()) return;
        for (var task : calls.pendingClosures()) {
            boolean closed = false;
            if (provider.matches(task.appId())) {
                try {
                    provider.close(task.room());
                    closed = true;
                } catch (ChatRtcProvider.Unavailable error) {
                    log.warn("Call room closure pending for call {}", task.id());
                }
            }
            calls.closureCompleted(task.id(), closed);
        }
    }
}
