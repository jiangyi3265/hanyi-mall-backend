package com.ruoyi.auction.service;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.annotation.PreDestroy;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import com.ruoyi.auction.mapper.GoodsTranslationMapper;
import com.ruoyi.common.exception.ServiceException;

@Service
public class GoodsTranslationService {
    private static final Logger LOG=LoggerFactory.getLogger(GoodsTranslationService.class);
    private static final int REVIVE_AFTER_HOURS=6;
    private static final long REVIVE_EVERY_MS=3600000L,QUOTA_WARN_EVERY_MS=600000L,OUTAGE_BASE_MS=30000L,OUTAGE_CAP_MS=900000L;
    @Autowired private GoodsTranslationMapper mapper;
    @Autowired private GoodsTextTranslator translator;
    // Translated copy is cached by content hash forever, so the budget is a one-off backfill cost, not a recurring one:
    // 200000 characters covers a full catalogue pass with retry headroom and prices under CNY 0.2 a day on hy-mt2-plus.
    @Value("${auction.translation.daily-character-limit:200000}") private int dailyLimit=200000;
    private final AtomicBoolean working=new AtomicBoolean();
    // Provider latency must never occupy the auction lifecycle scheduler or a purchase transaction.
    private final ExecutorService worker=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"goods-translation");t.setDaemon(true);return t;});
    private long scanAfter,contentScanAfter,artistScanAfter,merchantScanAfter,postScanAfter,commentScanAfter;// one cursor per resource: a shared cursor would make each sweep skip most of the other tables
    private int outage;// consecutive infrastructure failures; drives the provider-wide backoff below
    private long resumeAt,quotaWarnedAt,revivedAt;

    public Map<String,Object> translations(String requestedIds) {
        return collect(GoodsTranslationText.GOODS,"goodsId",mapper.publicGoods(parseIds(requestedIds),0));
    }
    /** Published articles, exhibitions, videos, notices and qualifications, whether operations or a merchant wrote them. The SQL,
     *  not the caller, decides visibility: a draft or rejected submission id returns nothing and queues nothing. */
    public Map<String,Object> contentTranslations(String requestedIds) {
        return collect(GoodsTranslationText.CONTENT,"contentId",mapper.publicContent(parseIds(requestedIds,"内容编号格式不正确","每次最多查询40条内容"),0));
    }
    public Map<String,Object> artistTranslations(String requestedIds) {
        return collect(GoodsTranslationText.ARTIST,"artistId",mapper.publicArtists(parseIds(requestedIds,"艺术家编号格式不正确","每次最多查询40位艺术家"),0));
    }
    public Map<String,Object> merchantTranslations(String requestedIds) {
        return collect(GoodsTranslationText.MERCHANT,"merchantId",mapper.publicMerchants(parseIds(requestedIds,"店铺编号格式不正确","每次最多查询40家店铺"),0));
    }
    public Map<String,Object> postTranslations(String requestedIds) {
        return collect(GoodsTranslationText.POST,"postId",mapper.publicPosts(parseIds(requestedIds,"动态编号格式不正确","每次最多查询40条动态"),0));
    }
    public Map<String,Object> commentTranslations(String requestedIds) {
        return collect(GoodsTranslationText.COMMENT,"commentId",mapper.publicComments(parseIds(requestedIds,"评论编号格式不正确","每次最多查询40条评论"),0));
    }
    private Map<String,Object> collect(GoodsTranslationText.Resource resource,String idKey,List<Map<String,Object>> rows) {
        Map<String,Object> result=new LinkedHashMap<>();result.put("enabled",true);result.put("automatic",translator.available());
        // Priority 1: whoever is reading this row right now jumps ahead of the backfill, including rows the sweep already queued.
        Map<String,Job> sources=sources(resource,rows);if(translator.available())enqueue(sources,1);
        Map<String,Map<String,Object>> cached=new HashMap<>();
        if(!sources.isEmpty())for(Map<String,Object> row:mapper.cached(new ArrayList<>(sources.keySet())))cached.put(String.valueOf(row.get("hash")),row);
        List<Map<String,Object>> entries=new ArrayList<>();
        for(Map<String,Object> subject:rows) {
            Map<String,String> original=GoodsTranslationText.fields(resource,subject),english=new LinkedHashMap<>();boolean pending=false,failed=false;
            Set<String> notes=new LinkedHashSet<>();
            for(Map.Entry<String,String> field:original.entrySet()) {
                if(!GoodsTranslationText.needsTranslation(field.getValue())) {english.put(field.getKey(),field.getValue());continue;}
                StringBuilder text=new StringBuilder();boolean complete=true;
                for(String chunk:GoodsTranslationText.chunks(field.getValue())) {
                    if(!GoodsTranslationText.needsTranslation(chunk)){text.append(chunk);continue;}
                    Map<String,Object> row=cached.get(GoodsTranslationText.hash(resource,chunk));
                    if(row!=null && "ready".equals(row.get("status")) && chunk.equals(row.get("source"))) {
                        text.append(String.valueOf(row.get("translated")));if(row.get("note")!=null)notes.add(String.valueOf(row.get("note")));
                    } else {
                        // 'skipped' is terminal like 'failed': reporting it as pending would leave the page waiting for a translation that will never arrive.
                        complete=false;String status=row==null?null:String.valueOf(row.get("status"));
                        if("failed".equals(status) || "skipped".equals(status))failed=true;else pending=true;
                    }
                }
                if(complete)english.put(field.getKey(),text.toString());
            }
            Map<String,Object> entry=new LinkedHashMap<>();entry.put(idKey,subject.get(idKey));entry.put("source",original);entry.put("english",english);entry.put("state",pending?(translator.available()?"pending":"unavailable"):failed?"failed":"ready");entry.put("notes",notes);entries.add(entry);
        }
        result.put("entries",entries);return result;
    }

    static List<Long> parseIds(String text) { return parseIds(text,"商品编号格式不正确","每次最多查询40件商品"); }
    static List<Long> parseIds(String text,String invalid,String tooMany) {
        if(text==null || text.length()>800)throw new ServiceException(invalid);
        Set<Long> ids=new LinkedHashSet<>();
        try {for(String part:text.split(",",-1)){if(!part.matches("[1-9][0-9]{0,17}"))throw new IllegalArgumentException();ids.add(Long.parseLong(part));}}
        catch(RuntimeException e){throw new ServiceException(invalid);}
        if(ids.size()>40)throw new ServiceException(tooMany);return new ArrayList<>(ids);
    }
    private static final class Job { final String text,kind;final int seq;Job(String text,int seq,String kind){this.text=text;this.seq=seq;this.kind=kind;} }
    /** Queue order inside one row: field rank first, then chunk index. Never 0, which marks rows queued before this column existed. */
    private static int seq(GoodsTranslationText.Resource resource,String field,int chunk) { int rank=resource.order.indexOf(field);return ((rank<0?resource.order.size():rank)+1)*1000+Math.min(chunk,999); }
    private Map<String,Job> sources(GoodsTranslationText.Resource resource,List<Map<String,Object>> rows) {
        Map<String,Job> result=new LinkedHashMap<>();
        for(Map<String,Object> row:rows)for(Map.Entry<String,String> field:GoodsTranslationText.fields(resource,row).entrySet()) {
            int index=0;
            for(String text:GoodsTranslationText.chunks(field.getValue())) {
                int order=seq(resource,field.getKey(),index++);if(!GoodsTranslationText.needsTranslation(text))continue;
                // The same text can be a title here and a subtitle there; keep the most urgent position it was ever seen in,
                // and the name prompt if it is a name anywhere (a short name gains nothing from the product-copy prompt).
                String hash=GoodsTranslationText.hash(resource,text),kind=resource.kind(field.getKey());Job prior=result.get(hash);
                if(prior!=null && GoodsTranslationText.KIND_NAME.equals(prior.kind))kind=prior.kind;
                if(prior==null || order<prior.seq || !kind.equals(prior.kind))result.put(hash,new Job(text,prior==null?order:Math.min(order,prior.seq),kind));
            }
        }
        return result;
    }
    /** A short page means the table is exhausted: restart from the top so edited copy is picked up again. */
    private static long cursor(List<Map<String,Object>> rows,String idKey) {
        if(rows.size()<40)return 0;Object last=rows.get(rows.size()-1).get(idKey);return last instanceof Number?((Number)last).longValue():0;
    }
    private void enqueue(Map<String,Job> sources,int priority) {
        List<Map.Entry<String,Job>> jobs=new ArrayList<>(sources.entrySet());
        // Insert in queue order so the millisecond timestamps agree with seq inside a batch instead of fighting it.
        jobs.sort((a,b)->Integer.compare(a.getValue().seq,b.getValue().seq));
        for(Map.Entry<String,Job> job:jobs)mapper.enqueue(job.getKey(),job.getValue().text,job.getValue().seq,priority,job.getValue().kind);
    }

    @Scheduled(fixedDelay=5000,initialDelay=15000)
    public void schedule() {
        if(!translator.available() || !working.compareAndSet(false,true))return;
        try {worker.execute(()->{try{sweep();}catch(Exception e){LOG.warn("Product translation pass failed ({}): {}",e.getClass().getSimpleName(),e.getMessage());}finally{working.set(false);}});}
        catch(RejectedExecutionException e){working.set(false);}
    }
    void sweep() {
        // Revisit existing goods as well as new uploads: content hashes invalidate edited copy automatically.
        List<Map<String,Object>> goods=mapper.publicGoods(null,scanAfter);enqueue(sources(GoodsTranslationText.GOODS,goods),0);
        scanAfter=cursor(goods,"goodsId");
        // Platform-owned content rides the same queue, quota and backoff. Its cursor is separate: sharing one would make each
        // pass resume the other table's id and skip nearly everything in this one.
        List<Map<String,Object>> content=mapper.publicContent(null,contentScanAfter);enqueue(sources(GoodsTranslationText.CONTENT,content),0);
        contentScanAfter=cursor(content,"contentId");
        List<Map<String,Object>> artists=mapper.publicArtists(null,artistScanAfter);enqueue(sources(GoodsTranslationText.ARTIST,artists),0);
        artistScanAfter=cursor(artists,"artistId");
        List<Map<String,Object>> merchants=mapper.publicMerchants(null,merchantScanAfter);enqueue(sources(GoodsTranslationText.MERCHANT,merchants),0);
        merchantScanAfter=cursor(merchants,"merchantId");
        List<Map<String,Object>> posts=mapper.publicPosts(null,postScanAfter);enqueue(sources(GoodsTranslationText.POST,posts),0);
        postScanAfter=cursor(posts,"postId");
        List<Map<String,Object>> comments=mapper.publicComments(null,commentScanAfter);enqueue(sources(GoodsTranslationText.COMMENT,comments),0);
        commentScanAfter=cursor(comments,"commentId");
        long now=System.currentTimeMillis();
        if(now-revivedAt>REVIVE_EVERY_MS) {
            revivedAt=now;int revived=mapper.revive(REVIVE_AFTER_HOURS);
            if(revived>0)LOG.warn("Product translation reopened {} job(s) that had used all 5 attempts more than {}h ago",revived,REVIVE_AFTER_HOURS);
        }
        mapper.ensureUsage();
        // The endpoint, not the copy, is broken: let the deferred rows come due instead of replaying the same failure every 5 seconds.
        if(now<resumeAt)return;
        for(Map<String,Object> job:mapper.pending()) {
            String hash=String.valueOf(job.get("hash")),source=String.valueOf(job.get("source")),lease=UUID.randomUUID().toString();
            String kind=job.get("kind")==null?GoodsTranslationText.KIND_COPY:String.valueOf(job.get("kind"));
            // Nothing left to translate (digits, dimensions, latin names): store the text verbatim rather than pay for an echo.
            if(!GoodsTranslationText.needsTranslation(source)) {if(mapper.claim(hash,lease)==1)mapper.finish(hash,lease,source,null);continue;}
            int characters=source.codePointCount(0,source.length());
            // Reserve before a billable call, but every path below that stores no translation gives the characters back.
            if(mapper.reserveUsage(characters,Math.max(0,dailyLimit))!=1) {
                if(now-quotaWarnedAt>QUOTA_WARN_EVERY_MS){quotaWarnedAt=now;LOG.warn("Product translation daily budget is spent or too small: this job needs {} characters and GOODS_TRANSLATION_DAILY_CHARACTERS is {}; the rest of the copy stays Chinese",characters,dailyLimit);}
                continue;// never break: one chunk larger than the whole daily ceiling would otherwise deadlock the queue permanently
            }
            if(mapper.claim(hash,lease)!=1){mapper.releaseUsage(characters);continue;}
            try {
                GoodsTextTranslator.Result translated=translator.translate(source,kind);
                if(translated.text==null || translated.text.trim().isEmpty())throw new IllegalStateException("Translation provider returned no text");
                if(source.equals(translated.text)) {
                    // Handed the Chinese straight back. Five more attempts would do the same, so close the job instead of burning the budget.
                    mapper.skip(hash,lease,"provider returned the source unchanged");mapper.releaseUsage(characters);outage=0;
                    LOG.warn("Product translation job skipped: provider returned the source unchanged ({} characters)",characters);continue;
                }
                mapper.finish(hash,lease,translated.text,translated.note);outage=0;
            } catch(Exception e) {
                mapper.releaseUsage(characters);
                GoodsTextTranslator.TranslationException provider=e instanceof GoodsTextTranslator.TranslationException?(GoodsTextTranslator.TranslationException)e:null;
                if(provider!=null && provider.retryable) {
                    outage++;long wait=Math.min(OUTAGE_BASE_MS<<Math.min(outage-1,5),OUTAGE_CAP_MS);resumeAt=System.currentTimeMillis()+wait;
                    mapper.defer(hash,lease,(int)(wait/1000));
                    LOG.warn("Product translation provider unavailable (HTTP {}), backing off {}s without counting an attempt: {}",provider.httpStatus,wait/1000,e.getMessage());
                    break;
                }
                if(provider!=null && provider.terminal) {mapper.skip(hash,lease,e.getMessage());LOG.warn("Product translation job skipped permanently: {}",e.getMessage());continue;}
                mapper.fail(hash,lease);LOG.warn("Product translation job failed ({}): {}",e.getClass().getSimpleName(),e.getMessage());
            }
        }
    }
    @PreDestroy public void stop(){worker.shutdownNow();}
}
