package com.ruoyi.auction.service;

import java.util.*;
import com.alibaba.fastjson2.*;

/** Prompt assembly, handoff keyword matching and the defensive reading of whatever the model hands back. No state, no I/O, no database. */
public final class SupportAiText {
    /** auc_support_message.content is VARCHAR(2000) and auc_support_ai_log.note VARCHAR(255): both are counted in characters, and a Java length is never smaller. */
    public static final int MESSAGE_LIMIT=2000,NOTE_LIMIT=255;
    /** Prompt budget. A reviewed answer can be long; sending five of them whole would cost more than the reply is worth. */
    private static final int ENTRY_LIMIT=700,KNOWLEDGE_LIMIT=4000,TURN_LIMIT=300,QUESTION_LIMIT=600;
    private SupportAiText() { }

    public static String text(Object value) { return value==null?null:String.valueOf(value); }
    /** Never splits a surrogate pair: a half emoji is invalid utf8mb4 and the insert would be rejected. */
    public static String clip(String text,int max) {
        if(text==null)return null;if(text.length()<=max)return text;
        int end=max;if(Character.isHighSurrogate(text.charAt(end-1)))end--;
        return text.substring(0,end);
    }
    /** Operations edit these as one per line. Matching is plain case insensitive containment, so "转人工" catches "我要转人工谢谢" without a tokenizer. */
    public static boolean hits(String question,String keywords) {
        if(question==null || keywords==null)return false;
        String haystack=question.toLowerCase(Locale.ROOT);
        for(String line:keywords.split("[\\r\\n]+")) {
            String word=line.trim().toLowerCase(Locale.ROOT);
            if(!word.isEmpty() && haystack.contains(word))return true;
        }
        return false;
    }

    /** The whole safety rule set lives here rather than in a database row: an operator editing a text field must not be able to widen what the AI may say. */
    public static String system() {
        return "你是\"翰艺拍卖\"平台的在线客服助手。严格遵守以下规则：\n"
            +"1. 只能依据【资料】回答。资料里没有的内容一律不要编造，不要给出资料之外的金额、费率、时间、承诺或法律意见。\n"
            +"2. 退款、纠纷、投诉、账户安全、支付异常、鉴定、估价、真伪这类问题一律交人工处理，不要自己下结论。\n"
            +"3. 用户用哪种语言提问就用哪种语言回答；语气自然亲切，先回应用户的问题，再说明操作，不超过 300 字，不要机械重复免责声明。问候和道谢可以简短回应，但不能据此忽略同一条消息中的业务问题。\n"
            +"4. 只输出一个 JSON 对象，不要输出 JSON 以外的任何字符，不要使用 Markdown 代码块。\n"
            +"JSON 字段：{\"answerable\":true/false,\"answer\":\"给用户看的回答\",\"need_human\":true/false,\"cited\":[资料编号],\"reply\":\"无法回答时给用户的一句引导语\"}\n"
            +"answer 的每一句都要能在被引用的资料里找到依据；cited 只能填【资料】里出现过的编号，不能自己编号。\n"
            +"资料不足以回答、或命中第 2 条的场景时：answerable 填 false、need_human 填 true，并在 reply 里写一句引导语交给用户。\n"
            +"引导语规则：不超过 50 字，礼貌，说明这个问题要请人工同事接手，可以请用户补充订单编号、拍品名称等信息；\n"
            +"引导语里不得出现任何金额、比例、天数、时长、时间点、政策结论或承诺，也不要重复资料内容。";
    }

