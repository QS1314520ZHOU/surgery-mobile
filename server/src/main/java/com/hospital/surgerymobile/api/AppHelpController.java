package com.hospital.surgerymobile.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hospital.surgerymobile.model.ApiResponse;
import com.hospital.surgerymobile.service.KnowledgeService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/** Application navigation help only. No patient records are sent to the model. */
@RestController
@RequestMapping("/api/app-help")
public class AppHelpController {
    private final ObjectMapper json;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final boolean enabled;
    private final String model;
    private final KnowledgeService knowledge;

    public AppHelpController(ObjectMapper json, KnowledgeService knowledge,
            @Value("${surgery.help.ai-enabled:false}") boolean enabled,
            @Value("${surgery.help.model:qwen2.5:7b}") String model) {
        this.json = json;
        this.knowledge = knowledge;
        this.enabled = enabled;
        this.model = model;
    }

    @PostMapping
    public ApiResponse<Map<String, Object>> help(@RequestBody Map<String, String> request) {
        String question = request.getOrDefault("question", "").trim();
        String role = "staff".equals(request.get("role")) ? "staff" : "patient";
        if (question.isEmpty() || question.length() > 300) return ApiResponse.error(400, "请输入 1 至 300 字的功能问题");
        // 医疗问题（诊断/用药/麻醉方案等）不给结论，引导联系医护
        if (knowledge.isMedicalQuestion(question)) {
            return ApiResponse.ok(Map.of("mode", "guide",
                    "answer", "这类问题涉及诊断、用药或麻醉方案，需要结合您的具体情况判断，我不能给出医疗结论。请联系您的手术/麻醉医生或病房护士咨询；如有不适请立即呼叫护士。",
                    "sources", List.of()));
        }
        // 先检索院内知识条目，命中则基于条目正文回答并标注来源
        Map<String, Object> fromKnowledge = knowledge.answerFromKnowledge(question);
        if (fromKnowledge != null) return ApiResponse.ok(fromKnowledge);
        if (!enabled) return ApiResponse.ok(result("guide", guide(role)));
        try {
            String catalog = role.equals("staff")
                ? "医护端：工作台查看今日概览与快捷入口，排班筛选台次，患者查看列表和详情，消息处理待办，我的查看我的病例；术后访视与质控从工作台进入。"
                : "患者端：首页查看阶段与准备清单，手术查看安排和进度，消息查看通知，我的管理家属授权与设置，宣教从首页进入。";
            String prompt = "你是小程序使用助手。仅根据以下功能说明回答如何使用应用。不要提供诊断、用药、禁食等医疗建议，不要推测患者情况。医疗问题请联系医护人员。回答简短，使用中文。"
                + catalog + "\n用户问题：" + question;
            String payload = json.writeValueAsString(Map.of("model", model, "prompt", prompt, "stream", false));
            HttpRequest http = HttpRequest.newBuilder(URI.create("http://127.0.0.1:11434/api/generate"))
                .timeout(Duration.ofSeconds(60)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload)).build();
            HttpResponse<String> response = client.send(http, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) throw new IllegalStateException();
            JsonNode answer = json.readTree(response.body()).path("response");
            if (answer.asText().isBlank()) throw new IllegalStateException();
            return ApiResponse.ok(result("ai", answer.asText()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ApiResponse.ok(result("guide", "AI 服务暂不可用。\n" + guide(role)));
        } catch (Exception e) {
            return ApiResponse.ok(result("guide", "AI 服务暂不可用。\n" + guide(role)));
        }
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
