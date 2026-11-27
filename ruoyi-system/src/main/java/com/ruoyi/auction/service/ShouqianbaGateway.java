package com.ruoyi.auction.service;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.LocalDate;
import java.time.ZoneId;
import java.math.BigDecimal;
import java.util.*;
import com.alibaba.fastjson2.*;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.common.exception.ServiceException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class ShouqianbaGateway {
    @Autowired private ShouqianbaConfiguration config;
    private static final ObjectMapper STRICT=new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION).enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    protected JSONObject post(String path,JSONObject body,JSONObject terminal) throws Exception {
        if (!Arrays.asList("/terminal/checkin","/upay/v2/query","/upay/v2/refund").contains(path)) throw new IllegalArgumentException("Unsupported provider operation");
        byte[] bytes=JSON.toJSONBytes(body);
        HttpURLConnection c=(HttpURLConnection)new URL(ShouqianbaProtocol.API_ORIGIN+path).openConnection();
        c.setInstanceFollowRedirects(false);c.setConnectTimeout(5000);c.setReadTimeout(10000);c.setRequestMethod("POST");c.setDoOutput(true);
        c.setRequestProperty("Content-Type","application/json; charset=UTF-8");
        c.setRequestProperty("Authorization",ShouqianbaProtocol.apiAuthorization(terminal.getString("terminal_sn"),terminal.getString("terminal_key"),bytes));
        try {
            try(OutputStream out=c.getOutputStream()){out.write(bytes);}
            if(c.getResponseCode()!=200) throw new IOException("Provider unavailable");
            try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()) {
                byte[] b=new byte[4096];int n;while((n=in.read(b))!=-1){out.write(b,0,n);if(out.size()>262144)throw new IOException("Oversized response");}
                return parse(out.toByteArray());
            }
        } finally {c.disconnect();}
    }
    static JSONObject parse(byte[] raw) throws Exception {
        if(raw==null || raw.length==0 || raw.length>262144 || !STRICT.readTree(raw).isObject()) throw new IllegalArgumentException("Invalid JSON");
        return JSON.parseObject(new String(raw,StandardCharsets.UTF_8));
    }
    private static void persist(Path target,JSONObject value) throws Exception {
        Path temp=Files.createTempFile(target.getParent(),".sqb-",".tmp");
        try {
            try {Files.setPosixFilePermissions(temp,PosixFilePermissions.fromString("rw-------"));} catch(UnsupportedOperationException ignored) { }
            try(FileChannel ch=FileChannel.open(temp,StandardOpenOption.WRITE)){ByteBuffer b=ByteBuffer.wrap(JSON.toJSONBytes(value));while(b.hasRemaining())ch.write(b);ch.force(true);}
            Files.move(temp,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            try(FileChannel dir=FileChannel.open(target.getParent(),StandardOpenOption.READ)){dir.force(true);}
        } finally {Files.deleteIfExists(temp);}
    }
    /** Key rotation serializes across threads/processes, outside order transactions. */
    private synchronized JSONObject terminal() throws Exception {
        Path path=config.terminalPath();
        try(FileChannel channel=FileChannel.open(path.resolveSibling("terminal.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE);FileLock lock=channel.lock()) {
            JSONObject current=config.terminal();String today=LocalDate.now(ZoneId.of("Asia/Shanghai")).toString();
            if(today.equals(current.getString("checked_day")))return current;
            JSONObject pending=new JSONObject(current);pending.put("rotation_pending",true);persist(path,pending);
            JSONObject request=new JSONObject();request.put("terminal_sn",current.getString("terminal_sn"));request.put("device_id",current.getString("device_id"));
            JSONObject response=post("/terminal/checkin",request,current);
            persist(path.resolveSibling("checkin-response.json"),response);
            JSONObject next=response.getJSONObject("biz_response");
            if(!"200".equals(response.getString("result_code")) || next==null || !current.getString("terminal_sn").equals(next.getString("terminal_sn"))
                || next.getString("terminal_key")==null || !next.getString("terminal_key").matches("[0-9a-fA-F]{32}")) throw new IOException("Key rotation requires review");
            current.put("terminal_key",next.getString("terminal_key"));current.put("checked_day",today);current.put("rotation_pending",false);persist(path,current);return current;
        }
    }
    public String checkoutUrl(Map<String,Object> p) {
        try {
            JSONObject t=terminal();if(!t.getString("terminal_sn").equals(p.get("expectedTerminalSn")))throw new IllegalArgumentException("Terminal changed");
            return ShouqianbaProtocol.checkoutUrl(t.getString("terminal_sn"),t.getString("terminal_key"),p.get("paymentNo").toString(),
                new BigDecimal(p.get("amount").toString()),"翰艺商城订单 "+p.get("orderId"),
                "https://www.hanyipaimai.com/payment-return.html?orderId="+p.get("orderId"),
                "https://www.hanyipaimai.com/app/shouqianba/notify");
        } catch(Exception e) {throw new ServiceException("付款入口暂未生成，请查询付款结果后重试");}
    }
    public Trade query(String no,String expectedTerminal) {
        try {
            JSONObject t=terminal();if(!t.getString("terminal_sn").equals(expectedTerminal))throw new IllegalArgumentException("Terminal changed");
            JSONObject request=new JSONObject();request.put("terminal_sn",expectedTerminal);request.put("client_sn",no);
            JSONObject r=post("/upay/v2/query",request,t),biz=r.getJSONObject("biz_response");
            if(!"200".equals(r.getString("result_code")) || biz==null)throw new IOException("Query unavailable");
            if("UPAY_ORDER_NOT_EXISTS".equals(biz.getString("error_code")))return Trade.missing();
            if(!"SUCCESS".equals(biz.getString("result_code")) || biz.getJSONObject("data")==null)throw new IOException("Query unavailable");
            JSONObject data=biz.getJSONObject("data");
            if(data.containsKey("terminal_sn") && !expectedTerminal.equals(data.getString("terminal_sn")))throw new IOException("Terminal mismatch");
            return new Trade(data);
        } catch(Exception e){throw new ServiceException("收钱吧付款结果暂未确认，请稍后查询");}
    }
    public JSONObject verifyNotification(byte[] raw,String authorization) {
        try {if(!ShouqianbaProtocol.verifyCallback(raw,authorization,config.publicKey()))throw new IllegalArgumentException("Signature rejected");return parse(raw);}
        catch(Exception e){throw new ServiceException("收钱吧通知验签失败",401);}
    }
    /** Dedicated full refund with stable request id; confirm both order identity and net amount. */
    public boolean refundFull(String no,String expectedTerminal,String providerNo,BigDecimal amount,String requestNo) {
        try {
            Trade prior=query(no,expectedTerminal);
            if(!no.equals(prior.paymentNo)||!providerNo.equals(prior.providerNo)||!ShouqianbaProtocol.cents(amount).equals(prior.amount))throw new IOException("Refund order mismatch");
            if("REFUNDED".equals(prior.status)&&"0".equals(prior.netAmount))return true;
            if(!"PAID".equals(prior.status))return false;
            if(!prior.amount.equals(prior.netAmount))throw new IOException("Partial refund requires reconciliation");
            JSONObject t=terminal();if(!expectedTerminal.equals(t.getString("terminal_sn")))throw new IOException("Terminal mismatch");
            JSONObject request=new JSONObject();request.put("terminal_sn",expectedTerminal);request.put("client_sn",no);
            request.put("refund_request_no",requestNo);request.put("refund_amount",ShouqianbaProtocol.cents(amount));request.put("operator","live-timeout");
            JSONObject result=post("/upay/v2/refund",request,t),biz=result.getJSONObject("biz_response");
            if(!"200".equals(result.getString("result_code"))||biz==null)throw new IOException("Refund unavailable");
            // Provider acknowledgement alone is insufficient: re-query the original transaction.
            Trade checked=query(no,expectedTerminal);
            return no.equals(checked.paymentNo)&&providerNo.equals(checked.providerNo)&&ShouqianbaProtocol.cents(amount).equals(checked.amount)&&"REFUNDED".equals(checked.status)&&"0".equals(checked.netAmount);
        }catch(Exception e){throw new ServiceException("原路退款结果暂未确认");}
    }
    /**
     * Refund a persisted recharge allocation. Reuse requestNo after any timeout.
     * Query the individual refund, never infer success from another refund's net amount.
     * See https://doc.shouqianba.com/zh-cn/api/interface/query.html (refund_request_no).
     */
    public static class RefundReconciliationException extends RuntimeException {
        public RefundReconciliationException(){super("退款累计金额与账本不一致，请联系客服核对");}
    }
    public boolean refundAmount(String no,String expectedTerminal,String providerNo,BigDecimal originalAmount,BigDecimal refundAmount,String requestNo) {
        return refundAmount(no,expectedTerminal,providerNo,originalAmount,refundAmount,requestNo,originalAmount);
    }
    public boolean refundAmount(String no,String expectedTerminal,String providerNo,BigDecimal originalAmount,BigDecimal refundAmount,String requestNo,BigDecimal expectedNetBefore) {
        try {
            if(no==null||expectedTerminal==null||providerNo==null||requestNo==null||!requestNo.matches("[A-Za-z0-9_-]{1,20}"))throw new IllegalArgumentException("Invalid refund identity");
            String original=ShouqianbaProtocol.cents(originalAmount),amount=ShouqianbaProtocol.cents(refundAmount);
            if(new BigDecimal(amount).compareTo(new BigDecimal(original))>0)throw new IllegalArgumentException("Refund exceeds payment");
            String expectedNet=ShouqianbaProtocol.cents(expectedNetBefore);
            if(new BigDecimal(expectedNet).compareTo(new BigDecimal(original))>0||new BigDecimal(expectedNet).compareTo(new BigDecimal(amount))<0)throw new IllegalArgumentException("Invalid expected net amount");
            Trade prior=query(no,expectedTerminal);
            if(!no.equals(prior.paymentNo)||!providerNo.equals(prior.providerNo)||!original.equals(prior.amount))throw new IOException("Refund order mismatch");
            if(prior.netAmount==null||!prior.netAmount.matches("[0-9]{1,10}")||new BigDecimal(prior.netAmount).compareTo(new BigDecimal(original))>0)throw new IOException("Invalid net amount");
            if("PAID".equals(prior.status)&&!original.equals(prior.netAmount))throw new IOException("Payment net amount requires reconciliation");
            if(!Arrays.asList("PAID","PARTIAL_REFUNDED","REFUNDED","REFUND_INPROGRESS").contains(prior.status))return false;
            JSONObject t=terminal();if(!expectedTerminal.equals(t.getString("terminal_sn")))throw new IOException("Terminal mismatch");
            if(!"PAID".equals(prior.status)) {
                if(confirmedRefund(no,expectedTerminal,providerNo,original,amount,requestNo,t))return true;
                if("REFUND_INPROGRESS".equals(prior.status))return false;
            }
            // Unrecorded refunds in the merchant portal must be reconciled before another send.
            if(!expectedNet.equals(prior.netAmount))throw new RefundReconciliationException();
            JSONObject request=new JSONObject();request.put("terminal_sn",expectedTerminal);request.put("client_sn",no);
            request.put("refund_request_no",requestNo);request.put("refund_amount",amount);request.put("operator","recharge-refund");
            // A transport failure may follow an accepted refund. Resolve it using the same request id.
            try {post("/upay/v2/refund",request,t);}catch(Exception ignored){ }
            return confirmedRefund(no,expectedTerminal,providerNo,original,amount,requestNo,t);
        }catch(RefundReconciliationException e){throw e;}
        catch(Exception e){throw new ServiceException("原路退款结果暂未确认，请稍后查询同一笔退款");}
    }
    private boolean confirmedRefund(String no,String terminalSn,String providerNo,String original,String amount,String requestNo,JSONObject terminal) throws Exception {
        JSONObject request=new JSONObject();request.put("terminal_sn",terminalSn);request.put("client_sn",no);request.put("refund_request_no",requestNo);
        JSONObject response=post("/upay/v2/query",request,terminal),biz=response.getJSONObject("biz_response");
        if(!"200".equals(response.getString("result_code"))||biz==null)throw new IOException("Refund query unavailable");
        if(!"SUCCESS".equals(biz.getString("result_code")))return false;
        JSONObject data=biz.getJSONObject("data");
        if(data==null||!no.equals(data.getString("client_sn"))||!providerNo.equals(data.getString("sn"))||!original.equals(data.getString("total_amount")))throw new IOException("Refund query identity mismatch");
        if(data.containsKey("terminal_sn")&&!terminalSn.equals(data.getString("terminal_sn")))throw new IOException("Refund terminal mismatch");
        if(data.containsKey("refund_request_no")&&!requestNo.equals(data.getString("refund_request_no")))throw new IOException("Refund request mismatch");
        if(!"SUCCESS".equals(data.getString("status"))||!Arrays.asList("PARTIAL_REFUNDED","REFUNDED").contains(data.getString("order_status")))return false;
        if(!amount.equals(data.getString("settlement_amount")))throw new IOException("Refund operation amount mismatch");
        String net=data.getString("net_amount");
        if(net==null||!net.matches("[0-9]{1,10}")||new BigDecimal(net).compareTo(new BigDecimal(original).subtract(new BigDecimal(amount)))>0)throw new IOException("Refund net amount mismatch");
        if("REFUNDED".equals(data.getString("order_status"))&&new BigDecimal(net).signum()!=0)throw new IOException("Refund status mismatch");
        if("PARTIAL_REFUNDED".equals(data.getString("order_status"))&&new BigDecimal(net).signum()<=0)throw new IOException("Partial refund status mismatch");
        return true;
    }
    public static final class Trade {
        public final String paymentNo,providerNo,tradeNo,status,amount,netAmount,payway;
        Trade(JSONObject data) {paymentNo=data.getString("client_sn");providerNo=data.getString("sn");tradeNo=data.getString("trade_no");status=data.getString("order_status");amount=data.getString("total_amount");netAmount=data.getString("net_amount");payway=data.getString("payway");}
        static Trade missing(){JSONObject d=new JSONObject();d.put("order_status","NOT_FOUND");return new Trade(d);}
    }
}
