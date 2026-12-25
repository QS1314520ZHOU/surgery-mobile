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

    /**
     * 发送绑定短信验证码 {visitID,name,idCardLast4,phone}：
     * 真实通道（sms.provider）先核对住院记录再发送，成功返回脱敏号/有效期；
     * 未配置 501、平台失败 502、超限流 429。限流键只用远端地址哈希，
     * 不采信可伪造的 X-Forwarded-For。
     */
    @PostMapping("/sms/send")
    public ApiResponse<Map<String, Object>> sendSms(
            @RequestBody(required = false) BindRequest req,
            javax.servlet.http.HttpServletRequest request) {
        String clientKey = request == null ? null : request.getRemoteAddr();
        return ApiResponse.ok(service.sendSms(req, clientKey));
    }

    @PostMapping("/bind")
    public ApiResponse<Map<String, Object>> bind(@RequestBody(required = false) BindRequest req) {
        // 微信手机号票据先核销再绑定（防前端伪造已验证）；绑定失败退回票据，
        // 改对住院号/身份证后四位可重试，不必重新授权计费。
        String phoneTicket = req == null ? null : req.getPhoneTicket();
        boolean hasPhoneTicket = phoneTicket != null && !phoneTicket.isBlank();
        String maskedPhone = null;
        try {
            if (hasPhoneTicket) {
                maskedPhone = wechat.claimPhoneTicket(phoneTicket);
            }
            Map<String, Object> out = service.bind(req, maskedPhone);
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
        } catch (SecurityException e) {
            if (maskedPhone != null) wechat.releasePhoneTicket(phoneTicket);
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            if (maskedPhone != null) wechat.releasePhoneTicket(phoneTicket);
            return ApiResponse.error(400, e.getMessage());
        } catch (RuntimeException e) {
            if (maskedPhone != null) wechat.releasePhoneTicket(phoneTicket);
            throw e;
        }
    }

    @GetMapping("/surgeries")
    public ApiResponse<java.util.List<Map<String, Object>>> surgeries(
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(service.mySurgeries(token));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @GetMapping("/surgeries/progress")
    public ApiResponse<Map<String, Object>> progress(
            @RequestParam("operId") String operId,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(service.progressOf(token, operId));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/surgeries/prep")
    public ApiResponse<Map<String, Object>> prep(
            @RequestParam("operId") String operId,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(flow.prep(token, operId));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/education")
    public ApiResponse<Map<String, Object>> education(
            @RequestParam(value = "stage", required = false) String stage,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(service.education(token, stage));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/surgeries/prep/ack")
    public ApiResponse<Map<String, Object>> ackPrep(
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(flow.ackPrep(token, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/messages/{id}/read")
    public ApiResponse<Map<String, Object>> markMessageRead(
            @PathVariable("id") String id,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(flow.markMessageRead(token, id));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/surgeries/consult")
    public ApiResponse<Map<String, Object>> consult(
            @RequestParam("operId") String operId,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(extras.consult(token, operId));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/surgeries/waiting")
    public ApiResponse<Map<String, Object>> waiting(
            @RequestParam("operId") String operId,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(extras.waiting(token, operId));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/surveys")
    public ApiResponse<Map<String, Object>> submitSurvey(
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(extras.submitSurvey(token, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/surveys")
    public ApiResponse<Map<String, Object>> surveys(
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(extras.surveys(token));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @GetMapping("/profile")
    public ApiResponse<Map<String, Object>> profile(
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(extras.profileCard(token));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @PostMapping("/unbind")
    public ApiResponse<Map<String, Object>> unbind(
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(extras.unbind(token));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @GetMapping("/messages")
    public ApiResponse<Map<String, Object>> messages(
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(flow.richMessages(token));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @PostMapping("/family-shares")
    public ApiResponse<Map<String, Object>> createFamilyShare(
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(extras.createFamilyShare(token, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/family-shares")
    public ApiResponse<Map<String, Object>> familyShares(
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(extras.familyShares(token));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @PostMapping("/family-shares/{shareToken}/revoke")
    public ApiResponse<Map<String, Object>> revokeFamilyShare(
            @PathVariable("shareToken") String shareToken,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(extras.revokeFamilyShare(token, shareToken));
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
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(extras.surveyTasks(token));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @GetMapping("/knowledge/search")
    public ApiResponse<Map<String, Object>> knowledgeSearch(
            @RequestParam(value = "q", required = false) String q,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            service.requireBinding(token);
            return ApiResponse.ok(knowledge.search(q));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

    @PostMapping("/messages/{id}/ack")
    public ApiResponse<Map<String, Object>> ackMessage(
            @PathVariable("id") String id,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(flow.ackMessage(token, id));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/preop-questionnaire")
    public ApiResponse<Map<String, Object>> submitQuestionnaire(
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(loop.submitQuestionnaire(token, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/preop-questionnaire")
    public ApiResponse<Map<String, Object>> myQuestionnaire(
            @RequestParam("operId") String operId,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(loop.myQuestionnaire(token, operId));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/rehab-diary")
    public ApiResponse<Map<String, Object>> addRehabDiary(
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(loop.addRehabDiary(token, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/rehab-diary")
    public ApiResponse<Map<String, Object>> rehabDiary(
            @RequestParam("operId") String operId,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(loop.rehabDiary(token, operId));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @PostMapping("/consult-messages")
    public ApiResponse<Map<String, Object>> createConsultMessage(
            @RequestBody(required = false) Map<String, Object> body,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(qualityConsult.createConsultMessage(
                    token, body));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(400, e.getMessage());
        }
    }

    @GetMapping("/consult-messages")
    public ApiResponse<Map<String, Object>> consultMessages(
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(qualityConsult.myConsultMessages(
                    token));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }


    /** 实时事件轮询：since 为 epochMillis，缺失默认近 24 小时。 */
    @GetMapping("/events")
    public ApiResponse<Map<String, Object>> events(
            @RequestParam(value = "since", required = false) Long since,
            @RequestHeader(value = "X-Token", required = false) String token) {
        try {
            return ApiResponse.ok(events.patientEvents(
                    token, since));
        } catch (SecurityException e) {
            return ApiResponse.error(401, e.getMessage());
        }
    }

}
