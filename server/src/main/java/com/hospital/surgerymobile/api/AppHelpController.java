package com.hospital.surgerymobile.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hospital.surgerymobile.model.ApiResponse;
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

    public AppHelpController(ObjectMapper json,
            @Value("${surgery.help.ai-enabled:false}") boolean enabled,
            @Value("${surgery.help.model:qwen2.5:7b}") String model) {
        this.json = json;
        this.enabled = enabled;
        this.model = model;
    }

    @PostMapping
    public ApiResponse<Map<String, Object>> help(@RequestBody Map<String, String> request) {
        String question = request.getOrDefault("question", "").trim();
        String role = "staff".equals(request.get("role")) ? "staff" : "patient";
        if (question.isEmpty() || question.length() > 300) return ApiResponse.error(400, "请输入 1 至 300 字的功能问题");
        if (!enabled) return ApiResponse.ok(result("guide", guide(role)));
        try {
            String catalog = role.equals("staff")
                ? "医护端：首页查看排班，患者查看患者列表和详情，急诊查看急诊排班，我的查看我的病例，消息查看消息，质控入口查看统计。"
                : "患者端：首页查看我的手术和准备清单，点击手术查看进度，宣教查看文章，消息查看通知，我的进入设置。";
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
            ? "首页可查看排班并进入患者详情。通过底部的患者、急诊、我的和消息入口查找对应内容。质控统计可从相关工作页面进入。"
            : "在「手术」查看安排和准备清单，点击手术卡片查看进度。在「宣教」查看文章，在「消息」查看通知，在「我的」管理设置。医疗问题请咨询医护人员。";
    }
}
