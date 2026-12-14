package com.aiscam.antiscam.video.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.aiscam.antiscam.media.TempAudioStore;
import com.aiscam.antiscam.video.storage.VideoObjectStore;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.transaction.PlatformTransactionManager;

class PersonalAssetPurgeTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(Scheduling.class, PersonalAssetPurge.class)
            .withBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class))
            .withBean(PersonalAssetLifecycle.class, () -> mock(PersonalAssetLifecycle.class))
            .withBean(VideoObjectStore.class, () -> mock(VideoObjectStore.class))
            .withBean(TempAudioStore.class, () -> mock(TempAudioStore.class))
            .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class));

    @Test
    void leavesPurgeUnregisteredByDefault() {
        context.run(app -> {
            assertThat(app).hasNotFailed().doesNotHaveBean(PersonalAssetPurge.class);
            assertThat(app.getBean(ScheduledTaskHolder.class).getScheduledTasks()).isEmpty();
        });
    }

    @Test
    void schedulesPurgeWhenExplicitlyEnabled() {
        context.withPropertyValues("app.personal-home.purge-enabled=true").run(app -> {
            assertThat(app).hasNotFailed().hasSingleBean(PersonalAssetPurge.class);
            assertThat(app.getBean(ScheduledTaskHolder.class).getScheduledTasks()).hasSize(1);
        });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    static class Scheduling {}
}
