package com.ruoyi.auction.service;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import com.ruoyi.auction.mapper.SupportAiMapper;
import com.ruoyi.common.exception.ServiceException;

/** 运营审核过的问答库。命中高分时 AI 会把这里的答案原样发给用户、根本不调模型，所以录入、发布、下线都要留痕，
 *  检索也不依赖任何模型密钥：ngram 全文为主，LIKE 短词兜底。 */
@Service
public class SupportKnowledgeService {
    private static final int QUESTION_MAX=255,ANSWER_MAX=4000,ALIAS_MAX=255,ALIAS_LINES=20,CATEGORY_MAX=64,KEYWORD_MAX=100;
    // RETRIEVE_MIN 就是 ngram_token_size 的默认值：比这更短的问题全文一定没命中，LIKE 又会把整张表捞回来。
    private static final int RETRIEVE_MAX=120,RETRIEVE_MIN=2,LIMIT_MAX=20,TERM_MAX=6,TERM_CLIP=4,TERM_LIMIT=3,WARN_MAX=5;
    private static final List<String> SCOPES=Arrays.asList("all","buyer","merchant"),STATUSES=Arrays.asList("draft","published","offline");
    // 只剥掉不会长在业务名词里的虚词。单字表里绝不能放"有""在""会""还""到""要"——"有效期""会员""退还""到账"会被切碎。
    private static final String[] FILLER={"想问一下","可不可以","能不能","为什么","有没有","是不是","一下","请问","想问","咨询","请教",
        "怎么","怎样","如何","什么","为啥","哪里","哪儿","哪个","哪些","多少","多久","可以","是否","需要","应该","这个","那个","这些","那些",
        "我们","你们","他们","谢谢","你好","您好","客服","麻烦","帮忙","帮我","的","了","吗","呢","吧","啊","呀","么","我","你","您","请","是"};
    private static final Pattern CODE=Pattern.compile("[0-9A-Za-z]+");
    private static final Pattern NUMBERS=Pattern.compile(
        "[0-9]+(\\.[0-9]+)?\\s*(%|％|万元|元|块钱|块|折|个点)|[￥¥$]\\s*[0-9]+(\\.[0-9]+)?|百分之[0-9零一二三四五六七八九十百]+");
    @Autowired private SupportAiMapper mapper;

    /** 跨单元契约：返回项含 knowledgeId/question/answer/score，score 降序。没有命中就是空表，绝不抛异常打断客服流程。 */
    public List<Map<String,Object>> search(String question,String roleScope,int limit) {
        String text=clean(question);int size=limit<1?1:Math.min(limit,LIMIT_MAX);
        List<Map<String,Object>> rows=new ArrayList<>();
        if(text.length()<RETRIEVE_MIN)return rows;
        String scope=scope(roleScope);Map<Long,Map<String,Object>> hits=new LinkedHashMap<>();
        merge(hits,mapper.search(text,scope,size),"fulltext");
        // 全文没凑够才兜底。LIKE 是全表扫描，而且只能传短词——整句传进去必然零命中。
        if(hits.size()<size)for(String term:terms(text))merge(hits,mapper.searchLike(term,scope,size),"like");
        rows.addAll(hits.values());
        rows.sort((a,b)->{int c=Double.compare(score(b),score(a));return c!=0?c:Long.compare(id(a),id(b));});
        return rows.size()>size?new ArrayList<>(rows.subList(0,size)):rows;
    }
    /** 试搜：运营拿真实问题调阈值用，走的就是上面那条检索路径。gap 是一二名分差，"分差太小就别直接回答"卡的就是它。 */
    public Map<String,Object> preview(String question,String roleScope,int limit) {
        String text=clean(question);List<Map<String,Object>> items=search(question,roleScope,limit);
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("question",text);result.put("terms",terms(text));result.put("roleScope",scope(roleScope));result.put("items",items);
        result.put("topScore",items.isEmpty()?null:items.get(0).get("score"));
        result.put("gap",items.size()<2?null:round(score(items.get(0))-score(items.get(1))));
        return result;
    }

