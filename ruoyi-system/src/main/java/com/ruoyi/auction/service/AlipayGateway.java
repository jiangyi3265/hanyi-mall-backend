package com.ruoyi.auction.service;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.TimeZone;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import com.alibaba.fastjson2.JSON;
import com.alipay.api.*;
import com.alipay.api.internal.util.AlipaySignature;
import com.alipay.api.request.*;
import com.alipay.api.response.*;
import com.ruoyi.common.exception.ServiceException;

/** Uses the official SDK for RSA2 request signatures and response verification. */
@Component
public class AlipayGateway {
    @Autowired private AlipayConfiguration config;
    private AlipayClient client() throws Exception {
        if (!config.credentialsReady()) throw new ServiceException("支付宝商户配置不完整");
        AlipayConfig c=new AlipayConfig(); c.setServerUrl(config.gateway()); c.setAppId(config.appId());
        c.setPrivateKey(config.privateKey()); c.setCharset("UTF-8"); c.setFormat("json"); c.setSignType("RSA2");
        c.setConnectTimeout(5000); c.setReadTimeout(10000);
        if (config.certificateMode()) {
            c.setAppCertPath(config.value("ALIPAY_APP_CERT_FILE",""));
            c.setAlipayPublicCertPath(config.value("ALIPAY_PUBLIC_CERT_FILE",""));
            c.setRootCertPath(config.value("ALIPAY_ROOT_CERT_FILE",""));
        } else c.setAlipayPublicKey(config.publicKey());
        return new DefaultAlipayClient(c);
    }
    private <T extends AlipayResponse> T execute(AlipayRequest<T> request) throws Exception {
        AlipayClient client=client();
        return config.certificateMode()?client.certificateExecute(request):client.execute(request);
    }
    public String checkoutUrl(Map<String,Object> p) {
        try {
            SimpleDateFormat date=new SimpleDateFormat("yyyy-MM-dd HH:mm:ss"); date.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
            Map<String,Object> body=new HashMap<>(); body.put("out_trade_no",p.get("paymentNo"));
            body.put("total_amount",p.get("amount").toString()); body.put("subject","中国翰艺订单 "+p.get("orderNo"));
            body.put("seller_id",p.get("expectedSellerId")); body.put("product_code","QUICK_WAP_WAY");
            body.put("time_expire",date.format((Date)p.get("payableUntil")));
            String back=config.siteOrigin()+"/#/pages/product/order_detail?id="+p.get("orderId")+"&payment=alipay";
            body.put("quit_url",back);
            AlipayTradeWapPayRequest request=new AlipayTradeWapPayRequest(); request.setBizContent(JSON.toJSONString(body));
            request.setNotifyUrl(config.notifyUrl()); request.setReturnUrl(back);
            String url=client().pageExecute(request,"GET").getBody();
            if (url==null || !url.startsWith(config.gateway()+"?")) throw new IllegalStateException("Invalid gateway URL");
            return url;
        } catch (Exception e) { throw new ServiceException("支付宝付款入口暂时无法生成，请稍后重试"); }
    }
    public Trade query(String paymentNo) {
        try {
            AlipayTradeQueryRequest req=new AlipayTradeQueryRequest(); req.setBizContent(JSON.toJSONString(java.util.Collections.singletonMap("out_trade_no",paymentNo)));
            AlipayTradeQueryResponse r=execute(req);
            if (!r.isSuccess()) {
                if ("ACQ.TRADE_NOT_EXIST".equals(r.getSubCode())) return Trade.missing();
                throw new IllegalStateException("Query unavailable");
            }
            return new Trade(r.getOutTradeNo(),r.getTradeNo(),r.getTradeStatus(),r.getTotalAmount());
        } catch (Exception e) { throw new ServiceException("支付宝付款结果暂未确认，请稍后查询，勿重复付款"); }
    }
    public boolean close(String paymentNo) {
        try {
            AlipayTradeCloseRequest req=new AlipayTradeCloseRequest(); req.setBizContent(JSON.toJSONString(java.util.Collections.singletonMap("out_trade_no",paymentNo)));
            AlipayTradeCloseResponse r=execute(req);
            return r.isSuccess() && paymentNo.equals(r.getOutTradeNo());
        } catch (Exception e) { return false; }
    }
    public boolean verifyNotification(Map<String,String> params) {
        if (!"RSA2".equals(params.get("sign_type")) || !config.credentialsReady()) return false;
        try {
            Map<String,String> copy=new HashMap<>(params);
            return config.certificateMode()
                ? AlipaySignature.rsaCertCheckV1(copy,config.value("ALIPAY_PUBLIC_CERT_FILE",""),"UTF-8","RSA2")
                : AlipaySignature.rsaCheckV1(copy,config.publicKey(),"UTF-8","RSA2");
        } catch (Exception e) { return false; }
    }
    public static final class Trade {
        public final String paymentNo,tradeNo,status,amount;
        public Trade(String paymentNo,String tradeNo,String status,String amount) { this.paymentNo=paymentNo;this.tradeNo=tradeNo;this.status=status;this.amount=amount; }
        static Trade missing() { return new Trade(null,null,"NOT_FOUND",null); }
    }
}
