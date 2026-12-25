package com.hospital.surgerymobile.config;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Set;

/**
 * ORDB / DataCenter 只读模板：代码层强制只读，不依赖部署账号权限。
 *
 * <p>三层拦截：
 * <ol>
 *   <li>MongoTemplate 写方法（save/insert/update/remove/bulkOps 等）直接抛错；</li>
 *   <li>{@link #getCollection(String)} 返回的集合代理拦截 insert/update/delete/
 *       findOneAndXxx/bulkWrite/createIndex/drop/rename 等写操作，
 *       并拦截 aggregate 管道中的 $out/$merge（聚合写回）；</li>
 *   <li>{@link #getDb()} 返回的数据库代理拦截 createCollection/drop/runCommand，
 *       其 getCollection 同样返回只读集合代理，避免绕过。</li>
 * </ol>
 * 本应用写入只能走 appTemplate（surgery_mobile 自有库）。
 * 上线仍须给 ORDB 连接配置只读账号（见 application.yml surgery.mongo.ordb-uri），
 * 本类是防误写的第二道防线，不替代账号权限。
 */
public class ReadOnlyMongoTemplate extends MongoTemplate {

    /** MongoCollection 写方法名（读方法 find/aggregate/count/distinct 等放行）。 */
    private static final Set<String> COLLECTION_WRITES = Set.of(
            "insertOne", "insertMany", "updateOne", "updateMany", "replaceOne",
            "deleteOne", "deleteMany", "bulkWrite",
            "findOneAndDelete", "findOneAndReplace", "findOneAndUpdate",
            "createIndex", "createIndexes", "dropIndex", "dropIndexes",
            "drop", "renameCollection");

    /** MongoDatabase 写方法名。 */
    private static final Set<String> DATABASE_WRITES = Set.of(
            "createCollection", "drop", "runCommand", "createView");

    public ReadOnlyMongoTemplate(MongoClient client, String databaseName) {
        super(client, databaseName);
    }

    private static UnsupportedOperationException readOnly(String op) {
        return new UnsupportedOperationException(
                "ORDB/DataCenter 只读，禁止写操作: " + op
                        + "（写入只能进自有库 surgery_mobile）");
    }

    // ---------- MongoTemplate 写方法拦截 ----------

    @Override public <T> T save(T objectToSave) { throw readOnly("save"); }
    @Override public <T> T save(T objectToSave, String collectionName) { throw readOnly("save"); }
    @Override public <T> T insert(T objectToSave) { throw readOnly("insert"); }
    @Override public <T> T insert(T objectToSave, String collectionName) { throw readOnly("insert"); }
    @Override public <T> java.util.Collection<T> insert(java.util.Collection<? extends T> batchToSave, Class<?> entityClass) { throw readOnly("insert"); }
    @Override public <T> java.util.Collection<T> insert(java.util.Collection<? extends T> batchToSave, String collectionName) { throw readOnly("insert"); }
    @Override public <T> java.util.Collection<T> insertAll(java.util.Collection<? extends T> objectsToSave) { throw readOnly("insertAll"); }

    @Override
    public com.mongodb.client.result.UpdateResult upsert(
            org.springframework.data.mongodb.core.query.Query query,
            org.springframework.data.mongodb.core.query.UpdateDefinition update, Class<?> entityClass) {
        throw readOnly("upsert");
    }

    @Override
    public com.mongodb.client.result.UpdateResult upsert(
            org.springframework.data.mongodb.core.query.Query query,
            org.springframework.data.mongodb.core.query.UpdateDefinition update, String collectionName) {
        throw readOnly("upsert");
    }

    @Override
    public com.mongodb.client.result.UpdateResult upsert(
            org.springframework.data.mongodb.core.query.Query query,
            org.springframework.data.mongodb.core.query.UpdateDefinition update,
            Class<?> entityClass, String collectionName) {
        throw readOnly("upsert");
    }

    @Override
    public com.mongodb.client.result.UpdateResult updateFirst(
            org.springframework.data.mongodb.core.query.Query query,
            org.springframework.data.mongodb.core.query.UpdateDefinition update, Class<?> entityClass) {
        throw readOnly("updateFirst");
    }

    @Override
    public com.mongodb.client.result.UpdateResult updateFirst(
            org.springframework.data.mongodb.core.query.Query query,
            org.springframework.data.mongodb.core.query.UpdateDefinition update, String collectionName) {
        throw readOnly("updateFirst");
    }

