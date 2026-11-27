package com.ruoyi.auction.service;

import java.util.*;
import java.util.concurrent.*;
import javax.annotation.PreDestroy;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.auction.mapper.SupportAiMapper;
import com.ruoyi.auction.mapper.SupportMapper;
import com.ruoyi.common.exception.ServiceException;

/**
 * AI reception for the support inbox: a queue row written inside send()'s transaction, a pool of its own that answers it, and a
 * write back that re-locks the conversation before it speaks. With the deployment switch closed this class touches no table at all,
 * so the support inbox behaves exactly as it did before the AI existed; with only the operations switch closed it reads its config
 * row, queues nothing, answers nothing, and still honours a takeover's cancel.
 *
 * The order of preference is fixed by the product: an entry the operations team reviewed and published answers on its own, the
 * model is only asked to phrase an answer out of entries that were retrieved for this very question, and anything left over goes
 * to a person. Nothing here ever answers from the model's own knowledge.
 */
@Service
public class SupportAiService {
    private static final Logger LOG=LoggerFactory.getLogger(SupportAiService.class);
    /** handoff_reason values. Short ASCII on purpose: the console groups the waiting queue by them. */
    static final String REASON_KEYWORD="keyword",REASON_UNSOLVED="unsolved",REASON_NO_KNOWLEDGE="no_knowledge",REASON_NO_ANSWER="no_answer",
        REASON_MODEL_OFF="model_off",REASON_MODEL_DOWN="model_down",REASON_MODEL_ERROR="model_error",REASON_BUDGET="budget",REASON_TIMEOUT="timeout";
    private static final String STATE_AI="ai",STATE_WAITING="waiting",ROLE_AI="ai",ROLE_ADMIN="admin",ROLE_USER="user";
    /** auc_user threads are the buyer side of the house; role_scope IN ('all','buyer') is what a customer may be told. */
    private static final String ROLE_SCOPE="buyer";
    private static final int WORKERS=2,BATCH=4,MAX_ATTEMPTS=3,RETRIEVE=5,HISTORY=12,HISTORY_SCAN=40,RETRY_SECONDS=15,UNSOLVED_LIMIT=2;
    /** STALE_MS matches the window the clients show "AI is replying" for: past it an answer is no longer worth posting, a person is. */
    private static final long CONFIG_TTL_MS=10000L,STALE_MS=120000L,ABANDON_MS=21600000L,OUTAGE_BASE_MS=10000L,OUTAGE_CAP_MS=120000L,WARN_EVERY_MS=60000L;
    /** 知识库里寒暄类条目的分类名。 */
    static final String SMALL_TALK="寒暄";
    /** 客套话里的常用字词，长的写在前面（正则按顺序尝试）。去掉它们后只剩不到两个字，这条消息就只是寒暄。
     *  「收到」在内而「没有」不在：「没有收到货」去掉后剩「没有货」，仍算真正的问题。 */
    private static final java.util.regex.Pattern COURTESY=java.util.regex.Pattern.compile(
        "谢谢|感谢|多谢|辛苦了|辛苦|麻烦了|麻烦|帮助|帮忙|早上好|上午好|中午好|下午好|晚上好|早安|晚安|你好|您好|哈喽|还在吗|在吗|在嘛|在不在|有人在吗|有人吗|有人|请问|好的|好滴|好吧|好嘞|知道了|明白了|明白|收到|了解|懂了"
        +"|再见|拜拜|没事了|没事|没有了|没别的了|没问题|不客气|客服|小姐姐|小哥哥|老师|服务|满意|不错|真好|很好|太好|挺好|非常|特别|真的"
        +"|你们|您们|thankyou|thanks|thank|goodmorning|goodafternoon|goodevening|goodnight|areyouthere|hello|okay|ok|hi|bye"
        +"|[嗨亲真太很你您我的了啊呀哈呢吧嘛哦噢嗯额哇啦咯吗好棒赞行]");
    /** 只是打招呼、道谢、应答，没有要办的事：这时才让寒暄条目回应，否则「好的作品在哪里找」会被「好的，知道了」抢答。 */
    static boolean smallTalkOnly(String question) {
        String text=SupportKnowledgeService.clean(question).replace(" ","").toLowerCase(java.util.Locale.ROOT);
        return !text.isEmpty() && COURTESY.matcher(text).replaceAll("").length()<=1;
    }
    /** Fixed social replies need neither a knowledge match nor a model. Require the WHOLE message to be social;
     *  a greeting followed by a business question must continue through retrieval and handoff checks. */
    static String smallTalkReply(String question) {
        String text=SupportKnowledgeService.clean(question).replace(" ","").toLowerCase(Locale.ROOT);
        boolean english=!text.matches(".*[\\u3400-\\u9fff].*");
        if(Arrays.asList("你是谁","你是机器人吗","你是ai吗","你能做什么","你会什么","whoareyou","areyouarobot","whatcanyoudo").contains(text))
            return english?"I'm the Hanyi Auctions AI Q&A assistant. I can help with buying, bidding, deposits and opening a shop. What would you like to know?"
                :"我是翰艺拍卖的 AI 问答助手，可以帮您了解购买、竞拍、保证金和入驻开店。您想先了解哪一项？";
        if(text.isEmpty() || !COURTESY.matcher(text).replaceAll("").isEmpty())return null;
        if(text.matches(".*(再见|拜拜|晚安|bye|goodnight).*"))
            return english?"Goodbye! You're welcome to come back with any questions.":"好的，回头见！有问题随时来问我。";
        if(text.matches(".*(谢谢|感谢|多谢|辛苦|thank).*"))
            return english?"You're welcome! I'm here if you need anything else.":"不客气，很高兴能帮到您。有其他问题也可以继续问我。";
        if(text.matches(".*(你好|您好|哈喽|嗨|早|上午好|中午好|下午好|晚上好|在吗|在嘛|在不在|有人|hello|hi|goodmorning|goodafternoon|goodevening|areyouthere).*"))
            return english?"Hello, I'm here! What would you like to know about buying, bidding or opening a shop?":"您好，我在的！想了解买作品、参加竞拍，还是入驻开店？您直接说就好。";
        if(text.matches(".*(好的|好滴|好吧|好嘞|知道|明白|收到|了解|懂了|没事|没有了|没别的了|没问题|okay|ok).*|[好嗯哦噢]+"))
            return english?"Okay. Take your time, and let me know if you have another question.":"好的，您先看看，需要帮忙时随时问我。";
        return null;
    }
    /** Said by the AI itself when it has nothing sourced to answer with. Deliberately carries no fact: it only sets the expectation and asks for detail. */
    static final String GUIDANCE_DEFAULT="这个问题我这边还没有可依据的资料，已经帮您转接人工同事。您可以先补充一下具体情况，例如订单编号或拍品名称。";
    static final String GUIDANCE_DEFAULT_EN="I don't have sourced information on this yet, so I've passed you to a colleague. Please add details such as your order number or the item name.";
    /** Questions written in English (Latin letters, no Chinese) get the English line; everything else the Chinese one. */
    static String guidanceFor(String question) {
        String text=question==null?"":question;
        return !text.matches("(?s).*[\\u3400-\\u9fff].*") && text.matches("(?s).*[A-Za-z].*")?GUIDANCE_DEFAULT_EN:GUIDANCE_DEFAULT;
    }
    /** A handoff the customer asked for, or one triggered by a keyword, needs no apology line: the notice below already explains it. */
    private static final String GUIDANCE_NONE="";
    private static final String HANDOFF_ASKED="已为您转接人工客服，工作人员会尽快回复。",HANDOFF_UNSURE="这个问题需要人工客服进一步确认，已为您转接，请稍候。";