    public List<Map<String,Object>> list(String keyword,String category,String status) {
        if(status!=null && !status.isEmpty() && !STATUSES.contains(status))throw new ServiceException("知识状态只能是 draft/published/offline");
        if(category!=null && category.length()>CATEGORY_MAX)throw new ServiceException("分类过长");
        return mapper.knowledgeList(like(keyword),category,status);
    }
    public Map<String,Object> detail(Long knowledgeId) { return require(knowledgeId); }
    /** 新增一律是草稿：发布是独立动作，谁发的、第几版都要留在 updated_by/version 上。 */
    public Map<String,Object> create(Map<String,Object> body,String operator) {
        Map<String,Object> row=fields(body,true);row.put("status","draft");row.put("operator",operator);
        mapper.insertKnowledge(row);
        return saved(((Number)row.get("knowledgeId")).longValue(),String.valueOf(row.get("answer")));
    }
    /** 改一次涨一版（version+1，updated_by 换人），不删行不重建行：消息表里的 knowledge_id 永远还指得到这条。 */
    public Map<String,Object> update(Long knowledgeId,Map<String,Object> body,String operator) {
        Map<String,Object> current=require(knowledgeId),row=fields(body,false);
        // fields() 根本不收 status：上下线只走 status 接口，免得一次编辑把草稿悄悄发出去。
        row.put("knowledgeId",knowledgeId);row.put("operator",operator);
        mapper.updateKnowledge(row);
        return saved(knowledgeId,String.valueOf(row.get("answer")!=null?row.get("answer"):current.get("answer")));
    }
    /** 停用是改 status，不是删行：AI 立刻不再引用，已发出去的回答仍查得到出处。 */
    public Map<String,Object> status(Long knowledgeId,String status,String operator) {
        Map<String,Object> current=require(knowledgeId);
        if(!STATUSES.contains(status))throw new ServiceException("知识状态只能是 draft/published/offline");
        String answer=current.get("answer")==null?"":String.valueOf(current.get("answer"));
        // 发布即生效，这段文字会被原样发给用户，空答案不能上线。
        if("published".equals(status) && answer.trim().isEmpty())throw new ServiceException("答案为空，不能发布");
        mapper.updateKnowledgeStatus(knowledgeId,status,operator);
        return saved(knowledgeId,answer);
    }
    public void remove(Long knowledgeId) {
        Map<String,Object> current=require(knowledgeId);
        if("published".equals(current.get("status")))throw new ServiceException("请先停用该条目再删除");
        mapper.deleteKnowledge(knowledgeId);
    }