    @Override
    public com.mongodb.client.result.UpdateResult updateFirst(
            org.springframework.data.mongodb.core.query.Query query,
            org.springframework.data.mongodb.core.query.UpdateDefinition update,
            Class<?> entityClass, String collectionName) {
        throw readOnly("updateFirst");
    }

    @Override
    public com.mongodb.client.result.UpdateResult updateMulti(
            org.springframework.data.mongodb.core.query.Query query,
            org.springframework.data.mongodb.core.query.UpdateDefinition update, Class<?> entityClass) {
        throw readOnly("updateMulti");
    }

    @Override
    public com.mongodb.client.result.UpdateResult updateMulti(
            org.springframework.data.mongodb.core.query.Query query,
            org.springframework.data.mongodb.core.query.UpdateDefinition update, String collectionName) {
        throw readOnly("updateMulti");
    }

    @Override
    public com.mongodb.client.result.UpdateResult updateMulti(
            org.springframework.data.mongodb.core.query.Query query,
            org.springframework.data.mongodb.core.query.UpdateDefinition update,
            Class<?> entityClass, String collectionName) {
        throw readOnly("updateMulti");
    }

    @Override
    public com.mongodb.client.result.DeleteResult remove(Object object) {
        throw readOnly("remove");
    }

    @Override
    public com.mongodb.client.result.DeleteResult remove(Object object, String collectionName) {
        throw readOnly("remove");
    }

    @Override
    public com.mongodb.client.result.DeleteResult remove(
            org.springframework.data.mongodb.core.query.Query query, Class<?> entityClass) {
        throw readOnly("remove");
    }

    @Override
    public com.mongodb.client.result.DeleteResult remove(
            org.springframework.data.mongodb.core.query.Query query, String collectionName) {
        throw readOnly("remove");
    }

    @Override
    public com.mongodb.client.result.DeleteResult remove(
            org.springframework.data.mongodb.core.query.Query query,
            Class<?> entityClass, String collectionName) {
        throw readOnly("remove");
    }

    @Override
    public <T> T findAndModify(
            org.springframework.data.mongodb.core.query.Query query,
            org.springframework.data.mongodb.core.query.UpdateDefinition update, Class<T> entityClass) {
        throw readOnly("findAndModify");
    }

    @Override
    public <T> T findAndModify(
            org.springframework.data.mongodb.core.query.Query query,
            org.springframework.data.mongodb.core.query.UpdateDefinition update,
            org.springframework.data.mongodb.core.FindAndModifyOptions options,
            Class<T> entityClass) {
        throw readOnly("findAndModify");
    }

    @Override
    public <T> T findAndModify(
            org.springframework.data.mongodb.core.query.Query query,
            org.springframework.data.mongodb.core.query.UpdateDefinition update,
            org.springframework.data.mongodb.core.FindAndModifyOptions options,
            Class<T> entityClass, String collectionName) {
        throw readOnly("findAndModify");
    }

    @Override
    public <T> T findAndModify(
            org.springframework.data.mongodb.core.query.Query query,
            org.springframework.data.mongodb.core.query.UpdateDefinition update,
            Class<T> entityClass, String collectionName) {
        throw readOnly("findAndModify");
    }

    @Override
    public <S, T> T findAndReplace(
            org.springframework.data.mongodb.core.query.Query query, S replacement,
            org.springframework.data.mongodb.core.FindAndReplaceOptions options,
            Class<S> entityClass, String collectionName, Class<T> resultClass) {
        throw readOnly("findAndReplace");
    }

    @Override
    public <T> T findAndReplace(
            org.springframework.data.mongodb.core.query.Query query, T replacement) {
        throw readOnly("findAndReplace");
    }

    @Override
    public <T> T findAndReplace(
            org.springframework.data.mongodb.core.query.Query query, T replacement,
            org.springframework.data.mongodb.core.FindAndReplaceOptions options) {
        throw readOnly("findAndReplace");
    }

    @Override
    public <T> T findAndReplace(
            org.springframework.data.mongodb.core.query.Query query, T replacement,
            org.springframework.data.mongodb.core.FindAndReplaceOptions options,
            String collectionName) {
        throw readOnly("findAndReplace");
    }

    @Override
    public <T> T findAndRemove(
            org.springframework.data.mongodb.core.query.Query query, Class<T> entityClass) {
        throw readOnly("findAndRemove");
    }

    @Override
    public <T> T findAndRemove(
            org.springframework.data.mongodb.core.query.Query query,
            Class<T> entityClass, String collectionName) {
        throw readOnly("findAndRemove");
    }

