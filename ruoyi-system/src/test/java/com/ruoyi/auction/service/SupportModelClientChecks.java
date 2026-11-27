package com.ruoyi.auction.service;

import java.io.*;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import com.alibaba.fastjson2.*;
import com.sun.net.httpserver.*;

/** The support model client: provider defaults, the request body each provider gets, how replies and failures are classified, and the real
 *  HTTP path against a local stand-in server (Authorization header, DeepSeek keep-alive lines, empty and non-JSON bodies, error statuses). */
public final class SupportModelClientChecks {
    static void equal(Object a,Object b){if(!Objects.equals(a,b))throw new AssertionError(a+" != "+b);}
    static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);}
    static void set(Object target,String field,Object value)throws Exception{Field f=OpenAiCompatibleChatModelClient.class.getDeclaredField(field);f.setAccessible(true);f.set(target,value);}
    static final List<String> sent=new ArrayList<>();
    static String reply="{\"choices\":[{\"message\":{\"content\":\"  {\\\"answerable\\\":true}  \",\"reasoning_content\":null},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":120,\"completion_tokens\":30}}";
    static OpenAiCompatibleChatModelClient client(String provider,String key)throws Exception {
        OpenAiCompatibleChatModelClient client=new OpenAiCompatibleChatModelClient(){
            @Override protected JSONObject exchange(String body){sent.add(body);return JSON.parseObject(reply);}
        };
        set(client,"provider",provider);set(client,"apiKey",key);set(client,"baseUrl","");set(client,"model","");
        return client;
    }
    static ChatModelClient.ModelException failure(String response){
        try{OpenAiCompatibleChatModelClient.parse(JSON.parseObject(response));}catch(ChatModelClient.ModelException e){return e;}
        throw new AssertionError("accepted: "+response);
    }
    /** A local stand-in for the provider, so the untouched exchange() runs end to end. */
    static void network()throws Exception {
        String[] mode={"ok"};String[] seenAuth={null};String[] seenBody={null};
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/chat/completions",exchange->{
            try {
                seenAuth[0]=exchange.getRequestHeaders().getFirst("Authorization");
                try(InputStream in=exchange.getRequestBody()){ByteArrayOutputStream b=new ByteArrayOutputStream();byte[] buf=new byte[4096];int n;while((n=in.read(buf))!=-1)b.write(buf,0,n);seenBody[0]=new String(b.toByteArray(),StandardCharsets.UTF_8);}
                if(mode[0].startsWith("status:")){byte[] err="{\"error\":{\"message\":\"x\"}}".getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(Integer.parseInt(mode[0].substring(7)),err.length);exchange.getResponseBody().write(err);return;}
                exchange.sendResponseHeaders(200,0);OutputStream out=exchange.getResponseBody();
                if("keepalive".equals(mode[0])) {
                    // DeepSeek under load: headers at once, then a blank line every second while the request waits for capacity.
                    for(int i=0;i<12;i++){out.write('\n');out.flush();Thread.sleep(1000);}
                }
                String reply="whitespace".equals(mode[0])?"\n\n\n":"html".equals(mode[0])?"<html>gateway error</html>":
                    "{\"choices\":[{\"message\":{\"content\":\"{\\\"answerable\\\":true}\"},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":5}}";
                out.write(reply.getBytes(StandardCharsets.UTF_8));
            } catch(Exception ignored) {
                // The client hanging up mid keep-alive is the expected outcome of that case.
            } finally {exchange.close();}
        });
        server.start();
        try {
            OpenAiCompatibleChatModelClient live=new OpenAiCompatibleChatModelClient();
            set(live,"provider","deepseek");set(live,"apiKey","test-key");set(live,"model","");set(live,"baseUrl","http://127.0.0.1:"+server.getAddress().getPort()+"/v1/");
            set(live,"readTimeout",5000);
            equal(live.call("s","u").text,"{\"answerable\":true}");
            equal(seenAuth[0],"Bearer test-key");equal(JSON.parseObject(seenBody[0]).getJSONObject("thinking").getString("type"),"disabled");
            // Keep-alive lines reset the per-read timeout; the whole-call deadline must still end the call well before the 12 s the server keeps going.
            mode[0]="keepalive";long started=System.currentTimeMillis();
            try{live.call("s","u");throw new AssertionError("keep-alive call was not cut off");}
            catch(ChatModelClient.ModelException e){long took=System.currentTimeMillis()-started;check(e.retryable,"a provider queueing timeout must be retryable");check(took<9000,"deadline not enforced: "+took+"ms");}
            mode[0]="whitespace";
            try{live.call("s","u");throw new AssertionError("empty body accepted");}catch(ChatModelClient.ModelException e){check(e.retryable,"an empty body is the provider's capacity, not the question");}
            mode[0]="html";
            try{live.call("s","u");throw new AssertionError("non-JSON body accepted");}catch(ChatModelClient.ModelException e){check(e.retryable,"a non-JSON body is infrastructure");check(!e.getMessage().contains("gateway"),"body echoed into the message");}
            mode[0]="status:402";
            try{live.call("s","u");throw new AssertionError("402 accepted");}catch(ChatModelClient.ModelException e){equal(e.httpStatus,402);check(e.retryable,"insufficient balance should back off and retry");check(!e.getMessage().contains("test-key"),"key in message");}
            mode[0]="status:422";
            try{live.call("s","u");throw new AssertionError("422 accepted");}catch(ChatModelClient.ModelException e){equal(e.httpStatus,422);check(!e.retryable,"a malformed request fails the same way again");}
        } finally {server.stop(0);}
    }
    public static void main(String[] args)throws Exception {
        // No key: not available, and a call is refused before any request leaves the server.
        OpenAiCompatibleChatModelClient off=client("deepseek","");
        equal(off.available(),false);
        try{off.call("s","u");throw new AssertionError("unconfigured call ran");}catch(ChatModelClient.ModelException e){equal(e.retryable,false);}
        equal(sent.size(),0);

        // DeepSeek is the default provider: official host, deepseek-flash, thinking switched off, no Bailian-only fields.
        OpenAiCompatibleChatModelClient deepseek=client(null,"test-key");
        equal(deepseek.available(),true);equal(deepseek.provider(),"deepseek");equal(deepseek.model(),"deepseek-flash");
        equal(deepseek.endpoint(),"https://api.deepseek.com/chat/completions");
        ChatModelClient.Usage usage=deepseek.call("系统提示","用户问题");
        equal(usage.text,"{\"answerable\":true}");equal(usage.promptTokens,120);equal(usage.completionTokens,30);
        JSONObject body=JSON.parseObject(sent.get(sent.size()-1));
        equal(body.getString("model"),"deepseek-flash");equal(body.getJSONObject("thinking").getString("type"),"disabled");
        check(!body.containsKey("enable_thinking") && !body.containsKey("top_p") && !body.containsKey("reasoning_effort"),"DeepSeek body carries fields meant for another mode or provider: "+body);
        check(!body.containsKey("response_format"),"JSON output mode must stay off: DeepSeek documents occasional empty content in that mode");
        equal(body.getBigDecimal("temperature").doubleValue(),0.2);equal(body.getIntValue("max_tokens"),800);equal(body.getBoolean("stream"),false);
        JSONArray messages=body.getJSONArray("messages");
        equal(messages.getJSONObject(0).getString("role"),"system");equal(messages.getJSONObject(0).getString("content"),"系统提示");
        equal(messages.getJSONObject(1).getString("role"),"user");equal(messages.getJSONObject(1).getString("content"),"用户问题");
        check(!sent.get(sent.size()-1).contains("test-key"),"The key must travel only in the Authorization header, never in the body");
        equal(client(" DeepSeek ","k").provider(),"deepseek");

        // Bailian stays selectable with its own defaults and its own thinking switch.
        OpenAiCompatibleChatModelClient bailian=client("bailian","test-key");
        equal(bailian.model(),"qwen3.8-flash");equal(bailian.endpoint(),"https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions");
        bailian.call("s","u");body=JSON.parseObject(sent.get(sent.size()-1));
        equal(body.getBoolean("enable_thinking"),false);equal(body.getBigDecimal("top_p").doubleValue(),0.8);check(!body.containsKey("thinking"),"Bailian got DeepSeek's thinking object");

        // Explicit base URL and model win over the provider defaults; a trailing slash does not double up.
        set(deepseek,"baseUrl","https://gateway.example/v1/");set(deepseek,"model","deepseek-v4-pro");
        equal(deepseek.endpoint(),"https://gateway.example/v1/chat/completions");equal(deepseek.model(),"deepseek-v4-pro");

        // An unknown provider name is not available, so the queue hands customers to people instead of sending malformed requests.
        OpenAiCompatibleChatModelClient typo=client("deepsek","test-key");equal(typo.available(),false);equal(typo.provider(),"deepsek");

        // Replies that must never be posted, and which of them are worth another attempt.
        equal(failure("{\"choices\":[{\"message\":{\"content\":\"半句\"},\"finish_reason\":\"length\"}]}").retryable,false);
        equal(failure("{\"choices\":[{\"message\":{\"content\":\"\"},\"finish_reason\":\"content_filter\"}]}").retryable,false);
        equal(failure("{\"choices\":[{\"message\":{\"content\":\"\"},\"finish_reason\":\"insufficient_system_resource\"}]}").retryable,true);
        equal(failure("{\"choices\":[{\"message\":{\"content\":\"x\"},\"finish_reason\":\"aborted\"}]}").retryable,true);
        equal(failure("{\"choices\":[{\"message\":{\"content\":\"   \"},\"finish_reason\":\"stop\"}]}").retryable,false);
        equal(failure("{\"choices\":[]}").retryable,false);
        equal(failure("{\"error\":{\"message\":\"bad\"}}").retryable,false);
        // Thinking output, if a provider ever sends it anyway, is not part of the answer.
        equal(OpenAiCompatibleChatModelClient.parse(JSON.parseObject("{\"choices\":[{\"message\":{\"content\":\"答\",\"reasoning_content\":\"想了很久\"},\"finish_reason\":\"stop\"}]}")).text,"答");

        // Rejected replies are still billed: the tokens ride on the exception so the daily ceiling counts them.
        ChatModelClient.ModelException billed=failure("{\"choices\":[{\"message\":{\"content\":\"半句\"},\"finish_reason\":\"length\"}],\"usage\":{\"prompt_tokens\":300,\"completion_tokens\":800}}");
        equal(billed.promptTokens,300);equal(billed.completionTokens,800);

        // A key with a line break in it is never put into a header (HttpURLConnection would quote the key in its exception), and the console is told why.
        OpenAiCompatibleChatModelClient broken=client("deepseek","sk-abc\nsk-def");
        equal(broken.available(),false);check(broken.problem().contains("非法字符"),"malformed key not reported: "+broken.problem());
        try{broken.call("s","u");throw new AssertionError("malformed key was used");}catch(ChatModelClient.ModelException e){check(!e.getMessage().contains("sk-abc"),"key leaked into the message");}
        // An unknown provider names itself in the console instead of pretending to be deepseek-flash with no key.
        equal(typo.model(),null);check(typo.problem().contains("deepsek"),"unknown provider not named: "+typo.problem());
        equal(deepseek.problem(),null);

        // HTTP statuses: account and capacity problems retry with backoff (402 is DeepSeek's insufficient balance); malformed requests do not.
        for(int code:new int[]{401,402,403,408,429,500,503})equal(OpenAiCompatibleChatModelClient.retryable(code),true);
        for(int code:new int[]{400,404,422})equal(OpenAiCompatibleChatModelClient.retryable(code),false);
        network();
        System.out.println("PASS SupportModelClientChecks: DeepSeek default (deepseek-flash, thinking disabled, no JSON mode), Bailian alternative, overrides, unknown provider, incomplete/filtered/empty replies with billed tokens, malformed key, retryable statuses, real HTTP path (auth header, keep-alive deadline, empty and non-JSON bodies, 402/422)");
    }
}
