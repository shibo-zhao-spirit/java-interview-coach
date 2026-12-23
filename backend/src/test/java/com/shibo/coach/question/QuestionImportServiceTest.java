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
import java.util.HashMap;
import java.util.Map;
import java.nio.file.Files;
import java.nio.file.Path;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shibo.coach.mapper.QuestionMapper;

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
    @Autowired QuestionMapper questions;
    @Autowired QuestionAccessService access;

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
    void packagedBankContainsOnlyPublicQuestionsAndNoOwnerAddresses() throws Exception {
        var main = new ClassPathResource("questions.json").getContentAsByteArray();
        var rows = new ObjectMapper().readTree(main).get("questions");
        assertEquals(53, rows.size());
        for (var row : rows) {
            assertEquals("public", row.path("visibility").asText());
            assertTrue(row.path("ownerEmail").asText("").isBlank());
            assertTrue(!row.at("/criteria/0/followupPrompt").asText().contains("说说来源"));
        }
        assertEquals(53, service.importFrom(new ByteArrayInputStream(main)).inserted());
        assertEquals(53, service.importFrom(new ByteArrayInputStream(main)).unchanged());
    }

    @Test
    void upgradeKeepsAllTenIdsAndPreservesPublicAndOwnerOnlyCounts() throws Exception {
        var json = new ObjectMapper();
        var main = new ClassPathResource("questions.json").getContentAsByteArray();
        var publicCounts = Map.of("Java基础与集合", 13L, "JVM", 4L, "并发", 5L, "MySQL", 5L, "Redis", 4L,
                "Spring", 9L, "计算机基础", 4L, "项目与场景题", 9L);
        var users = java.util.List.of(UUID.randomUUID(), UUID.randomUUID());
        var privatePath = Path.of("../private-bank/questions.private.json");
        byte[] privateData;
        if (Files.isRegularFile(privatePath)) {
            privateData = Files.readAllBytes(privatePath);
        } else {
            // CI 只用合成数据，私有文件和所有者邮箱不进入测试资源。
            String[] fixtures = java.util.stream.IntStream.range(0, 72).mapToObj(i ->
                    question("PRIVATE-" + i, "测试题").replace("Java基础", "测试分类" + (i < 33 ? 1 : i < 39 ? 2 : 3))
                            .replace("\"public\"", "\"private\"")
                            .replace("\"ownerEmail\":null", "\"ownerEmail\":\"owner@example.test\""))
                    .toArray(String[]::new);
            privateData = file(fixtures).getBytes(StandardCharsets.UTF_8);
        }
        var rows = json.readTree(privateData).path("questions");
        assertEquals(72, rows.size());
        var owner = rows.get(0).path("ownerEmail").asText();
        var allCounts = new HashMap<>(publicCounts);
        for (var row : rows) {
            assertTrue(owner.equals(row.path("ownerEmail").asText()));
            allCounts.merge(row.path("category").asText(), 1L, Long::sum);
        }
        assertEquals(11, allCounts.size());
        jdbc.update("INSERT INTO users(id,email,password_hash) VALUES (?,?,?), (?,?,?)",
                users.getFirst(), owner, "hash", users.getLast(), "other@example.test", "hash");
        try (var legacy = new ClassPathResource("legacy-seeds.json").getInputStream()) {
            service.importFrom(legacy);
        }
        Map<String, UUID> oldIds = new HashMap<>();
        QuestionImportService.LEGACY.forEach((code, legacy) ->
                oldIds.put(code, questions.findByCode(legacy).orElseThrow().getId()));
        var migrated = service.importBank(new ByteArrayInputStream(main), new ByteArrayInputStream(privateData));
        assertEquals(new QuestionImportService.ImportResult(115, 10, 0), migrated);
        oldIds.forEach((code, id) -> assertEquals(id, questions.findByCode(code).orElseThrow().getId()));
        int criteria = count("question_criteria");
        var repeat = service.importBank(new ByteArrayInputStream(main), new ByteArrayInputStream(privateData));
        assertEquals(new QuestionImportService.ImportResult(0, 0, 125), repeat);
        assertEquals(125, count("questions"));
        assertEquals(criteria, count("question_criteria"));
        for (var user : new UUID[]{null, users.getLast(), users.getFirst()}) {
            boolean isOwner = users.getFirst().equals(user);
            var counts = new HashMap<String, Long>();
            for (var c : questions.findVisibleCategories(user)) counts.put(c.getCategory(), c.getQuestionCount());
            assertTrue(counts.equals(isOwner ? allCounts : publicCounts));
            assertEquals(isOwner ? 125 : 53, questions.findVisible(user).size());
            assertEquals(isOwner ? 125 : 53, access.listVisibleQuestionIds(user).size());
            for (var row : rows) {
                var id = questions.findByCode(row.get("code").asText()).orElseThrow().getId();
                assertEquals(isOwner, access.canAccess(id, user));
            }
        }
    }

    @Test
    void supplementalBankCannotInjectPublicQuestionsOrChangeOwner() {
        var source = file(question("PUB", "公共"));
        assertThrows(QuestionImportService.QuestionImportException.class,
                () -> service.importBank(json(source), json(file(question("OTHER", "错误")))));
        assertEquals(0, count("questions"));
        jdbc.update("INSERT INTO users(id,email,password_hash) VALUES (?,?,?)",
                UUID.randomUUID(), "owner@example.test", "hash");
        var priv = question("PUB", "私有").replace("\"public\"", "\"private\"")
                .replace("\"ownerEmail\":null", "\"ownerEmail\":\"owner@example.test\"");
        service.importFrom(json(file(priv)));
        assertThrows(QuestionImportService.QuestionImportException.class, () -> service.importFrom(json(source)));
        assertEquals("private", questions.findByCode("PUB").orElseThrow().getVisibility());
    }

    @Test
    void seedFileImportsAndSnapshotWorks() throws Exception {
        try (var in = new ClassPathResource("legacy-seeds.json").getInputStream()) {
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