    /** 用户原文只做白名单清洗后按参数交给 MyBatis：% 和 _ 这类通配符在这一步就没了，更谈不上拼 SQL 片段。 */
    static String clean(String question) {
        if(question==null)return "";
        StringBuilder text=new StringBuilder();
        for(int i=0;i<question.length() && text.length()<RETRIEVE_MAX;i++) {
            char c=question.charAt(i);
            boolean keep=(c>='0'&&c<='9')||(c>='a'&&c<='z')||(c>='A'&&c<='Z')||(c>=0x4E00&&c<=0x9FFF);
            text.append(keep?c:' ');
        }
        return text.toString().trim().replaceAll("\\s+"," ");
    }
    /** LIKE 兜底用的短词：剥虚词、切片段，长片段只取首尾各 4 字（更长的整串在答案正文里一定连不上）。 */
    static List<String> terms(String cleaned) {
        String text=cleaned;for(String filler:FILLER)text=text.replace(filler," ");
        List<String> terms=new ArrayList<>(),heads=new ArrayList<>();
        for(String fragment:text.split(" ")) {
            if(fragment.length()<RETRIEVE_MIN)continue;
            boolean code=CODE.matcher(fragment).matches();// 订单号、流水号：切成前后 4 位只会在答案里乱命中，还挤掉真正的问题词
            if(fragment.length()<=TERM_MAX)add(terms,fragment);
            else if(!code){add(terms,fragment.substring(0,TERM_CLIP));add(terms,fragment.substring(fragment.length()-TERM_CLIP));}
            // 片段上总黏着一个剥不干净的单字（"落槌后""落槌价"），再留一个双字词头垫底，LIKE 至少还能碰到"落槌"。
            if(fragment.length()>RETRIEVE_MIN && !code)add(heads,fragment.substring(0,RETRIEVE_MIN));
        }
        // 长的先查：两字片段可能命中半张表，具体名词才是运营想看到的那条。
        terms.sort((a,b)->b.length()-a.length());
        for(String head:heads)add(terms,head);
        return terms.size()>TERM_LIMIT?new ArrayList<>(terms.subList(0,TERM_LIMIT)):terms;
    }
    private static void add(List<String> terms,String term) { if(!terms.contains(term))terms.add(term); }
    /** 两路分数量纲不同（全文是 MATCH 相关度，LIKE 是固定的 1.0/0.5），同一条只留高的那个；并统一成 Double——
     *  不归一化的话调用方会同时拿到 Float 和 BigDecimal，阈值比较迟早出错。 */
    private static void merge(Map<Long,Map<String,Object>> hits,List<Map<String,Object>> rows,String from) {
        for(Map<String,Object> row:rows) {
            Long key=id(row);if(key==null)continue;
            double value=score(row);Map<String,Object> kept=hits.get(key);
            if(kept!=null && score(kept)>=value)continue;
            Map<String,Object> item=new LinkedHashMap<>();
            item.put("knowledgeId",key);item.put("question",row.get("question"));item.put("answer",row.get("answer"));
            item.put("category",row.get("category"));// 寒暄过滤靠它：只让纯客套话命中寒暄条目（SupportAiService.smallTalkOnly）
            item.put("score",round(value));item.put("matchedBy",from);
            hits.put(key,item);
        }
    }
    private static Long id(Map<String,Object> row) { Object v=row.get("knowledgeId");return v instanceof Number?((Number)v).longValue():null; }
    private static double score(Map<String,Object> row) { Object v=row.get("score");return v instanceof Number?((Number)v).doubleValue():0d; }
    private static double round(double value) { return Math.round(value*1000)/1000.0; }
    private static String scope(String roleScope) { return roleScope!=null && SCOPES.contains(roleScope)?roleScope:"all"; }
    private static String like(String keyword) {
        if(keyword==null)return null;
        if(keyword.length()>KEYWORD_MAX)throw new ServiceException("搜索内容过长");
        return keyword.replace("%"," ").replace("_"," ").trim();
    }
    private Map<String,Object> require(Long knowledgeId) {
        Map<String,Object> row=knowledgeId==null?null:mapper.knowledge(knowledgeId);
        if(row==null)throw new ServiceException("知识条目不存在");
        return row;
    }
    private Map<String,Object> saved(Long knowledgeId,String answer) {
        Map<String,Object> row=new LinkedHashMap<>(require(knowledgeId));row.put("warning",warning(answer));return row;
    }
    /** 缺的 key 留 null，XML 的 if 判空会跳过：新增必须齐全，修改只写传了的，传空串表示清空。 */
    private static Map<String,Object> fields(Map<String,Object> body,boolean creating) {
        String question=text(body,"question",QUESTION_MAX,"问题"),answer=text(body,"answer",ANSWER_MAX,"答案");
        if(creating && (question==null || question.isEmpty() || answer==null || answer.isEmpty()))throw new ServiceException("请填写问题和答案");
        if("".equals(question) || "".equals(answer))throw new ServiceException("问题和答案不能清空");
        Map<String,Object> row=new HashMap<>();
        row.put("question",question);row.put("answer",answer);
        row.put("category",text(body,"category",CATEGORY_MAX,"分类"));row.put("aliases",aliases(body));
        Object scope=body.get("roleScope");String value=scope==null?null:String.valueOf(scope).trim();
        if(value!=null && !SCOPES.contains(value))throw new ServiceException("适用角色只能是 all/buyer/merchant");
        row.put("roleScope",value!=null?value:(creating?"all":null));
        return row;
    }
    private static String text(Map<String,Object> body,String key,int max,String label) {
        Object raw=body.get(key);if(raw==null)return null;
        String value=String.valueOf(raw).trim();
        if(value.length()>max)throw new ServiceException(label+"最多"+max+"字");
        return value;
    }
    /** 其它问法按行存，和 question 共用一个全文索引，所以这里只去重限长，不做分词。 */
    private static String aliases(Map<String,Object> body) {
        Object raw=body.get("aliases");if(raw==null)return null;
        List<String> lines=new ArrayList<>();
        for(String line:String.valueOf(raw).replace("\r\n","\n").replace('\r','\n').split("\n")) {
            String value=line.trim();if(value.isEmpty() || lines.contains(value))continue;
            if(value.length()>ALIAS_MAX)throw new ServiceException("其它问法每行最多"+ALIAS_MAX+"字");
            if(lines.size()>=ALIAS_LINES)throw new ServiceException("其它问法最多"+ALIAS_LINES+"行");
            lines.add(value);
        }
        return String.join("\n",lines);
    }
    /** 不阻断保存，只提醒：费率、保证金比例这些数字随时会在后台被改，写死在答案里迟早变成错的。 */
    static String warning(String answer) {
        if(answer==null)return null;
        Matcher matcher=NUMBERS.matcher(answer);Set<String> found=new LinkedHashSet<>();
        while(found.size()<WARN_MAX && matcher.find())found.add(matcher.group().trim());
        if(found.isEmpty())return null;
        return "答案里写了具体数字（"+String.join("、",found)+"）。佣金、手续费、保证金比例这类会变的数，"
            +"请改成“以后台当前配置为准”一类的说法，后台一调这条答案就过期了。";
    }
}
