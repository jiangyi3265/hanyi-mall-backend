package com.ruoyi.auction.service;

import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.sql.Timestamp;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import com.ruoyi.auction.live.LiveStore;
import com.ruoyi.common.exception.ServiceException;
import com.tencentcloudapi.common.Credential;
import com.tencentcloudapi.common.profile.ClientProfile;
import com.tencentcloudapi.common.profile.HttpProfile;
import com.tencentcloudapi.sms.v20210111.SmsClient;
import com.tencentcloudapi.sms.v20210111.models.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import static com.ruoyi.auction.live.LiveRules.*;

/** Six-digit, one-use SMS challenges. No OTPs, phone numbers or provider secrets in logs. */
@Service
public class PhoneVerification {
    @Autowired LiveStore db;
    @Autowired PlatformTransactionManager transactions;
    @Value("${account.sms.enabled:false}") boolean enabled;
    @Value("${account.sms.secret-id:}") String secretId;
    @Value("${account.sms.secret-key:}") String secretKey;
    @Value("${account.sms.app-id:}") String appId;
    @Value("${account.sms.sign:}") String sign;
    @Value("${account.sms.template-id:}") String template;
    @Value("${account.sms.international-template-id:}") String internationalTemplate;
    @Value("${account.sms.region:ap-guangzhou}") String region;
    @Value("${account.sms.daily-limit:500}") int dailyLimit;
    private final SecureRandom random=new SecureRandom();
    public boolean enabled(){return enabled;}
    public boolean ready(){return enabled&&!blank(secretId)&&!blank(secretKey)&&!blank(appId)&&!blank(template)&&!blank(sign);}
    private static boolean blank(String s){return s==null||s.trim().isEmpty();}
    public static String phone(Object raw){
        String p=text(raw,30,true).replace(" ","").replace("-","");
        if(p.matches("^\\+861[3-9]\\d{9}$"))p=p.substring(3);
        require(p.matches("^1[3-9]\\d{9}$")||p.matches("^\\+[1-9]\\d{7,14}$"),"请输入国内手机号，或带+国家区号的境外号码");return p;
    }
    private String hash(String value){
        try{Mac m=Mac.getInstance("HmacSHA256");m.init(new SecretKeySpec(secretKey.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));StringBuilder h=new StringBuilder();for(byte b:m.doFinal(value.getBytes(StandardCharsets.UTF_8)))h.append(String.format("%02x",b));return h.toString();}
        catch(Exception e){throw new IllegalStateException("SMS verifier configuration is invalid");}
    }
    private void limit(String key,int maximum,int cooldown,long now){
        db.update("INSERT IGNORE INTO auc_phone_limit(bucket,expires_at) VALUES(?,?)",key,new Timestamp(now+86400000));
        Map<String,Object> row=db.one("SELECT * FROM auc_phone_limit WHERE bucket=? FOR UPDATE",key);
        if(epoch(row.get("expires_at"))<=now){db.update("UPDATE auc_phone_limit SET count=0,last_at=NULL,expires_at=? WHERE bucket=?",new Timestamp(now+86400000),key);row.put("count",0);row.put("last_at",null);}
        require(((Number)row.get("count")).intValue()<maximum,"验证码发送次数已达上限，请稍后再试");
        require(row.get("last_at")==null||now-epoch(row.get("last_at"))>=cooldown,"请稍候再获取验证码");
        db.update("UPDATE auc_phone_limit SET count=count+1,last_at=? WHERE bucket=?",new Timestamp(now),key);
    }
    public void send(Object number,String ip){
        require(ready(),"短信服务尚未配置，请联系平台");String p=phone(number);
        require(!p.startsWith("+")||!blank(internationalTemplate),"境外短信尚未开放");
        String nonce=UUID.randomUUID().toString(),code=String.format("%06d",random.nextInt(1000000));
        new TransactionTemplate(transactions).execute(tx->{long now=db.now();
            // Consistent global -> IP -> phone lock order serializes counters across instances.
            limit("global",Math.max(1,dailyLimit),0,now);limit("ip:"+hash(ip==null?"unknown":ip),20,0,now);limit("phone:"+hash(p),5,60000,now);
            db.update("INSERT INTO auc_phone_challenge(phone,code_hash,nonce,expires_at) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE code_hash=VALUES(code_hash),nonce=VALUES(nonce),expires_at=VALUES(expires_at),attempts=0,sent=0,proof_hash=NULL,proof_expires=NULL,consumed=0",p,hash(p+":"+nonce+":"+code),nonce,new Timestamp(now+300000));return null;
        });
        try{deliver(p,code);db.update("UPDATE auc_phone_challenge SET sent=1 WHERE phone=? AND nonce=?",p,nonce);}
        catch(Exception e){db.update("UPDATE auc_phone_challenge SET consumed=1 WHERE phone=? AND nonce=?",p,nonce);throw new ServiceException("验证码未确认发送成功，请稍后重试");}
    }
    void deliver(String phone,String code)throws Exception {
        HttpProfile http=new HttpProfile();http.setEndpoint("sms.tencentcloudapi.com");http.setConnTimeout(5);http.setReadTimeout(10);
        ClientProfile profile=new ClientProfile();profile.setHttpProfile(http);
        SmsClient client=new SmsClient(new Credential(secretId,secretKey),region,profile);
        SendSmsRequest req=new SendSmsRequest();req.setSmsSdkAppId(appId);req.setSignName(sign);req.setTemplateId(phone.startsWith("+")?internationalTemplate:template);
        req.setPhoneNumberSet(new String[]{phone.startsWith("+")?phone:"+86"+phone});req.setTemplateParamSet(new String[]{code,"5"});
        SendSmsResponse response=client.SendSms(req);
        require(response.getSendStatusSet()!=null&&response.getSendStatusSet().length==1&&"Ok".equals(response.getSendStatusSet()[0].getCode()),"SMS delivery rejected");
    }
    @Transactional(noRollbackFor=ServiceException.class)
    public String verify(Object number,Object value){
        require(ready(),"短信服务尚未配置");String p=phone(number),code=text(value,6,true);require(code.matches("\\d{6}"),"验证码为6位数字");
        Map<String,Object> row=db.one("SELECT * FROM auc_phone_challenge WHERE phone=? FOR UPDATE",p);
        require(row!=null&&yes(row.get("sent"))&&!yes(row.get("consumed"))&&epoch(row.get("expires_at"))>db.now()&&((Number)row.get("attempts")).intValue()<5,"验证码失效，请重新获取");
        db.update("UPDATE auc_phone_challenge SET attempts=attempts+1 WHERE phone=?",p);
        require(MessageDigest.isEqual(hash(p+":"+row.get("nonce")+":"+code).getBytes(StandardCharsets.US_ASCII),row.get("code_hash").toString().getBytes(StandardCharsets.US_ASCII)),"验证码不正确");
        require(row.get("proof_hash")==null,"验证码已使用，请重新获取");
        byte[] bytes=new byte[32];random.nextBytes(bytes);String proof=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        db.update("UPDATE auc_phone_challenge SET proof_hash=?,proof_expires=? WHERE phone=?",hash(proof),new Timestamp(db.now()+600000),p);return proof;
    }
    // Called inside the enclosing registration or binding transaction. Only consumption success marks verification.
    public void consume(String phone,Object proof,long uid){
        require(ready(),"短信服务尚未配置");String value=text(proof,100,true);
        int changed=db.update("UPDATE auc_phone_challenge SET consumed=1 WHERE phone=? AND proof_hash=? AND consumed=0 AND proof_expires>CURRENT_TIMESTAMP(3)",phone,hash(value));
        require(changed==1,"手机号验证已失效，请重新验证");
        db.update("INSERT INTO auc_phone_verified(user_id,phone) VALUES(?,?) ON DUPLICATE KEY UPDATE phone=VALUES(phone),verified_at=CURRENT_TIMESTAMP(3)",uid,phone);
    }
    public boolean verified(long uid,String phone){return db.count("SELECT COUNT(*) FROM auc_phone_verified WHERE user_id=? AND phone=?",uid,phone)>0;}
}
