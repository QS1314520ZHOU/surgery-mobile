package com.hospital.surgerymobile.config;

import org.springframework.beans.factory.annotation.Qualifier;

import com.hospital.surgerymobile.security.LogSanitizer;
import com.mongodb.client.model.IndexOptions;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 自有库（surgery_mobile）自然键唯一索引：写入幂等与并发收敛的地基。
 *
 * <p>此前无任何索引，upsert 的「查不到就插」在并发下会插出重复记录
 * （已读/回执/待办/访视/草稿/核查等），deleteMany+insert 的会话单例
 * 也会被并发登录打破。索引建好后并发输家收到 duplicate key，
 * 由 {@code MongoWrites} 重试收敛。</p>
 *
 * <p>存量数据若已有重复，单个索引创建会失败：只记脱敏告警不阻断启动，
 * 需先按自然键去重再重启补建（告警含集合与索引名）。可用
 * {@code surgery.mongo.indexes-enabled=false} 关闭（如只读账号部署时
 * 由 DBA 预建）。只动自有库，不碰 ORDB/DataCenter。</p>
 */
@Component
public class AppIndexInitializer implements ApplicationRunner {

    private static final Logger log =
            LoggerFactory.getLogger(AppIndexInitializer.class);

    private final MongoTemplate app;
    private final boolean enabled;

    public AppIndexInitializer(@Qualifier("appTemplate") MongoTemplate appTemplate,
                               @Value("${surgery.mongo.indexes-enabled:true}")
                               boolean enabled) {
        this.app = appTemplate;
        this.enabled = enabled;
    }

    /** 一条唯一索引定义：集合、键、partial 过滤（可空）。 */
    public static final class UniqueIndex {
        public final String collection;
        public final Document keys;
        public final Document partial;

        UniqueIndex(String collection, Document keys) {
            this(collection, keys, null);
        }

        UniqueIndex(String collection, Document keys, Document partial) {
            this.collection = collection;
            this.keys = keys;
            this.partial = partial;
        }

        String name() {
            StringBuilder sb = new StringBuilder("uniq");
            keys.keySet().forEach(k -> sb.append('_').append(k));
            return sb.toString();
        }
    }

    public static List<UniqueIndex> indexes() {
        return List.of(
                // 会话单例：一个住院号/一个医护同时只有一个有效 token
                new UniqueIndex("bindings", new Document("visitID", 1)),
                new UniqueIndex("bindings", new Document("token", 1)),
                new UniqueIndex("staff_sessions", new Document("staffId", 1)),
                new UniqueIndex("staff_sessions", new Document("token", 1)),
                // 患者确认/已读/回执：自然键唯一，重复提交幂等
                new UniqueIndex("prep_acknowledgements", new Document("visitID", 1)
                        .append("operId", 1).append("contentVersion", 1)
                        .append("publicationVersion", 1)),
                new UniqueIndex("patient_message_reads", new Document("visitID", 1)
                        .append("messageId", 1)),
                new UniqueIndex("patient_message_acks", new Document("visitID", 1)
                        .append("messageId", 1)),
                // 医护单例记录
                new UniqueIndex("preop_checks", new Document("operId", 1)
                        .append("item", 1).append("staffId", 1)),
                new UniqueIndex("staff_visit_records", new Document("operId", 1)),
                new UniqueIndex("staff_summary_drafts", new Document("operId", 1)),
                new UniqueIndex("staff_task_processes", new Document("taskId", 1)),
                // 准备发布版本递增并发：同台同版本只许一条，输家重试取新版本
                new UniqueIndex("prep_publications", new Document("operId", 1)
                        .append("version", 1)),
                // 家属分享 token 不可重复
                new UniqueIndex("family_shares", new Document("shareToken", 1)),
                // 业务 id 唯一（创建类接口 idempotencyKey 派生确定性 _id 的兜底）
                new UniqueIndex("quality_issues", new Document("id", 1)),
                new UniqueIndex("consult_messages", new Document("id", 1)),
                new UniqueIndex("staff_handovers", new Document("id", 1)),
                new UniqueIndex("knowledge_entries", new Document("id", 1)),
                // 随访幂等键：仅对带键记录唯一（无键记录可多条）
                new UniqueIndex("patient_surveys", new Document("visitID", 1)
                        .append("idempotencyKey", 1),
                        new Document("idempotencyKey",
                                new Document("$type", "string"))),
                // 微信绑定：同一 openid / 同一主体在同一小程序只绑一条
                new UniqueIndex("wechat_bindings", new Document("app", 1)
                        .append("openid", 1)),
                new UniqueIndex("wechat_bindings", new Document("app", 1)
                        .append("visitID", 1),
                        new Document("visitID", new Document("$type", "string"))),
                new UniqueIndex("wechat_bindings", new Document("app", 1)
                        .append("staffId", 1),
                        new Document("staffId", new Document("$type", "string"))),
                // 企业微信/钉钉绑定同理
                new UniqueIndex("platform_bindings", new Document("platform", 1)
                        .append("externalId", 1)),
                new UniqueIndex("platform_bindings", new Document("platform", 1)
                        .append("staffId", 1)));
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!enabled) {
            log.info("app unique indexes disabled by config");
            return;
        }
        for (UniqueIndex index : indexes()) {
            try {
                IndexOptions options = new IndexOptions()
                        .unique(true).name(index.name());
                if (index.partial != null) {
                    options.partialFilterExpression(index.partial);
                }
                app.getCollection(index.collection)
                        .createIndex(index.keys, options);
            } catch (RuntimeException e) {
                // 存量重复数据/无建索引权限：不阻断启动，告警脱敏（错误消息
                // 可能带重复键的 token 等文档值）。
                log.warn("create unique index {}.{} failed: {} {}",
                        index.collection, index.name(),
                        e.getClass().getSimpleName(),
                        LogSanitizer.sanitize(e.getMessage()));
            }
        }
    }
}
