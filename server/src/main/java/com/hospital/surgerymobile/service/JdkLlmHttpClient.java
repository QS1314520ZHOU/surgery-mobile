package com.hospital.surgerymobile.service;

import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/** 基于 JDK HttpClient 的模型接口调用：超时控制，异常不回显 URL/密钥。 */
@Component
public class JdkLlmHttpClient implements LlmHttpClient {

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @Override
    public String postJson(String url, String jsonBody, Map<String, String> headers,
                           int timeoutSeconds) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(Math.max(1, timeoutSeconds)))
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(
                        jsonBody == null ? "{}" : jsonBody, StandardCharsets.UTF_8));
        if (headers != null) {
            headers.forEach(builder::header);
        }
        try {
            HttpResponse<String> resp = client.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new LlmHttpException("模型接口 HTTP " + resp.statusCode());
            }
            return resp.body() == null ? "" : resp.body();
        } catch (LlmHttpException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmHttpException("模型接口调用被中断");
        } catch (Exception e) {
            throw new LlmHttpException("模型接口调用失败（网络/超时）");
        }
    }
}
