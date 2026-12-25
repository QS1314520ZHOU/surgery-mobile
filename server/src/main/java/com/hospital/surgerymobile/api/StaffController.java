package com.hospital.surgerymobile.api;

import com.hospital.surgerymobile.model.ApiResponse;
import com.hospital.surgerymobile.model.ApiException;
import com.hospital.surgerymobile.model.LoginRequest;
import com.hospital.surgerymobile.service.BusinessLoopService;
import com.hospital.surgerymobile.service.KnowledgeService;
import com.hospital.surgerymobile.service.QualityConsultService;
import com.hospital.surgerymobile.service.RealtimeEventService;
import com.hospital.surgerymobile.service.StaffExtrasService;
import com.hospital.surgerymobile.service.StaffHandoverService;
import com.hospital.surgerymobile.service.StaffService;
import com.hospital.surgerymobile.service.StaffAssistService;
import com.hospital.surgerymobile.service.StaffAiService;
import com.hospital.surgerymobile.service.StaffWorkbenchService;
import com.hospital.surgerymobile.service.PlatformNotifyService;
import com.hospital.surgerymobile.service.WechatService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/staff")
public class StaffController {

    private final StaffService service;
    private final StaffWorkbenchService workbench;
    private final StaffExtrasService extras;
    private final KnowledgeService knowledge;
    private final StaffHandoverService handovers;
    private final BusinessLoopService loop;
    private final QualityConsultService qualityConsult;
    private final RealtimeEventService events;
    private final WechatService wechat;
    private final PlatformNotifyService platforms;
    private final StaffAssistService assist;
    private final StaffAiService ai;

    public StaffController(StaffService service, StaffWorkbenchService workbench,
                           StaffExtrasService extras, KnowledgeService knowledge,
                           StaffHandoverService handovers, BusinessLoopService loop,
                           QualityConsultService qualityConsult,
                           RealtimeEventService events,
                           WechatService wechat,
                           PlatformNotifyService platforms,
                           StaffAssistService assist,
                           StaffAiService ai) {
        this.service = service;
        this.workbench = workbench;
        this.extras = extras;
        this.knowledge = knowledge;
        this.handovers = handovers;
        this.loop = loop;
        this.qualityConsult = qualityConsult;
        this.events = events;
        this.wechat = wechat;
        this.platforms = platforms;
        this.assist = assist;
        this.ai = ai;
    }

