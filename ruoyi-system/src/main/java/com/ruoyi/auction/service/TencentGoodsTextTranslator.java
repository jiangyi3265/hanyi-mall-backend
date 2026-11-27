package com.ruoyi.auction.service;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import com.alibaba.fastjson2.*;

/** Tencent TokenHub translations, with legacy Hunyuan compatibility. Keys stay on the server. */
@Component
public class TencentGoodsTextTranslator implements GoodsTextTranslator {
    @Value("${auction.translation.enabled:false}") private boolean enabled;
    @Value("${auction.translation.secret-id:}") private String secretId;
    @Value("${auction.translation.secret-key:}") private String secretKey;
    @Value("${auction.translation.model:hunyuan-translation}") private String model;
    @Value("${auction.translation.api-key:}") private String apiKey;
    @Value("${auction.translation.tokenhub-model:hy-mt2-plus}") private String tokenHubModel;
    private static final String HOST="hunyuan.ai.tencentcloudapi.com";
    // The response shape is documented but not contractual: accept anything that delivers complete text, and only reject what is provably unusable.
    private static final Set<String> TRUNCATED=new HashSet<>(Arrays.asList("length","max_tokens","max_token","token_limit"));
    private static final Set<String> COMPLETE=new HashSet<>(Arrays.asList("stop","eos","end","end_turn","complete","completed","finished","normal","success"));
    /** Measured on hy-mt2-plus 2026-09-18: without the unit note 四尺 became "Four feet" and 平尺 "square feet" (a 4-chi sheet is about 4.3 ft),
     *  and 铜 in an antique title came out as copper. Personal names already come back in Hanyu Pinyin. A term list sent as references
     *  fixed chi but turned 铜器 into "brass wares", so the guidance lives in the context instead. Changing this text does not re-translate
     *  cached rows by itself: the cache key is the source text. */
    static final String CONTEXT="Art and collectibles product descriptions. Preserve names, dimensions, numbers and uncertainty; do not add authenticity claims."
        +" Chinese paper sizes: 尺 is the Chinese chi, not feet: 四尺 = 4-chi, 六尺 = 6-chi, 八尺 = 8-chi, 整张 = full sheet, 对开 = half sheet, 平尺 = square chi."
        +" 五代 is the Five Dynasties period. 铜 in antiques is bronze.";
    /** Person, pen, shop, institution and place names. Product-copy framing made the provider guess at readings; this prompt does not. */
    static final String NAME_CONTEXT="A name shown on a Chinese art marketplace: a person, pen name, shop or institution. Romanize personal names in standard Hanyu Pinyin,"
        +" surname first, given name written as one word (张大千 -> Zhang Daqian). Translate shop and institution names into natural English.";
    private static boolean configured(String value){return value!=null && !value.trim().isEmpty();}
    public boolean available() { return enabled && (configured(apiKey) || configured(secretId) && configured(secretKey)); }

    public Result translate(String source) throws Exception { return translate(source,GoodsTranslationText.KIND_COPY); }
    public Result translate(String source,String kind) throws Exception {
        if(!available())throw new IllegalStateException("Translation is not configured");
        String context=GoodsTranslationText.KIND_NAME.equals(kind)?NAME_CONTEXT:CONTEXT;
        StringBuilder result=new StringBuilder();String note="";
        for(String chunk:GoodsTranslationText.chunks(source)) {
            if(!GoodsTranslationText.needsTranslation(chunk)) {result.append(chunk);continue;}
            int first=0,last=chunk.length();while(first<last && Character.isWhitespace(chunk.charAt(first)))first++;while(last>first && Character.isWhitespace(chunk.charAt(last-1)))last--;
            String input=chunk.substring(first,last);
            if(configured(apiKey)) {
                Map<String,Object> request=new LinkedHashMap<>();request.put("model",tokenHubModel);request.put("stream",false);
                request.put("text",input);request.put("source","zh");request.put("target","en");
                // Chunks are capped at 1200 UTF-16 characters; without a ceiling the provider stops at its own default and reports finish_reason=length.
                request.put("max_tokens",Math.min(4096,Math.max(512,input.length()*2+256)));
                request.put("context",context);
                JSONObject response=sendTokenHub(JSON.toJSONString(request));
                if(response.containsKey("error"))throw new TranslationException("Translation provider rejected request: "+String.valueOf(response.get("error")),false,false,200);
                JSONArray choices=response.getJSONArray("choices");
                if(choices==null || choices.isEmpty())throw new TranslationException("Translation provider returned no result",false,false,200);
                JSONObject choice=choices.getJSONObject(0),message=choice.getJSONObject("message");
                String translated=message==null?null:message.getString("content");
                ensureComplete(choice.getString("finish_reason"),translated);
                result.append(chunk.substring(0,first)).append(translated.trim()).append(chunk.substring(last));
                if(response.getString("note")!=null)note=response.getString("note");
                continue;
            }
            Map<String,Object> body=new LinkedHashMap<>();body.put("Model",model);body.put("Stream",false);body.put("Text",input);body.put("Source","zh");body.put("Target","en");body.put("Field",context);
            JSONObject response=send(JSON.toJSONString(body));
            if(response.containsKey("Error") || response.getJSONObject("ErrorMsg")!=null)throw new TranslationException("Translation provider rejected request: "+String.valueOf(response.get("Error")),false,false,200);
            JSONArray choices=response.getJSONArray("Choices");
            if(choices==null || choices.isEmpty())throw new TranslationException("Translation provider returned no result",false,false,200);
            JSONObject choice=choices.getJSONObject(0), message=choice.getJSONObject("Message");
            String translated=message==null?null:message.getString("Content");
            ensureComplete(choice.getString("FinishReason"),translated);
            result.append(chunk.substring(0,first)).append(translated.trim()).append(chunk.substring(last));
            if(response.getString("Note")!=null)note=response.getString("Note");
        }
        return new Result(result.toString(),note);
    }

