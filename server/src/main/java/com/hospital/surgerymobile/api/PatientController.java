package com.hospital.surgerymobile.api;

import com.hospital.surgerymobile.model.ApiResponse;
import com.hospital.surgerymobile.model.BindRequest;
import com.hospital.surgerymobile.service.BusinessLoopService;
import com.hospital.surgerymobile.service.KnowledgeService;
import com.hospital.surgerymobile.service.PatientExtrasService;
import com.hospital.surgerymobile.service.PatientFlowService;
import com.hospital.surgerymobile.service.PatientService;
import com.hospital.surgerymobile.service.QualityConsultService;
import com.hospital.surgerymobile.service.RealtimeEventService;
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
@RequestMapping("/api/patient")
public class PatientController {

    private final PatientService service;
    private final PatientFlowService flow;
    private final PatientExtrasService extras;
    private final KnowledgeService knowledge;
    private final BusinessLoopService loop;
    private final QualityConsultService qualityConsult;
    private final RealtimeEventService events;
    private final WechatService wechat;

    public PatientController(PatientService service, PatientFlowService flow,
                             PatientExtrasService extras, KnowledgeService knowledge,
                             BusinessLoopService loop,
                             QualityConsultService qualityConsult,
                             RealtimeEventService events,
                             WechatService wechat) {
        this.service = service;
        this.flow = flow;
        this.extras = extras;
        this.knowledge = knowledge;
        this.loop = loop;
        this.qualityConsult = qualityConsult;
        this.events = events;
        this.wechat = wechat;
    }

    @PostMapping("/sms/send")
    public ApiResponse<Map<String, Object>> sendSms(@RequestBody BindRequest req) {
        return ApiResponse.ok(service.sendSms(req));
    }

