package com.hospital.surgerymobile.config;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * 多库模板：ORDB（手术麻醉）/ DataCenter（HIS 视图）/ surgery_mobile（本应用绑定与会话）。
 * 关闭 Spring Boot 单库自动配置，全部手工装配。
 */
@Configuration
public class MongoConfig {

    @Value("${surgery.mongo.uri}")
    private String uri;

    @Value("${surgery.mongo.ordb}")
    private String ordbDb;

    @Value("${surgery.mongo.datacenter}")
    private String dataCenterDb;

    @Value("${surgery.mongo.app}")
    private String appDb;

    @Bean(destroyMethod = "close")
    public MongoClient mongoClient() {
        return MongoClients.create(uri);
    }

    @Bean
    public MongoTemplate ordbTemplate(MongoClient client) {
        return new MongoTemplate(client, ordbDb);
    }

    @Bean
    public MongoTemplate dataCenterTemplate(MongoClient client) {
        return new MongoTemplate(client, dataCenterDb);
    }

    @Bean
    public MongoTemplate appTemplate(MongoClient client) {
        return new MongoTemplate(client, appDb);
    }
}
