package com.shibo.coach.question;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:question_import;MODE=PostgreSQL;DB_CLOSE_DELAY=-1")
class QuestionImportServiceTest {

    @Autowired
    QuestionImportService service;
    @Autowired
    QuestionSnapshotService snapshotService;
    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM question_criteria");
        jdbc.update("DELETE FROM questions");
        jdbc.update("DELETE FROM users");
    }

    private ByteArrayInputStream json(String body) {
        return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
    }

    private String file(String... questions) {
        return "{\"version\":1,\"questions\":[" + String.join(",", questions) + "]}";
    }

    private String question(String code, String title) {
        return "{\"code\":\"" + code + "\",\"category\":\"Java基础\",\"title\":\"" + title + "\","
                + "\"prompt\":\"题面\",\"referenceAnswer\":\"参考答案\",\"oralSummary\":\"我这样答\","
                + "\"visibility\":\"public\",\"ownerEmail\":null,"
                + "\"criteria\":[{\"code\":\"c1\",\"description\":\"要点一\",\"weight\":3,"
                + "\"ambiguityHint\":\"只说了一半\"}]}";
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    @Test
    void firstImportInsertsAndRepeatIsIdempotent() {
        var first = service.importFrom(json(file(question("Q-1", "题一"), question("Q-2", "题二"))));
        assertEquals(2, first.inserted());
        var second = service.importFrom(json(file(question("Q-1", "题一"), question("Q-2", "题二"))));
        assertEquals(0, second.inserted());
        assertEquals(2, second.unchanged());
        assertEquals(2, count("questions"));
        assertEquals(2, count("question_criteria"));
    }

    @Test
    void sameCodeWithChangedContentUpdates() {
        service.importFrom(json(file(question("Q-1", "旧标题"))));
        var result = service.importFrom(json(file(question("Q-1", "新标题"))));
        assertEquals(1, result.updated());
        assertEquals(1, count("questions"));
        assertEquals("新标题", jdbc.queryForObject(
                "SELECT title FROM questions WHERE code='Q-1'", String.class));
    }

    @Test
    void oneInvalidQuestionRollsBackWholeBatch() {
        String invalid = question("Q-BAD", "坏题").replace("\"weight\":3", "\"weight\":0");
        assertThrows(QuestionImportService.QuestionImportException.class,
                () -> service.importFrom(json(file(question("Q-1", "好题"), invalid))));
        assertEquals(0, count("questions"));
    }

    @Test
    void activeFieldIsAcceptedAndSynced() {
        String inactive = question("Q-OFF", "下架题").replace("\"criteria\"", "\"active\":false,\"criteria\"");
        assertEquals(1, service.importFrom(json(file(inactive))).inserted());
        assertEquals(false, jdbc.queryForObject(
                "SELECT active FROM questions WHERE code='Q-OFF'", Boolean.class));
        String active = inactive.replace("\"active\":false", "\"active\":true");
        assertEquals(1, service.importFrom(json(file(active))).updated());
        assertEquals(true, jdbc.queryForObject(
                "SELECT active FROM questions WHERE code='Q-OFF'", Boolean.class));
    }

    @Test
    void versionAndWeightOutsideIntRangeRejected() {
        assertThrows(QuestionImportService.QuestionImportException.class,
                () -> service.importFrom(json("{\"version\":4294967297,\"questions\":["
                        + question("Q-1", "题") + "]}")));
        String hugeWeight = question("Q-1", "题").replace("\"weight\":3", "\"weight\":4294967297");
        assertThrows(QuestionImportService.QuestionImportException.class,
                () -> service.importFrom(json(file(hugeWeight))));
    }

    @Test
    void lengthPrefixedHashAvoidsDelimiterCollision() {
        service.importFrom(json(file(question("Q-1", "a|b"))));
        String changed = question("Q-1", "a").replace("\"prompt\":\"题面\"", "\"prompt\":\"b|题面\"");
        var result = service.importFrom(json(file(changed)));
        assertEquals(1, result.updated());
    }

    @Test
    void privateQuestionWithUnknownOwnerFails() {
        String priv = question("Q-P", "私有题")
                .replace("\"visibility\":\"public\"", "\"visibility\":\"private\"")
                .replace("\"ownerEmail\":null", "\"ownerEmail\":\"nobody@example.com\"");
        var ex = assertThrows(QuestionImportService.QuestionImportException.class,
                () -> service.importFrom(json(file(priv))));
        assertTrue(ex.getMessage().contains("Q-P"));
        assertEquals(0, count("questions"));
    }

    @Test
    void privateQuestionWithExistingOwnerImports() {
        jdbc.update("INSERT INTO users (id, email, password_hash) VALUES (?,?,?)",
                UUID.randomUUID(), "owner@example.com", "hash");
        String priv = question("Q-P", "私有题")
                .replace("\"visibility\":\"public\"", "\"visibility\":\"private\"")
                .replace("\"ownerEmail\":null", "\"ownerEmail\":\"owner@example.com\"");
        assertEquals(1, service.importFrom(json(file(priv))).inserted());
    }

    @Test
    void unknownFieldAndMissingOralSummaryRejected() {
        String unknown = question("Q-1", "题").replace("\"criteria\"", "\"extra\":1,\"criteria\"");
        assertThrows(QuestionImportService.QuestionImportException.class,
                () -> service.importFrom(json(file(unknown))));
        String noOral = question("Q-1", "题").replace("\"oralSummary\":\"我这样答\",", "");
        assertThrows(QuestionImportService.QuestionImportException.class,
                () -> service.importFrom(json(file(noOral))));
        assertEquals(0, count("questions"));
    }

    @Test
    void seedFileImportsAndSnapshotWorks() throws Exception {
        try (var in = new ClassPathResource("questions.json").getInputStream()) {
            assertEquals(10, service.importFrom(in).inserted());
        }
        UUID id = jdbc.queryForObject(
                "SELECT id FROM questions WHERE code='JAVA-HASHMAP-001'", UUID.class);
        var snapshot = snapshotService.snapshot(id);
        assertEquals("HashMap 底层原理", snapshot.title());
        assertEquals(10, snapshot.maxScore());
        assertEquals(5, snapshot.criteria().size());
        assertTrue(snapshotService.snapshotJson(id).contains("oralSummary"));
    }
}
