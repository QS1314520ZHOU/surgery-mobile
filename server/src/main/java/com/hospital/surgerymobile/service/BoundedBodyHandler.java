package com.hospital.surgerymobile.service;

import java.io.ByteArrayOutputStream;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;

/**
 * 有界响应体处理器：替代 BodyHandlers.ofString 的无界累积。
 * 超过上限立即 cancel 订阅并以异常完成，避免异常/被劫持的对端
 * 用超大响应打爆内存；请求超时仍由 HttpRequest.timeout 控制全程。
 */
final class BoundedBodyHandler implements HttpResponse.BodyHandler<String> {

    private final int maxBytes;

    BoundedBodyHandler(int maxBytes) {
        this.maxBytes = Math.max(1024, maxBytes);
    }

    @Override
    public HttpResponse.BodySubscriber<String> apply(
            HttpResponse.ResponseInfo responseInfo) {
        return new Subscriber(maxBytes);
    }

    static final class Subscriber implements HttpResponse.BodySubscriber<String> {
        private final int maxBytes;
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private final CompletableFuture<String> body = new CompletableFuture<>();
        private Flow.Subscription subscription;
        private boolean done;

        Subscriber(int maxBytes) {
            this.maxBytes = maxBytes;
        }

        @Override
        public CompletionStage<String> getBody() {
            return body;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            subscription.request(Long.MAX_VALUE);
        }

        @Override
        public synchronized void onNext(List<ByteBuffer> items) {
            if (done) return;
            for (ByteBuffer item : items) {
                int remaining = item.remaining();
                if (buffer.size() + remaining > maxBytes) {
                    done = true;
                    if (subscription != null) subscription.cancel();
                    body.completeExceptionally(new IllegalStateException(
                            "响应体超过上限 " + maxBytes + " 字节"));
                    return;
                }
                byte[] chunk = new byte[remaining];
                item.get(chunk);
                buffer.write(chunk, 0, chunk.length);
            }
        }

        @Override
        public synchronized void onError(Throwable throwable) {
            if (done) return;
            done = true;
            body.completeExceptionally(throwable);
        }

        @Override
        public synchronized void onComplete() {
            if (done) return;
            done = true;
            body.complete(buffer.toString(StandardCharsets.UTF_8));
        }
    }
}