    /** Deployment gate: false means no queue rows, no scheduler work and no reads of the AI tables, which may not even exist yet. */
    @Value("${auction.support.ai.enabled:false}") private boolean enabled;
    /** Retrieval is trusted enough to answer by itself above this score and this lead over the runner up. MATCH scores have no upper
     *  bound but run small, and searchLike pays a flat 1.0, so anything at or below 1.0 here would let a substring answer a customer. */
    @Value("${auction.support.ai.direct-score:2.0}") private double directScore=2.0;
    @Value("${auction.support.ai.direct-margin:0.5}") private double directMargin=0.5;
    @Autowired private SupportMapper mapper;
    @Autowired private SupportAiMapper aiMapper;
    // Both optional: a missing knowledge or model bean degrades this unit to "hand it to a person" instead of stopping the application.
    @Autowired(required=false) private SupportKnowledgeService knowledge;
    @Autowired(required=false) private ChatModelClient model;
    private TransactionTemplate tx;
    @Autowired public void transactions(PlatformTransactionManager manager) { tx=new TransactionTemplate(manager); }

    // Provider latency must never occupy the auction lifecycle scheduler, and two threads are the whole budget: the pool of 20 connections is shared with the shop.
    private final ExecutorService worker=Executors.newFixedThreadPool(WORKERS,r->{Thread t=new Thread(r,"support-ai");t.setDaemon(true);return t;});
    private final Semaphore slots=new Semaphore(WORKERS);
    private volatile Map<String,Object> config;
    private volatile long configAt,resumeAt,warnedAt;
    private volatile int outage;// consecutive infrastructure failures; drives the provider wide backoff

