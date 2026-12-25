package com.hospital.surgerymobile.service;

import org.springframework.beans.factory.annotation.Qualifier;

import com.hospital.surgerymobile.model.ApiException;
import com.hospital.surgerymobile.security.StaffIdentity;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
* 院内知识检索（P09）：代码内种子条目（分阶段宣教 + 功能指南，只读 builtin）
* 与自有库 knowledge_entries 医护维护条目合并。自定义条目须审核 approved 后
* 才参与患者检索/app-help；医护检索可含 pending/returned 并标注 reviewStatus。
* 只做关键词检索，不接外部模型，不读取、不发送任何真实病历。
*/
@Service
public class KnowledgeService {

public static final String EDU_SOURCE = "应用宣教资料（待院方审核）";
public static final String GUIDE_SOURCE = "应用功能指南（待院方审核）";
public static final String UPDATED_AT = "2026-12-24T00:00:00Z";

/** 医疗问题强信号词：命中则引导联系医护，不给医疗结论。 */
private static final List<String> MEDICAL_PHRASES = List.of(
"诊断", "用什么药", "吃什么药", "吃药", "停药", "加药", "剂量", "处方",
"麻醉方案", "选哪种麻醉", "能不能手术", "可以手术吗", "手术风险大",
"治疗方案", "怎么治疗", "病情严重", "抗生素", "止痛药", "胰岛素");

private final List<Map<String, Object>> entries = buildEntries();
private final MongoTemplate app;
// 自定义条目缓存：原每次检索/宣教都全量拉 knowledge_entries（上限 500 条），
// 问答路径一次请求拉两次。30 秒 TTL + 本机新建/审核时主动失效；
// 多实例部署时其他实例最迟 30 秒后可见新条目（审核生效可接受延迟）。
static final long CUSTOM_CACHE_TTL_MILLIS = 30_000L;
private volatile List<Map<String, Object>> customCache;
private volatile long customCacheAtMillis;

@Autowired
public KnowledgeService(@Qualifier("appTemplate") MongoTemplate appTemplate) {
this.app = appTemplate;
}

/** 纯单元测试用：无自有库，仅种子条目。 */
public KnowledgeService() {
this.app = null;
}

/** 全量种子条目（含 keywords，供检索；对外返回时按需裁剪）。 */
public List<Map<String, Object>> entries() {
return entries;
}

/** 分阶段宣教条目（P04 复用同一数据源，避免两处维护）。 */
public List<Map<String, Object>> educationItems() {
List<Map<String, Object>> out = new ArrayList<>();
for (Map<String, Object> e: entries) {
String stage = String.valueOf(e.get("stage"));
if (List.of("preop", "day", "postop").contains(stage)) {
Map<String, Object> m = new LinkedHashMap<>();
m.put("id", e.get("id"));
m.put("title", e.get("title"));
m.put("body", e.get("body"));
m.put("stage", stage);
m.put("source", e.get("source"));
m.put("version", e.get("version"));
m.put("updatedAt", e.get("updatedAt"));
m.put("reviewed", e.get("reviewed"));
m.put("reviewStatus", e.get("reviewStatus"));
m.put("builtin", true);
out.add(m);
}
}
for (Map<String, Object> e : customEntries()) {
String stage = String.valueOf(e.get("stage"));
if (!"approved".equals(e.get("reviewStatus"))) continue;
if (!List.of("preop", "day", "postop").contains(stage)) continue;
Map<String, Object> m = new LinkedHashMap<>();
m.put("id", e.get("id"));
m.put("title", e.get("title"));
m.put("body", e.get("body"));
m.put("stage", stage);
m.put("source", e.get("source"));
m.put("version", e.get("version"));
m.put("updatedAt", e.get("updatedAt"));
m.put("reviewed", true);
m.put("reviewStatus", "approved");
m.put("builtin", false);
out.add(m);
}
return out;
}

/**
* 关键词检索：整串子串匹配（标题/keywords/正文加权）+ 中文二元组匹配。
* 返回按 score 降序的命中列表，无结果为空列表。
*/
public Map<String, Object> search(String q) {
return search(q, false);
}

/** 医护检索：含 pending/returned 自定义条目并标注 reviewStatus。 */
public Map<String, Object> searchForStaff(String q) {
return search(q, true);
}

public Map<String, Object> search(String q, boolean includeUnreviewed) {
String query = q == null? "": q.trim();
if (query.length() > 100) throw new IllegalArgumentException("搜索关键词过长");
List<Map<String, Object>> hits = new ArrayList<>();
if (!query.isEmpty()) {
for (Map<String, Object> e: searchableEntries(includeUnreviewed)) {
int score = score(e, query);
if (score <= 0) continue;
Map<String, Object> m = new LinkedHashMap<>();
m.put("id", e.get("id"));
m.put("title", e.get("title"));
m.put("snippet", snippet(String.valueOf(e.get("body")), query));
m.put("stage", e.get("stage"));
m.put("source", e.get("source"));
m.put("version", e.get("version"));
m.put("updatedAt", e.get("updatedAt"));
m.put("reviewed", e.get("reviewed"));
m.put("reviewStatus", e.get("reviewStatus"));
m.put("builtin", e.get("builtin"));
m.put("score", score);
hits.add(m);
}
hits.sort(Comparator.comparingInt(
(Map<String, Object> m) -> (Integer) m.get("score")).reversed());
if (hits.size() > 10) hits = new ArrayList<>(hits.subList(0, 10));
}
Map<String, Object> out = new LinkedHashMap<>();
out.put("list", hits);
out.put("total", hits.size());
out.put("q", query);
return out;
}

/** 是否为需引导联系医护的医疗问题（诊断/用药/麻醉方案等）。 */
public boolean isMedicalQuestion(String question) {
if (question == null) return false;
for (String phrase: MEDICAL_PHRASES) {
if (question.contains(phrase)) return true;
}
return false;
}

/**
* 基于命中条目组织回答（确定性拼接，不生成新医疗结论）。
* 无命中返回 null，由调用方走原功能指南逻辑。
*/
public Map<String, Object> answerFromKnowledge(String question) {
@SuppressWarnings("unchecked")
List<Map<String, Object>> hits =
(List<Map<String, Object>>) search(question).get("list");
if (hits.isEmpty()) return null;
Map<String, Object> top = hits.get(0);
List<Map<String, Object>> pool = searchableEntries(false);
Map<String, Object> entry = byId(pool, String.valueOf(top.get("id")));
if (entry == null) return null;
StringBuilder answer = new StringBuilder();
answer.append("根据「").append(entry.get("title")).append("」：")
.append(entry.get("body"));
List<Map<String, Object>> sources = new ArrayList<>();
sources.add(sourceOf(entry));
if (hits.size() > 1) {
Map<String, Object> second = byId(pool, String.valueOf(hits.get(1).get("id")));
if (second!= null) {
answer.append("\n另可参考「").append(second.get("title")).append("」。");
sources.add(sourceOf(second));
}
}
answer.append("approved".equals(entry.get("reviewStatus"))
? "\n以上为院内知识库已审核资料，不替代医嘱；具体问题请联系医护人员。"
: "\n以上为应用资料（待院方审核），不替代医嘱；具体问题请联系医护人员。");
Map<String, Object> out = new LinkedHashMap<>();
out.put("mode", "knowledge");
out.put("answer", answer.toString());
out.put("sources", sources);
return out;
}

/**
* 已审核命中条目（供 A01 大模型基于资料生成）：仅 reviewStatus=approved，
* 种子条目为 pending（待院方审核）不参与生成。无命中返回空列表。
*/
public List<Map<String, Object>> approvedHits(String question) {
List<Map<String, Object>> out = new ArrayList<>();
if (question == null || question.isBlank()) return out;
@SuppressWarnings("unchecked")
List<Map<String, Object>> hits =
(List<Map<String, Object>>) search(question).get("list");
List<Map<String, Object>> pool = searchableEntries(false);
for (Map<String, Object> hit : hits) {
Map<String, Object> entry = byId(pool, String.valueOf(hit.get("id")));
if (entry == null || !"approved".equals(entry.get("reviewStatus"))) continue;
Map<String, Object> m = new LinkedHashMap<>();
m.put("id", entry.get("id"));
m.put("title", entry.get("title"));
m.put("body", entry.get("body"));
m.put("source", entry.get("source"));
m.put("version", entry.get("version"));
m.put("updatedAt", entry.get("updatedAt"));
m.put("reviewStatus", entry.get("reviewStatus"));
m.put("builtin", entry.get("builtin"));
out.add(m);
if (out.size() >= 2) break;
}
return out;
}

private Map<String, Object> sourceOf(Map<String, Object> e) {
Map<String, Object> s = new LinkedHashMap<>();
s.put("id", e.get("id"));
s.put("title", e.get("title"));
s.put("version", e.get("version"));
s.put("updatedAt", e.get("updatedAt"));
s.put("source", e.get("source"));
s.put("reviewStatus", e.get("reviewStatus"));
s.put("builtin", e.get("builtin"));
return s;
}

private Map<String, Object> byId(List<Map<String, Object>> pool, String id) {
for (Map<String, Object> e: pool) {
if (id.equals(e.get("id"))) return e;
}
return null;
}

private int score(Map<String, Object> e, String query) {
String title = String.valueOf(e.get("title"));
String body = String.valueOf(e.get("body"));
@SuppressWarnings("unchecked")
List<String> keywords = (List<String>) e.get("keywords");
String q = normalize(query);
int score = 0;
if (normalize(title).contains(q)) score += 10;
for (String kw: keywords) {
String k = normalize(kw);
if (k.contains(q) || q.contains(k)) score += 8;
}
if (normalize(body).contains(q)) score += 5;
// 中文二元组：长问句未整串命中时按片段计分
List<String> grams = bigrams(q);
for (String g: grams) {
if (normalize(title).contains(g)) score += 2;
for (String kw: keywords) {
if (normalize(kw).contains(g)) { score += 2; break;}
}
if (normalize(body).contains(g)) score += 1;
}
return score;
}

private String normalize(String s) {
return s == null? "": s.toLowerCase()
.replaceAll("[\\s，。？！、；：,.?!;:（）()\\[\\]\"'“”‘’]", "");
}

private List<String> bigrams(String q) {
List<String> grams = new ArrayList<>();
if (q.length() < 2) return grams;
for (int i = 0; i + 2 <= q.length(); i++) {
String g = q.substring(i, i + 2);
if (!grams.contains(g)) grams.add(g);
}
return grams;
}

private String snippet(String body, String query) {
int idx = body.indexOf(query.trim());
if (idx < 0) {
for (String g: bigrams(normalize(query))) {
idx = body.indexOf(g);
if (idx >= 0) break;
}
}
if (idx < 0) return body.length() <= 90? body: body.substring(0, 90) + "…";
int from = Math.max(0, idx - 30);
int to = Math.min(body.length(), idx + query.trim().length() + 50);
return (from > 0? "…": "") + body.substring(from, to)
+ (to < body.length()? "…": "");
}


// ---------- 知识库管理（医护维护 + 审核） ----------

static final List<String> STAGES = List.of("preop", "day", "postop", "guide");

/** 条目列表：种子只读合并展示（builtin:true）；status 过滤自定义条目，
* all/pending 时含种子（种子 reviewStatus=pending，待院方审核）。 */
public Map<String, Object> listEntries(String status) {
String wanted = status == null || status.isBlank()
? "all" : status.trim().toLowerCase();
if (!List.of("all", "pending", "approved", "returned").contains(wanted)) {
throw new IllegalArgumentException("status 仅支持 all/pending/approved/returned");
}
List<Map<String, Object>> custom = customEntries();
List<Map<String, Object>> list = new ArrayList<>();
long pending = 0, approved = 0, returned = 0;
for (Map<String, Object> e : custom) {
String st = String.valueOf(e.get("reviewStatus"));
if ("pending".equals(st)) pending++;
else if ("approved".equals(st)) approved++;
else if ("returned".equals(st)) returned++;
if ("all".equals(wanted) || wanted.equals(st)) list.add(entryView(e));
}
if ("all".equals(wanted) || "pending".equals(wanted)) {
for (Map<String, Object> e : entries) list.add(entryView(e));
}
Map<String, Object> out = new LinkedHashMap<>();
out.put("list", list);
out.put("total", list.size());
out.put("pendingCount", pending);
out.put("approvedCount", approved);
out.put("returnedCount", returned);
out.put("builtinCount", entries.size());
out.put("note", "内置资料为只读参考；自建条目需审核通过后才会出现在患者端检索结果中");
return out;
}

/** 新建自定义条目：reviewStatus=pending，审核前不参与患者检索。 */
public Map<String, Object> createEntry(String createdBy, String staffId,
Map<String, Object> body) {
if (app == null) throw new IllegalStateException("知识库存储未配置");
if (body == null) throw new IllegalArgumentException("缺少知识条目内容");
String title = requiredText(body.get("title"), "标题", 200);
String text = requiredText(body.get("body"), "正文", 5000);
String stage = validateStage(body.get("stage"));
String source = optionalText(body.get("source"), "来源", 100);
if (source == null) source = "院内知识库（医护维护）";
List<String> keywords = parseKeywords(body.get("keywords"));
// idempotencyKey：重复新建只落一条，不重复审计。
String idemKey = MongoWrites.idempotencyKey(body);
String id = idemKey == null ? UUID.randomUUID().toString()
: MongoWrites.deterministicId("knowledge_entry", staffId, idemKey);
String now = Instant.now().toString();
Document doc = new Document()
.append("_id", id).append("id", id)
.append("title", title).append("body", text).append("stage", stage)
.append("source", source).append("version", "custom-v1")
.append("keywords", keywords)
.append("reviewStatus", "pending")
.append("createdBy", createdBy).append("createdByStaffId", staffId)
.append("createdAt", now)
.append("reviewedBy", null).append("reviewedAt", null)
.append("reviewComment", null).append("updatedAt", now);
if (idemKey != null) doc.append("idempotencyKey", idemKey);
if (!MongoWrites.insertIdempotent(app.getCollection("knowledge_entries"), doc)) {
Document existing = app.findOne(new Query(Criteria.where("_id").is(id)),
Document.class, "knowledge_entries");
Map<String, Object> dup = entryView(docToEntry(existing == null ? doc : existing));
dup.put("ok", true);
dup.put("duplicated", true);
return dup;
}
invalidateCustomCache();
audit("knowledge_entry_create", id, staffId, createdBy, "pending");
Map<String, Object> out = entryView(docToEntry(doc));
out.put("ok", true);
out.put("duplicated", false);
return out;
}

/** 审核自定义条目：approved 后参与患者检索；returned 退回。种子条目只读。 */
public Map<String, Object> reviewEntry(String id, String reviewedBy, String staffId,
Map<String, Object> body) {
if (app == null) throw new IllegalStateException("知识库存储未配置");
if (id == null || id.isBlank()) throw new IllegalArgumentException("缺少条目 id");
String entryId = id.trim();
for (Map<String, Object> e : entries) {
if (entryId.equals(e.get("id"))) {
throw new IllegalArgumentException("内置种子条目只读，不能审核");
}
}
String result = body == null || body.get("result") == null
? null : String.valueOf(body.get("result")).trim().toLowerCase();
if (!"approved".equals(result) && !"returned".equals(result)) {
throw new IllegalArgumentException("result 仅支持 approved/returned");
}
String comment = optionalText(body == null ? null : body.get("comment"), "审核意见", 500);
Document doc = app.findOne(new Query(Criteria.where("id").is(entryId)),
Document.class, "knowledge_entries");
if (doc == null) throw new ApiException(404, "知识条目不存在");
// 四眼原则：创建人不得审核自己的条目（审核通过即对患者可见）。
if (StaffIdentity.samePerson(staffId, reviewedBy,
        doc.getString("createdByStaffId"), doc.getString("createdBy"))) {
throw new ApiException(403, "创建人不能审核自己创建的知识条目");
}
// 同一审核结果重复提交幂等返回，不覆盖审核时间、不重复审计。
if (result.equals(doc.getString("reviewStatus"))
&& java.util.Objects.equals(comment, doc.getString("reviewComment"))
&& java.util.Objects.equals(reviewedBy, doc.getString("reviewedBy"))) {
Map<String, Object> dup = entryView(docToEntry(doc));
dup.put("ok", true);
dup.put("duplicated", true);
return dup;
}
String now = Instant.now().toString();
// CAS：以读到的 reviewStatus/updatedAt 为版本，并发审核只有一方生效。
long modified = MongoWrites.modified(app.getCollection("knowledge_entries").updateOne(
new Document("id", entryId)
.append("reviewStatus", doc.getString("reviewStatus"))
.append("updatedAt", doc.getString("updatedAt")),
new Document("$set", new Document()
.append("reviewStatus", result)
.append("reviewedBy", reviewedBy)
.append("reviewedAt", now)
.append("reviewComment", comment)
.append("updatedAt", now))));
if (modified == 0) {
throw new IllegalArgumentException("知识条目审核状态已变化，请刷新后重试");
}
invalidateCustomCache();
audit("knowledge_entry_review", entryId, staffId, reviewedBy, result);
doc.append("reviewStatus", result).append("reviewedBy", reviewedBy)
.append("reviewedAt", now).append("reviewComment", comment)
.append("updatedAt", now);
Map<String, Object> out = entryView(docToEntry(doc));
out.put("ok", true);
return out;
}

static String validateStage(Object raw) {
String stage = raw == null ? null : String.valueOf(raw).trim().toLowerCase();
if (stage == null || stage.isEmpty()) return "guide";
if (!STAGES.contains(stage)) {
throw new IllegalArgumentException("stage 仅支持 preop/day/postop/guide");
}
return stage;
}

static List<String> parseKeywords(Object raw) {
List<String> out = new ArrayList<>();
if (raw == null) return out;
List<String> parts = new ArrayList<>();
if (raw instanceof List) {
for (Object o : (List<?>) raw) if (o != null) parts.add(String.valueOf(o));
} else {
for (String p : String.valueOf(raw).split("[,，、;；\\s]+")) parts.add(p);
}
for (String p : parts) {
String kw = p.trim();
if (kw.isEmpty() || out.contains(kw)) continue;
if (kw.length() > 50) throw new IllegalArgumentException("单个关键词不能超过 50 字");
out.add(kw);
if (out.size() > 20) throw new IllegalArgumentException("keywords 不能超过 20 个");
}
return out;
}

private static String requiredText(Object raw, String label, int max) {
String v = raw == null ? null : String.valueOf(raw).trim();
if (v == null || v.isEmpty()) throw new IllegalArgumentException(label + "不能为空");
if (v.length() > max) throw new IllegalArgumentException(label + "不能超过 " + max + " 字");
return v;
}

private static String optionalText(Object raw, String label, int max) {
if (raw == null) return null;
String v = String.valueOf(raw).trim();
if (v.isEmpty()) return null;
if (v.length() > max) throw new IllegalArgumentException(label + "不能超过 " + max + " 字");
return v;
}

/** 可检索池：种子 + 自定义（患者仅 approved，医护含未审核并标注）。 */
List<Map<String, Object>> searchableEntries(boolean includeUnreviewed) {
List<Map<String, Object>> pool = new ArrayList<>(entries);
for (Map<String, Object> e : customEntries()) {
if (includeUnreviewed || "approved".equals(e.get("reviewStatus"))) pool.add(e);
}
return pool;
}

private List<Map<String, Object>> customEntries() {
if (app == null) return new ArrayList<>();
long now = System.currentTimeMillis();
List<Map<String, Object>> cached = customCache;
if (cached != null && now - customCacheAtMillis < CUSTOM_CACHE_TTL_MILLIS) {
return new ArrayList<>(cached);
}
synchronized (this) {
cached = customCache;
now = System.currentTimeMillis();
if (cached != null && now - customCacheAtMillis < CUSTOM_CACHE_TTL_MILLIS) {
return new ArrayList<>(cached);
}
List<Map<String, Object>> out = new ArrayList<>();
List<Document> docs = app.find(new Query()
.with(Sort.by(Sort.Direction.DESC, "updatedAt")).limit(500),
Document.class, "knowledge_entries");
if (docs != null) for (Document d : docs) out.add(docToEntry(d));
customCache = out;
customCacheAtMillis = System.currentTimeMillis();
return new ArrayList<>(out);
}
}

private void invalidateCustomCache() {
customCache = null;
customCacheAtMillis = 0L;
}

static Map<String, Object> docToEntry(Document d) {
Map<String, Object> m = new LinkedHashMap<>();
m.put("id", d.getString("id") != null ? d.getString("id") : String.valueOf(d.get("_id")));
m.put("title", d.getString("title"));
m.put("body", d.getString("body"));
m.put("stage", d.getString("stage") != null ? d.getString("stage") : "guide");
m.put("source", d.getString("source"));
m.put("version", d.getString("version") != null ? d.getString("version") : "custom-v1");
m.put("updatedAt", d.getString("updatedAt") != null
? d.getString("updatedAt") : d.getString("createdAt"));
String status = d.getString("reviewStatus") != null
? d.getString("reviewStatus") : "pending";
m.put("reviewStatus", status);
m.put("reviewed", "approved".equals(status));
m.put("builtin", false);
List<String> keywords = new ArrayList<>();
Object rawKw = d.get("keywords");
if (rawKw instanceof List) {
for (Object o : (List<?>) rawKw) if (o != null) keywords.add(String.valueOf(o));
}
m.put("keywords", keywords);
m.put("createdBy", d.getString("createdBy"));
m.put("createdAt", d.getString("createdAt"));
m.put("reviewedBy", d.getString("reviewedBy"));
m.put("reviewedAt", d.getString("reviewedAt"));
m.put("reviewComment", d.getString("reviewComment"));
return m;
}

private Map<String, Object> entryView(Map<String, Object> e) {
Map<String, Object> m = new LinkedHashMap<>();
for (String key : List.of("id", "title", "body", "stage", "source", "version",
"keywords", "reviewStatus", "reviewed", "builtin",
"createdBy", "createdAt", "reviewedBy", "reviewedAt",
"reviewComment", "updatedAt")) {
m.put(key, e.get(key));
}
return m;
}

private void audit(String action, String refId, String staffId,
String staffName, String status) {
app.getCollection("audit_logs").insertOne(new Document()
.append("_id", UUID.randomUUID().toString())
.append("action", action).append("refId", refId)
.append("staffId", staffId).append("staffName", staffName)
.append("status", status).append("createdAt", Instant.now().toString()));
}

private List<Map<String, Object>> buildEntries() {
List<Map<String, Object>> all = new ArrayList<>();
// 分阶段宣教（与 P04 同源）
all.add(entry("preop-fasting", "preop", "术前禁食禁饮",
"成人通常术前禁食 8 小时、禁饮 2 小时，清饮料时限以麻醉医生交代为准；如误食误饮请立即告知护士，不要隐瞒。",
EDU_SOURCE, "edu-v1", List.of("禁食", "禁饮", "吃饭", "喝水", "空腹")));
all.add(entry("preop-medication", "preop", "术前用药",
"降压、降糖、抗凝等药物是否继续服用差异很大，请按麻醉/手术医生交代执行，不要自行停药或加药。",
EDU_SOURCE, "edu-v1", List.of("术前用药", "降压药", "降糖药", "抗凝")));
all.add(entry("preop-items", "preop", "物品与着装",
"取下义齿、首饰、隐形眼镜和指甲油，穿宽松病员服；贵重物品交家属保管。",
EDU_SOURCE, "edu-v1", List.of("义齿", "首饰", "隐形眼镜", "指甲油", "病员服")));
all.add(entry("day-waiting", "day", "手术当天",
"在病房等待接台通知，勿擅自离院；急诊手术可能临时调台，请保持手机畅通。",
EDU_SOURCE, "edu-v1", List.of("接台", "调台", "手术当天", "等待")));
all.add(entry("day-family", "day", "家属等候",
"家属请在等候区关注进度更新；预计结束时间可能随手术情况变化，以现场通知为准。",
EDU_SOURCE, "edu-v1", List.of("家属", "等候区", "预计结束")));
all.add(entry("postop-observation", "postop", "术后观察",
"术后体位、饮食恢复以医嘱为准；伤口渗血、疼痛加重、发热或呼吸不适请及时呼叫护士。",
EDU_SOURCE, "edu-v1", List.of("术后", "伤口", "渗血", "发热", "饮食恢复")));
all.add(entry("postop-pain-activity", "postop", "疼痛与活动",
"疼痛不必强忍，可告知护士评估；首次下床需陪同，活动量按医护指导逐步增加。",
EDU_SOURCE, "edu-v1", List.of("疼痛", "下床", "活动")));
// 功能指南（患者端）
all.add(entry("guide-patient-home", "guide", "患者端首页与手术进度",
"患者端底部导航为首页、手术、消息、我的。首页查看当前阶段、下一步和准备事项；「手术」查看安排，点击手术卡片查看进度时间轴，预计结束时间可能随手术情况变化。",
GUIDE_SOURCE, "guide-v1", List.of("首页", "进度", "手术安排", "导航")));
all.add(entry("guide-patient-family-share", "guide", "家属授权分享",
"在「我的」或首页进入家属授权，选择手术、授权范围和有效期后生成分享链接发给家属；家属免登录只能看脱敏进度，看不到诊断和文书；可随时在授权列表撤销，过期自动失效。",
GUIDE_SOURCE, "guide-v1", List.of("家属授权", "分享链接", "撤销授权")));
all.add(entry("guide-patient-survey", "guide", "术后随访填写",
"术后在随访页查看任务状态（待填写/已提交）和截止时间，填写疼痛、恶心、活动、睡眠等自报信息后提交；提交为患者自报，不替代医护评估，不适请及时联系医护。",
GUIDE_SOURCE, "guide-v1", List.of("随访", "问卷", "填写")));
all.add(entry("guide-patient-messages", "guide", "消息与已读",
"「消息」查看排班、进度等通知，未读消息在首页置顶提示；点击消息标记已读并可跳转对应手术进度。",
GUIDE_SOURCE, "guide-v1", List.of("消息", "通知", "未读", "已读")));
// 功能指南（医护端）
all.add(entry("guide-staff-workbench", "guide", "医护端工作台与排班",
"医护端底部导航为工作台、排班、患者、消息、我的。工作台查看今日台次、进行中、待接、急诊并可点击筛选；排班可按日期、状态、手术间、关键词筛选，条件经链接参数保留。",
GUIDE_SOURCE, "guide-v1", List.of("工作台", "排班", "筛选", "手术间")));
all.add(entry("guide-staff-visits", "guide", "术后访视处理",
"工作台快捷入口进入术后访视：查看待访视与问卷回收情况，分配责任人，填写访视记录并标记已访视或退回待访视；患者问卷为自报信息，与医护访视记录分开展示。",
GUIDE_SOURCE, "guide-v1", List.of("术后访视", "访视记录", "问卷回收")));
all.add(entry("guide-staff-stats", "guide", "质控统计口径",
"质控页可切换近 7/14/30 天，指标均注明分子、分母与口径定义；分母为 0 时不显示比率。术前核查、随访回收、术后访视完成率为应用自有库口径，与 ORDB 文书口径分开标注。",
GUIDE_SOURCE, "guide-v1", List.of("质控", "统计", "口径", "分母")));
all.add(entry("guide-staff-summary", "guide", "摘要草稿审核",
"患者详情可生成结构化摘要草稿：由手术、诊断、麻醉、阶段、文书、核查与问卷字段按模板拼装，缺失字段标注未记录；草稿必须经医护审核编辑后使用，不构成医疗结论。",
GUIDE_SOURCE, "guide-v1", List.of("摘要草稿", "草稿审核")));
return all;
}

private Map<String, Object> entry(String id, String stage, String title, String body,
String source, String version, List<String> keywords) {
Map<String, Object> m = new LinkedHashMap<>();
m.put("id", id);
m.put("title", title);
m.put("body", body);
m.put("stage", stage);
m.put("source", source);
m.put("version", version);
m.put("updatedAt", UPDATED_AT);
m.put("reviewed", false);
m.put("reviewStatus", "pending");
m.put("builtin", true);
m.put("keywords", keywords);
return m;
}
}