    /**
     * A missing or unfamiliar finish reason is not evidence of a bad translation: only empty text, an explicit truncation
     * and an explicit rejection are. Truncation and rejection repeat for the same input, so they are reported as terminal.
     */
    private static void ensureComplete(String reason,String translated) throws TranslationException {
        if(translated==null || translated.trim().isEmpty())throw new TranslationException("Translation provider returned empty text (finish_reason="+reason+")",false,false,200);
        String key=reason==null?"":reason.trim().toLowerCase(Locale.ROOT);
        if(TRUNCATED.contains(key))throw new TranslationException("Translation was truncated by the provider (finish_reason="+reason+")",false,true,200);
        if(!key.isEmpty() && !COMPLETE.contains(key))throw new TranslationException("Translation was refused by the provider (finish_reason="+reason+")",false,true,200);
    }

    protected JSONObject sendTokenHub(String body) throws Exception {
        HttpURLConnection connection=(HttpURLConnection)new URL("https://tokenhub.tencentmaas.com/v1/api/translations").openConnection();
        connection.setConnectTimeout(5000);connection.setReadTimeout(25000);connection.setInstanceFollowRedirects(false);
        connection.setRequestMethod("POST");connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type","application/json; charset=utf-8");
        connection.setRequestProperty("Authorization","Bearer "+apiKey.trim());
        return exchange(connection,body);
    }

    protected JSONObject send(String body) throws Exception {
        long timestamp=Instant.now().getEpochSecond();String day=Instant.ofEpochSecond(timestamp).atZone(ZoneOffset.UTC).toLocalDate().toString();
        String canonical="POST\n/\n\ncontent-type:application/json; charset=utf-8\nhost:"+HOST+"\n\ncontent-type;host\n"+hex(MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8)));
        String scope=day+"/hunyuan/tc3_request";
        String toSign="TC3-HMAC-SHA256\n"+timestamp+"\n"+scope+"\n"+hex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
        byte[] signing=hmac(hmac(hmac(("TC3"+secretKey).getBytes(StandardCharsets.UTF_8),day),"hunyuan"),"tc3_request");
        String authorization="TC3-HMAC-SHA256 Credential="+secretId+"/"+scope+", SignedHeaders=content-type;host, Signature="+hex(hmac(signing,toSign));
        HttpURLConnection connection=(HttpURLConnection)new URL("https://"+HOST+"/").openConnection();
        connection.setConnectTimeout(5000);connection.setReadTimeout(25000);connection.setInstanceFollowRedirects(false);connection.setRequestMethod("POST");connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type","application/json; charset=utf-8");connection.setRequestProperty("Authorization",authorization);connection.setRequestProperty("X-TC-Action","ChatTranslations");connection.setRequestProperty("X-TC-Version","2023-09-01");connection.setRequestProperty("X-TC-Timestamp",String.valueOf(timestamp));
        JSONObject response=exchange(connection,body).getJSONObject("Response");
        if(response==null)throw new TranslationException("Invalid translation response: no Response envelope",false,false,200);return response;
    }

    /** Every failure leaves here as a TranslationException whose message names the HTTP status, so operations can tell 401 from 429 from 5xx in one log line. */
    private static JSONObject exchange(HttpURLConnection connection,String body) throws Exception {
        int code=0;
        try {
            try {
                try(OutputStream stream=connection.getOutputStream()){stream.write(body.getBytes(StandardCharsets.UTF_8));}
                code=connection.getResponseCode();
                // 401/403 wrong or revoked key, 408/429 throttling, 5xx provider outage: all fixable without touching the text.
                if(code!=200)throw new TranslationException("Translation HTTP request failed with status "+code+errorDetail(connection),code==401||code==403||code==408||code==429||code>=500,false,code);
                ByteArrayOutputStream output=new ByteArrayOutputStream();
                try(InputStream stream=connection.getInputStream()){byte[] buf=new byte[4096];int n;while((n=stream.read(buf))!=-1){if(output.size()+n>1024*1024)throw new TranslationException("Translation response too large",false,true,code);output.write(buf,0,n);}}
                JSONObject response=JSON.parseObject(new String(output.toByteArray(),StandardCharsets.UTF_8));
                if(response==null)throw new TranslationException("Invalid translation response: body is not a JSON object",false,false,code);return response;
            } catch(IOException e) {
                if(e instanceof TranslationException)throw e;
                // Connect and read timeouts, resets and DNS faults: infrastructure, never the fault of the product copy.
                throw new TranslationException("Translation transport failed ("+e.getClass().getSimpleName()+"): "+e.getMessage(),true,false,code);
            }
        } finally {connection.disconnect();}
    }

    private static String errorDetail(HttpURLConnection connection) {
        try(InputStream stream=connection.getErrorStream()) {
            if(stream==null)return "";
            ByteArrayOutputStream output=new ByteArrayOutputStream();byte[] buf=new byte[256];int n;
            while(output.size()<512 && (n=stream.read(buf))!=-1)output.write(buf,0,n);
            String text=new String(output.toByteArray(),StandardCharsets.UTF_8).replaceAll("\\s+"," ").trim();
            return text.isEmpty()?"":", body="+(text.length()>512?text.substring(0,512):text);
        } catch(Exception e) {return "";}
    }
    private static byte[] hmac(byte[] key,String text)throws Exception {Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(key,"HmacSHA256"));return mac.doFinal(text.getBytes(StandardCharsets.UTF_8));}
    private static String hex(byte[] bytes){StringBuilder result=new StringBuilder();for(byte b:bytes)result.append(String.format("%02x",b));return result.toString();}
}
