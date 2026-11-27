package com.ruoyi.auction.service;

import java.util.*;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import com.ruoyi.auction.live.LiveStore;
import com.ruoyi.common.exception.ServiceException;

/** Uses real isolated SQL counters; SMS transport is deliberately replaced and makes no provider calls. */
public class PhoneVerificationChecks {
    static class Fake extends PhoneVerification {String code;boolean fail;@Override void deliver(String p,String c)throws Exception{code=c;if(fail)throw new Exception("mock transport failure");}}
    static void require(boolean value,String message){if(!value)throw new AssertionError(message);}
    static void denied(Runnable r){try{r.run();}catch(ServiceException expected){return;}throw new AssertionError("Expected rejection");}
    public static void main(String[] args)throws Exception{
        if(args.length!=1||!args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))throw new IllegalArgumentException("Only isolated local test DB");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        DriverManagerDataSource ds=new DriverManagerDataSource(args[0],"root","");LiveStore db=new LiveStore(ds);Fake s=new Fake();s.db=db;s.transactions=new DataSourceTransactionManager(ds);s.enabled=true;s.secretId="fake-id";s.secretKey="fake-secret-for-local-tests";s.appId="fake-app";s.sign="local-test";s.template="fake-template";s.internationalTemplate="fake-international";s.dailyLimit=500;
        TransactionTemplate tx=new TransactionTemplate(s.transactions);String phone="+1555"+String.format("%07d",new java.security.SecureRandom().nextInt(10000000));
        long uid=db.insert("INSERT INTO auc_user(phone,password_hash,nickname) VALUES(?,'disabled-test','短信本地验收')",phone);
        try{
            require(PhoneVerification.phone("+8613800000000").equals("13800000000"),"Domestic canonical form");require(PhoneVerification.phone("+1 555-1234567").equals("+15551234567"),"International canonical form");denied(()->PhoneVerification.phone("abc"));
            s.send(phone,"local-sms-test:"+uid);denied(()->s.send(phone,"local-sms-test:"+uid));
            String wrong=s.code.equals("000000")?"111111":"000000";
            for(int i=0;i<5;i++)tx.execute(t->{denied(()->s.verify(phone,wrong));return null;});
            tx.execute(t->{denied(()->s.verify(phone,s.code));return null;});
            // Reset only this synthetic challenge to test expiry and one-use proof.
            db.update("UPDATE auc_phone_challenge SET attempts=0,expires_at=DATE_SUB(NOW(),INTERVAL 1 SECOND) WHERE phone=?",phone);
            tx.execute(t->{denied(()->s.verify(phone,s.code));return null;});
            db.update("UPDATE auc_phone_challenge SET expires_at=DATE_ADD(NOW(),INTERVAL 5 MINUTE) WHERE phone=?",phone);
            String proof=tx.execute(t->s.verify(phone,s.code));tx.execute(t->{denied(()->s.verify(phone,s.code));return null;});
            denied(()->tx.execute(t->{s.consume(phone+"1",proof,uid);return null;}));
            tx.execute(t->{s.consume(phone,proof,uid);return null;});require(s.verified(uid,phone),"Verification not recorded");denied(()->tx.execute(t->{s.consume(phone,proof,uid);return null;}));
            s.enabled=false;denied(()->s.send(phone,"local"));
            require(!db.one("SELECT code_hash FROM auc_phone_challenge WHERE phone=?",phone).get("code_hash").equals(s.code),"Plaintext OTP persisted");
        } finally {db.update("DELETE FROM auc_phone_verified WHERE user_id=?",uid);db.update("DELETE FROM auc_phone_challenge WHERE phone=?",phone);db.update("DELETE FROM auc_user WHERE user_id=? AND password_hash='disabled-test'",uid);}
        System.out.println("PASS: SMS canonical phone numbers, real SQL cooldown/attempt limits, expiry, one-use phone-bound proof, verification record; mock SMS transport only");
    }
}
