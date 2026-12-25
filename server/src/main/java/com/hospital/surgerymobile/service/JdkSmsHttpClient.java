package com.hospital.surgerymobile.service;

import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;

/**
 * 基于 JDK HttpClient 的短信平台调用：连接/请求超时、响应体限长、
 * 不跟随重定向（防院内地址被 3xx 带偏），异常不回显 URL/请求头/请求体。
 */
@Component
public class JdkSmsHttpClient implements SmsHttpClient {

    /** JDK HttpClient 受限头（签名用 host 只参与签名计算，不实际设置）。 */
    private static final Set<String> RESTRICTED_HEADERS = Set.of(
            "host", "content-length", "connection", "expect", "upgrade");

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    @Override
    public Response execute(Request request) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(request.getUrl()))
                    .timeout(Duration.ofSeconds(
                            Math.max(1, request.getTimeoutSeconds())));
            request.getHeaders().forEach((name, value) -> {
                if (name != null && value != null
                        && !RESTRICTED_HEADERS.contains(
                                name.trim().toLowerCase(Locale.ROOT))) {
                    builder.header(name.trim(), value);
                }
            });
            if ("GET".equalsIgnoreCase(request.getMethod())) {
                builder.GET();
            } else {
                builder.POST(HttpRequest.BodyPublishers.ofString(
                        request.getBody(), StandardCharsets.UTF_8));
            }
            HttpResponse<String> resp = client.send(builder.build(),
                    new BoundedBodyHandler(1024 * 1024));
            return new Response(resp.statusCode(),
                    resp.body() == null ? "" : resp.body());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SmsHttpException("短信平台调用被中断");
        } catch (SmsHttpException e) {
            throw e;
        } catch (Exception e) {
            // 不回显 URL/请求头/请求体（可能含令牌、手机号、验证码）。
            throw new SmsHttpException("短信平台调用失败（网络/超时）");
        }
    }
}