    @PostMapping("/login")
    public ApiResponse<Map<String, Object>> login(@RequestBody(required = false) LoginRequest req) {
        try {
            Map<String, Object> out = service.login(req);
            // 平台未绑定免登下发的 bindTicket：口令登录成功后绑定 staffId
            // （未接统一认证前的过渡方案，见 docs/MINIPROGRAM.md、
            // docs/PLATFORM_ADAPTERS.md）。先试企业微信/钉钉票据，
            // 不属于两平台再试微信票据。
            if (req.getBindTicket() != null && !req.getBindTicket().isBlank()) {
                Object user = out.get("user");
                String staffId = user instanceof Map
                        ? String.valueOf(((Map<?, ?>) user).get("loginName"))
                        : null;
                try {
                    Map<String, Object> bound = platforms.tryCompleteBind(
                            req.getBindTicket(), staffId);
                    if (bound != null) {
                        out.put("platformBound", true);
                        out.put("platform", bound.get("platform"));
                    } else {
                        wechat.completeBind(req.getBindTicket(),
                                WechatService.APP_STAFF, staffId);
                        out.put("wechatBound", true);
                    }
                } catch (IllegalArgumentException e) {
                    out.put("platformBound", false);
                    out.put("wechatBound", false);
                    out.put("platformBindError", e.getMessage());
                    out.put("wechatBindError", e.getMessage());
                }
            }
            return ApiResponse.ok(out);
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/today")
    public ApiResponse<Map<String, Object>> today(
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(workbench.today(token));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @GetMapping("/emergency")
    public ApiResponse<Map<String, Object>> emergency(
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(extras.emergencyBoard(token));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @GetMapping("/my-cases")
    public ApiResponse<Map<String, Object>> myCases(
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(extras.myCases(token));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @GetMapping("/notifications")
    public ApiResponse<Map<String, Object>> notifications(
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(extras.notifications(token));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @PostMapping("/notifications/{id}/process")
    public ApiResponse<Map<String, Object>> processNotification(
            @PathVariable("id") String id,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(extras.processNotification(
                    token, id, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/patients/{operId}/checks")
    public ApiResponse<Map<String, Object>> listChecks(
            @PathVariable("operId") String operId,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(extras.listChecks(token, operId));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @PostMapping("/patients/{operId}/checks")
    public ApiResponse<Map<String, Object>> saveCheck(
            @PathVariable("operId") String operId,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            if (body == null) {
                throw new IllegalArgumentException("缺少核查内容");
            }
            body.put("operId", operId);
            return ApiResponse.ok(extras.saveCheck(token, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/schedule")
    public ApiResponse<Map<String, Object>> schedule(
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "date", required = false) String date) {
        try {
            return ApiResponse.ok(service.schedule(token, date));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/patients")
    public ApiResponse<Map<String, Object>> patients(
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "q", required = false) String q) {
        try {
            return ApiResponse.ok(service.patients(token, q));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @GetMapping("/patients/{operId}")
    public ApiResponse<Map<String, Object>> patientDetail(
            @PathVariable("operId") String operId,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(service.patientDetail(token, operId));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/patients/{operId}/documents/{type}")
    public ApiResponse<Map<String, Object>> document(
            @PathVariable("operId") String operId,
            @PathVariable("type") String type,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(workbench.structuredDocument(
                    token, operId, type));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/stats")
    public ApiResponse<Map<String, Object>> stats(
            @RequestParam(value = "days", required = false) Integer days,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(service.stats(token, days));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/work-summary")
    public ApiResponse<Map<String, Object>> workSummary(
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(assist.workSummary(token));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @PostMapping("/stats/query")
    public ApiResponse<Map<String, Object>> statsQuery(
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            Object q = body == null ? null : body.get("question");
            return ApiResponse.ok(assist.statsQuery(token,
                    q == null ? null : String.valueOf(q)));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/knowledge/search")
    public ApiResponse<Map<String, Object>> knowledgeSearch(
            @RequestParam(value = "q", required = false) String q,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            service.requireStaff(token);
            return ApiResponse.ok(knowledge.searchForStaff(q));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }


    @GetMapping("/knowledge/entries")
    public ApiResponse<Map<String, Object>> knowledgeEntries(
            @RequestParam(value = "status", required = false) String status,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            service.requireStaff(token);
            return ApiResponse.ok(knowledge.listEntries(status));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/knowledge/entries")
    public ApiResponse<Map<String, Object>> createKnowledgeEntry(
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            org.bson.Document session =
                    service.requireStaff(token);
            return ApiResponse.ok(knowledge.createEntry(
                    session.getString("trueName"), session.getString("staffId"), body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/knowledge/entries/{id}/review")
    public ApiResponse<Map<String, Object>> reviewKnowledgeEntry(
            @PathVariable("id") String id,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            org.bson.Document session =
                    service.requireStaff(token);
            return ApiResponse.ok(knowledge.reviewEntry(id,
                    session.getString("trueName"), session.getString("staffId"), body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (ApiException e) {
            return ApiResponse.error(e.getCode(), e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    /** 实时事件轮询：since 为 epochMillis，缺失默认近 24 小时。 */
    @GetMapping("/events")
    public ApiResponse<Map<String, Object>> events(
            @RequestParam(value = "since", required = false) Long since,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(events.staffEvents(
                    token, since));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @PostMapping("/patients/{operId}/summary-draft")
    public ApiResponse<Map<String, Object>> summaryDraft(
            @PathVariable("operId") String operId,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(extras.summaryDraft(token, operId));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/patients/{operId}/summary-draft/save")
    public ApiResponse<Map<String, Object>> saveSummaryDraft(
            @PathVariable("operId") String operId,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(extras.saveSummaryDraft(
                    token, operId, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/patients/{operId}/summary-draft")
    public ApiResponse<Map<String, Object>> savedSummaryDraft(
            @PathVariable("operId") String operId,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(extras.savedSummaryDraft(
                    token, operId));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/visits")
    public ApiResponse<Map<String, Object>> visits(
            @RequestParam(value = "status", required = false) String status,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(extras.visits(token, status));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/visits/{operId}/assign")
    public ApiResponse<Map<String, Object>> assignVisit(
            @PathVariable("operId") String operId,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(extras.assignVisit(token, operId, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/visits/{operId}/record")
    public ApiResponse<Map<String, Object>> recordVisit(
            @PathVariable("operId") String operId,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(extras.recordVisit(token, operId, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }


    @PostMapping("/handovers")
    public ApiResponse<Map<String, Object>> createHandover(
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(handovers.create(token, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (ApiException e) {
            return ApiResponse.error(e.getCode(), e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/handovers")
    public ApiResponse<Map<String, Object>> handovers(
            @RequestParam(value = "box", required = false) String box,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(handovers.list(token, box));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (ApiException e) {
            return ApiResponse.error(e.getCode(), e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/handovers/{id}/confirm")
    public ApiResponse<Map<String, Object>> confirmHandover(
            @PathVariable("id") String id,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(handovers.confirm(token, id));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (ApiException e) {
            return ApiResponse.error(e.getCode(), e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/notifications/{id}/claim")
    public ApiResponse<Map<String, Object>> claimNotification(
            @PathVariable("id") String id,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(extras.claimNotification(token, id));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/notifications/{id}/transfer")
    public ApiResponse<Map<String, Object>> transferNotification(
            @PathVariable("id") String id,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(extras.transferNotification(
                    token, id, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/patients/{operId}/completeness")
    public ApiResponse<Map<String, Object>> completeness(
            @PathVariable("operId") String operId,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(extras.completeness(token, operId));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/patients/{operId}/preop-questionnaire")
    public ApiResponse<Map<String, Object>> staffQuestionnaire(
            @PathVariable("operId") String operId,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(loop.staffQuestionnaire(token, operId));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/patients/{operId}/preop-questionnaire/review")
    public ApiResponse<Map<String, Object>> reviewQuestionnaire(
            @PathVariable("operId") String operId,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(loop.reviewQuestionnaire(
                    token, operId, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/patients/{operId}/prep-publish")
    public ApiResponse<Map<String, Object>> publishPrep(
            @PathVariable("operId") String operId,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(loop.publishPrep(token, operId, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/patients/{operId}/prep-publish")
    public ApiResponse<Map<String, Object>> prepPublication(
            @PathVariable("operId") String operId,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(loop.prepPublication(token, operId));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/quality-issues")
    public ApiResponse<Map<String, Object>> createQualityIssue(
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(qualityConsult.createQualityIssue(
                    token, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/quality-issues")
    public ApiResponse<Map<String, Object>> qualityIssues(
            @RequestParam(value = "status", required = false) String status,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(qualityConsult.qualityIssues(
                    token, status));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/quality-issues/{id}/rectify")
    public ApiResponse<Map<String, Object>> rectifyQualityIssue(
            @PathVariable("id") String id,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(qualityConsult.rectifyQualityIssue(
                    token, id, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (ApiException e) {
            return ApiResponse.error(e.getCode(), e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/quality-issues/{id}/review")
    public ApiResponse<Map<String, Object>> reviewQualityIssue(
            @PathVariable("id") String id,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(qualityConsult.reviewQualityIssue(
                    token, id, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (ApiException e) {
            return ApiResponse.error(e.getCode(), e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/handovers/{id}/items/{index}/confirm")
    public ApiResponse<Map<String, Object>> confirmHandoverItem(
            @PathVariable("id") String id,
            @PathVariable("index") int index,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(handovers.confirmItem(
                    token, id, index));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (ApiException e) {
            return ApiResponse.error(e.getCode(), e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/consult-messages")
    public ApiResponse<Map<String, Object>> consultMessages(
            @RequestParam(value = "status", required = false) String status,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(qualityConsult.staffConsultMessages(
                    token, status));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/consult-messages/{id}/reply")
    public ApiResponse<Map<String, Object>> replyConsultMessage(
            @PathVariable("id") String id,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(qualityConsult.replyConsultMessage(
                    token, id, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (ApiException e) {
            return ApiResponse.error(e.getCode(), e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/consult-messages/{id}/transfer")
    public ApiResponse<Map<String, Object>> transferConsultMessage(
            @PathVariable("id") String id,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(qualityConsult.transferConsultMessage(
                    token, id, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (ApiException e) {
            return ApiResponse.error(e.getCode(), e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/consult-messages/{id}/resolve")
    public ApiResponse<Map<String, Object>> resolveConsultTransfer(
            @PathVariable("id") String id,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(qualityConsult.resolveConsultTransfer(
                    token, id, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (ApiException e) {
            return ApiResponse.error(e.getCode(), e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/visits/batch-assign")
    public ApiResponse<Map<String, Object>> batchAssignVisits(
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(extras.batchAssignVisits(
                    token, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/patients/{operId}/summary-draft/review")
    public ApiResponse<Map<String, Object>> reviewSummaryDraft(
            @PathVariable("operId") String operId,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(extras.reviewSummaryDraft(
                    token, operId, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    // ---------- 医护 AI 草稿（仅整理草稿、人工确认，不自动发送/保存） ----------

    @PostMapping("/ai/preop-checklist")
    public ApiResponse<Map<String, Object>> aiPreopChecklist(
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            ai.requireStaff(token);
            return ApiResponse.ok(ai.preopChecklist(token, bodyText(body, "operId")));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (ApiException e) {
            return ApiResponse.error(e.getCode(), e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/ai/handover-draft")
    public ApiResponse<Map<String, Object>> aiHandoverDraft(
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            ai.requireStaff(token);
            return ApiResponse.ok(ai.handoverDraft(token, bodyText(body, "shift")));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (ApiException e) {
            return ApiResponse.error(e.getCode(), e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/consult-messages/{id}/ai-reply-draft")
    public ApiResponse<Map<String, Object>> aiConsultReplyDraft(
            @PathVariable("id") String id,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            ai.requireStaff(token);
            return ApiResponse.ok(ai.consultReplyDraft(token, id));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (ApiException e) {
            return ApiResponse.error(e.getCode(), e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/ai/quality-analysis")
    public ApiResponse<Map<String, Object>> aiQualityAnalysis(
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            ai.requireStaff(token);
            return ApiResponse.ok(ai.qualityAnalysis(token, bodyDays(body)));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (ApiException e) {
            return ApiResponse.error(e.getCode(), e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/ai/visit-structure")
    public ApiResponse<Map<String, Object>> aiVisitStructure(
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            ai.requireStaff(token);
            return ApiResponse.ok(ai.visitStructure(token,
                    bodyText(body, "operId"), bodyText(body, "text")));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (ApiException e) {
            return ApiResponse.error(e.getCode(), e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/ai/schedule-explain")
    public ApiResponse<Map<String, Object>> aiScheduleExplain(
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            ai.requireStaff(token);
            return ApiResponse.ok(ai.scheduleExplain(token, bodyText(body, "date")));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (ApiException e) {
            return ApiResponse.error(e.getCode(), e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    /**
     * AI 接口文本参数只接受字符串：数字/布尔/对象/数组一律 400，
     * 不做 String.valueOf 强转（避免把对象文本当访视正文/班次喂模型，
     * 或把非法 operId 类型伪装成 404）。
     */
    private static String bodyText(Map<String, Object> body, String key) {
        Object value = body == null ? null : body.get(key);
        if (value == null) return null;
        if (!(value instanceof String)) {
            throw new IllegalArgumentException(key + " 须为字符串");
        }
        return (String) value;
    }

    /** days 可为数字或数字字符串；其余类型/非整数按参数错误处理。 */
    private static Integer bodyDays(Map<String, Object> body) {
        Object value = body == null ? null : body.get("days");
        if (value == null) return null;
        if (value instanceof Number) {
            double d = ((Number) value).doubleValue();
            if (d != Math.rint(d)) {
                throw new IllegalArgumentException("days 仅支持 7/14/30");
            }
            return ((Number) value).intValue();
        }
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) return null;
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("days 仅支持 7/14/30");
        }
    }

}
