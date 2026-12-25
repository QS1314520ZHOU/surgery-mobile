package com.hospital.surgerymobile.api;

import com.hospital.surgerymobile.model.ApiResponse;
import com.hospital.surgerymobile.service.KnowledgeService;
import com.hospital.surgerymobile.service.LlmService;
import com.hospital.surgerymobile.service.PatientService;
import com.hospital.surgerymobile.service.StaffService;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A01 知识问答：医疗问题先拦截；检索到已审核资料且大模型可用时，
 * 仅基于资料生成回答（mode=llm，附 sources）；否则回退检索拼接
 * （mode=retrieval）或功能指南（mode=guide）。不发送任何真实病历。
 *
 * 鉴权：必须携带患者绑定或医护会话 token（X-Token 头）；角色由 token
 * 类型决定，不接受请求体自报 role。未鉴权不得调用知识检索与大模型，
 * 防止匿名滥用模型算力与套取院内知识。
 */
@RestController
@RequestMapping("/api/app-help")
public class AppHelpController {
    private final KnowledgeService knowledge;
    private final LlmService llm;
    private final PatientService patientService;
    private final StaffService staffService;

    public AppHelpController(KnowledgeService knowledge, LlmService llm,
                             PatientService patientService,
                             StaffService staffService) {
        this.knowledge = knowledge;
        this.llm = llm == null ? LlmService.disabled() : llm;
        this.patientService = patientService;
        this.staffService = staffService;
    }

    /** token 属于患者绑定返回 patient、属于医护会话返回 staff，均无效返回 null。 */
    private String roleOf(String token) {
        if (token == null || token.isBlank()) return null;
        try {
            patientService.requireBinding(token);
            return "patient";
        } catch (SecurityException ignored) {
            // 继续尝试医护会话
        }
        try {
            staffService.requireStaff(token);
            return "staff";
        } catch (SecurityException ignored) {
            return null;
        }
    }

    @PostMapping
    public ApiResponse<Map<String, Object>> help(
            @RequestBody(required = false) Map<String, String> request,
            @RequestHeader(value = "X-Token", required = false) String token) {
        String role = roleOf(token);
        if (role == null) {
            return ApiResponse.error(401, "未登录");
        }
        // 空 body / {"question":null} 不再 NPE，统一走下面的 400。
        String rawQuestion = request == null ? null : request.get("question");
        String question = rawQuestion == null ? "" : rawQuestion.trim();
        if (question.isEmpty() || question.length() > 300) {
            return ApiResponse.error(400, "请输入 1 至 300 字的功能问题");
        }
        // 医疗问题（诊断/用药/麻醉方案等）不给结论、不调用模型，引导联系医护
        if (knowledge.isMedicalQuestion(question)) {
            return ApiResponse.ok(Map.of("mode", "guide",
                    "answer", "这类问题涉及诊断、用药或麻醉方案，需要结合您的具体情况判断，我不能给出医疗结论。请联系您的手术/麻醉医生或病房护士咨询；如有不适请立即呼叫护士。",
                    "sources", List.of()));
        }
        // 已审核资料 + 模型可用：仅基于资料生成，附引用来源
        List<Map<String, Object>> approved = knowledge.approvedHits(question);
        if (!approved.isEmpty() && llm.isEnabled()) {
            var generated = llm.generate(knowledgePrompt(question, approved));
            if (generated.isPresent()) {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("mode", "llm");
                out.put("model", llm.model());
                out.put("answer", generated.get()
                        + "\n以上基于院内已审核资料整理，不替代医嘱；具体问题请联系医护人员。");
                out.put("sources", approved.stream().map(AppHelpController::sourceView).collect(java.util.stream.Collectors.toList()));
                return ApiResponse.ok(out);
            }
            // 模型失败：回退检索拼接，不伪造
        }
        Map<String, Object> fromKnowledge = knowledge.answerFromKnowledge(question);
        if (fromKnowledge != null) {
            Map<String, Object> out = new LinkedHashMap<>(fromKnowledge);
            out.put("mode", "retrieval");
            return ApiResponse.ok(out);
        }
        if (!llm.isEnabled()) return ApiResponse.ok(result("guide", guide(role)));
        String catalog = role.equals("staff")
            ? "医护端：工作台查看今日概览与快捷入口，排班筛选台次，患者查看列表和详情，消息处理待办，我的查看我的病例；术后访视与质控从工作台进入。"
            : "患者端：首页查看阶段与准备清单，手术查看安排和进度，消息查看通知，我的管理家属授权与设置，宣教从首页进入。";
        String prompt = "你是小程序使用助手。仅根据以下功能说明回答如何使用应用。不要提供诊断、用药、禁食等医疗建议，不要推测患者情况。医疗问题请联系医护人员。回答简短，使用中文。"
            + catalog + "\n用户问题：" + question;
        var generated = llm.generate(prompt);
        if (generated.isPresent()) {
            Map<String, Object> out = new LinkedHashMap<>(result("llm", generated.get()));
            out.put("model", llm.model());
            return ApiResponse.ok(out);
        }
        return ApiResponse.ok(result("guide", "AI 服务暂不可用。\n" + guide(role)));
    }

    static String knowledgePrompt(String question, List<Map<String, Object>> approved) {
        StringBuilder sb = new StringBuilder();
        sb.append("你是院内知识助手。只能依据下面已审核资料回答，不得使用资料之外的知识，")
          .append("不得编造；资料未覆盖时明确说资料未覆盖并建议联系医护。")
          .append("不得给出诊断、用药、麻醉方案等医疗结论。回答简短，使用中文。\n");
        for (Map<String, Object> e : approved) {
            sb.append("【资料：").append(e.get("title")).append("】")
              .append(e.get("body")).append("\n");
        }
        sb.append("用户问题：").append(question);
        return sb.toString();
    }

    private static Map<String, Object> sourceView(Map<String, Object> e) {
        Map<String, Object> s = new LinkedHashMap<>();
        for (String key : List.of("id", "title", "version", "updatedAt",
                "source", "reviewStatus", "builtin")) {
            s.put(key, e.get(key));
        }
        return s;
    }

    private Map<String, Object> result(String mode, String answer) {
        return Map.of("mode", mode, "answer", answer,
                "sources", List.of(Map.of(
                        "title", "应用功能指南（待院方审核）",
                        "version", "guide-v1",
                        "updatedAt", "2026-12-24T00:00:00Z")));
    }

    private String guide(String role) {
        return role.equals("staff")
            ? "底部导航为工作台、排班、患者、消息、我的。工作台可看今日概览并进入急诊、术后访视、质控等快捷入口；排班可按日期、状态、手术间筛选。"
            : "底部导航为首页、手术、消息、我的。首页看当前阶段与准备事项，「手术」查看安排和进度，「消息」查看通知，「我的」管理家属授权与设置；宣教从首页快捷入口进入。医疗问题请咨询医护人员。";
    }
}
