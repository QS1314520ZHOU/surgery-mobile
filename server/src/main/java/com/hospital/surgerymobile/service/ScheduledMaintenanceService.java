package com.hospital.surgerymobile.service;

import org.springframework.beans.factory.annotation.Qualifier;

import com.mongodb.client.result.DeleteResult;
import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.List;
import java.util.Map;

/**
 * 定时维护（原后端无任何定时任务）：
 * 1) 过期一次性票据清理：wechat/platform bind tickets 与微信手机号票据 10 分钟过期，
 *    过期后无任何业务用途，原先只增不删。保留 24 小时宽限便于排查后删除。
 *    审计/发送日志、会话、家属分享的保留期属院方策略，不在此自动删除。
 * 2) 自有库（surgery_mobile）索引自愈：原先无任何索引，token/visitID/
 *    operId 等高频查询随数据增长退化为全表扫描。每日幂等 ensureIndex，
 *    单个失败只记日志不阻断其余索引与应用启动（不在启动路径同步建索引）。
 *    ORDB 为原系统只读库，不在此建索引（需院方 DBA 核对，见审计报告）。
 */
@Service
public class ScheduledMaintenanceService {

    private static final Logger log =
            Logger.getLogger(ScheduledMaintenanceService.class.getName());

    /** 票据过期后保留宽限：24 小时。 */
    static final long TICKET_GRACE_MILLIS = 24L * 3600 * 1000;

    static final List<String> TICKET_COLLECTIONS =
            List.of("wechat_bind_tickets", "platform_bind_tickets",
                    "wechat_phone_tickets");

    /** 短信验证码记录保留期：过期后 30 天（发送对账/限流追溯），之后清理。 */
    static final long SMS_CODE_RETENTION_MILLIS = 30L * 24 * 3600 * 1000;

    private final MongoTemplate app;

    public ScheduledMaintenanceService(@Qualifier("appTemplate") MongoTemplate appTemplate) {
        this.app = appTemplate;
    }

    @Scheduled(initialDelay = 5 * 60 * 1000L, fixedDelay = 3600 * 1000L)
    public void scheduledCleanup() {
        long now = System.currentTimeMillis();
        cleanupExpiredTickets(now);
        cleanupExpiredSmsCodes(now);
    }

    /** 删除过期超过保留期的短信验证码记录（只存哈希/脱敏号，仍定期清理）。 */
    long cleanupExpiredSmsCodes(long nowMillis) {
        try {
            DeleteResult result = app.getCollection("sms_verification_codes")
                    .deleteMany(new Document("expiresAtMillis",
                            new Document("$lt",
                                    nowMillis - SMS_CODE_RETENTION_MILLIS)));
            long count = result == null ? 0 : result.getDeletedCount();
            if (count > 0) {
                log.info("清理过期短信验证码记录: " + count + " 条");
            }
            return count;
        } catch (Exception e) {
            log.log(Level.WARNING, "清理过期短信验证码记录失败: "
                    + e.getClass().getSimpleName());
            return -1L;
        }
    }

    /** 删除过期超过宽限期的绑定票据；单集合失败不影响另一个。 */
    Map<String, Long> cleanupExpiredTickets(long nowMillis) {
        long cutoff = nowMillis - TICKET_GRACE_MILLIS;
        Map<String, Long> deleted = new LinkedHashMap<>();
        for (String collection : TICKET_COLLECTIONS) {
            try {
                DeleteResult result = app.getCollection(collection).deleteMany(
                        new Document("expiresAtMillis",
                                new Document("$lt", cutoff)));
                long count = result == null ? 0 : result.getDeletedCount();
                deleted.put(collection, count);
                if (count > 0) {
                    log.info("清理过期绑定票据 " + collection + ": " + count + " 条");
                }
            } catch (Exception e) {
                log.log(Level.WARNING, "清理过期绑定票据失败 " + collection
                        + ": " + e.getClass().getSimpleName());
                deleted.put(collection, -1L);
            }
        }
        return deleted;
    }

    @Scheduled(initialDelay = 60 * 1000L, fixedDelay = 24 * 3600 * 1000L)
    public void scheduledEnsureIndexes() {
        ensureIndexes();
    }

    /** 幂等创建自有库索引；返回成功个数，单个失败不阻断其余。 */
    int ensureIndexes() {
        int ok = 0;
        for (Map.Entry<String, Index> e : indexDefinitions().entrySet()) {
            // key 形如 collection|字段签名，仅用于去重/日志
            String collection = e.getKey().substring(0, e.getKey().indexOf('|'));
            try {
                app.indexOps(collection).ensureIndex(e.getValue());
                ok++;
            } catch (Exception ex) {
                log.log(Level.WARNING, "创建索引失败 " + e.getKey()
                        + ": " + ex.getClass().getSimpleName());
            }
        }
        log.info("自有库索引自愈完成: " + ok + "/" + indexDefinitions().size());
        return ok;
    }

    /**
     * 索引清单（按实际查询模式）：visitID/operId 关联、状态+时间列表、
     * 票据过期清理。自然键唯一索引由 AppIndexInitializer 启动时创建，
     * 此处不重复相同键型（避免 IndexOptionsConflict），只补查询型索引。
     */
    static Map<String, Index> indexDefinitions() {
        Map<String, Index> defs = new LinkedHashMap<>();
        def(defs, "patient_surveys", "visitID");
        def(defs, "patient_surveys", "operId");
        def(defs, "staff_handovers", "status", "createdAt");
        def(defs, "staff_handovers", "toStaff", "status");
        def(defs, "staff_handovers", "toStaffId", "status");
        def(defs, "consult_messages", "visitID", "createdAt");
        def(defs, "consult_messages", "status", "createdAt");
        def(defs, "quality_issues", "status", "createdAt");
        def(defs, "prep_publications", "operId", "publishedAt");
        def(defs, "preop_questionnaires", "operId", "submittedAt");
        def(defs, "preop_questionnaires", "visitID");
        def(defs, "family_shares", "visitID", "createdAt");
        def(defs, "knowledge_entries", "updatedAt");
        def(defs, "wechat_bind_tickets", "expiresAtMillis");
        def(defs, "platform_bind_tickets", "expiresAtMillis");
        def(defs, "wechat_phone_tickets", "expiresAtMillis");
        def(defs, "sms_verification_codes", "phoneHash", "createdAtMillis");
        def(defs, "sms_verification_codes", "visitID", "createdAtMillis");
        def(defs, "sms_verification_codes", "clientHash", "createdAtMillis");
        def(defs, "sms_verification_codes", "expiresAtMillis");
        def(defs, "rehab_diary", "visitID", "createdAt");
        def(defs, "audit_logs", "createdAt");
        return defs;
    }

    private static void def(Map<String, Index> defs, String collection,
                            String... fields) {
        Index index = new Index();
        for (String field : fields) {
            index = index.on(field, Sort.Direction.ASC);
        }
        defs.put(collection + "|" + String.join(",", fields), index);
    }
}