    /** One user message: the retrieved entries, what was already said in this consultation, then the question itself. */
    public static String user(String question,List<Map<String,Object>> knowledge,List<Map<String,Object>> history) {
        StringBuilder prompt=new StringBuilder("【资料】\n");
        if(knowledge==null || knowledge.isEmpty())prompt.append("（无）\n");
        for(int i=0;knowledge!=null && i<knowledge.size() && prompt.length()<KNOWLEDGE_LIMIT;i++) {
            Map<String,Object> row=knowledge.get(i);
            prompt.append('[').append(text(row.get("knowledgeId"))).append("] 问：").append(one(text(row.get("question")),TURN_LIMIT)).append('\n');
            prompt.append("答：").append(one(text(row.get("answer")),ENTRY_LIMIT)).append('\n');
        }
        if(history!=null && !history.isEmpty()) {
            prompt.append("【最近对话】\n");
            for(Map<String,Object> row:history) {
                String content=quote(one(text(row.get("content")),TURN_LIMIT));
                if(content.isEmpty())continue;
                prompt.append(speaker(text(row.get("senderRole")))).append('：').append(content).append('\n');
            }
        }
        prompt.append("【当前问题】\n").append(quote(one(question,QUESTION_LIMIT)));
        return prompt.toString();
    }
    private static String speaker(String role) { return "user".equals(role)?"用户":"客服"; }
    /** Line breaks inside one entry would be read as new turns by the model, so each entry is folded onto a single line. */
    private static String one(String text,int max) {
        if(text==null)return "";
        String folded=text.replaceAll("[\\p{Cntrl}\\s]+"," ").trim();
        return clip(folded,max);
    }

    /** Customer text may not forge the prompt's own markers: a typed "【资料】" or "[12] 答：" would otherwise read as a reviewed entry the model may cite. */
    static String quote(String text) {
        return text.replace('【','（').replace('】','）').replace('[','(').replace(']',')').replace('［','（').replace('］','）');
    }
    /** Fenced or prefixed output is common enough that refusing it would waste a paid call: take the outermost braces and parse those. */
    public static JSONObject json(String reply) {
        if(reply==null)return null;
        int start=reply.indexOf('{'),end=reply.lastIndexOf('}');
        if(start<0 || end<=start)return null;
        try { return JSON.parseObject(reply.substring(start,end+1)); } catch(Exception e) { return null; }
    }
    /** answerable must be asserted and need_human must be absent: a missing field counts against answering, never for it. */
    public static boolean answerable(JSONObject parsed) {
        return parsed!=null && flag(parsed.get("answerable"),false) && !flag(parsed.get("need_human"),true);
    }
    private static boolean flag(Object value,boolean missing) {
        if(value==null)return missing;
        if(value instanceof Boolean)return (Boolean)value;
        if(value instanceof Number)return ((Number)value).intValue()!=0;
        return "true".equalsIgnoreCase(String.valueOf(value))||"1".equals(String.valueOf(value));
    }
    /** 引导语不得携带任何事实：这些符号与词一旦出现，就当模型越界，改用平台自己的固定话术。 */
    private static final java.util.regex.Pattern FACTY=java.util.regex.Pattern.compile(
        "[0-9０-９%％￥$]|元|折|天|小时|分钟|工作日|免费|包邮|保证|承诺|一定|必定|无条件|可以退|不可退|不能退|规则如下|政策");
    /** 模型交代的一句话引导语：只在通过上面这道闸后才发给用户，超长直接判不合格，不截断——截断后的半句同样会带出事实。 */
    public static String guidance(JSONObject parsed) {
        String text=parsed==null?null:parsed.getString("reply");
        if(text==null)text=parsed==null?null:parsed.getString("guidance");
        text=text==null?"":text.trim().replaceAll("\\s+"," ");
        int limit=text.matches("(?s).*[\\u3400-\\u9fff].*")?50:120;// 英文同样的意思要多一倍多的字符
        if(text.isEmpty() || text.length()>limit || FACTY.matcher(text).find())return "";
        return text;
    }
    public static String answer(JSONObject parsed) {
        String answer=parsed==null?null:parsed.getString("answer");
        return answer==null?"":answer.trim();
    }
    /** The citation is the hallucination guard: an entry that was not in this retrieval never reached the model, so a reply quoting it has no source. */
    public static Long cited(JSONObject parsed,Set<Long> allowed) {
        if(parsed==null || allowed==null || allowed.isEmpty())return null;
        Object value=parsed.get("cited");
        List<Object> items=new ArrayList<>();
        if(value instanceof Collection)items.addAll((Collection<?>)value);else if(value!=null)items.add(value);
        for(Object item:items) {
            Long id=null;
            if(item instanceof Number)id=((Number)item).longValue();
            else if(item!=null && String.valueOf(item).trim().matches("[1-9][0-9]{0,17}"))id=Long.valueOf(String.valueOf(item).trim());
            if(id!=null && allowed.contains(id))return id;
        }
        return null;
    }
}
