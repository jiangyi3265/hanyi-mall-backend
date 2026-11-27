package com.ruoyi.auction.mapper;

import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Param;

public interface SupportMapper {
    int ensureThread(@Param("userId") Long userId);
    Map<String,Object> lockThread(@Param("userId") Long userId);
    /** ai=false keeps the pre-AI column list, so the inbox runs on an unmigrated schema while the deployment switch is off. */
    Map<String,Object> findMessage(@Param("userId") Long userId,@Param("role") String role,@Param("key") String key,@Param("ai") boolean ai);
    /** Keys: userId,role,operator,key,content (+ optional source,replyTo,knowledgeId). messageId is written back. */
    int insertMessage(Map<String,Object> message);
    int updateLast(@Param("userId") Long userId,@Param("messageId") Long messageId);
    List<Map<String,Object>> messages(@Param("userId") Long userId,@Param("afterId") Long afterId,@Param("beforeId") Long beforeId,@Param("ai") boolean ai);
    int markRead(@Param("userId") Long userId,@Param("role") String role,@Param("messageId") Long messageId);
    /** state is optional and accepts a comma separated list ("waiting,human"); null or empty keeps the legacy unfiltered list. ai=false ignores it and selects no AI column. */
    List<Map<String,Object>> threads(@Param("keyword") String keyword,@Param("state") String state,@Param("ai") boolean ai);
    /** Plain read for API responses; the AI write-back must use lockThreadState instead. */
    Map<String,Object> thread(@Param("userId") Long userId);
    /** Same columns FOR UPDATE: the write-back re-reads state and version under the row lock before it speaks. */
    Map<String,Object> lockThreadState(@Param("userId") Long userId);
    /** Optimistic lock on state_version. expectVersion null forces the change, which is what a human takeover needs. */
    int updateState(@Param("userId") Long userId,@Param("state") String state,@Param("expectVersion") Integer expectVersion,@Param("reason") String reason,@Param("assignee") String assignee);
    /** Moves the consultation start forward only; re-running with the same id returns 0 and changes nothing. */
    int startSession(@Param("userId") Long userId,@Param("messageId") Long messageId);
    /** Rounds closed inside this consultation: one AI reply closes one round. */
    int countRoundsSince(@Param("userId") Long userId,@Param("sinceId") Long sinceId);
    /** userId is part of the key on purpose: a rating must not reach another customer's message. */
    int markFeedback(@Param("userId") Long userId,@Param("messageId") Long messageId,@Param("value") String value);
    /** Ascending transcript of this consultation, for the prompt; messages() is paged for the UI and caps at 51. */
    List<Map<String,Object>> historySince(@Param("userId") Long userId,@Param("sinceId") Long sinceId,@Param("limit") int limit);
}