    /** Called inside send()'s transaction. One INSERT IGNORE and nothing else: a customer's message must never wait for, or fail because of, the AI. */
    public boolean enqueue(Long userId,Long messageId) {
        if(!available() || userId==null || messageId==null || messageId<=0)return false;
        try {
            aiMapper.enqueue(userId,messageId); // INSERT IGNORE also succeeds for an existing task.
            return true;
        } catch(Exception e) {
            warn("AI 问答任务入队失败",e);
            return false;
        }
    }
    /** A person took the thread, or closed it: drop everything still queued here, including the answer being generated right now
     *  (cancel clears its lease, so its finish() matches no row). Gated on the deployment switch only, because turning the
     *  operations switch off must not disarm the cancel path for tasks that were queued while it was on. */
    public void cancelFor(Long userId) {
        if(!enabled || userId==null)return;
        try { aiMapper.cancel(userId); } catch(Exception e) { warn("AI 问答任务作废失败",e); }
    }
    /** Deployment gate alone, a field read and no query: SupportService keeps its pre-AI statement sequence exactly when this is false. */
    public boolean deployed() { return enabled; }
    /** Both gates: the property is the deployment one (no key, no migration, no AI), the config row is the one operations can close from the console. */
    public boolean available() {
        if(!enabled)return false;
        Map<String,Object> row=config();
        return row!=null && truthy(row.get("enabled"));
    }

