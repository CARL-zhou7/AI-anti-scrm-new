package com.aiscam.antiscam.simulation;

import static org.mockito.Mockito.*;

import com.aiscam.antiscam.auth.domain.UserRole;
import com.aiscam.antiscam.simulation.domain.InterventionMode;
import com.aiscam.antiscam.simulation.domain.SimulationMode;
import com.aiscam.antiscam.simulation.service.SimulationService;
import com.aiscam.antiscam.simulation.service.SimulationTransitions;
import com.aiscam.antiscam.simulation.web.dto.SimulationViews.StartRequest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class SimulationReviewStartTest {
    @Test
    void onlyAdministratorsStartWatchWithRoundReview() {
        var transitions = mock(SimulationTransitions.class);
        var now = Instant.parse("2026-10-29T00:00:00Z");
        var service = new SimulationService(transitions, null, null, null, null, null, Clock.fixed(now, ZoneOffset.UTC));
        service.markRecovered();
        var request = new StartRequest("00000000-0000-4000-8000-000000000001", "1", "2", "3", null);
        service.start(7, UserRole.USER, "http", request);
        service.start(7, UserRole.USER, "http", request, true);
        service.start(7, UserRole.ADMIN, "http", request, true);
        verify(transitions).start(7, "http", request, 1, 2, 3, now, InterventionMode.NONE, false);
        verify(transitions).start(7, "http", request, 1, 2, 3, now, InterventionMode.NONE, true);
        verify(transitions).start(7, "http", request, 1, 2, 3, now, InterventionMode.ADMIN_TEST, false);
    }

    @Test
    void administratorsStartReverseWithApprovedCommunityCaseAndStageRole() {
        var transitions = mock(SimulationTransitions.class);
        var now = Instant.parse("2026-10-29T00:00:00Z");
        var service = new SimulationService(transitions, null, null, null, null, null, Clock.fixed(now, ZoneOffset.UTC));
        service.markRecovered();
        var request = new StartRequest("00000000-0000-4000-8000-000000000002", "1", "2", "3", null,
                SimulationMode.REVERSE, "27", "虚构客服");
        service.start(7, UserRole.ADMIN, "http", request, true);
        verify(transitions).start(7, "http", request, 1, 2, 3, now, InterventionMode.ADMIN_TEST, false);
    }
}
