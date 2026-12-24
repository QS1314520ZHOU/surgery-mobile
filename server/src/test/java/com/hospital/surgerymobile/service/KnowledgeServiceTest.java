package com.hospital.surgerymobile.service;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 知识检索（P09）：纯单元测试，无 Spring 上下文、无 Mongo。 */
class KnowledgeServiceTest {

    private final KnowledgeService service = new KnowledgeService();

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> hits(String q) {
        return (List<Map<String, Object>>) service.search(q).get("list");
    }

    @Test
    void searchFastingRanksFastingEntryFirst() {
        List<Map<String, Object>> hits = hits("禁食");
        assertFalse(hits.isEmpty());
        assertEquals("preop-fasting", hits.get(0).get("id"));
    }

    @Test
    void searchFamilyShareRanksGuideFirst() {
        List<Map<String, Object>> hits = hits("家属授权");
        assertFalse(hits.isEmpty());
        assertEquals("guide-patient-family-share", hits.get(0).get("id"));
    }

    @Test
    void searchScoresAreDescendingAndCapped() {
        List<Map<String, Object>> hits = hits("手术");
        assertTrue(hits.size() <= 10);
        for (int i = 1; i < hits.size(); i++) {
            int prev = (Integer) hits.get(i - 1).get("score");
            int cur = (Integer) hits.get(i).get("score");
            assertTrue(prev >= cur, "score 应降序: " + prev + " < " + cur);
        }
    }

    @Test
    void searchNoResultReturnsEmptyList() {
        Map<String, Object> out = service.search("火星基地天气预报xyz");
        assertEquals(0, out.get("total"));
        assertTrue(hits("火星基地天气预报xyz").isEmpty());
    }

    @Test
    void searchBlankOrNullReturnsEmpty() {
        assertEquals(0, service.search("").get("total"));
        assertEquals(0, service.search("   ").get("total"));
        assertEquals(0, service.search(null).get("total"));
    }

    @Test
    void searchHitCarriesSourceVersionAndReviewState() {
        Map<String, Object> top = hits("禁食").get(0);
        assertEquals(KnowledgeService.EDU_SOURCE, top.get("source"));
        assertNotNull(top.get("version"));
        assertNotNull(top.get("updatedAt"));
        assertEquals(Boolean.FALSE, top.get("reviewed"));
        assertFalse(top.containsKey("keywords"), "对外结果不应暴露 keywords");
        assertFalse(top.containsKey("body"), "对外结果只给 snippet，不给全文 body");
    }

    @Test
    void medicalQuestionsAreIntercepted() {
        assertTrue(service.isMedicalQuestion("我该吃什么药"));
        assertTrue(service.isMedicalQuestion("能不能手术"));
        assertTrue(service.isMedicalQuestion("麻醉方案选哪种"));
        assertTrue(service.isMedicalQuestion("这个诊断严重吗，病情严重不严重"));
    }

    @Test
    void nonMedicalQuestionsAreNotIntercepted() {
        assertFalse(service.isMedicalQuestion("术前禁食多久"));
        assertFalse(service.isMedicalQuestion("家属授权怎么开通"));
        assertFalse(service.isMedicalQuestion("消息未读在哪里看"));
        assertFalse(service.isMedicalQuestion(null));
        assertFalse(service.isMedicalQuestion(""));
    }

    @Test
    void answerFromKnowledgeCitesSources() {
        Map<String, Object> out = service.answerFromKnowledge("禁食禁饮要注意什么");
        assertNotNull(out);
        assertEquals("knowledge", out.get("mode"));
        assertTrue(String.valueOf(out.get("answer")).contains("术前禁食禁饮"));
        assertTrue(String.valueOf(out.get("answer")).contains("不替代医嘱"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> sources = (List<Map<String, Object>>) out.get("sources");
        assertFalse(sources.isEmpty());
        assertEquals("preop-fasting", sources.get(0).get("id"));
        assertNotNull(sources.get(0).get("version"));
    }

    @Test
    void answerFromKnowledgeReturnsNullWhenNoHit() {
        assertNull(service.answerFromKnowledge("火星基地天气预报xyz"));
    }

    @Test
    void educationItemsOnlyContainStagedEntries() {
        List<Map<String, Object>> items = service.educationItems();
        assertEquals(7, items.size());
        for (Map<String, Object> item : items) {
            assertTrue(List.of("preop", "day", "postop").contains(item.get("stage")));
            assertEquals(Boolean.FALSE, item.get("reviewed"));
            assertFalse(item.containsKey("keywords"));
        }
    }
}
