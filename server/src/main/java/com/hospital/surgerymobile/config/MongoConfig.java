package com.hospital.surgerymobile.config;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoTemplate;

import java.util.concurrent.TimeUnit;

/**
 * 多库模板：ORDB（手术麻醉）/ DataCenter（HIS 视图）/ surgery_mobile（本应用绑定与会话）。
 * 关闭 Spring Boot 单库自动配置，全部手工装配。
 *
 * 超时/连接池显式配置（原 MongoClients.create(uri) 走驱动默认：
 * socket readTimeout=0 无限等待、serverSelection=30s、池等待 120s，
 * 慢查询可无限占用 Tomcat 线程）。以下显式值覆盖 URI 中的同名参数；
 * URI 仍负责地址/账号/副本集等连接串信息。数值可在 application.yml
 * surgery.mongo.* 调整，非法值钳制到安全区间。
 *
 * 只读边界（双保险）：ORDB/DataCenter 使用 {@link ReadOnlyMongoTemplate}
 * 代码层拦截一切写操作；连接串可分离，surgery.mongo.ordb-uri 应配置
 * 院方只读账号、surgery.mongo.app-uri 配置自有库读写账号，未配置时
 * 回退 surgery.mongo.uri（本地演示）。启动校验自有库名不得与
 * ORDB/DataCenter 相同，防止配置错误把写入落进生产库。
 * 注入点必须带 @Qualifier，不得依赖构造参数名匹配（参数名丢失时
 * Spring 可能把 app/ordb 模板装反，写入将直达 ORDB）。
 */
@Configuration
public class MongoConfig {

    private static final Logger log =
            LoggerFactory.getLogger(MongoConfig.class);

    @Value("${surgery.mongo.uri}")
    private String uri;

    /** ORDB/DataCenter 只读连接串（只读账号）；空则回退 uri。 */
    @Value("${surgery.mongo.ordb-uri:}")
    private String ordbUri;

    /** 自有库读写连接串；空则回退 uri。 */
    @Value("${surgery.mongo.app-uri:}")
    private String appUri;

    @Value("${surgery.mongo.ordb}")
    private String ordbDb;

    @Value("${surgery.mongo.datacenter}")
    private String dataCenterDb;

    @Value("${surgery.mongo.app}")
    private String appDb;

    @Value("${surgery.mongo.connect-timeout-ms:5000}")
    private int connectTimeoutMs;

    @Value("${surgery.mongo.read-timeout-ms:15000}")
    private int readTimeoutMs;

    @Value("${surgery.mongo.server-selection-timeout-ms:5000}")
    private int serverSelectionTimeoutMs;

    @Value("${surgery.mongo.max-pool-size:100}")
    private int maxPoolSize;

    @Value("${surgery.mongo.pool-wait-timeout-ms:5000}")
    private int poolWaitTimeoutMs;

    /** 校验三库命名：自有库与只读库不得重名（大小写不敏感）。 */
    public static void validateDbNames(String ordbDb, String dataCenterDb, String appDb) {
        requireName("surgery.mongo.ordb", ordbDb);
        requireName("surgery.mongo.datacenter", dataCenterDb);
        requireName("surgery.mongo.app", appDb);
        if (appDb.trim().equalsIgnoreCase(ordbDb.trim())
                || appDb.trim().equalsIgnoreCase(dataCenterDb.trim())) {
            throw new IllegalStateException(
                    "surgery.mongo.app 不得与 ORDB/DataCenter 同名（当前 app="
                            + appDb + "），写入只能进自有库 surgery_mobile");
        }
    }

    private static void requireName(String key, String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(key + " 未配置");
        }
    }

    private String effectiveUri(String specific) {
        return specific == null || specific.isBlank() ? uri : specific.trim();
    }

    @Bean(destroyMethod = "close")
    public MongoClient ordbMongoClient() {
        validateDbNames(ordbDb, dataCenterDb, appDb);
        if (ordbUri == null || ordbUri.isBlank()) {
            // 只告警不打印连接串：回退单连接仅适合本地演示，
            // 生产必须经 MONGO_ORDB_URI 配置院方只读账号。
            log.warn("未配置 MONGO_ORDB_URI，ORDB/DataCenter 回退共用连接串"
                    + "（仅本地演示）；生产须配置只读账号");
        }
        return MongoClients.create(buildSettings(effectiveUri(ordbUri),
                connectTimeoutMs, readTimeoutMs, serverSelectionTimeoutMs,
                maxPoolSize, poolWaitTimeoutMs));
    }

    @Bean(destroyMethod = "close")
    public MongoClient appMongoClient() {
        validateDbNames(ordbDb, dataCenterDb, appDb);
        // 与 ORDB 同连接串时仍建独立客户端：部署切到只读/读写双账号时
        // 只改配置即可，代码路径不变。
        return MongoClients.create(buildSettings(effectiveUri(appUri),
                connectTimeoutMs, readTimeoutMs, serverSelectionTimeoutMs,
                maxPoolSize, poolWaitTimeoutMs));
    }

    /**
     * 构建客户端设置：连接 5s、读 15s、选主 5s、池等待 5s 为默认；
     * 空闲连接 60s 回收、连接最长寿命 30 分钟，避免半开连接长期占用。
     * 参数钳制：超时 [100ms, 120s]，池大小 [1, 500]。
     */
    public static MongoClientSettings buildSettings(String uri, int connectTimeoutMs,
                                             int readTimeoutMs,
                                             int serverSelectionTimeoutMs,
                                             int maxPoolSize,
                                             int poolWaitTimeoutMs) {
        return MongoClientSettings.builder()
                .applyConnectionString(new ConnectionString(uri))
                .applyToSocketSettings(b -> b
                        .connectTimeout(clampTimeout(connectTimeoutMs),
                                TimeUnit.MILLISECONDS)
                        .readTimeout(clampTimeout(readTimeoutMs),
                                TimeUnit.MILLISECONDS))
                .applyToClusterSettings(b -> b
                        .serverSelectionTimeout(
                                clampTimeout(serverSelectionTimeoutMs),
                                TimeUnit.MILLISECONDS))
                .applyToConnectionPoolSettings(b -> b
                        .maxSize(Math.max(1, Math.min(500, maxPoolSize)))
                        .maxWaitTime(clampTimeout(poolWaitTimeoutMs),
                                TimeUnit.MILLISECONDS)
                        .maxConnectionIdleTime(60, TimeUnit.SECONDS)
                        .maxConnectionLifeTime(30, TimeUnit.MINUTES))
                .build();
    }

    private static int clampTimeout(int ms) {
        return Math.max(100, Math.min(120_000, ms));
    }

    @Bean
    public MongoTemplate ordbTemplate(
            @Qualifier("ordbMongoClient") MongoClient client) {
        validateDbNames(ordbDb, dataCenterDb, appDb);
        return new ReadOnlyMongoTemplate(client, ordbDb);
    }

    @Bean
    public MongoTemplate dataCenterTemplate(
            @Qualifier("ordbMongoClient") MongoClient client) {
        validateDbNames(ordbDb, dataCenterDb, appDb);
        return new ReadOnlyMongoTemplate(client, dataCenterDb);
    }

    @Bean
    public MongoTemplate appTemplate(
            @Qualifier("appMongoClient") MongoClient client) {
        validateDbNames(ordbDb, dataCenterDb, appDb);
        return new MongoTemplate(client, appDb);
    }
}
