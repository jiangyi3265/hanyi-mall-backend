package com.ruoyi.auction.live;

import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import javax.crypto.Cipher;
import javax.crypto.spec.*;
import javax.imageio.*;
import javax.imageio.stream.ImageInputStream;
import java.io.ByteArrayInputStream;
import com.alibaba.fastjson2.JSON;
import org.springframework.beans.factory.annotation.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.auction.live.LiveRules.*;

/** Evidence stays encrypted in the private database and is only read by identity-review administrators. */
@Service
public class LiveIdentity {
    @Autowired LiveStore db;
    @Autowired LiveService live;
    @Autowired(required=false) LiveAgreements agreements;
    @Value("${live.identity.encryption-key:}") String encryptionKey;
    private byte[] key(){try{byte[] k=Base64.getDecoder().decode(encryptionKey);require(k.length==32,"实名材料加密配置无效");return k;}catch(IllegalArgumentException e){throw new com.ruoyi.common.exception.ServiceException("实名材料加密配置无效");}}
    public boolean ready(){try{return key().length==32;}catch(Exception e){return false;}}
    byte[] encrypt(byte[] raw,String context){try{byte[] iv=new byte[12];new SecureRandom().nextBytes(iv);Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(key(),"AES"),new GCMParameterSpec(128,iv));c.updateAAD(context.getBytes(StandardCharsets.UTF_8));byte[] bytes=c.doFinal(raw);byte[] out=Arrays.copyOf(iv,iv.length+bytes.length);System.arraycopy(bytes,0,out,iv.length,bytes.length);return out;}catch(Exception e){throw new IllegalStateException("Unable to encrypt identity material");}}
    byte[] decrypt(byte[] raw,String context){try{Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.DECRYPT_MODE,new SecretKeySpec(key(),"AES"),new GCMParameterSpec(128,Arrays.copyOf(raw,12)));c.updateAAD(context.getBytes(StandardCharsets.UTF_8));return c.doFinal(Arrays.copyOfRange(raw,12,raw.length));}catch(Exception e){throw new IllegalStateException("Unable to read identity material with the configured key");}}
    static String imageType(byte[] data){
        require(data!=null&&data.length>0&&data.length<=5*1024*1024,"请上传5MB以内的JPEG或PNG图片");
        try(ImageInputStream stream=ImageIO.createImageInputStream(new ByteArrayInputStream(data))){
            Iterator<ImageReader> readers=ImageIO.getImageReaders(stream);require(readers.hasNext(),"材料必须是JPEG或PNG图片");ImageReader reader=readers.next();
            try{reader.setInput(stream);String format=reader.getFormatName().toLowerCase(Locale.ROOT);require(Arrays.asList("jpeg","png").contains(format),"材料必须是JPEG或PNG图片");require(reader.getWidth(0)>0&&reader.getHeight(0)>0&&(long)reader.getWidth(0)*reader.getHeight(0)<=40000000,"图片尺寸过大");return "image/"+format;}finally{reader.dispose();}
        }catch(java.io.IOException e){throw new com.ruoyi.common.exception.ServiceException("图片无法读取");}
    }
    static boolean validIdentityNumber(String number){
        if(!number.matches("[0-9]{17}[0-9Xx]"))return false;
        int[] weights={7,9,10,5,8,4,2,1,6,3,7,9,10,5,8,4,2};
        int sum=0;for(int i=0;i<weights.length;i++)sum+=(number.charAt(i)-'0')*weights[i];
        return Character.toUpperCase(number.charAt(17))=="10X98765432".charAt(sum%11);
    }
    @Transactional(rollbackFor=Exception.class)
    public long submit(String token,Map<String,Object>b,byte[] evidence,byte[] back){
        require(ready(),"实名材料安全存储尚未配置，请联系平台");long uid=live.user(token);
        require(yes(b.get("accepted")),"请确认实名材料仅用于身份核验");
        if(agreements!=null)agreements.accept(uid,"identity",b.get("termsVersion"),true);
        String name=text(b.get("name"),80,true),country=text(b.get("country"),80,true),type=text(b.get("documentType"),16,true);
        require(Arrays.asList("identity","passport").contains(type),"证件类型无效");boolean mainland="identity".equals(type);
        String phone=text(b.get("phone"),16,true),number=text(b.get("idNumber"),64,true);
        require(phone.matches(mainland?"1[3-9][0-9]{9}":"(?:1[3-9][0-9]{9}|[+][1-9][0-9]{6,14})"),"手机号格式无效");
        if(mainland){require(validIdentityNumber(number),"身份证号校验失败");number=number.toUpperCase(Locale.ROOT);require(back!=null,"请上传国徽页照片");}
        String mime=imageType(evidence),backMime=back==null?null:imageType(back);
        db.one("SELECT user_id FROM auc_user WHERE user_id=? FOR UPDATE",uid);
        require(db.count("SELECT COUNT(*) FROM live_identity_application WHERE user_id=? AND status='pending'",uid)==0,"已有材料正在审核，请勿重复提交");
        // A verified member may submit again only to have an adult (18+) confirmed for gifts.
        require(!live.adult(uid),"已完成实名核验，无需重复提交");
        require(db.count("SELECT COUNT(*) FROM live_identity_application WHERE user_id=? AND created_at>DATE_SUB(NOW(),INTERVAL 1 DAY)",uid)<3,"今日提交次数已达上限");
        String body=JSON.toJSONString(map("phone",phone,"idNumber",number,"name",name,"country",country,"documentType",type,"note",text(b.get("note"),500,false)));
        long id=db.insert("INSERT INTO live_identity_application(user_id,personal_data,evidence,evidence_type,evidence_back,evidence_back_type) VALUES(?,?,?,?,?,?)",uid,encrypt(body.getBytes(StandardCharsets.UTF_8),uid+":personal"),encrypt(evidence,uid+":evidence"),mime,back==null?null:encrypt(back,uid+":evidence_back"),backMime);
        live.audit(0,"user:"+uid,"submit_identity",id,Collections.emptyMap(),"");return id;
    }
    @Transactional(readOnly=true)
    public Map<String,Object> mine(String token){long uid=live.user(token);return map("ready",ready(),"verified",db.count("SELECT COUNT(*) FROM live_verification WHERE user_id=? AND status='approved'",uid)>0,"adult",live.adult(uid),"rows",db.list("SELECT id,status,reason,UNIX_TIMESTAMP(created_at)*1000 created_ms,reviewed_at FROM live_identity_application WHERE user_id=? ORDER BY id DESC LIMIT 20",uid));}
    @Transactional(readOnly=true)
    public Map<String,Object> applications(String state,int page){int off=LiveCatalogue.offset(page);require(Arrays.asList("pending","approved","rejected","").contains(state),"审核状态无效");return map("rows",db.list("SELECT id,user_id,status,reason,operator,reference,created_at,reviewed_at FROM live_identity_application WHERE (?='' OR status=?) ORDER BY id DESC LIMIT 20 OFFSET ?",state,state,off),"total",db.count("SELECT COUNT(*) FROM live_identity_application WHERE (?='' OR status=?)",state,state),"pageNum",page);}
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> read(long id,String actor,String side){
        require(Arrays.asList("detail","front","back").contains(side),"材料页无效");
        boolean file=!"detail".equals(side);String column="back".equals(side)?"evidence_back":"evidence";
        String fields=file?column+" AS photo,"+column+"_type AS mime":"status,personal_data,evidence_back IS NOT NULL AS has_back";
        Map<String,Object> row=db.one("SELECT user_id,"+fields+" FROM live_identity_application WHERE id=?",id);
        require(row!=null,"材料不存在");long uid=id(row.get("user_id"));
        live.audit(0,actor,file?"read_identity_evidence":"read_identity",id,map("side",side),"");
        if(file){byte[] bytes=(byte[])row.get("photo");require(bytes!=null,"材料不存在");return map("type",row.get("mime"),"bytes",decrypt(bytes,uid+":"+column));}
        Map<String,Object> info=JSON.parseObject(new String(decrypt((byte[])row.get("personal_data"),uid+":personal"),StandardCharsets.UTF_8));
        info.putAll(map("hasBack",yes(row.get("has_back")),"id",id,"user_id",uid,"status",row.get("status")));return info;
    }
    @Transactional(rollbackFor=Exception.class)
    public void review(long id,Map<String,Object>b,String actor){
        Map<String,Object> row=db.one("SELECT status,user_id FROM live_identity_application WHERE id=? FOR UPDATE",id);require(row!=null&&"pending".equals(row.get("status")),"该申请已处理或不存在");
        String state=text(b.get("status"),16,true),reference=text(b.get("reference"),120,true),reason=text(b.get("reason"),500,"rejected".equals(state));require(Arrays.asList("approved","rejected").contains(state),"审核状态无效");
        long uid=id(row.get("user_id"));
        // Turning down an age-confirmation request leaves an earlier approval for bidding in place.
        boolean approvedBefore=db.count("SELECT COUNT(*) FROM live_verification WHERE user_id=? AND status='approved'",uid)>0;
        if("approved".equals(state)||!approvedBefore)live.recordVerification(uid,map("status",state,"reference",reference,"adult",yes(b.get("adult"))),actor);
        db.update("UPDATE live_identity_application SET status=?,reason=?,reference=?,operator=?,reviewed_at=CURRENT_TIMESTAMP(3) WHERE id=?",state,reason,reference,actor,id);live.audit(0,actor,"review_identity",id,map("status",state),"");
    }
}
