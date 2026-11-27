package com.ruoyi.auction.mapper;

import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Param;

public interface GoodsTranslationMapper {
    List<Map<String,Object>> publicGoods(@Param("ids") List<Long> ids, @Param("afterId") long afterId);
    /** Published content, platform-owned and merchant-submitted alike. */
    List<Map<String,Object>> publicContent(@Param("ids") List<Long> ids, @Param("afterId") long afterId);
    List<Map<String,Object>> publicArtists(@Param("ids") List<Long> ids, @Param("afterId") long afterId);
    List<Map<String,Object>> publicMerchants(@Param("ids") List<Long> ids, @Param("afterId") long afterId);
    List<Map<String,Object>> publicPosts(@Param("ids") List<Long> ids, @Param("afterId") long afterId);
    List<Map<String,Object>> publicComments(@Param("ids") List<Long> ids, @Param("afterId") long afterId);
    List<Map<String,Object>> cached(@Param("hashes") List<String> hashes);
    /** kind: GoodsTranslationText.KIND_COPY or KIND_NAME. A row first cached as copy and later seen as a name is queued again with the name prompt. */
    int enqueue(@Param("hash") String hash, @Param("source") String source, @Param("seq") int seq, @Param("priority") int priority, @Param("kind") String kind);
    List<Map<String,Object>> pending();
    int claim(@Param("hash") String hash, @Param("lease") String lease);
    int finish(@Param("hash") String hash, @Param("lease") String lease, @Param("text") String text, @Param("note") String note);
    int fail(@Param("hash") String hash, @Param("lease") String lease);
    /** Terminal: the provider can never translate this text, so stop spending attempts and characters on it. */
    int skip(@Param("hash") String hash, @Param("lease") String lease, @Param("note") String note);
    /** Infrastructure trouble: hand the row back without counting the attempt the claim added. */
    int defer(@Param("hash") String hash, @Param("lease") String lease, @Param("seconds") int seconds);
    /** Reopen jobs that used up all their attempts long ago, so a fixed credential recovers without manual SQL. */
    int revive(@Param("hours") int hours);
    int ensureUsage();
    int reserveUsage(@Param("characters") int characters, @Param("limit") int limit);
    /** Give reserved characters back whenever no translation was stored. */
    int releaseUsage(@Param("characters") int characters);
}
