package com.ruoyi.auction.service;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import com.alibaba.fastjson2.*;

/**
 * The support-reply model over an OpenAI compatible /chat/completions route: DeepSeek by default (chosen 2026-09-19), Aliyun Bailian (Qwen)
 * as the alternative, picked by SUPPORT_AI_PROVIDER. The key stays on the server and never reaches a log line. Every setting reads the
 * project style property first and the environment variable second; base URL and model fall back to the chosen provider's defaults, so
 * a deployment only needs the provider and the key, and an unconfigured server simply reports available()=false.
 */
@Component
public class OpenAiCompatibleChatModelClient implements ChatModelClient {
    static final String DEEPSEEK="deepseek",BAILIAN="bailian";
    @Value("${auction.support.ai.provider:${SUPPORT_AI_PROVIDER:deepseek}}") private String provider=DEEPSEEK;
    @Value("${auction.support.ai.api-key:${SUPPORT_AI_API_KEY:}}") private String apiKey;
    // Blank means the provider default below. For Bailian the dedicated workspace domain https://{WorkspaceId}.cn-beijing.maas.aliyuncs.com/compatible-mode/v1
    // is preferred once the account exists: the shared dashscope host stops receiving new features after 2026-09-30.
    @Value("${auction.support.ai.base-url:${SUPPORT_AI_BASE_URL:}}") private String baseUrl;
    @Value("${auction.support.ai.model:${SUPPORT_AI_MODEL:}}") private String model;
    // A support answer that arrives after the customer gave up is worthless, so the read timeout is far shorter than the translation queue's.
    @Value("${auction.support.ai.read-timeout-ms:20000}") private int readTimeout=20000;
    @Value("${auction.support.ai.max-tokens:800}") private int maxTokens=800;
    /** Finish reasons that mean the text is not a whole answer: posting it would show the customer half a sentence or a filtered stub. */
    private static final Set<String> INCOMPLETE=new HashSet<>(Arrays.asList("length","content_filter"));
    /** DeepSeek's own capacity or cancellation: the question is fine and a later attempt may land. */
    private static final Set<String> PROVIDER_SIDE=new HashSet<>(Arrays.asList("insufficient_system_resource","aborted"));
    private static boolean configured(String value) { return value!=null && !value.trim().isEmpty(); }
    /** Unknown names answer null, which makes available() false: a typo in the environment hands customers to people instead of failing requests. */
    private String kind() {
        String name=configured(provider)?provider.trim().toLowerCase(Locale.ROOT):DEEPSEEK;
        return DEEPSEEK.equals(name) || BAILIAN.equals(name)?name:null;
    }
    /** A key is printable ASCII without spaces. Anything else (a line break pasted into the env file, say) would make HttpURLConnection throw
     *  an exception whose message quotes the whole header, key included, straight into the support log table and the server log. */
    private static boolean validKey(String value) { return configured(value) && value.trim().matches("[\\x21-\\x7E]+"); }
    public boolean available() { return kind()!=null && validKey(apiKey); }
    public String provider() { return kind()==null?String.valueOf(provider):kind(); }
    @Override public String problem() {
        if(kind()==null)return "服务商名称无法识别："+provider+"（SUPPORT_AI_PROVIDER 应为 deepseek 或 bailian）";
        if(configured(apiKey) && !validKey(apiKey))return "模型密钥含空格、换行等非法字符，请检查 SUPPORT_AI_API_KEY";
        return null;
    }
    public String model() {
        if(configured(model))return model.trim();
        if(kind()==null)return null;
        // deepseek-flash is DeepSeek-V4.1-Flash, the provider's recommended model (api-docs.deepseek.com, checked 2026-09-19).
        return BAILIAN.equals(kind())?"qwen3.8-flash":"deepseek-flash";
    }
    String endpoint() {
        String base=configured(baseUrl)?baseUrl.trim():BAILIAN.equals(kind())?"https://dashscope.aliyuncs.com/compatible-mode/v1":"https://api.deepseek.com";
        return base.replaceAll("/+$","")+"/chat/completions";
    }

    public String complete(String system,String user) throws Exception { return call(system,user).text; }
    @Override public Usage call(String system,String user) throws Exception {
        if(!available())throw new ModelException("Support AI model is not configured",false,0);
        return parse(exchange(JSON.toJSONString(body(system,user))));
    }

    /** Thinking tokens are billed as output and add seconds to a reply nobody reads: a customer service turn must never think out loud.
     *  DeepSeek thinks by default and is switched off with thinking.type=disabled; in that mode temperature applies and top_p is fixed at 1.
     *  JSON output mode is left off on purpose: DeepSeek documents that it may return empty content, and the prompt already asks for one
     *  JSON object that SupportAiText.json extracts. */
    Map<String,Object> body(String system,String user) {
        Map<String,Object> body=new LinkedHashMap<>();body.put("model",model());body.put("stream",false);
        if(BAILIAN.equals(kind())) { body.put("enable_thinking",false);body.put("top_p",0.8); }
        else body.put("thinking",Collections.singletonMap("type","disabled"));
        body.put("temperature",0.2);body.put("max_tokens",Math.max(256,maxTokens));
        List<Map<String,Object>> messages=new ArrayList<>();messages.add(message("system",system));messages.add(message("user",user));
        body.put("messages",messages);
        return body;
    }
    private static Map<String,Object> message(String role,String content) { Map<String,Object> row=new LinkedHashMap<>();row.put("role",role);row.put("content",content==null?"":content);return row; }

