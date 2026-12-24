package com.hospital.surgerymobile.service;

import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * 基于 JDK HttpClient 的微信接口调用：连接/请求超时，异常不回显含密钥的 URL。
 */
@Component
public class JdkWechatHttpClient implements WechatHttpClient {

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @Override
    public String get(String url) {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build();
        return send(req);
    }

    @Override
    public String postJson(String url, String jsonBody) {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(
                        jsonBody == null ? "{}" : jsonBody, StandardCharsets.UTF_8))
                .build();
        return send(req);
    }

    private String send(HttpRequest req) {
        try {
            HttpResponse<String> resp = client.send(req,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                // 不回显 URL（可能含 AppSecret/access_token），只报状态码。
                throw new WechatHttpException("微信接口 HTTP " + resp.statusCode());
            }
            return resp.body() == null ? "" : resp.body();
        } catch (WechatHttpException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new WechatHttpException("微信接口调用被中断");
        } catch (Exception e) {
            throw new WechatHttpException("微信接口调用失败（网络/超时）");
        }
    }
}