    /** What an open chat window needs. aiEnabled=false (either switch off, or the migration not applied) keeps clients on the pre-AI layout,
     *  so this reads the config row only when both gates are open and never exposes the keywords or the budget to customers. */
    public Map<String,Object> publicConfig() {
        Map<String,Object> result=new HashMap<>();boolean on=available();Map<String,Object> row=on?config():null;
        result.put("aiEnabled",on);result.put("welcome",blank(row,"welcome"));result.put("serviceHours",blank(row,"serviceHours"));
        return result;
    }
    /** Console view. With the deployment switch off the AI tables may not exist yet, so nothing is queried and the switches read as off. */
    public Map<String,Object> adminConfig() {
        Map<String,Object> result=new HashMap<>(),row=null;
        if(enabled) { configAt=0;row=config(); }
        result.put("deployed",enabled);result.put("modelAvailable",model!=null && model.available());
        // One line for the console: provider and model, or the configuration fault that stops the model from being used.
        String problem=model==null?null:model.problem();
        result.put("model",model==null?null:problem!=null?problem:model.provider()+" · "+(model.model()==null?"未设置":model.model()));
        result.put("enabled",row!=null && truthy(row.get("enabled")));result.put("welcome",blank(row,"welcome"));result.put("serviceHours",blank(row,"serviceHours"));
        result.put("handoffKeywords",blank(row,"handoffKeywords"));
        Object limit=row==null?null:row.get("dailyTokenLimit");result.put("dailyTokenLimit",limit instanceof Number?((Number)limit).longValue():0L);
        return result;
    }
    /** Writes only the fields sent. The cache is dropped so the queue and every client pick the change up on their next read instead of ten seconds later. */
    public Map<String,Object> saveConfig(Map<String,Object> body) {
        if(!enabled)throw new ServiceException("AI 问答尚未部署：请先在服务器开启 auction.support.ai.enabled 并执行迁移脚本");
        if(body==null)throw new ServiceException("请提交要修改的设置");
        Map<String,Object> row=new HashMap<>();
        if(body.containsKey("enabled"))row.put("enabled",truthy(body.get("enabled"))?1:0);
        if(body.containsKey("welcome"))row.put("welcome",bounded(body.get("welcome"),500,"欢迎语"));
        if(body.containsKey("serviceHours"))row.put("serviceHours",bounded(body.get("serviceHours"),100,"人工服务时间"));
        if(body.containsKey("handoffKeywords"))row.put("handoffKeywords",bounded(body.get("handoffKeywords"),4000,"转人工关键词"));
        if(body.containsKey("dailyTokenLimit")) {
            long limit;
            try { limit=Long.parseLong(String.valueOf(body.get("dailyTokenLimit")).trim()); } catch(NumberFormatException e) { throw new ServiceException("每日 Token 上限须为整数，0 表示不限"); }
            if(limit<0 || limit>Integer.MAX_VALUE)throw new ServiceException("每日 Token 上限须在 0～2147483647 之间，0 表示不限");
            row.put("dailyTokenLimit",(int)limit);
        }
        if(row.isEmpty())throw new ServiceException("请提交要修改的设置");
        aiMapper.ensureConfig();aiMapper.updateConfig(row);configAt=0;
        return adminConfig();
    }
    /** One row per calendar day, newest first, zero-filled so the console table never has gaps. "handoff" counts the AI's own transfers only. */
    public Map<String,Object> usage(Integer days) {
        int span=days==null?7:Math.max(1,Math.min(30,days));
        Map<String,Map<String,Object>> byDay=new LinkedHashMap<>();
        java.time.LocalDate today=java.time.LocalDate.now();
        for(int i=0;i<span;i++) {
            String day=today.minusDays(i).toString();Map<String,Object> row=new LinkedHashMap<>();row.put("day",day);
            for(String key:new String[]{"total","knowledge","model","handoff","failed","promptTokens","completionTokens"})row.put(key,0L);
            byDay.put(day,row);
        }
        if(enabled) {
            for(Map<String,Object> row:aiMapper.usageByDay(span)) {
                Map<String,Object> target=byDay.get(String.valueOf(row.get("day")));if(target==null)continue;
                for(String key:new String[]{"total","knowledge","model","failed","promptTokens","completionTokens"})target.put(key,count(row.get(key)));
            }
            for(Map<String,Object> row:aiMapper.handoffsByDay(span)) {
                Map<String,Object> target=byDay.get(String.valueOf(row.get("day")));if(target!=null)target.put("handoff",count(row.get("handoff")));
            }
        }
        Map<String,Object> result=new HashMap<>();result.put("days",new ArrayList<>(byDay.values()));return result;
    }
    private static String blank(Map<String,Object> row,String key) { Object value=row==null?null:row.get(key);return value==null?"":String.valueOf(value); }
    private static long count(Object value) { return value instanceof Number?((Number)value).longValue():0L; }
    private static String bounded(Object value,int max,String label) {
        String text=value==null?"":String.valueOf(value).trim();
        if(text.length()>max)throw new ServiceException(label+"不能超过 "+max+" 个字符");
        return text;
    }

    @Scheduled(fixedDelay=3000,initialDelay=20000)
    public void schedule() {
        // No provider backoff here: a model outage must not stall the answers the knowledge base gives on its own. It is applied right before the call instead.
        if(!enabled)return;
        for(int i=0;i<WORKERS;i++) {
            if(!slots.tryAcquire())return;
            try { worker.execute(()->{try{sweep();}catch(Exception e){LOG.warn("AI 问答队列扫描失败 ({}): {}",e.getClass().getSimpleName(),e.getMessage());}finally{slots.release();}}); }
            catch(RejectedExecutionException e) { slots.release();return; }
        }
    }
    void sweep() {
        if(!enabled)return;// a pass already on the pool when the switch closed must not read the AI tables either
        Map<String,Object> config=config();
        // Operations switch closed: leave the rows exactly where they are. They resume when it opens, and whatever aged out by then is handed to a person rather than answered late.
        if(config==null || !truthy(config.get("enabled")))return;
        for(Map<String,Object> task:aiMapper.pending(BATCH)) {
            try { handle(task,config); }
            catch(Exception e) { LOG.warn("AI 问答任务处理失败 ({}): {}",e.getClass().getSimpleName(),e.getMessage()); }
        }
    }

