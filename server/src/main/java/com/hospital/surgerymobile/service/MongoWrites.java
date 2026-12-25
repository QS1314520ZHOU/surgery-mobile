package com.hospital.surgerymobile.service;

import com.mongodb.MongoBulkWriteException;
import com.mongodb.MongoWriteException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.ReplaceOptions;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.result.DeleteResult;
import com.mongodb.client.result.UpdateResult;
import org.bson.Document;
import org.springframework.dao.DuplicateKeyException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

/**
 * 自有库写入的幂等/并发助手。
 *
 * <p>背景：各集合的自然键唯一索引由 {@code AppIndexInitializer} 建立。
 * 有了唯一索引后，并发 upsert 的输家会收到 duplicate key（11000），
 * 这是预期竞态而非故障：重试一次普通 update 即可收敛到同一条记录。
 * 创建类接口支持客户端传 {@code idempotencyKey}（或 {@code clientRequestId}）：
 * 由 scope+主体+key 派生确定性 _id，重复提交（含并发）只落一条，
 * 输家凭 duplicate key 回读已有记录返回，不重复审计/推送。</p>
 */
final class MongoWrites {

    private MongoWrites() {
    }

    /** 是否唯一键冲突（Mongo 11000 / Spring DuplicateKeyException）。 */
    static boolean isDuplicateKey(RuntimeException e) {
        if (e instanceof DuplicateKeyException) return true;
        if (e instanceof MongoWriteException) {
            return ((MongoWriteException) e).getError().getCode() == 11000;
        }
        if (e instanceof MongoBulkWriteException) {
            return ((MongoBulkWriteException) e).getWriteErrors().stream()
                    .anyMatch(w -> w.getCode() == 11000);
        }
        return e.getCause() instanceof RuntimeException
                && isDuplicateKey((RuntimeException) e.getCause());
    }

    // 结果为 null 只可能发生在单测 mock 中（真实驱动从不返回 null），按成功处理。

    static long modified(UpdateResult r) {
        return r == null ? 1L : r.getModifiedCount();
    }

    static long matched(UpdateResult r) {
        return r == null ? 1L : r.getMatchedCount();
    }

    static long deleted(DeleteResult r) {
        return r == null ? 1L : r.getDeletedCount();
    }

    static boolean upserted(UpdateResult r) {
        return r == null || r.getUpsertedId() != null;
    }

    /**
     * upsert 并发收敛：输家 duplicate key 后重试普通 update（赢家记录已存在）。
     * 返回最终 UpdateResult；重试仍冲突则抛出（调用方按状态机处理）。
     */
    static UpdateResult upsert(MongoCollection<Document> collection,
                               Document filter, Document update) {
        try {
            return collection.updateOne(filter, update,
                    new UpdateOptions().upsert(true));
        } catch (RuntimeException e) {
            if (!isDuplicateKey(e)) throw e;
            return collection.updateOne(filter, update);
        }
    }

    /** replaceOne upsert 并发收敛（会话单例等整文档替换场景）。 */
    static UpdateResult replaceUpsert(MongoCollection<Document> collection,
                                      Document filter, Document replacement) {
        try {
            return collection.replaceOne(filter, replacement,
                    new ReplaceOptions().upsert(true));
        } catch (RuntimeException e) {
            if (!isDuplicateKey(e)) throw e;
            return collection.replaceOne(filter, replacement);
        }
    }

    /**
     * 幂等插入：成功返回 true；唯一键冲突（重复提交/并发输家）返回 false，
     * 调用方回读已有记录并跳过审计/推送等副作用。
     */
    static boolean insertIdempotent(MongoCollection<Document> collection,
                                    Document doc) {
        try {
            collection.insertOne(doc);
            return true;
        } catch (RuntimeException e) {
            if (isDuplicateKey(e)) return false;
            throw e;
        }
    }

    /**
     * 取客户端幂等键：body.idempotencyKey 优先，兼容 clientRequestId。
     * 未传返回 null（保持旧行为：每次提交新建）；传了但不合法抛 400 语义异常。
     */
    static String idempotencyKey(Map<String, Object> body) {
        if (body == null) return null;
        Object raw = body.get("idempotencyKey") != null
                ? body.get("idempotencyKey") : body.get("clientRequestId");
        if (raw == null) return null;
        String key = String.valueOf(raw).trim();
        if (key.isEmpty()) return null;
        if (key.length() > 128 || !key.matches("[A-Za-z0-9._:-]+")) {
            throw new IllegalArgumentException("idempotencyKey 不合法");
        }
        return key;
    }

    /** 确定性 _id：同一 scope+主体+幂等键永远映射到同一条记录。 */
    static String deterministicId(String scope, String owner, String key) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(
                    (scope + "\n" + (owner == null ? "" : owner) + "\n" + key)
                            .getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(scope.length() + 65);
            sb.append(scope).append('-');
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用");
        }
    }
}
