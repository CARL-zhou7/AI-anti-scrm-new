package com.aiscam.antiscam.volunteer;

import com.aiscam.antiscam.common.error.ApiException;
import com.aiscam.antiscam.volunteer.MembershipService.Change;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import static org.junit.jupiter.api.Assertions.*;

@Testcontainers
@DataJpaTest(showSql = false, properties = "MYSQL_APP_PASSWORD=test-only")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import(MembershipService.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class MembershipMySqlIT {
    @Container
    static MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.0.45")
            .withCommand("--character-set-server=utf8mb4", "--collation-server=utf8mb4_0900_bin")
            .withUrlParam("connectionTimeZone", "UTC")
            .withUrlParam("forceConnectionTimeZoneToSession", "true");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) throws Exception {
        Flyway.configure().dataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword())
                .target("61").load().migrate();
        try (var connection = mysql.createConnection(""); var statement = connection.createStatement()) {
            statement.executeUpdate("""
                    INSERT INTO sys_user(id, username, password_hash, role, created_at) VALUES
                    (7, 'sampleA', 'fixture', 'USER', '2026-01-01 00:00:00.123'),
                    (8, 'sampleB', 'fixture', 'USER', '2026-01-01 00:00:00.123'),
                    (9, 'sampleAdmin', 'fixture', 'ADMIN', '2026-01-01 00:00:00.123')
                    """);
        }
        properties.add("spring.datasource.url", mysql::getJdbcUrl);
        properties.add("spring.datasource.username", mysql::getUsername);
        properties.add("spring.datasource.password", mysql::getPassword);
    }

    @Autowired MembershipService service;
    @Autowired JdbcTemplate jdbc;
    @Autowired Flyway flyway;

    @Test
    void upgradePreservesAccountsAndConcurrentWritesAuditExactlyOnce() throws Exception {
        flyway.validate();
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM sys_user WHERE password_hash = 'fixture'", Integer.class));
        assertEquals(new MembershipService.Membership("7", "NONE", "0"), service.current(7));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM volunteer_membership", Integer.class));
        var first = service.list("9", "SAMPLE", null, 1);
        assertEquals("8", first.items().getFirst().userId());
        var last = service.list("9", "SAMPLE", first.nextCursor(), 1);
        assertEquals("7", last.items().getFirst().userId());
        assertNull(last.nextCursor());

        race("ACTIVE", "0");
        assertEquals(new MembershipService.Membership("7", "ACTIVE", "1"), service.current(7));
        race("SUSPENDED", "1");
        assertEquals("SUSPENDED", service.current(7).status());
        assertEquals("3", service.change(9, 7, new Change("ACTIVE", "restore", "2"), "req-3").version());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM volunteer_membership", Integer.class));
        assertEquals(List.of("ACTIVE:1", "SUSPENDED:2", "ACTIVE:3"), jdbc.queryForList(
                "SELECT after_ref FROM audit_event WHERE actor_id = 9 AND object_ref = 'volunteer_membership:7' ORDER BY id",
                String.class));
        assertEquals("3", service.list("9", "sampleA", null, 20).items().getFirst().version());

        // A missing request ID violates the audit constraint after the membership write.
        assertThrows(DataIntegrityViolationException.class,
                () -> service.change(9, 7, new Change("SUSPENDED", "rollback", "3"), null));
        assertEquals(new MembershipService.Membership("7", "ACTIVE", "3"), service.current(7));
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM audit_event", Integer.class));
    }

    private void race(String status, String version) throws Exception {
        var start = new CyclicBarrier(2);
        Callable<Integer> worker = () -> {
            start.await(10, TimeUnit.SECONDS);
            try {
                service.change(9, 7, new Change(status, "race", version), "req-" + version);
                return 200;
            } catch (ApiException ex) { return ex.status; }
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(worker);
            var b = pool.submit(worker);
            assertEquals(List.of(200, 409), List.of(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS))
                    .stream().sorted().toList());
        }
    }
}