    private void handle(Map<String,Object> task,Map<String,Object> config) {
        long taskId=number(task.get("taskId")),userId=number(task.get("userId")),messageId=number(task.get("messageId")),age=age(task.get("createdAt"));
        int version=(int)number(task.get("stateVersion"));String lease=UUID.randomUUID().toString();
        // Closed without any work: an agent's own message, a thread that already left AI reception, or a task so old the consultation is history.
        if(!ROLE_USER.equals(text(task.get("senderRole"))) || !STATE_AI.equals(text(task.get("state"))) || age>ABANDON_MS) {
            if(aiMapper.claim(taskId,lease)==1)aiMapper.skip(taskId,lease);return;
        }
        if(aiMapper.claim(taskId,lease)!=1)return;// the other worker read the same batch and won this row
        boolean last=number(task.get("attempts"))+1>=MAX_ATTEMPTS;
        Answer answer;
        try {
            if(age>STALE_MS) {
                log(userId,messageId,"skipped",0,0,0,"task aged out after "+(age/1000)+"s");answer=Answer.human(REASON_TIMEOUT,GUIDANCE_NONE);
            } else answer=decide(task,config,userId,messageId);
        } catch(Exception e) {
            boolean backoff=e instanceof Backoff,retryable=e instanceof ChatModelClient.ModelException && ((ChatModelClient.ModelException)e).retryable;
            if(!backoff) {
                ChatModelClient.ModelException billed=e instanceof ChatModelClient.ModelException?(ChatModelClient.ModelException)e:null;
                log(userId,messageId,"failed",billed==null?0:billed.promptTokens,billed==null?0:billed.completionTokens,0,e.getClass().getSimpleName()+": "+e.getMessage());
                LOG.warn("AI 问答回复生成失败 (retryable={}, {}): {}",retryable,e.getClass().getSimpleName(),e.getMessage());
                // The endpoint is down, not the question: back the provider off so the queued questions stop replaying the same failure.
                if(retryable) { outage++;resumeAt=System.currentTimeMillis()+Math.min(OUTAGE_BASE_MS<<Math.min(outage-1,4),OUTAGE_CAP_MS); }
            }
            // Attempts left: hand the row back and let it come due. On the last one the customer has waited long enough for a person.
            if(retryable && !last) { aiMapper.fail(taskId,lease,RETRY_SECONDS);return; }
            if(backoff)log(userId,messageId,"skipped",0,0,0,"provider still backing off on the last attempt");
            answer=Answer.human(retryable?REASON_MODEL_DOWN:REASON_MODEL_ERROR,GUIDANCE_NONE);// 模型不通是我们的故障，不该对用户说「没有资料」
        }
        boolean written=answer.reason==null?write(taskId,lease,userId,messageId,version,answer):handoff(taskId,lease,userId,messageId,version,answer.reason,answer.guidance);
        // Either way this task is over: a write back that lost its race must not be replayed, because by then a person is talking.
        if(written && answer.reason==null)aiMapper.finish(taskId,lease);else aiMapper.skip(taskId,lease);
    }

