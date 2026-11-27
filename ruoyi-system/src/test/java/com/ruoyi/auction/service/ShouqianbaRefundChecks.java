package com.ruoyi.auction.service;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.math.BigDecimal;
import java.util.*;

/** Tests the real refund gateway's identity/amount checks with in-memory provider responses. */
public class ShouqianbaRefundChecks {
    static JSONObject obj(Object... values){JSONObject o=new JSONObject();for(int i=0;i<values.length;i+=2)o.put(values[i].toString(),values[i+1]);return o;}
    static JSONObject trade(String status,String payment,String provider,String amount,String net){return obj("result_code","200","biz_response",obj("result_code","SUCCESS","data",obj("client_sn",payment,"sn",provider,"terminal_sn","TESTTERMINAL","total_amount",amount,"net_amount",net,"order_status",status)));}
    static class Gateway extends ShouqianbaGateway {
        Deque<JSONObject> queries=new ArrayDeque<>();int refunds;boolean failRefund;
        @Override protected JSONObject post(String path,JSONObject body,JSONObject terminal)throws Exception {
            if("/upay/v2/query".equals(path))return queries.removeFirst();
            if(!"/upay/v2/refund".equals(path))throw new AssertionError("Unexpected provider operation");
            if(!"LR123".equals(body.getString("refund_request_no"))||!"1990".equals(body.getString("refund_amount"))||!"PAY123".equals(body.getString("client_sn")))throw new AssertionError("Refund request changed");
            refunds++;if(failRefund)throw new java.io.IOException("Simulated timeout");return obj("result_code","200","biz_response",obj("result_code","SUCCESS"));
        }
        boolean refund(){return refundFull("PAY123","TESTTERMINAL","PROVIDER123",new BigDecimal("19.90"),"LR123");}
    }
    static void check(boolean value){if(!value)throw new AssertionError("Refund check failed");}
    static void denied(Gateway g){try{g.refund();}catch(ServiceException expected){return;}throw new AssertionError("Expected rejection");}
    static class PartialGateway extends ShouqianbaGateway {
        Deque<JSONObject> orders=new ArrayDeque<>(),refundResults=new ArrayDeque<>();int refunds;boolean timeout;
        @Override protected JSONObject post(String path,JSONObject body,JSONObject terminal)throws Exception {
            if("/upay/v2/query".equals(path)) {
                if(body.containsKey("refund_request_no")) {check("RF123".equals(body.getString("refund_request_no")));return refundResults.removeFirst();}
                return orders.removeFirst();
            }
            check("/upay/v2/refund".equals(path));
            check("RF123".equals(body.getString("refund_request_no"))&&"600".equals(body.getString("refund_amount"))&&"PAY123".equals(body.getString("client_sn")));
            refunds++;if(timeout)throw new java.io.IOException("Simulated timeout");return obj("result_code","200","biz_response",obj("result_code","REFUND_SUCCESS"));
        }
        boolean refund(){return refundAmount("PAY123","TESTTERMINAL","PROVIDER123",new BigDecimal("19.90"),new BigDecimal("6.00"),"RF123");}
        boolean refundAfterRecordedPartial(){return refundAmount("PAY123","TESTTERMINAL","PROVIDER123",new BigDecimal("19.90"),new BigDecimal("6.00"),"RF123",new BigDecimal("13.90"));}
    }
    static JSONObject partialResult(String operationAmount,String net,String requestNo){JSONObject response=trade("PARTIAL_REFUNDED","PAY123","PROVIDER123","1990",net);JSONObject data=response.getJSONObject("biz_response").getJSONObject("data");data.put("settlement_amount",operationAmount);data.put("refund_request_no",requestNo);data.put("status","SUCCESS");return response;}
    static void partialChecks(java.lang.reflect.Field config,Path terminal)throws Exception {
        JSONObject paid=trade("PAID","PAY123","PROVIDER123","1990","1990"),part=trade("PARTIAL_REFUNDED","PAY123","PROVIDER123","1990","1390"),good=partialResult("600","1390","RF123");
        PartialGateway p=new PartialGateway();config.set(p,new ShouqianbaConfiguration(k->"SQB_TERMINAL_FILE".equals(k)?terminal.toString():null));
        p.orders.add(paid);p.refundResults.add(good);check(p.refund());check(p.refunds==1);
        p.orders.add(part);p.refundResults.add(good);check(p.refund());check(p.refunds==1); // same refund query recovers without a second send
        p.orders.add(paid);p.timeout=true;p.refundResults.add(good);check(p.refund());check(p.refunds==2);p.timeout=false;
        for(JSONObject wrong:Arrays.asList(partialResult("500","1390","RF123"),partialResult("600","1990","RF123"),partialResult("600","1390","OTHER"))) {
            p.orders.add(paid);p.refundResults.add(wrong);boolean rejected=false;try{p.refund();}catch(ServiceException expected){rejected=true;}check(rejected);
        }
        JSONObject wrongIdentity=partialResult("600","1390","RF123");wrongIdentity.getJSONObject("biz_response").getJSONObject("data").put("sn","OTHER");
        p.orders.add(paid);p.refundResults.add(wrongIdentity);boolean denied=false;try{p.refund();}catch(ServiceException expected){denied=true;}check(denied);
        JSONObject pending=partialResult("600","1390","RF123");pending.getJSONObject("biz_response").getJSONObject("data").put("status","INPROGRESS");
        p.orders.add(paid);p.refundResults.add(pending);check(!p.refund());
        // A different successful partial refund cannot be mistaken for this request.
        JSONObject missing=obj("result_code","200","biz_response",obj("result_code","FAIL","error_code","REFUND_NOT_FOUND"));
        int before=p.refunds;p.orders.add(part);p.refundResults.add(missing);boolean manualDenied=false;
        try{p.refund();}catch(ShouqianbaGateway.RefundReconciliationException expected){manualDenied=true;}check(manualDenied);check(p.refunds==before);
        p.orders.add(part);p.refundResults.add(missing);p.refundResults.add(partialResult("600","790","RF123"));check(p.refundAfterRecordedPartial());check(p.refunds==before+1);
        // Invalid amounts and over-length request keys never reach the transport.
        for(BigDecimal bad:Arrays.asList(BigDecimal.ZERO,new BigDecimal("-1"),new BigDecimal("20"),new BigDecimal("1.001"))) {
            boolean rejected=false;try{p.refundAmount("PAY123","TESTTERMINAL","PROVIDER123",new BigDecimal("19.90"),bad,"RF123");}catch(ServiceException expected){rejected=true;}check(rejected);
        }
        System.out.println("PASS: SQB partial refund scoped-query, amount/identity validation, pending/timeout recovery and stable request id (mock transport only)");
    }
    public static void main(String[] args)throws Exception {
        Path folder=Files.createTempDirectory("hanyi-sqb-refund-test-");Path terminal=folder.resolve("terminal.json");
        try {
            Files.write(terminal,obj("app_id","2026102000013679","terminal_sn","TESTTERMINAL","terminal_key","00000000000000000000000000000000","device_id","hanyi-www-h5-prod-v1","checked_day",LocalDate.now(ZoneId.of("Asia/Shanghai")).toString()).toJSONString().getBytes(StandardCharsets.UTF_8));
            Gateway g=new Gateway();java.lang.reflect.Field f=ShouqianbaGateway.class.getDeclaredField("config");f.setAccessible(true);f.set(g,new ShouqianbaConfiguration(k->"SQB_TERMINAL_FILE".equals(k)?terminal.toString():null));
            JSONObject paid=trade("PAID","PAY123","PROVIDER123","1990","1990"),refunded=trade("REFUNDED","PAY123","PROVIDER123","1990","0");
            g.queries.add(paid);g.queries.add(refunded);check(g.refund());check(g.refunds==1);
            g.queries.add(refunded);check(g.refund());check(g.refunds==1); // query-confirmed retry never refunds twice
            for(JSONObject wrong:Arrays.asList(trade("PAID","OTHER","PROVIDER123","1990","1990"),trade("PAID","PAY123","OTHER","1990","1990"),trade("PAID","PAY123","PROVIDER123","1900","1900"),trade("PAID","PAY123","PROVIDER123","1990","1000"))) {g.queries.add(wrong);denied(g);check(g.refunds==1);}
            g.queries.add(trade("REFUND_INPROGRESS","PAY123","PROVIDER123","1990","1990"));check(!g.refund());check(g.refunds==1);
            g.queries.add(paid);g.queries.add(paid);check(!g.refund());check(g.refunds==2); // acknowledgement is not proof of refund
            g.queries.add(paid);g.failRefund=true;denied(g);g.queries.add(refunded);check(g.refund());check(g.refunds==3);
            System.out.println("PASS: SQB refund identity, amount, partial-refund rejection, pending outcome and timeout recovery (mock transport only)");
            partialChecks(f,terminal);
        }finally{Files.deleteIfExists(folder.resolve("terminal.lock"));Files.deleteIfExists(terminal);Files.deleteIfExists(folder);}
    }
}
