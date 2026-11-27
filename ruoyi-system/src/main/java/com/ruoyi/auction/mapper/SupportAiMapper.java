package com.ruoyi.auction.mapper;

import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Param;

/** AI 问答的任务队列、知识库、调用日志与运营开关。会话与消息仍归 SupportMapper。 */
public interface SupportAiMapper {
    /** Called inside send()'s transaction: one INSERT IGNORE on the unique message_id, nothing slow. */
    int enqueue(@Param("userId") Long userId,@Param("messageId") Long messageId);
    /** taskId,userId,messageId,attempts,createdAt + the triggering content and the current thread state, so the worker needs no second round trip. */
    List<Map<String,Object>> pending(@Param("limit") int limit);
    int claim(@Param("taskId") Long taskId,@Param("lease") String lease);
    /** 1 while this worker still holds the task; read under the thread row lock right before the write back, after the model has answered. */
    int leased(@Param("taskId") Long taskId,@Param("lease") String lease);
    int finish(@Param("taskId") Long taskId,@Param("lease") String lease);
    /** Infrastructure trouble: hand the task back with a backoff. Three attempts and it stays failed, because a late answer is worthless in a chat. */
    int fail(@Param("taskId") Long taskId,@Param("lease") String lease,@Param("seconds") int seconds);
    /** Terminal: handed to a human, out of budget, or refused. Never retried. */
    int skip(@Param("taskId") Long taskId,@Param("lease") String lease);
    /** Human takeover: drop every unfinished task of this thread, including the one in flight (clearing the lease makes its finish() match no row). */
    int cancel(@Param("userId") Long userId);
    /** Keys: userId,messageId,provider,model,promptTokens,completionTokens,elapsedMs,result,note. Missing keys fall back to 0 / 'ok'. note is truncated to 255 by the caller. */
    int insertLog(Map<String,Object> log);
    long usedTokensToday();
    /** Admin console listing, paged by startPage(); every filter is optional. */
    List<Map<String,Object>> logs(@Param("userId") Long userId,@Param("result") String result,@Param("days") Integer days);
    /** Console usage table, one row per day that had calls: day,total,knowledge,model,failed,promptTokens,completionTokens. */
    List<Map<String,Object>> usageByDay(@Param("days") int days);
    /** AI-initiated handoffs per day, counted from the system notices the queue posts. A customer's own "transfer" tap posts none. */
    List<Map<String,Object>> handoffsByDay(@Param("days") int days);
    int ensureConfig();
    Map<String,Object> config();
    /** Partial update; updated_at is always touched so the statement is never empty. */
    int updateConfig(Map<String,Object> config);
    /** Full text search over published entries. Needs a question of at least ngram_token_size (2) characters. Returns knowledgeId,question,answer,score. */
    List<Map<String,Object>> search(@Param("question") String question,@Param("roleScope") String roleScope,@Param("limit") int limit);
    /** Fallback for what the ngram index cannot reach. Pass a short term, not the whole sentence, and strip % and _ first. Fixed low score: 1.0 on question or aliases, 0.5 on the answer body. */
    List<Map<String,Object>> searchLike(@Param("keyword") String keyword,@Param("roleScope") String roleScope,@Param("limit") int limit);
    Map<String,Object> knowledge(@Param("knowledgeId") Long knowledgeId);
    /** Admin console listing, paged by startPage(); every filter is optional. */
    List<Map<String,Object>> knowledgeList(@Param("keyword") String keyword,@Param("category") String category,@Param("status") String status);
    /** Keys: category,question,aliases,answer,roleScope,status,operator. knowledgeId is written back. */
    int insertKnowledge(Map<String,Object> row);
    /** Same keys plus knowledgeId; only the keys present are written, and version is bumped. */
    int updateKnowledge(Map<String,Object> row);
    int updateKnowledgeStatus(@Param("knowledgeId") Long knowledgeId,@Param("status") String status,@Param("operator") String operator);
    int deleteKnowledge(@Param("knowledgeId") Long knowledgeId);
}
