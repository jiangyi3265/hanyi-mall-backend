package com.ruoyi.auction.live;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import javax.servlet.ReadListener;
import javax.servlet.ServletInputStream;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletRequest;
import com.ruoyi.common.filter.RepeatableFilter;
import com.ruoyi.common.filter.RepeatedlyRequestWrapper;

/** Verifies the HTTP filter preserves provider-signed bytes before verification. */
public class LiveCallbackBodyChecks {
    static HttpServletRequest request(String path, byte[] body) {
        ByteArrayInputStream input = new ByteArrayInputStream(body);
        ServletInputStream stream = new ServletInputStream() {
            public int read() { return input.read(); }
            public boolean isFinished() { return input.available() == 0; }
            public boolean isReady() { return true; }
            public void setReadListener(ReadListener listener) { }
        };
        return (HttpServletRequest) Proxy.newProxyInstance(HttpServletRequest.class.getClassLoader(),
                new Class<?>[] {HttpServletRequest.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getServletPath": return path;
                        case "getContentType": return "application/json; charset=utf-8";
                        case "getInputStream": return stream;
                        default: return null;
                    }
                });
    }
    public static void main(String[] args) throws Exception {
        RepeatableFilter filter = new RepeatableFilter();
        ServletResponse response = (ServletResponse) Proxy.newProxyInstance(ServletResponse.class.getClassLoader(),
                new Class<?>[] {ServletResponse.class}, (proxy, method, values) -> null);
        for (String json : new String[] {"{\"EventType\":103}", "{\n  \"EventType\": 103\n}\n",
                "{\r\n  \"EventType\": 103, \"value\": \"中文\"\r\n}\r\n"}) {
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            filter.doFilter(request("/app/live/media/events", body), response, (req, res) -> {
                if (!Arrays.equals(body, req.getInputStream().readNBytes(16385)))
                    throw new AssertionError("Signed callback bytes changed by filter");
            });
        }
        filter.doFilter(request("/app/live/rooms/1/chat", "{}".getBytes(StandardCharsets.UTF_8)), response, (req, res) -> {
            if (!(req instanceof RepeatedlyRequestWrapper))
                throw new AssertionError("Unrelated JSON endpoints must retain repeatable wrapper");
        });
        System.out.println("PASS: TRTC HTTP filter preserves compact, LF, CRLF and UTF-8 signed bytes; ordinary JSON wrapper retained");
    }
}
