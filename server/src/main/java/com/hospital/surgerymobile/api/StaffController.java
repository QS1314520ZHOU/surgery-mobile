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

    public StaffController(StaffService service, StaffWorkbenchService workbench,
                           StaffExtrasService extras, KnowledgeService knowledge,
                           StaffHandoverService handovers, BusinessLoopService loop,
                           QualityConsultService qualityConsult,
                           RealtimeEventService events,
                           WechatService wechat,
                           PlatformNotifyService platforms,
                           StaffAssistService assist) {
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
    }

    @PostMapping("/login")
    public ApiResponse<Map<String, Object>> login(@RequestBody LoginRequest req) {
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
        } catch (IllegalArgumentException | SecurityException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/today")
    public ApiResponse<Map<String, Object>> today(
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(workbench.today(firstNonBlank(token, queryToken)));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (Exception e) {
            return ApiResponse.error(400, String.valueOf(e.getMessage()));
        }
    }

    @GetMapping("/emergency")
    public ApiResponse<Map<String, Object>> emergency(
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(extras.emergencyBoard(firstNonBlank(token, queryToken)));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @GetMapping("/my-cases")
    public ApiResponse<Map<String, Object>> myCases(
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(extras.myCases(firstNonBlank(token, queryToken)));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @GetMapping("/notifications")
    public ApiResponse<Map<String, Object>> notifications(
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(extras.notifications(firstNonBlank(token, queryToken)));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @PostMapping("/notifications/{id}/process")
    public ApiResponse<Map<String, Object>> processNotification(
            @PathVariable("id") String id,
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(extras.processNotification(
                    firstNonBlank(token, queryToken), id, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/patients/{operId}/checks")
    public ApiResponse<Map<String, Object>> listChecks(
            @PathVariable("operId") String operId,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(extras.listChecks(firstNonBlank(token, queryToken), operId));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @PostMapping("/patients/{operId}/checks")
    public ApiResponse<Map<String, Object>> saveCheck(
            @PathVariable("operId") String operId,
            @RequestBody Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            body.put("operId", operId);
            return ApiResponse.ok(extras.saveCheck(firstNonBlank(token, queryToken), body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (Exception e) {
            return ApiResponse.error(400, String.valueOf(e.getMessage()));
        }
    }

    @GetMapping("/schedule")
    public ApiResponse<Map<String, Object>> schedule(
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken,
            @RequestParam(value = "date", required = false) String date) {
        try {
            return ApiResponse.ok(service.schedule(firstNonBlank(token, queryToken), date));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (Exception e) {
            return ApiResponse.error(400, String.valueOf(e.getMessage()));
        }
    }

    @GetMapping("/patients")
    public ApiResponse<Map<String, Object>> patients(
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken,
            @RequestParam(value = "q", required = false) String q) {
        try {
            return ApiResponse.ok(service.patients(firstNonBlank(token, queryToken), q));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @GetMapping("/patients/{operId}")
    public ApiResponse<Map<String, Object>> patientDetail(
            @PathVariable("operId") String operId,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(service.patientDetail(firstNonBlank(token, queryToken), operId));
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
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(workbench.structuredDocument(
                    firstNonBlank(token, queryToken), operId, type));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/stats")
    public ApiResponse<Map<String, Object>> stats(
            @RequestParam(value = "days", required = false) Integer days,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(service.stats(firstNonBlank(token, queryToken), days));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/work-summary")
    public ApiResponse<Map<String, Object>> workSummary(
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(assist.workSummary(firstNonBlank(token, queryToken)));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @PostMapping("/stats/query")
    public ApiResponse<Map<String, Object>> statsQuery(
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            Object q = body == null ? null : body.get("question");
            return ApiResponse.ok(assist.statsQuery(firstNonBlank(token, queryToken),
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
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            service.requireStaff(firstNonBlank(token, queryToken));
            return ApiResponse.ok(knowledge.searchForStaff(q));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }


    @GetMapping("/knowledge/entries")
    public ApiResponse<Map<String, Object>> knowledgeEntries(
            @RequestParam(value = "status", required = false) String status,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            service.requireStaff(firstNonBlank(token, queryToken));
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
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            org.bson.Document session =
                    service.requireStaff(firstNonBlank(token, queryToken));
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
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            org.bson.Document session =
                    service.requireStaff(firstNonBlank(token, queryToken));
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
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(events.staffEvents(
                    firstNonBlank(token, queryToken), since));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @PostMapping("/patients/{operId}/summary-draft")
    public ApiResponse<Map<String, Object>> summaryDraft(
            @PathVariable("operId") String operId,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(extras.summaryDraft(firstNonBlank(token, queryToken), operId));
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
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(extras.saveSummaryDraft(
                    firstNonBlank(token, queryToken), operId, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/patients/{operId}/summary-draft")
    public ApiResponse<Map<String, Object>> savedSummaryDraft(
            @PathVariable("operId") String operId,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(extras.savedSummaryDraft(
                    firstNonBlank(token, queryToken), operId));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/visits")
    public ApiResponse<Map<String, Object>> visits(
            @RequestParam(value = "status", required = false) String status,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(extras.visits(firstNonBlank(token, queryToken), status));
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
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(extras.assignVisit(firstNonBlank(token, queryToken), operId, body));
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
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(extras.recordVisit(firstNonBlank(token, queryToken), operId, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }


    @PostMapping("/handovers")
    public ApiResponse<Map<String, Object>> createHandover(
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(handovers.create(firstNonBlank(token, queryToken), body));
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
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(handovers.list(firstNonBlank(token, queryToken), box));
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
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(handovers.confirm(firstNonBlank(token, queryToken), id));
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
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(extras.claimNotification(firstNonBlank(token, queryToken), id));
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
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(extras.transferNotification(
                    firstNonBlank(token, queryToken), id, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/patients/{operId}/completeness")
    public ApiResponse<Map<String, Object>> completeness(
            @PathVariable("operId") String operId,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(extras.completeness(firstNonBlank(token, queryToken), operId));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/patients/{operId}/preop-questionnaire")
    public ApiResponse<Map<String, Object>> staffQuestionnaire(
            @PathVariable("operId") String operId,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(loop.staffQuestionnaire(firstNonBlank(token, queryToken), operId));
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
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(loop.reviewQuestionnaire(
                    firstNonBlank(token, queryToken), operId, body));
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
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(loop.publishPrep(firstNonBlank(token, queryToken), operId, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/patients/{operId}/prep-publish")
    public ApiResponse<Map<String, Object>> prepPublication(
            @PathVariable("operId") String operId,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(loop.prepPublication(firstNonBlank(token, queryToken), operId));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/quality-issues")
    public ApiResponse<Map<String, Object>> createQualityIssue(
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(qualityConsult.createQualityIssue(
                    firstNonBlank(token, queryToken), body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/quality-issues")
    public ApiResponse<Map<String, Object>> qualityIssues(
            @RequestParam(value = "status", required = false) String status,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(qualityConsult.qualityIssues(
                    firstNonBlank(token, queryToken), status));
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
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(qualityConsult.rectifyQualityIssue(
                    firstNonBlank(token, queryToken), id, body));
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
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(qualityConsult.reviewQualityIssue(
                    firstNonBlank(token, queryToken), id, body));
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
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(handovers.confirmItem(
                    firstNonBlank(token, queryToken), id, index));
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
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(qualityConsult.staffConsultMessages(
                    firstNonBlank(token, queryToken), status));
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
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(qualityConsult.replyConsultMessage(
                    firstNonBlank(token, queryToken), id, body));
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
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(qualityConsult.transferConsultMessage(
                    firstNonBlank(token, queryToken), id, body));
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
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(qualityConsult.resolveConsultTransfer(
                    firstNonBlank(token, queryToken), id, body));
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
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(extras.batchAssignVisits(
                    firstNonBlank(token, queryToken), body));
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
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(extras.reviewSummaryDraft(
                    firstNonBlank(token, queryToken), operId, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    private String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a;
        return b;
    }
}
