package com.ruoyi.auction.service;

import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.ruoyi.auction.mapper.SupportMapper;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.common.exception.ServiceException;

@Service
public class SupportService {
    /** Parked on handoff_reason when an agent closes a case: the state is already back to 'ai', but the consultation boundary waits for the customer's next message. */
    private static final String RESOLVED="resolved";
    /** Past this an unanswered question is no longer reported as pending: the queue gives up after three attempts, and a stuck "AI is replying" only lies to the UI. */
    private static final long PENDING_WINDOW_MS=120000L;
    private static final Set<String> STATES=new HashSet<>(Arrays.asList("ai","waiting","human"));
    @Autowired private SupportMapper mapper;
    @Autowired private AuctionMapper auctionMapper;
    @Autowired private WechatStaffNotices staffNotices;
    // Lazy: with the switch off the AI side is asked one field (deployed()) and nothing else, and the proxy keeps the wiring acyclic if that unit injects this service back.
    @Autowired @Lazy private SupportAiService ai;

    public List<Map<String,Object>> threads(String keyword,String state) {
        if(keyword!=null && keyword.length()>100) throw new ServiceException("搜索内容过长");
        // Switch off: the pre-AI statement, and the state filter is ignored rather than validated, like any unknown parameter was before.
        boolean on=ai.deployed();return mapper.threads(keyword,on?filter(state):null,on);
    }
    public Map<String,Object> messages(Long userId,Long afterId,Long beforeId) {
        if((afterId!=null && afterId<0)||(beforeId!=null && beforeId<=0)||(afterId!=null&&beforeId!=null)) throw new ServiceException("消息分页参数无效");
        boolean on=ai.deployed();List<Map<String,Object>> rows=mapper.messages(userId,afterId,beforeId,on);
        boolean more=rows.size()>50;
        if(more) rows=new ArrayList<>(rows.subList(0,50));
        if(afterId==null) Collections.reverse(rows);
        Map<String,Object> result=new HashMap<>();result.put("messages",rows);result.put("hasMore",more);
        // Returned with the switch off as well ('ai' / false), so no client needs a second code path for "is there an AI at all".
        // Switch off costs no extra query: the constant answer a thread without an AI would give anyway.
        Map<String,Object> thread=on?mapper.thread(userId):null;Integer version=version(thread);
        result.put("state",state(thread));result.put("stateVersion",version==null?Integer.valueOf(0):version);result.put("aiPending",awaitingAi(userId,thread));
        return result;
    }
    /** An agent's conversation that has gone quiet this long is over: the customer's next message opens a new consultation served by the AI again.
     *  Without it a thread taken over once stays with people forever unless someone remembers to press 结束处理. 0 turns the release off.
     *  Six hours, not one: a customer answering the agent's own question (an order number, a photo) usually does so within hours, and that
     *  reply must reach the agent, not the AI. A return visit the next day is a new consultation. */
    @org.springframework.beans.factory.annotation.Value("${auction.support.ai.human-idle-minutes:360}") private int humanIdleMinutes=360;
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> send(Long userId,String role,String operator,Map<String,Object> body) {
        if(userId==null || auctionMapper.selectUserById(userId)==null) throw new ServiceException("客户不存在");
        String content=body.get("content") instanceof String ? ((String)body.get("content")).trim() : "";
        String key=body.get("clientMessageId") instanceof String ? (String)body.get("clientMessageId") : "";
        if(content.isEmpty() || content.length()>2000) throw new ServiceException("请输入 1～2000 字的消息");
        if(!key.matches("[A-Za-z0-9_-]{8,64}")) throw new ServiceException("消息标识无效，请刷新后重试");
        // Lock one conversation before assigning IDs so concurrent sends are ordered and retries are safe.
        // Same lock, more columns: a plain read would answer from this transaction's snapshot and could miss a takeover committed while we waited for the row.
        // Switch off: the legacy lock and no state read at all, so the statements run are exactly the pre-AI ones.
        boolean on=ai.deployed();mapper.ensureThread(userId);Map<String,Object> thread=on?mapper.lockThreadState(userId):mapper.lockThread(userId);
        // A locking read sees a retry committed while this transaction waited, even under REPEATABLE READ.
        Map<String,Object> existing=mapper.findMessage(userId,role,key,on);
        if(existing!=null) {
            if(!content.equals(existing.get("content"))) throw new ServiceException("消息已发送，请为新消息重新提交");
            return existing;// a retry moves no state and queues no second AI task
        }
        Map<String,Object> row=new HashMap<>();row.put("userId",userId);row.put("role",role);row.put("operator",operator);row.put("key",key);row.put("content",content);
        mapper.insertMessage(row);long messageId=((Number)row.get("messageId")).longValue();mapper.updateLast(userId,messageId);
        if(!on) {
            if("user".equals(role)) staffNotices.queueUnreadInquiry(userId);
            return mapper.findMessage(userId,role,key,false);
        }
        String state=state(thread);
        if("user".equals(role)) {
            if("human".equals(state) && idle(thread.get("updatedAt"),thread.get("stateChangedAt")) && agentSpokeLast(userId,thread)) {
                // The agent's consultation went quiet (both clocks were read under the lock, before this message moved updated_at): archive it the
                // way 结束处理 would and let this message open the next one with the AI. Left alone: a 'waiting' thread (that customer asked for a
                // person), a fresh takeover (state_changed_at restarts the clock), and a thread whose last word is the customer's (the agent owes a reply).
                mapper.startSession(userId,messageId);
                mapper.updateState(userId,"ai",version(thread),null,null);
                state="ai";
            } else {
            // "Case closed" only put the state back; this message is what opens the next consultation, and the closed transcript stops feeding the prompt here.
            boolean opened="ai".equals(state) && RESOLVED.equals(thread.get("handoffReason"));
            if(opened || number(thread.get("sessionStartId"))<=0) mapper.startSession(userId,messageId);
            if(opened) mapper.updateState(userId,state,version(thread),null,(String)thread.get("assignee"));
            }
            // One row in the queue table and nothing else: the model runs on the AI unit's own pool, after this transaction has committed.
            boolean queuedForAi="ai".equals(state) && ai.enqueue(userId,messageId);
            if("waiting".equals(state)) staffNotices.queueWaitingInquiry(userId,messageId);
            else if(!queuedForAi) staffNotices.queueUnreadInquiry(userId);
        } else if("admin".equals(role)) {
            ai.cancelFor(userId);// an agent is speaking; a half generated answer must not land next to theirs
            // An agent who speaks owns the thread: from 'waiting' so the queue empties, and from 'ai' so the customer's follow up is not answered by the AI
            // in the middle of the agent's conversation. The version bump also fails any write back already in flight.
            if(!"human".equals(state)) mapper.updateState(userId,"human",version(thread),(String)thread.get("handoffReason"),operator);
        }
        return mapper.findMessage(userId,role,key,true);
    }
    /** Idle means quiet since the later of the last message and the last state change (a takeover restarts the clock).
     *  The columns arrive as java.util.Date/Timestamp or LocalDateTime depending on the driver; anything unreadable counts as active, never as idle. */
    private boolean idle(Object updatedAt,Object stateChangedAt) {
        if(humanIdleMinutes<=0)return false;
        long last=Math.max(millis(updatedAt),millis(stateChangedAt));
        return last>0 && System.currentTimeMillis()-last>=humanIdleMinutes*60000L;
    }
    /** The message before this one is an agent's own words (not a system notice, not the customer's): the agent had nothing left to say. */
    private boolean agentSpokeLast(Long userId,Map<String,Object> thread) {
        long previous=number(thread.get("lastMessageId"));
        if(previous<=0)return false;
        List<Map<String,Object>> rows=mapper.historySince(userId,previous,1);
        if(rows==null || rows.isEmpty())return false;
        Map<String,Object> last=rows.get(0);
        return number(last.get("messageId"))==previous && "admin".equals(last.get("senderRole")) && !"system".equals(last.get("source"));
    }
    @Transactional(rollbackFor=Exception.class)
    public void read(Long userId,String role,Long messageId) {
        if(messageId==null||messageId<=0) throw new ServiceException("消息标识无效");
        Map<String,Object> thread="admin".equals(role)?mapper.lockThread(userId):null;
        int updated=mapper.markRead(userId,role,messageId);
        if(updated!=0 && thread!=null && number(thread.get("adminReadId"))<messageId && messageId<number(thread.get("lastMessageId"))) {
            staffNotices.advanceUnreadInquiry(userId,number(thread.get("adminReadId")),messageId);
        }
    }
    /** Customer asked for a person. Only an AI served thread has anywhere to go; a second tap while queued or already taken over just reads the state back. */
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> handoff(Long userId,Map<String,Object> body) {
        deployed();
        Map<String,Object> thread=userId==null?null:mapper.lockThreadState(userId);
        // A thread without messages never appears in the console list (it joins on last_message_id), so a transfer there would queue for nobody.
        if(thread==null || number(thread.get("lastMessageId"))<=0) throw new ServiceException("请先发送您的问题，再转人工");
        if("ai".equals(state(thread))) {
            ai.cancelFor(userId);
            mapper.updateState(userId,"waiting",version(thread),reason(body==null?null:body.get("reason")),null);
        }
        return status(userId);
    }
    /** Agent takes the thread. Forced on purpose: the version bump is what makes an in flight AI answer fail its write back, cancelFor then drops the task itself. */
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> takeover(Long userId,String operator) {
        return takeover(userId,operator,null);
    }
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> takeover(Long userId,String operator,Integer expectedVersion) {
        deployed();
        Map<String,Object> thread=locked(userId);
        checkVersion(thread,expectedVersion);
        ai.cancelFor(userId);
        mapper.updateState(userId,"human",null,(String)thread.get("handoffReason"),operator);// the customer's reason survives the takeover, the console still shows why
        return status(userId);
    }
    /** Agent closes the case: AI serves again, but session_start_id stays where it is, so the finished consultation is not replayed into the next one. */
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> resolve(Long userId) {
        return resolve(userId,null);
    }
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> resolve(Long userId,Integer expectedVersion) {
        deployed();
        checkVersion(locked(userId),expectedVersion);
        ai.cancelFor(userId);
        mapper.updateState(userId,"ai",null,RESOLVED,null);
        return status(userId);
    }
    /** Rated by customer as well as by message, so a rating can never reach another customer's thread. What an "unsolved" then triggers is the AI unit's rule, not a transfer by itself. */
    public void feedback(Long userId,Map<String,Object> body) {
        deployed();
        Object id=body==null?null:body.get("messageId");
        long messageId=id instanceof Number?((Number)id).longValue():(id instanceof String && ((String)id).matches("[1-9][0-9]{0,17}")?Long.parseLong((String)id):0L);
        String value=body!=null && body.get("value") instanceof String?(String)body.get("value"):"";
        if(messageId<=0) throw new ServiceException("消息标识无效");
        if(!"solved".equals(value) && !"unsolved".equals(value)) throw new ServiceException("评价内容无效");
        if(mapper.markFeedback(userId,messageId,value)==0) throw new ServiceException("该消息不支持评价");
    }
    /** Switch off: the four AI era endpoints refuse before any statement, so a closed switch cannot park a thread in a state nobody serves (or hit unmigrated columns). */
    private void deployed() { if(!ai.deployed()) throw new ServiceException("AI 问答未开启"); }
    private static void checkVersion(Map<String,Object> thread,Integer expected) {
        if(expected!=null && !expected.equals(version(thread))) throw new ServiceException("会话状态已变更，请核对后重试");
    }
    private Map<String,Object> locked(Long userId) {
        Map<String,Object> thread=userId==null?null:mapper.lockThreadState(userId);
        if(thread==null) throw new ServiceException("会话不存在");
        return thread;
    }
    /** The state after the change, read back inside the same transaction so the caller renders it without a second round trip. */
    private Map<String,Object> status(Long userId) {
        Map<String,Object> thread=mapper.thread(userId);Integer version=version(thread);Map<String,Object> result=new HashMap<>();
        result.put("state",state(thread));result.put("stateVersion",version==null?Integer.valueOf(0):version);
        result.put("handoffReason",thread==null?null:thread.get("handoffReason"));result.put("assignee",thread==null?null:thread.get("assignee"));
        return result;
    }
    /** Still owing the customer an AI answer: AI served thread, the last word is theirs, and it is recent enough that an answer is still worth waiting for.
     *  Read off the thread rather than the queue table, so a closed switch costs one boolean and no query. */
    private boolean awaitingAi(Long userId,Map<String,Object> thread) {
        if(thread==null || !"ai".equals(state(thread)) || !ai.available()) return false;
        long last=number(thread.get("lastMessageId"));if(last<=0) return false;
        List<Map<String,Object>> tail=mapper.historySince(userId,last,1);
        if(tail.isEmpty() || !"user".equals(tail.get(0).get("senderRole"))) return false;
        long at=millis(tail.get(0).get("createdAt"));
        return at<=0 || System.currentTimeMillis()-at<PENDING_WINDOW_MS;
    }
    private static String state(Map<String,Object> thread) {
        Object value=thread==null?null:thread.get("state");
        return value instanceof String && STATES.contains(value)?(String)value:"ai";
    }
    /** null means "force the update", which is exactly what a takeover needs; a read under the row lock passes the version it saw. */
    private static Integer version(Map<String,Object> thread) {
        Object value=thread==null?null:thread.get("stateVersion");
        return value instanceof Number?Integer.valueOf(((Number)value).intValue()):null;
    }
    private static long number(Object value) { return value instanceof Number?((Number)value).longValue():0L; }
    /** MySQL DATETIME maps to LocalDateTime on this driver, not always java.util.Date. */
    private static long millis(Object value) {
        if(value instanceof Date) return ((Date)value).getTime();
        if(value instanceof java.time.LocalDateTime) return java.sql.Timestamp.valueOf((java.time.LocalDateTime)value).getTime();
        return 0L;
    }
    /** FIND_IN_SET takes a list, but only these three words may reach it; an unknown one is a client bug, not an empty result. */
    private static String filter(String state) {
        if(state==null || state.trim().isEmpty()) return null;
        StringBuilder text=new StringBuilder();
        for(String part:state.split(",")) {
            String one=part.trim();if(one.isEmpty()) continue;
            if(!STATES.contains(one)) throw new ServiceException("会话状态无效");
            if(text.length()>0) text.append(',');
            text.append(one);
        }
        return text.length()==0?null:text.toString();
    }
    /** handoff_reason holds 64 characters and ends up as a queue label in the console, so line breaks and control characters are folded out first. */
    private static String reason(Object value) {
        if(!(value instanceof String)) return null;
        String text=((String)value).replaceAll("[\\p{Cntrl}\\s]+"," ").trim();
        if(text.isEmpty()) return null;
        return text.length()>64?text.substring(0,64):text;
    }
}