    /** Knowledge first, the model only to phrase what was retrieved, a person for everything else. Every branch writes its own log row. */
    private Answer decide(Map<String,Object> task,Map<String,Object> config,long userId,long messageId) throws Exception {
        String question=text(task.get("content"));
        if(question==null || question.trim().isEmpty())return Answer.human(REASON_NO_ANSWER,GUIDANCE_NONE);
        if(SupportAiText.hits(question,text(config.get("handoffKeywords")))) {
            log(userId,messageId,"skipped",0,0,0,"handoff keyword matched");return Answer.human(REASON_KEYWORD,GUIDANCE_NONE);
        }
        List<Map<String,Object>> rows=mapper.historySince(userId,Math.max(number(task.get("sessionStartId")),0L),HISTORY_SCAN);
        // Two answers the customer marked "not solved" in one consultation is the cheapest and most reliable unsolved signal there is; a third attempt adds nothing.
        if(unsolved(rows)>=UNSOLVED_LIMIT) { log(userId,messageId,"skipped",0,0,0,"unsolved feedback twice");return Answer.human(REASON_UNSOLVED,GUIDANCE_NONE); }
        String social=smallTalkReply(question);
        if(social!=null) { log(userId,messageId,"knowledge",0,0,0,"platform social reply");return Answer.reply(social,null); }
        List<Map<String,Object>> hits=knowledge==null?new ArrayList<Map<String,Object>>():knowledge.search(question,ROLE_SCOPE,RETRIEVE);
        // 寒暄条目（谢谢、好的、再见、你好）只回应纯客套话，不能抢真正的问题：「好的作品在哪里找」里有实际内容，寒暄命中剔掉。
        // 反过来「谢谢你们的帮助，辛苦了」是纯道谢：保留寒暄命中，别让字面沾边的业务条目（入驻开店）抢答。
        if(!smallTalkOnly(question))hits.removeIf(hit->SMALL_TALK.equals(hit.get("category")));
        double top=score(hits,0),margin=top-score(hits,1);
        if(top>=directScore && margin>=directMargin) {
            Map<String,Object> best=hits.get(0);String reviewed=text(best.get("answer"));
            if(reviewed!=null && !reviewed.trim().isEmpty()) {
                // No model call at all: this is the path that keeps the whole feature working before a key exists.
                log(userId,messageId,"knowledge",0,0,0,"score="+round(top)+" margin="+round(margin)+" knowledgeId="+best.get("knowledgeId"));
                return Answer.reply(SupportAiText.clip(reviewed.trim(),SupportAiText.MESSAGE_LIMIT),id(best.get("knowledgeId")));
            }
        }
        if(model==null || !model.available()) { log(userId,messageId,"skipped",0,0,0,"model unavailable, top score="+round(top));return Answer.human(REASON_MODEL_OFF,guidanceFor(question)); }// 没有模型同样是「我答不了」，客户该听到一句话
        // Nothing was retrieved, so no citation could ever be valid: the model would be asked a question it is forbidden to answer.
        // The customer still hears one sentence rather than a bare transfer notice, and it costs no tokens.
        if(hits.isEmpty()) { log(userId,messageId,"skipped",0,0,0,"no knowledge match");return Answer.human(REASON_NO_KNOWLEDGE,guidanceFor(question)); }
        long limit=number(config.get("dailyTokenLimit"));
        if(limit>0 && aiMapper.usedTokensToday()>=limit) { log(userId,messageId,"skipped",0,0,0,"daily token limit "+limit+" reached");return Answer.human(REASON_BUDGET,GUIDANCE_NONE); }
        if(System.currentTimeMillis()<resumeAt)throw new Backoff();
        long started=System.currentTimeMillis();
        ChatModelClient.Usage usage=model.call(SupportAiText.system(),SupportAiText.user(question,hits,recent(rows,messageId)));
        int elapsed=(int)Math.min(Integer.MAX_VALUE,System.currentTimeMillis()-started);outage=0;
        JSONObject parsed=SupportAiText.json(usage.text);
        if(parsed==null) {
            log(userId,messageId,"failed",usage.promptTokens,usage.completionTokens,elapsed,"model returned no JSON object");return Answer.human(REASON_MODEL_ERROR,guidanceFor(question));
        }
        String answer=SupportAiText.answer(parsed);Long cited=SupportAiText.cited(parsed,ids(hits));
        if(!SupportAiText.answerable(parsed) || answer.isEmpty() || cited==null) {
            // A citation outside this retrieval is the hallucination guard: unsourced text is treated as no answer, never posted.
            String guidance=SupportAiText.guidance(parsed);
            log(userId,messageId,"ok",usage.promptTokens,usage.completionTokens,elapsed,"declined: answerable="+parsed.get("answerable")+" need_human="+parsed.get("need_human")+" cited="+parsed.get("cited")+" guidance="+(guidance.isEmpty()?"default":"model"));
            return Answer.human(REASON_NO_ANSWER,guidance.isEmpty()?guidanceFor(question):guidance);// 闸没放行就用平台自己的话术，不能让客户听不到任何回应
        }
        log(userId,messageId,"ok",usage.promptTokens,usage.completionTokens,elapsed,"knowledgeId="+cited);
        return Answer.reply(SupportAiText.clip(answer,SupportAiText.MESSAGE_LIMIT),cited);
    }

