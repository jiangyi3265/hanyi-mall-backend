package com.ruoyi.web.controller.auction;

import javax.servlet.http.HttpServletRequest;

/** Production nginx replaces X-Real-IP. Only trust it from the local reverse proxy. */
final class LiveClientIp {
    private LiveClientIp() {}
    static String read(HttpServletRequest request) {
        String remote=request.getRemoteAddr();
        if("127.0.0.1".equals(remote)||"::1".equals(remote)||"0:0:0:0:0:0:0:1".equals(remote)) {
            String value=request.getHeader("X-Real-IP");
            if(value!=null&&value.matches("[0-9a-fA-F:.]{3,45}")) {
                try {return java.net.InetAddress.getByName(value).getHostAddress();}catch(java.net.UnknownHostException ignored) {}
            }
        }
        return remote;
    }
}