    static Usage parse(JSONObject response) throws ModelException {
        if(response.containsKey("error"))throw new ModelException("Model rejected the request: "+String.valueOf(response.get("error")),false,200);
        JSONArray choices=response.getJSONArray("choices");
        if(choices==null || choices.isEmpty())throw new ModelException("Model returned no choice",false,200);
        JSONObject choice=choices.getJSONObject(0),message=choice.getJSONObject("message");
        String text=message==null?null:message.getString("content"),reason=choice.getString("finish_reason");
        String key=reason==null?"":reason.trim().toLowerCase(Locale.ROOT);
        // Rejected replies are still billed, so their tokens ride on the exception and count against the daily ceiling.
        JSONObject usage=response.getJSONObject("usage");
        int prompt=usage==null?0:usage.getIntValue("prompt_tokens"),completion=usage==null?0:usage.getIntValue("completion_tokens");
        if(PROVIDER_SIDE.contains(key))throw new ModelException("Model stopped on the provider side (finish_reason="+reason+")",true,200).tokens(prompt,completion);
        // A truncated or filtered answer is worse than no answer here: the queue must hand the thread to a human, not post half a sentence.
        if(INCOMPLETE.contains(key))throw new ModelException("Model answer is incomplete (finish_reason="+reason+")",false,200).tokens(prompt,completion);
        if(text==null || text.trim().isEmpty())throw new ModelException("Model returned empty text (finish_reason="+reason+")",false,200).tokens(prompt,completion);
        return new Usage(text.trim(),prompt,completion);
    }

    /** Every failure leaves here as a ModelException whose message names the HTTP status, so operations can tell 401 from 429 from 5xx in one log line. */
    protected JSONObject exchange(String body) throws Exception {
        if(!validKey(apiKey))throw new ModelException("Support AI API key is missing or malformed",false,0);
        HttpURLConnection connection=(HttpURLConnection)new URL(endpoint()).openConnection();
        connection.setConnectTimeout(5000);connection.setReadTimeout(Math.max(5000,readTimeout));connection.setInstanceFollowRedirects(false);
        connection.setRequestMethod("POST");connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type","application/json; charset=utf-8");
        connection.setRequestProperty("Authorization","Bearer "+apiKey.trim());
        // setReadTimeout bounds each read, not the call. Under load DeepSeek answers 200 at once and then sends a blank keep-alive line every
        // few seconds for up to ten minutes, which would hold one of the two support workers the whole time. This is the whole-call budget.
        long deadline=System.currentTimeMillis()+Math.max(5000,readTimeout);
        int code=0;
        try {
            try {
                try(OutputStream stream=connection.getOutputStream()){stream.write(body.getBytes(StandardCharsets.UTF_8));}
                code=connection.getResponseCode();
                if(code!=200)throw new ModelException("Support AI HTTP request failed with status "+code+errorDetail(connection),retryable(code),code);
                ByteArrayOutputStream output=new ByteArrayOutputStream();
                try(InputStream stream=connection.getInputStream()){byte[] buf=new byte[4096];int n;while((n=stream.read(buf))!=-1){
                    if(System.currentTimeMillis()>deadline)throw new ModelException("Support AI reply took longer than "+Math.max(5000,readTimeout)+"ms (provider queueing)",true,code);
                    if(output.size()+n>1024*1024)throw new ModelException("Support AI response too large",false,code);output.write(buf,0,n);
                }}
                String text=new String(output.toByteArray(),StandardCharsets.UTF_8).trim();
                // Only keep-alive lines and then a close: the provider gave up on the request before answering, which is its capacity, not the question.
                if(text.isEmpty())throw new ModelException("Support AI returned an empty body",true,code);
                JSONObject response;
                // fastjson2 throws a RuntimeException for non-JSON; its message may quote the body, so a fixed message replaces it.
                try { response=JSON.parseObject(text); } catch(JSONException e) { throw new ModelException("Invalid support AI response: body is not JSON",true,code); }
                if(response==null)throw new ModelException("Invalid support AI response: body is not a JSON object",false,code);return response;
            } catch(IOException e) {
                if(e instanceof ModelException)throw e;
                // Connect and read timeouts, resets and DNS faults: infrastructure, never the fault of the customer's wording.
                throw new ModelException("Support AI transport failed ("+e.getClass().getSimpleName()+"): "+e.getMessage(),true,code);
            }
        } finally {connection.disconnect();}
    }
    /** 401/403 wrong or revoked key, 402 DeepSeek balance used up, 408/429 throttling, 5xx provider outage: all fixable without touching the
     *  question, so the queue backs off and retries. 400/422 are a malformed request and would fail the same way again. */
    static boolean retryable(int code) { return code==401 || code==402 || code==403 || code==408 || code==429 || code>=500; }

    /** First 512 bytes of the provider's error body. The request headers, and with them the key, are never read back or printed. */
    private static String errorDetail(HttpURLConnection connection) {
        try(InputStream stream=connection.getErrorStream()) {
            if(stream==null)return "";
            ByteArrayOutputStream output=new ByteArrayOutputStream();byte[] buf=new byte[256];int n;
            while(output.size()<512 && (n=stream.read(buf))!=-1)output.write(buf,0,n);
            String text=new String(output.toByteArray(),StandardCharsets.UTF_8).replaceAll("\\s+"," ").trim();
            return text.isEmpty()?"":", body="+(text.length()>512?text.substring(0,512):text);
        } catch(Exception e) {return "";}
    }
}
