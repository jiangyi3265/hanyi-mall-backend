package com.ruoyi.auction.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.Pattern;

/** Only public, published copy enters the translation service. No recursive response translation. */
public final class GoodsTranslationText {
    /** A translatable resource: which columns are public copy, the order they are queued in, and which hash namespace their text lives in. */
    public static final class Resource {
        /** Hash namespace. Two resources must never share it: the same Chinese sentence would otherwise reuse one cache row across tables. */
        public final String prefix;
        /** Columns sent to the provider. Anything absent here is never translated, never queued and never billed. */
        public final List<String> fields;
        /** Queue rank: short display fields first, the unbounded long text last, so a row shows a complete English title long before its body is ready. */
        public final List<String> order;
        /** Fields holding a person, shop, institution or place name: they are sent with the name prompt (KIND_NAME), everything else as copy. */
        public final Set<String> names;
        private Resource(String prefix,List<String> fields,List<String> order,String...names) {
            this.prefix=prefix;this.fields=Collections.unmodifiableList(fields);this.order=Collections.unmodifiableList(order);
            this.names=Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(names)));
        }
        public String kind(String field) { return names.contains(field)?KIND_NAME:KIND_COPY; }
    }
    /** Queue column auc_goods_translation.text_kind. Measured 2026-09-18: with the product-copy prompt 金巧勤 came back as "Jin Qiaoxin"
     *  four times out of four; with the name prompt "Jin Qiaoqin" three out of three, and shop names stayed natural English. */
    public static final String KIND_COPY="copy",KIND_NAME="name";
    /** returnReason is the merchant's own words for why the item is exempt from 7-day returns, read out of trade_terms. */
    public static final Resource GOODS=new Resource("goods-en-v1",
        Arrays.asList("title","subtitle","description","material","sizeText","artCategory","sceneText","subjectText","returnReason"),
        Arrays.asList("title","subtitle","material","sizeText","artCategory","sceneText","subjectText","returnReason","description"));
    /** Every published auc_content row, platform-owned or merchant-submitted (2026-09-18: the English site translates merchant copy too).
     *  author and location joined later: hy-mt2-plus romanizes personal names in Hanyu Pinyin and renders venues in English,
     *  so adding them re-queues nothing already cached (hashes are per text, not per field list). */
    public static final Resource CONTENT=new Resource("content-en-v1",
        Arrays.asList("title","summary","author","location","content"),Arrays.asList("title","summary","author","location","content"),"author","location");
    /** Public artist profiles (auc_artist.status=1). name is the person's name, title their motto or honorific, introduction the bio. */
    public static final Resource ARTIST=new Resource("artist-en-v1",
        Arrays.asList("name","title","artistType","introduction"),Arrays.asList("name","title","artistType","introduction"),"name");
    /** Approved shops and institutions. Contact name and phone never leave the server: they are not shown on the English storefront copy. */
    public static final Resource MERCHANT=new Resource("merchant-en-v1",
        Arrays.asList("name","region","introduction"),Arrays.asList("name","region","introduction"),"name","region");
    /** Published community posts: the poster's nickname and the post text. */
    public static final Resource POST=new Resource("post-en-v1",
        Arrays.asList("author","content"),Arrays.asList("author","content"),"author");
    /** Visible comments under published posts. Only the text: commenter nicknames are not shown next to comments. */
    public static final Resource COMMENT=new Resource("comment-en-v1",Collections.singletonList("content"),Collections.singletonList("content"));
    /** The goods column list, kept under its pre-split name. Not a general field list: content has its own in CONTENT.fields. */
    public static final List<String> FIELDS=GOODS.fields;
    private static final Pattern HAN=Pattern.compile("[\\p{IsHan}]");
    private GoodsTranslationText() { }
    public static boolean needsTranslation(String text) { return text!=null && HAN.matcher(text).find(); }
    /** Goods digest, unchanged byte for byte by the resource split, so every translation already cached stays valid. */
    public static String hash(String text) { return hash(GOODS,text); }
    public static String hash(Resource resource,String text) {
        try {
            // The prefix is part of the digest input, so a goods title and an identical content title occupy separate cache rows.
            byte[] digest=MessageDigest.getInstance("SHA-256").digest((resource.prefix+"\n"+text).getBytes(StandardCharsets.UTF_8));
            StringBuilder value=new StringBuilder();for(byte b:digest)value.append(String.format("%02x",b));return value.toString();
        } catch(Exception e) { throw new IllegalStateException(e); }
    }
    public static Map<String,String> fields(Map<String,Object> row) { return fields(GOODS,row); }
    public static Map<String,String> fields(Resource resource,Map<String,Object> row) {
        Map<String,String> fields=new LinkedHashMap<>();
        for(String key:resource.fields) { Object raw=row.get(key);if(raw instanceof String && !((String)raw).trim().isEmpty())fields.put(key,(String)raw); }
        return fields;
    }
    /** Bound each provider input and preserve source line breaks and edge whitespace. */
    public static List<String> chunks(String text) {
        List<String> parts=new ArrayList<>();int start=0;
        while(start<text.length()) {
            int end=Math.min(start+1200,text.length());
            if(end<text.length() && Character.isHighSurrogate(text.charAt(end-1)))end--;
            if(end<text.length()) {int boundary=Math.max(text.lastIndexOf('\n',end-1),text.lastIndexOf('。',end-1));if(boundary>=start+400)end=boundary+1;}
            parts.add(text.substring(start,end));start=end;
        }
        return parts;
    }
}