    @Override
    public org.springframework.data.mongodb.core.BulkOperations bulkOps(
            org.springframework.data.mongodb.core.BulkOperations.BulkMode mode,
            Class<?> entityClass) {
        throw readOnly("bulkOps");
    }

    @Override
    public org.springframework.data.mongodb.core.BulkOperations bulkOps(
            org.springframework.data.mongodb.core.BulkOperations.BulkMode mode,
            Class<?> entityClass, String collectionName) {
        throw readOnly("bulkOps");
    }

    @Override
    public org.springframework.data.mongodb.core.BulkOperations bulkOps(
            org.springframework.data.mongodb.core.BulkOperations.BulkMode mode,
            String collectionName) {
        throw readOnly("bulkOps");
    }

    @Override public <T> void dropCollection(Class<T> entityClass) { throw readOnly("dropCollection"); }
    @Override public void dropCollection(String collectionName) { throw readOnly("dropCollection"); }

    @Override
    public <T> MongoCollection<Document> createCollection(Class<T> entityClass) {
        throw readOnly("createCollection");
    }

    @Override
    public MongoCollection<Document> createCollection(String collectionName) {
        throw readOnly("createCollection");
    }

    @Override
    public <T> MongoCollection<Document> createCollection(
            Class<T> entityClass,
            org.springframework.data.mongodb.core.CollectionOptions collectionOptions) {
        throw readOnly("createCollection");
    }

    @Override
    public MongoCollection<Document> createCollection(
            String collectionName,
            org.springframework.data.mongodb.core.CollectionOptions collectionOptions) {
        throw readOnly("createCollection");
    }

    @Override
    public org.springframework.data.mongodb.core.index.IndexOperations indexOps(Class<?> entityClass) {
        throw readOnly("indexOps");
    }

    @Override
    public org.springframework.data.mongodb.core.index.IndexOperations indexOps(String collectionName) {
        throw readOnly("indexOps");
    }

    // ---------- 集合 / 数据库代理 ----------

    @Override
    public MongoCollection<Document> getCollection(String collectionName) {
        return readOnlyCollection(super.getCollection(collectionName));
    }

    @Override
    public MongoDatabase getDb() {
        return readOnlyDatabase(super.getDb());
    }

    @SuppressWarnings("unchecked")
    static <T> MongoCollection<T> readOnlyCollection(MongoCollection<T> delegate) {
        if (delegate == null) return null;
        return (MongoCollection<T>) Proxy.newProxyInstance(
                ReadOnlyMongoTemplate.class.getClassLoader(),
                new Class<?>[]{MongoCollection.class},
                new GuardHandler(delegate, COLLECTION_WRITES, true));
    }

    static MongoDatabase readOnlyDatabase(MongoDatabase delegate) {
        if (delegate == null) return null;
        return (MongoDatabase) Proxy.newProxyInstance(
                ReadOnlyMongoTemplate.class.getClassLoader(),
                new Class<?>[]{MongoDatabase.class},
                new GuardHandler(delegate, DATABASE_WRITES, false));
    }

    /** aggregate 管道是否含 $out/$merge 写回阶段。 */
    static boolean pipelineWrites(Object pipeline) {
        if (!(pipeline instanceof List)) return false;
        for (Object stage : (List<?>) pipeline) {
            if (stage instanceof Document) {
                Document doc = (Document) stage;
                if (doc.containsKey("$out") || doc.containsKey("$merge")) return true;
            } else if (stage instanceof org.bson.conversions.Bson) {
                String text = stage.toString();
                if (text.contains("$out") || text.contains("$merge")) return true;
            }
        }
        return false;
    }

    private static final class GuardHandler implements InvocationHandler {
        private final Object delegate;
        private final Set<String> writes;
        private final boolean collection;

        GuardHandler(Object delegate, Set<String> writes, boolean collection) {
            this.delegate = delegate;
            this.writes = writes;
            this.collection = collection;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if (writes.contains(name)) {
                throw readOnly(name);
            }
            if (collection && "aggregate".equals(name)
                    && args != null && args.length > 0 && pipelineWrites(args[0])) {
                throw readOnly("aggregate $out/$merge");
            }
            Object result;
            try {
                result = method.invoke(delegate, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
            // withDocumentClass/withCodecRegistry 等返回的新集合、数据库的
            // getCollection 返回值继续套只读代理，防止绕过。
            if (result instanceof MongoCollection) {
                return readOnlyCollection((MongoCollection<?>) result);
            }
            if (result instanceof MongoDatabase) {
                return readOnlyDatabase((MongoDatabase) result);
            }
            return result;
        }
    }
}