    @PostMapping("/bind")
    public ApiResponse<Map<String, Object>> bind(@RequestBody BindRequest req) {
        try {
            Map<String, Object> out = service.bind(req);
            // 微信未绑定登录下发的 bindTicket：绑定成功后写 wechat_bindings。
            if (req.getBindTicket() != null && !req.getBindTicket().isBlank()) {
                try {
                    wechat.completeBind(req.getBindTicket(),
                            WechatService.APP_PATIENT, req.getVisitID());
                    out.put("wechatBound", true);
                } catch (IllegalArgumentException e) {
                    out.put("wechatBound", false);
                    out.put("wechatBindError", e.getMessage());
                }
            }
            return ApiResponse.ok(out);
        } catch (IllegalArgumentException | SecurityException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/surgeries")
    public ApiResponse<java.util.List<Map<String, Object>>> surgeries(
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(service.mySurgeries(firstNonBlank(token, queryToken)));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @GetMapping("/surgeries/progress")
    public ApiResponse<Map<String, Object>> progress(
            @RequestParam("operId") String operId,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(service.progressOf(firstNonBlank(token, queryToken), operId));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/surgeries/prep")
    public ApiResponse<Map<String, Object>> prep(
            @RequestParam("operId") String operId,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(flow.prep(firstNonBlank(token, queryToken), operId));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/education")
    public ApiResponse<Map<String, Object>> education(
            @RequestParam(value = "stage", required = false) String stage,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(service.education(firstNonBlank(token, queryToken), stage));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/surgeries/prep/ack")
    public ApiResponse<Map<String, Object>> ackPrep(
            @RequestBody Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(flow.ackPrep(firstNonBlank(token, queryToken), body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/messages/{id}/read")
    public ApiResponse<Map<String, Object>> markMessageRead(
            @PathVariable("id") String id,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(flow.markMessageRead(firstNonBlank(token, queryToken), id));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/surgeries/consult")
    public ApiResponse<Map<String, Object>> consult(
            @RequestParam("operId") String operId,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(extras.consult(firstNonBlank(token, queryToken), operId));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/surgeries/waiting")
    public ApiResponse<Map<String, Object>> waiting(
            @RequestParam("operId") String operId,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(extras.waiting(firstNonBlank(token, queryToken), operId));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/surveys")
    public ApiResponse<Map<String, Object>> submitSurvey(
            @RequestBody Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(extras.submitSurvey(firstNonBlank(token, queryToken), body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (Exception e) {
            return ApiResponse.error(400, String.valueOf(e.getMessage()));
        }
    }

    @GetMapping("/surveys")
    public ApiResponse<Map<String, Object>> surveys(
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(extras.surveys(firstNonBlank(token, queryToken)));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @GetMapping("/profile")
    public ApiResponse<Map<String, Object>> profile(
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(extras.profileCard(firstNonBlank(token, queryToken)));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @PostMapping("/unbind")
    public ApiResponse<Map<String, Object>> unbind(
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(extras.unbind(firstNonBlank(token, queryToken)));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @GetMapping("/messages")
    public ApiResponse<Map<String, Object>> messages(
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(flow.richMessages(firstNonBlank(token, queryToken)));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @PostMapping("/family-shares")
    public ApiResponse<Map<String, Object>> createFamilyShare(
            @RequestBody Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(extras.createFamilyShare(firstNonBlank(token, queryToken), body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/family-shares")
    public ApiResponse<Map<String, Object>> familyShares(
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(extras.familyShares(firstNonBlank(token, queryToken)));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @PostMapping("/family-shares/{shareToken}/revoke")
    public ApiResponse<Map<String, Object>> revokeFamilyShare(
            @PathVariable("shareToken") String shareToken,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(extras.revokeFamilyShare(firstNonBlank(token, queryToken), shareToken));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (PatientExtrasService.ShareAccessException e) {
            return ApiResponse.error(e.getCode(), e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/surveys/tasks")
    public ApiResponse<Map<String, Object>> surveyTasks(
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(extras.surveyTasks(firstNonBlank(token, queryToken)));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @GetMapping("/knowledge/search")
    public ApiResponse<Map<String, Object>> knowledgeSearch(
            @RequestParam(value = "q", required = false) String q,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            service.requireBinding(firstNonBlank(token, queryToken));
            return ApiResponse.ok(knowledge.search(q));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @PostMapping("/messages/{id}/ack")
    public ApiResponse<Map<String, Object>> ackMessage(
            @PathVariable("id") String id,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(flow.ackMessage(firstNonBlank(token, queryToken), id));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/preop-questionnaire")
    public ApiResponse<Map<String, Object>> submitQuestionnaire(
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(loop.submitQuestionnaire(firstNonBlank(token, queryToken), body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/preop-questionnaire")
    public ApiResponse<Map<String, Object>> myQuestionnaire(
            @RequestParam("operId") String operId,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(loop.myQuestionnaire(firstNonBlank(token, queryToken), operId));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/rehab-diary")
    public ApiResponse<Map<String, Object>> addRehabDiary(
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(loop.addRehabDiary(firstNonBlank(token, queryToken), body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/rehab-diary")
    public ApiResponse<Map<String, Object>> rehabDiary(
            @RequestParam("operId") String operId,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(loop.rehabDiary(firstNonBlank(token, queryToken), operId));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/consult-messages")
    public ApiResponse<Map<String, Object>> createConsultMessage(
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(qualityConsult.createConsultMessage(
                    firstNonBlank(token, queryToken), body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/consult-messages")
    public ApiResponse<Map<String, Object>> consultMessages(
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(qualityConsult.myConsultMessages(
                    firstNonBlank(token, queryToken)));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }


    /** 实时事件轮询：since 为 epochMillis，缺失默认近 24 小时。 */
    @GetMapping("/events")
    public ApiResponse<Map<String, Object>> events(
            @RequestParam(value = "since", required = false) Long since,
            @RequestHeader(value = "X-Token", required = false) String token,
            @RequestParam(value = "token", required = false) String queryToken) {
        try {
            return ApiResponse.ok(events.patientEvents(
                    firstNonBlank(token, queryToken), since));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    private String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a;
        return b;
    }
}