    /** Re-lock, re-check, then speak: still AI served, the version the task was read with, the lease still ours, and this question not already answered.
     *  Any of them failing drops the answer. The lease is read under the thread lock, which every cancelFor() caller holds too, so a cancel either lands first or waits. */
    private boolean write(long taskId,String lease,long userId,long messageId,int version,Answer answer) {
        return Boolean.TRUE.equals(tx.execute(status->{
            if(!current(taskId,lease,userId,version))return Boolean.FALSE;
            String key="ai-"+messageId;// the existing (user_id,sender_role,client_key) unique index is the deduplication, no new column needed
            if(mapper.findMessage(userId,ROLE_AI,key,true)!=null)return Boolean.FALSE;
            Map<String,Object> row=new HashMap<>();
            row.put("userId",userId);row.put("role",ROLE_AI);row.put("operator",null);row.put("key",key);row.put("content",answer.text);
            row.put("source","ai");row.put("replyTo",messageId);row.put("knowledgeId",answer.knowledgeId);
            mapper.insertMessage(row);mapper.updateLast(userId,number(row.get("messageId")));
            return Boolean.TRUE;
        }));
    }
    /** The thread goes to the waiting queue and the customer is told so in the transcript, both under the same row lock. */
    private boolean handoff(long taskId,String lease,long userId,long messageId,int version,String reason,String guidance) {
        return Boolean.TRUE.equals(tx.execute(status->{
            if(!current(taskId,lease,userId,version))return Boolean.FALSE;
            if(mapper.updateState(userId,STATE_WAITING,Integer.valueOf(version),reason,null)!=1)return Boolean.FALSE;
            // The AI speaks first when it has a line to say, so the customer sees an answer-shaped reply instead of only a transfer notice.
            // It is written as an AI message: labelled 人工智能生成 by all clients, rated like any other AI round, and deduplicated by the same key scheme.
            if(guidance!=null && !guidance.trim().isEmpty()) {
                String said="ai-"+messageId;
                if(mapper.findMessage(userId,ROLE_AI,said,true)==null) {
                    Map<String,Object> line=new HashMap<>();
                    line.put("userId",userId);line.put("role",ROLE_AI);line.put("operator",null);line.put("key",said);
                    line.put("content",SupportAiText.clip(guidance.trim(),SupportAiText.MESSAGE_LIMIT));line.put("source","ai");line.put("replyTo",messageId);line.put("knowledgeId",null);
                    mapper.insertMessage(line);mapper.updateLast(userId,number(line.get("messageId")));
                }
            }
            String key="ai-handoff-"+messageId;
            // source='system' is what tells the three clients to render a status line instead of an agent's words; sender_role stays 'admin'
            // so this notice is not counted as an AI round and cannot be rated.
            if(mapper.findMessage(userId,ROLE_ADMIN,key,true)==null) {
                Map<String,Object> row=new HashMap<>();
                row.put("userId",userId);row.put("role",ROLE_ADMIN);row.put("operator","system");row.put("key",key);
                row.put("content",SupportAiText.clip(notice(reason),SupportAiText.MESSAGE_LIMIT));row.put("source","system");row.put("replyTo",messageId);
                mapper.insertMessage(row);mapper.updateLast(userId,number(row.get("messageId")));
            }
            return Boolean.TRUE;
        }));
    }
    /** Thread row locked first, then: still AI served, same state_version as when the task was read, and the task still leased to this worker
     *  (an agent reply cancels without bumping the version when nothing else changes, and an expired lease may have been re-claimed elsewhere). */
    private boolean current(long taskId,String lease,long userId,int version) {
        Map<String,Object> thread=mapper.lockThreadState(userId);
        if(thread==null || !STATE_AI.equals(text(thread.get("state"))) || number(thread.get("stateVersion"))!=version)return false;
        return aiMapper.leased(taskId,lease)==1;
    }
    /** Asking for a person, or naming a sensitive matter, is answered as a transfer; everything else admits the AI could not be sure. */
    private String notice(String reason) {
        String text=REASON_KEYWORD.equals(reason)?HANDOFF_ASKED:HANDOFF_UNSURE;
        Map<String,Object> config=this.config;String hours=config==null?null:text(config.get("serviceHours"));
        return hours==null || hours.trim().isEmpty()?text:text+"（人工服务时间："+hours.trim()+"）";
    }

