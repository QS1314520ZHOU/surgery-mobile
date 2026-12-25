package com.hospital.surgerymobile.service;

import com.hospital.surgerymobile.model.ApiException;

import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 家属授权（P07）状态判定与脱敏白名单：mock MongoTemplate，不连真实 Mongo。 */
class PatientExtrasServiceFamilyTest {

    private MongoTemplate ordb;
    private MongoTemplate app;
    private PatientService patientService;
    private ProgressService progress;
    private PatientExtrasService service;

    @BeforeEach
    void setUp() {
        ordb = mock(MongoTemplate.class);
        app = mock(MongoTemplate.class);
        patientService = mock(PatientService.class);
        progress = mock(ProgressService.class);
        PatientFlowService flow = mock(PatientFlowService.class);
        service = new PatientExtrasService(ordb, app, patientService, progress, flow);
    }

    private Document share(String scope, String expiresAt, String revokedAt) {
        return new Document()
                .append("shareToken", "tok-1")
                .append("visitID", "V1")
                .append("operId", "op1")
                .append("scope", scope)
                .append("expiresAt", expiresAt)
                .append("revokedAt", revokedAt)
                .append("createdAt", "2026-12-24T00:00:00Z");
    }

    private void stubShare(Document share) {
        when(app.findOne(any(Query.class), eq(Document.class), eq("family_shares")))
                .thenReturn(share);
    }

    private void stubOperation() {
        Document op = new Document()
                .append("_id", "op1")
                .append("visitID", "V1")
                .append("patient", new Document().append("name", "张小丰")
                        .append("idCard", "不应出现"))
                .append("appliedInfo", new Document()
                        .append("nishiOper", "腹腔镜胆囊切除术")
                        .append("shuQianZhenDuan", "不应出现的诊断"));
        when(patientService.findOperation("op1")).thenReturn(op);
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", "inRoom");
        node.put("label", "入手术室");
        node.put("time", "2026-12-24T01:00:00Z");
        node.put("done", true);
        node.put("internal", "不应出现");
        Map<String, Object> timeline = new LinkedHashMap<>();
        timeline.put("phaseLabel", "进行中");
        timeline.put("operRoom", "3");
        timeline.put("planTime", "2026-12-24T01:30:00Z");
        timeline.put("estimatedEndTime", "2026-12-24T03:30:00Z");
        timeline.put("nodes", List.of(node));
        when(progress.buildTimeline(any(Document.class))).thenReturn(timeline);
    }

    @Test
    void familyViewBlankTokenReturns404() {
        PatientExtrasService.ShareAccessException e = assertThrows(
                PatientExtrasService.ShareAccessException.class,
                () -> service.familyView(" "));
        assertEquals(404, e.getCode());
    }

    @Test
    void familyViewUnknownTokenReturns404() {
        stubShare(null);
        PatientExtrasService.ShareAccessException e = assertThrows(
                PatientExtrasService.ShareAccessException.class,
                () -> service.familyView("tok-x"));
        assertEquals(404, e.getCode());
    }

    @Test
    void familyViewRevokedReturns410() {
        stubShare(share("progress", Instant.now().plusSeconds(3600).toString(),
                "2026-12-24T00:30:00Z"));
        PatientExtrasService.ShareAccessException e = assertThrows(
                PatientExtrasService.ShareAccessException.class,
                () -> service.familyView("tok-1"));
        assertEquals(410, e.getCode());
    }

    @Test
    void familyViewExpiredReturns410() {
        stubShare(share("progress", Instant.now().minusSeconds(60).toString(), null));
        PatientExtrasService.ShareAccessException e = assertThrows(
                PatientExtrasService.ShareAccessException.class,
                () -> service.familyView("tok-1"));
        assertEquals(410, e.getCode());
    }

    @Test
    void familyViewProgressScopeIsWhitelistOnly() {
        stubShare(share("progress", Instant.now().plusSeconds(3600).toString(), null));
        stubOperation();
        Map<String, Object> out = service.familyView("tok-1");
        assertEquals(Set.of("patientNameMasked", "operId", "surgeryName", "phaseLabel",
                        "roomName", "planTime", "estimatedEndTime", "updatedAt", "scope",
                        "expiresAt", "nodes"),
                out.keySet(), "progress 范围只能返回白名单字段且不含 waitingTip");
        assertEquals("张**丰", out.get("patientNameMasked"));
        assertFalse(String.valueOf(out).contains("不应出现"),
                "脱敏视图不得泄露诊断/身份证等字段");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> nodes = (List<Map<String, Object>>) out.get("nodes");
        assertEquals(Set.of("label", "time", "done"), nodes.get(0).keySet());
    }

    @Test
    void familyViewWaitingScopeAddsWaitingTip() {
        stubShare(share("progress_waiting",
                Instant.now().plusSeconds(3600).toString(), null));
        stubOperation();
        Map<String, Object> out = service.familyView("tok-1");
        assertTrue(out.containsKey("waitingTip"));
        assertFalse(String.valueOf(out.get("waitingTip")).isBlank());
    }

    @Test
    void familySharesListComputesStatus() {
        when(patientService.requireBinding(anyString()))
                .thenReturn(new Document().append("visitID", "V1"));
        when(app.find(any(Query.class), eq(Document.class), eq("family_shares")))
                .thenReturn(List.of(
                        share("progress", Instant.now().plusSeconds(3600).toString(), null),
                        share("progress", Instant.now().minusSeconds(60).toString(), null),
                        share("progress", Instant.now().plusSeconds(3600).toString(),
                                "2026-12-24T00:30:00Z")));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> list =
                (List<Map<String, Object>>) service.familyShares("token").get("list");
        assertEquals("active", list.get(0).get("status"));
        assertEquals("expired", list.get(1).get("status"));
        assertEquals("revoked", list.get(2).get("status"));
    }

    @Test
    void createFamilyShareRejectsBadScopeAndHours() {
        when(patientService.requireBinding(anyString()))
                .thenReturn(new Document().append("visitID", "V1"));
        when(patientService.findOperation("op1")).thenReturn(new Document()
                .append("_id", "op1").append("visitID", "V1"));
        assertThrows(IllegalArgumentException.class, () -> service.createFamilyShare(
                "token", Map.of("operId", "op1", "scope", "full")));
        assertThrows(IllegalArgumentException.class, () -> service.createFamilyShare(
                "token", Map.of("operId", "op1", "expiresInHours", 0)));
        assertThrows(IllegalArgumentException.class, () -> service.createFamilyShare(
                "token", Map.of("operId", "op1", "expiresInHours", 721)));
        assertThrows(IllegalArgumentException.class, () -> service.createFamilyShare(
                "token", Map.of("operId", "op1", "expiresInHours", "abc")));
    }

    @Test
    void createFamilyShareRejectsOtherPatientsSurgery() {
        when(patientService.requireBinding(anyString()))
                .thenReturn(new Document().append("visitID", "V1"));
        when(patientService.findOperation("op1")).thenReturn(new Document()
                .append("_id", "op1").append("visitID", "V2"));
        ApiException e = assertThrows(ApiException.class,
                () -> service.createFamilyShare("token", Map.of("operId", "op1")));
        assertEquals(403, e.getCode());
    }
}
