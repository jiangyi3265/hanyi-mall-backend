package com.ruoyi.auction.service;

import java.lang.reflect.*;
import java.util.*;
import com.alibaba.fastjson2.*;
import com.ruoyi.auction.mapper.GoodsTranslationMapper;

public final class GoodsTranslationChecks {
    static Map<String,Object> row(Object...args){Map<String,Object> r=new LinkedHashMap<>();for(int i=0;i<args.length;i+=2)r.put((String)args[i],args[i+1]);return r;}
    static void equal(Object a,Object b){if(!Objects.equals(a,b))throw new AssertionError(a+" != "+b);}
    static void set(Object target,String field,Object value)throws Exception{Field f=target.getClass().getDeclaredField(field);f.setAccessible(true);f.set(target,value);}
    public static void main(String[] args)throws Exception {
        Map<String,Object> product=row("goodsId",7L,"title","青花瓷瓶","material","瓷器","sizeText","15cm","price","120.00","receiverPhone","13900000000","description","旧藏青花瓷瓶。");
        Map<String,Object> original=new LinkedHashMap<>(product);
        Map<String,Map<String,Object>> cache=new LinkedHashMap<>();int[] calls={0},usage={0};boolean[] configured={true},budget={true},fails={false},echo={false},outage={false};
        List<int[]> queued=new ArrayList<>();Map<String,String> kinds=new HashMap<>(),sentKinds=new HashMap<>();
        // Every auc_content row, including the ones publicContent must filter out, so the WHERE clause is actually exercised.
        List<Map<String,Object>> contentRows=new ArrayList<>(),artistRows=new ArrayList<>(),merchantRows=new ArrayList<>(),postRows=new ArrayList<>(),commentRows=new ArrayList<>();
        long[] goodsAfter={-1},contentAfter={-1},artistAfter={-1},merchantAfter={-1},postAfter={-1};
        GoodsTranslationMapper mapper=(GoodsTranslationMapper)Proxy.newProxyInstance(GoodsTranslationMapper.class.getClassLoader(),new Class[]{GoodsTranslationMapper.class},(p,m,a)->{
            switch(m.getName()) {
                case "publicGoods":goodsAfter[0]=(Long)a[1];return a[0]==null||((List<?>)a[0]).contains(7L)?Collections.singletonList(product):Collections.emptyList();
                case "publicContent":{
                    contentAfter[0]=(Long)a[1];List<Map<String,Object>> rows=new ArrayList<>();
                    for(Map<String,Object> c:contentRows) {
                        if(!"published".equals(c.get("status")))continue;
                        if(a[0]==null?(Long)c.get("contentId")<=(Long)a[1]:!((List<?>)a[0]).contains(c.get("contentId")))continue;
                        rows.add(c);
                    }
                    return rows;
                }
                // Same visibility rules as the XML: status=1 artists, approved shops, published posts.
                case "publicArtists":artistAfter[0]=(Long)a[1];return visible(artistRows,"artistId","status",1,a);
                case "publicMerchants":merchantAfter[0]=(Long)a[1];return visible(merchantRows,"merchantId","status","approved",a);
                case "publicPosts":postAfter[0]=(Long)a[1];return visible(postRows,"postId","status","published",a);
                case "publicComments":return visible(commentRows,"commentId","status",1,a);
                case "enqueue":queued.add(new int[]{(Integer)a[2],(Integer)a[3]});kinds.put((String)a[1],(String)a[4]);cache.putIfAbsent((String)a[0],row("hash",a[0],"source",a[1],"status","pending","seq",a[2],"priority",a[3],"kind",a[4]));return 1;
                case "cached":{List<Map<String,Object>> result=new ArrayList<>();for(Object key:(List<?>)a[0])if(cache.containsKey(key))result.add(cache.get(key));return result;}
                case "pending":{List<Map<String,Object>> result=new ArrayList<>();for(Map<String,Object> r:cache.values())if("pending".equals(r.get("status")))result.add(r);return result;}
                case "claim":cache.get(a[0]).put("status","processing");return 1;
                case "finish":cache.get(a[0]).putAll(row("status","ready","translated",a[2],"note",a[3]));return 1;
                case "fail":cache.get(a[0]).put("status","failed");return 1;
                case "skip":cache.get(a[0]).putAll(row("status","skipped","note",a[2]));return 1;
                case "defer":cache.get(a[0]).putAll(row("status","pending","deferred",Boolean.TRUE));return 1;
                case "revive":return 0;
                case "ensureUsage":return 1;
                case "reserveUsage":if(!budget[0])return 0;usage[0]+=(Integer)a[0];return 1;
                case "releaseUsage":usage[0]-=(Integer)a[0];return 1;
                default:throw new AssertionError(m.getName());
            }
        });
        GoodsTextTranslator translator=new GoodsTextTranslator(){
            public boolean available(){return configured[0];}
            public Result translate(String text,String kind)throws Exception {sentKinds.put(text,kind);return translate(text);}
            public Result translate(String text)throws Exception {
                calls[0]++;
                if(outage[0])throw new GoodsTextTranslator.TranslationException("Translation HTTP request failed with status 401",true,false,401);
                if(fails[0])throw new IllegalStateException();
                if(echo[0])return new Result(text,null);
                return new Result("Translation "+calls[0],"provider note");
            }
        };
        GoodsTranslationService service=new GoodsTranslationService();set(service,"mapper",mapper);set(service,"translator",translator);
        try {
            equal(state(service.translations("7")),"pending");equal(calls[0],0);equal(cache.size(),3);
            // Short fields are queued ahead of the long description, and what a visitor is reading outranks the background backfill.
            equal(queued.size(),3);equal(queued.get(0)[0],1000);equal(queued.get(2)[0],9000);equal(queued.get(0)[1],1);// description ranks 9th, after returnReason
            queued.clear();service.sweep();equal(queued.get(0)[1],0);equal(calls[0],3);equal(usage[0],13);equal(state(service.translations("7")),"ready");
            service.sweep();equal(calls[0],3);equal(product,original);
            Map<?,?> entry=entry(service.translations("7"));Map<?,?> sources=(Map<?,?>)entry.get("source");if(sources.containsKey("price")||sources.containsKey("receiverPhone"))throw new AssertionError("Non-copy data leaked");
            configured[0]=false;equal(state(service.translations("7")),"ready");
            product.put("title","新上传藏品");equal(state(service.translations("7")),"unavailable");if(((Map<?,?>)entry(service.translations("7")).get("english")).containsKey("title"))throw new AssertionError("Stale translation reused");
            configured[0]=true;service.translations("7");service.sweep();equal(calls[0],4);equal(state(service.translations("7")),"ready");
            product.put("subtitle","另一件新增藏品");service.translations("7");budget[0]=false;service.sweep();equal(calls[0],4);budget[0]=true;fails[0]=true;service.sweep();equal(state(service.translations("7")),"failed");
            // A failed call gives its reserved characters back: a broken provider must never be able to eat the whole daily budget.
            equal(usage[0],18);fails[0]=false;
            equal(((List<?>)service.translations("999").get("entries")).size(),0);
            for(String invalid:Arrays.asList("","1,", "-1", "1 OR 1=1","0")){try{GoodsTranslationService.parseIds(invalid);throw new AssertionError(invalid);}catch(com.ruoyi.common.exception.ServiceException expected){}}
            equal(GoodsTranslationService.parseIds("7,7"),Collections.singletonList(7L));
            String longText=String.join("",Collections.nCopies(700,"青花😀。\n"));equal(String.join("",GoodsTranslationText.chunks(longText)),longText);for(String part:GoodsTranslationText.chunks(longText))if(part.length()>1200||Character.isHighSurrogate(part.charAt(part.length()-1)))throw new AssertionError("Chunk split corrupts source");
            // Long descriptions are cached in bounded jobs and displayed only after every chunk is ready.
            cache.clear();product.clear();product.putAll(row("goodsId",7L,"description",longText));
            equal(state(service.translations("7")),"pending");
            for(Map<String,Object> chunk:cache.values())if(((String)chunk.get("source")).length()>1200)throw new AssertionError("Unbounded billable job");
            service.sweep();equal(state(service.translations("7")),"ready");
            String expected="";for(String chunk:GoodsTranslationText.chunks(longText))expected+=cache.get(GoodsTranslationText.hash(chunk)).get("translated");
            equal(((Map<?,?>)entry(service.translations("7")).get("english")).get("description"),expected);
            cache.values().iterator().next().put("status","pending");
            if(((Map<?,?>)entry(service.translations("7")).get("english")).containsKey("description"))throw new AssertionError("Partial description displayed");
            // Text with nothing left to translate is stored verbatim: no provider call, no characters charged.
            cache.clear();product.clear();product.putAll(row("goodsId",7L,"title","青花瓷瓶"));
            cache.put("legacy",row("hash","legacy","source","Ming 1600 cm","status","pending","seq",0,"priority",0));
            int before=calls[0],charged=usage[0];service.sweep();
            equal(calls[0],before+1);equal(usage[0],charged+4);equal(cache.get("legacy").get("status"),"ready");equal(cache.get("legacy").get("translated"),"Ming 1600 cm");
            // The provider handing the Chinese straight back is a dead end, not something to retry five times at full price.
            cache.clear();product.clear();product.putAll(row("goodsId",7L,"sizeText","高28厘米，口径17厘米"));
            echo[0]=true;charged=usage[0];service.sweep();echo[0]=false;
            equal(state(service.translations("7")),"failed");equal(usage[0],charged);
            for(Map<String,Object> skipped:cache.values())equal(skipped.get("status"),"skipped");
            // A wrong key or a 5xx spends no attempt and no characters, hands the row back, and pauses the pass instead of replaying the failure.
            cache.clear();product.clear();product.putAll(row("goodsId",7L,"title","青花瓷瓶"));
            outage[0]=true;charged=usage[0];before=calls[0];service.sweep();outage[0]=false;
            equal(usage[0],charged);equal(state(service.translations("7")),"pending");
            for(Map<String,Object> deferred:cache.values()){equal(deferred.get("status"),"pending");equal(deferred.get("deferred"),Boolean.TRUE);}
            service.sweep();equal(calls[0],before+1);
            // Published auc_content rides the same queue, quota and backoff, whether operations or a merchant wrote it (2026-09-18 decision).
            // The outage above parked the pass for 30s; clear it so this block exercises the queue rather than the backoff.
            cache.clear();product.clear();queued.clear();set(service,"resumeAt",0L);
            contentRows.add(row("contentId",5L,"submitterUserId",null,"status","published","title","青花瓷特展","summary","展期三个月。","content","展览正文介绍。","author","翰艺文化","location","北京市朝阳区"));
            contentRows.add(row("contentId",6L,"submitterUserId",9L,"status","published","title","商家投稿动态","summary","商家自己写的摘要。","content","商家自己写的正文。"));
            contentRows.add(row("contentId",8L,"submitterUserId",null,"status","draft","title","未发布的草稿","content","草稿正文。"));
            equal(((List<?>)service.contentTranslations("8").get("entries")).size(),0);// unpublished drafts are not public copy
            equal(queued.size(),0);
            Map<?,?> article=entry(service.contentTranslations("5"));
            equal(article.get("contentId"),5L);equal(article.get("state"),"pending");
            // author and location are translated too: the provider romanizes personal names, so the English page no longer shows them in Chinese.
            equal(new ArrayList<>(((Map<?,?>)article.get("source")).keySet()),Arrays.asList("title","summary","author","location","content"));
            // title(1000) -> summary(2000) -> author(3000) -> location(4000) -> content(5000), priority 1 because a reader asked for this article now.
            equal(kinds.get("翰艺文化"),"name");equal(kinds.get("北京市朝阳区"),"name");equal(kinds.get("青花瓷特展"),"copy");
            equal(queued.size(),5);equal(queued.get(0)[0],1000);equal(queued.get(1)[0],2000);equal(queued.get(2)[0],3000);equal(queued.get(3)[0],4000);equal(queued.get(4)[0],5000);equal(queued.get(0)[1],1);
            Map<?,?> submitted=entry(service.contentTranslations("6"));// a merchant submission is queued like platform copy
            equal(submitted.get("contentId"),6L);equal(submitted.get("state"),"pending");
            charged=usage[0];before=calls[0];queued.clear();service.sweep();
            equal(queued.get(0)[1],0);// the background sweep queues content at backfill priority, exactly like goods
            equal(calls[0],before+8);equal(usage[0],charged+52);// 5+6+4+6+7 platform + 6+9+9 merchant characters; the draft is never charged
            for(Map<String,Object> job:cache.values())if(String.valueOf(job.get("source")).contains("草稿"))throw new AssertionError("Draft copy was sent for translation");
            Map<?,?> translated=entry(service.contentTranslations("5"));equal(translated.get("state"),"ready");
            equal(new ArrayList<>(((Map<?,?>)translated.get("english")).keySet()),Arrays.asList("title","summary","author","location","content"));
            equal(entry(service.contentTranslations("6")).get("state"),"ready");
            // Artist profiles, shops and community posts: own id key, own visibility rule, own hash namespace, same queue and budget.
            cache.clear();queued.clear();
            artistRows.add(row("artistId",3L,"status",1,"name","金巧勤","title","喜上眉梢","artistType","国画","introduction","河南人，职业画家。"));
            artistRows.add(row("artistId",4L,"status",0,"name","隐藏艺术家","introduction","已停用。"));
            merchantRows.add(row("merchantId",2L,"status","approved","name","国画艺术馆","region","北京市","introduction","传统与当代艺术交流空间"));
            merchantRows.add(row("merchantId",5L,"status","pending","name","待审核机构","introduction","尚未通过审核。"));
            postRows.add(row("postId",9L,"status","published","author","宝宝","content","清乾隆铜香炉"));
            postRows.add(row("postId",10L,"status","rejected","author","路人","content","违规内容"));
            commentRows.add(row("commentId",21L,"status",1,"content","漂亮"));
            commentRows.add(row("commentId",22L,"status",0,"content","已删除的评论"));
            equal(((List<?>)service.artistTranslations("4").get("entries")).size(),0);
            equal(((List<?>)service.merchantTranslations("5").get("entries")).size(),0);
            equal(((List<?>)service.postTranslations("10").get("entries")).size(),0);
            equal(((List<?>)service.commentTranslations("22").get("entries")).size(),0);
            equal(queued.size(),0);
            Map<?,?> artist=entry(service.artistTranslations("3"));equal(artist.get("artistId"),3L);equal(artist.get("state"),"pending");
            equal(new ArrayList<>(((Map<?,?>)artist.get("source")).keySet()),Arrays.asList("name","title","artistType","introduction"));
            Map<?,?> shop=entry(service.merchantTranslations("2"));equal(shop.get("merchantId"),2L);
            equal(new ArrayList<>(((Map<?,?>)shop.get("source")).keySet()),Arrays.asList("name","region","introduction"));
            Map<?,?> post=entry(service.postTranslations("9"));equal(post.get("postId"),9L);
            equal(new ArrayList<>(((Map<?,?>)post.get("source")).keySet()),Arrays.asList("author","content"));
            equal(new ArrayList<>(((Map<?,?>)entry(service.commentTranslations("21")).get("source")).keySet()),Collections.singletonList("content"));
            equal(queued.size(),10);for(int[] job:queued)equal(job[1],1);
            // Names go out with the name prompt; mottos, bios, post text and comments stay copy.
            equal(kinds.get("金巧勤"),"name");equal(kinds.get("喜上眉梢"),"copy");equal(kinds.get("河南人，职业画家。"),"copy");
            equal(kinds.get("国画艺术馆"),"name");equal(kinds.get("北京市"),"name");equal(kinds.get("传统与当代艺术交流空间"),"copy");
            equal(kinds.get("宝宝"),"name");equal(kinds.get("清乾隆铜香炉"),"copy");equal(kinds.get("漂亮"),"copy");
            service.sweep();
            equal(entry(service.artistTranslations("3")).get("state"),"ready");equal(entry(service.merchantTranslations("2")).get("state"),"ready");equal(entry(service.postTranslations("9")).get("state"),"ready");
            equal(entry(service.commentTranslations("21")).get("state"),"ready");
            equal(sentKinds.get("金巧勤"),"name");equal(sentKinds.get("清乾隆铜香炉"),"copy");
            for(Map<String,Object> job:cache.values()){String text=String.valueOf(job.get("source"));if(text.contains("隐藏")||text.contains("待审核")||text.contains("违规")||text.contains("已删除"))throw new AssertionError("Non-public profile copy was queued: "+text);}
            try{service.artistTranslations("x");throw new AssertionError("x");}catch(com.ruoyi.common.exception.ServiceException badId){equal(badId.getMessage(),"艺术家编号格式不正确");}
            // Hash namespaces are isolated: the same sentence as a product title and as an article title are separate cache rows.
            // The goods digest is byte-identical to the pre-split one, so no existing cached translation is invalidated.
            equal(GoodsTranslationText.hash("青花瓷瓶"),GoodsTranslationText.hash(GoodsTranslationText.GOODS,"青花瓷瓶"));
            equal(GoodsTranslationText.hash("青花瓷瓶"),"a6590b93e0713fe5a7ccc4c39465a05d667f8789367d8660b97053967f4d9659");
            Set<String> digests=new HashSet<>();
            for(GoodsTranslationText.Resource resource:Arrays.asList(GoodsTranslationText.GOODS,GoodsTranslationText.CONTENT,GoodsTranslationText.ARTIST,GoodsTranslationText.MERCHANT,GoodsTranslationText.POST,GoodsTranslationText.COMMENT))digests.add(GoodsTranslationText.hash(resource,"青花瓷瓶"));
            if(digests.size()!=6)throw new AssertionError("Hash namespaces collide across resources");
            try{service.contentTranslations("0");throw new AssertionError("0");}catch(com.ruoyi.common.exception.ServiceException badId){equal(badId.getMessage(),"内容编号格式不正确");}
            // One scan cursor per resource: a goods cursor must never be handed to the content scan, which would skip most of auc_content.
            set(service,"scanAfter",1234L);set(service,"artistScanAfter",77L);goodsAfter[0]=-1;contentAfter[0]=-1;artistAfter[0]=-1;merchantAfter[0]=-1;postAfter[0]=-1;service.sweep();
            equal(goodsAfter[0],1234L);equal(contentAfter[0],0L);equal(artistAfter[0],77L);equal(merchantAfter[0],0L);equal(postAfter[0],0L);
            TencentGoodsTextTranslator provider=new TencentGoodsTextTranslator(){protected JSONObject send(String body){JSONObject sent=JSON.parseObject(body);equal(sent.getString("Source"),"zh");equal(sent.getString("Target"),"en");if(sent.containsKey("Messages"))throw new AssertionError("Text treated as instructions");return JSON.parseObject("{\"Choices\":[{\"Message\":{\"Content\":\"Blue-and-white vase\"},\"FinishReason\":\"stop\"}],\"Note\":\"provider note\"}");}};
            for(String f:Arrays.asList("enabled","secretId","secretKey","model")){Field field=TencentGoodsTextTranslator.class.getDeclaredField(f);field.setAccessible(true);field.set(provider,f.equals("enabled")?Boolean.TRUE:"local-test");}
            equal(provider.translate("  青花瓷瓶\n").text,"  Blue-and-white vase\n");
            String[] tokenHubReply={"{\"choices\":[{\"message\":{\"content\":\"Blue-and-white vase\"},\"finish_reason\":\"stop\"}]}"};
            TencentGoodsTextTranslator tokenHub=new TencentGoodsTextTranslator(){
                protected JSONObject sendTokenHub(String body){
                    JSONObject sent=JSON.parseObject(body);equal(sent.getString("source"),"zh");equal(sent.getString("target"),"en");
                    equal(sent.getString("model"),"hy-mt2-plus");equal(sent.getBoolean("stream"),false);equal(sent.getString("text"),"青花瓷瓶");
                    if(sent.getIntValue("max_tokens")<512)throw new AssertionError("Chunk may be truncated by the provider default");
                    if(sent.containsKey("messages") || sent.containsKey("api_key"))throw new AssertionError("Invalid public copy request");
                    // Without the unit note hy-mt2-plus rendered 四尺 as "Four feet" and 平尺 as "square feet".
                    String context=sent.getString("context");
                    if(!context.equals(TencentGoodsTextTranslator.NAME_CONTEXT) && (!context.contains("四尺 = 4-chi") || !context.contains("平尺 = square chi")))throw new AssertionError("Chinese size units lost from the context");
                    if(context.equals(TencentGoodsTextTranslator.NAME_CONTEXT) && !context.contains("Hanyu Pinyin"))throw new AssertionError("Name prompt lost its romanization rule");
                    return JSON.parseObject(tokenHubReply[0]);
                }
                protected JSONObject send(String body){throw new AssertionError("TokenHub unexpectedly fell back to legacy credentials");}
            };
            for(String f:Arrays.asList("enabled","apiKey","tokenHubModel")){Field field=TencentGoodsTextTranslator.class.getDeclaredField(f);field.setAccessible(true);field.set(tokenHub,f.equals("enabled")?Boolean.TRUE:f.equals("apiKey")?"local-test-api-key":"hy-mt2-plus");}
            equal(tokenHub.available(),true);equal(tokenHub.translate("  青花瓷瓶\n").text,"  Blue-and-white vase\n");
            equal(tokenHub.translate("青花瓷瓶",GoodsTranslationText.KIND_NAME).text,"Blue-and-white vase");
            for(String rejected:Arrays.asList("{\"error\":{\"message\":\"rejected\"}}","{\"choices\":[]}","{\"choices\":[{\"message\":{\"content\":\"Incomplete\"},\"finish_reason\":\"length\"}]}","{\"choices\":[{\"message\":{\"content\":\"Filtered\"},\"finish_reason\":\"sensitive\"}]}")){
                tokenHubReply[0]=rejected;try{tokenHub.translate("青花瓷瓶");throw new AssertionError("Invalid result was accepted");}catch(java.io.IOException expectedError){}
            }
            // A truncated or filtered answer is terminal, an absent finish_reason is not: the response shape was never verified against the live service.
            tokenHubReply[0]="{\"choices\":[{\"message\":{\"content\":\"Incomplete\"},\"finish_reason\":\"length\"}]}";
            try{tokenHub.translate("青花瓷瓶");throw new AssertionError("Truncated result was accepted");}catch(GoodsTextTranslator.TranslationException e){equal(e.terminal,true);equal(e.retryable,false);}
            tokenHubReply[0]="{\"choices\":[{\"message\":{\"content\":\"Blue-and-white vase\"}}]}";
            equal(tokenHub.translate("青花瓷瓶").text,"Blue-and-white vase");
            System.out.println("PASS: public copy whitelist, cache reuse, new/edited goods, unavailable provider, failure isolation, quota refund, queue priority and ordering, terminal skips, infrastructure backoff, source preservation, budget ceiling, input validation, provider protocol parsing, published content scope (platform and merchant rows, drafts excluded, author and location translated), artist/shop/post/comment scope (hidden, pending, rejected and deleted rows excluded), field order and hash namespace isolation across six resources, per-resource scan cursors, chi unit guidance in the provider context, name prompt for person/shop/place fields");
        } finally {service.stop();}
    }
    static List<Map<String,Object>> visible(List<Map<String,Object>> rows,String idKey,String statusKey,Object shown,Object[] a) {
        List<Map<String,Object>> result=new ArrayList<>();
        for(Map<String,Object> r:rows) {
            if(!shown.equals(r.get(statusKey)))continue;
            if(a[0]==null?(Long)r.get(idKey)<=(Long)a[1]:!((List<?>)a[0]).contains(r.get(idKey)))continue;
            Map<String,Object> copy=new LinkedHashMap<>(r);copy.remove(statusKey);result.add(copy);
        }
        return result;
    }
    static Map<?,?> entry(Map<String,Object> response){return (Map<?,?>)((List<?>)response.get("entries")).get(0);}
    static Object state(Map<String,Object> response){return entry(response).get("state");}
}