    /** One row per turn, whether a model was called or not: result='knowledge' is the evidence that the reviewed answer, not a model, spoke. */
    private void log(long userId,long messageId,String result,int prompt,int completion,int elapsed,String note) {
        try {
            Map<String,Object> row=new HashMap<>();
            row.put("userId",userId);row.put("messageId",messageId);
            row.put("provider",model==null?null:model.provider());row.put("model",model==null?null:model.model());
            row.put("promptTokens",prompt);row.put("completionTokens",completion);row.put("elapsedMs",elapsed);
            row.put("result",result);row.put("note",SupportAiText.clip(note,SupportAiText.NOTE_LIMIT));
            aiMapper.insertLog(row);
        } catch(Exception e) { warn("AI 问答日志写入失败",e); }
    }
    /** Cached for ten seconds: available() is on the polling path of every open client, and a failed read (migration not applied yet) must not be retried per request either. */
    private Map<String,Object> config() {
        long now=System.currentTimeMillis();
        if(now-configAt<CONFIG_TTL_MS)return config;
        configAt=now;
        try {
            Map<String,Object> row=aiMapper.config();
            if(row==null) { aiMapper.ensureConfig();row=aiMapper.config(); }
            config=row;
        } catch(Exception e) { config=null;warn("AI 问答配置读取失败",e); }
        return config;
    }
    private void warn(String what,Exception e) {
        long now=System.currentTimeMillis();
        if(now-warnedAt<WARN_EVERY_MS)return;
        warnedAt=now;LOG.warn("{} ({}): {}",what,e.getClass().getSimpleName(),e.getMessage());
    }
    @PreDestroy public void stop() { worker.shutdownNow(); }

    /** Raised instead of a call while the provider backs off: the task spends one attempt and no request, then comes due again or goes to a person. */
    private static final class Backoff extends ChatModelClient.ModelException {
        private static final long serialVersionUID=1L;
        Backoff() { super("provider backing off",true,0); }
    }
    /** Either a reply to post or a reason to hand the thread over; never both. */
    private static final class Answer {
        final String text;final Long knowledgeId;final String reason;
        /** One short, fact free line the AI says before a person takes over, so a handoff is not silence. Never empty for a handoff. */
        final String guidance;
        private Answer(String text,Long knowledgeId,String reason,String guidance) { this.text=text;this.knowledgeId=knowledgeId;this.reason=reason;this.guidance=guidance; }
        static Answer reply(String text,Long knowledgeId) { return new Answer(text,knowledgeId,null,null); }
        static Answer human(String reason) { return new Answer(null,null,reason,GUIDANCE_DEFAULT); }
        /** guidance is taken exactly as given: GUIDANCE_NONE means this kind of handoff explains itself and the AI stays quiet. */
        static Answer human(String reason,String guidance) { return new Answer(null,null,reason,guidance==null?null:guidance.trim()); }
    }
    /** The tail of this consultation, without the message being answered: enough context for a follow up question, short enough to stay cheap. */
    private static List<Map<String,Object>> recent(List<Map<String,Object>> rows,long messageId) {
        List<Map<String,Object>> result=new ArrayList<>();
        for(Map<String,Object> row:rows)if(number(row.get("messageId"))!=messageId)result.add(row);
        return result.size()>HISTORY?new ArrayList<>(result.subList(result.size()-HISTORY,result.size())):result;
    }
    private static int unsolved(List<Map<String,Object>> rows) {
        int count=0;for(Map<String,Object> row:rows)if("unsolved".equals(row.get("feedback")))count++;return count;
    }
    private static Set<Long> ids(List<Map<String,Object>> hits) {
        Set<Long> result=new HashSet<>();for(Map<String,Object> row:hits){Long id=id(row.get("knowledgeId"));if(id!=null)result.add(id);}return result;
    }
    private static double score(List<Map<String,Object>> hits,int index) {
        if(hits==null || index>=hits.size())return 0;
        Object value=hits.get(index).get("score");return value instanceof Number?((Number)value).doubleValue():0;
    }
    private static double round(double value) { return Math.round(value*100)/100.0; }
    private static Long id(Object value) { return value instanceof Number?Long.valueOf(((Number)value).longValue()):null; }
    private static String text(Object value) { return value==null?null:String.valueOf(value); }
    private static long number(Object value) { return value instanceof Number?((Number)value).longValue():0L; }
    private static boolean truthy(Object value) {
        if(value instanceof Boolean)return (Boolean)value;
        if(value instanceof Number)return ((Number)value).intValue()!=0;
        return "1".equals(String.valueOf(value))||"true".equalsIgnoreCase(String.valueOf(value));
    }
    /** MySQL DATETIME arrives as LocalDateTime on this driver. A negative age (clock skew between the database and this JVM) is read as brand new, never as expired. */
    private static long age(Object createdAt) {
        long at=0;
        if(createdAt instanceof Date)at=((Date)createdAt).getTime();
        else if(createdAt instanceof java.time.LocalDateTime)at=java.sql.Timestamp.valueOf((java.time.LocalDateTime)createdAt).getTime();
        return at<=0?0:Math.max(0,System.currentTimeMillis()-at);
    }
}
