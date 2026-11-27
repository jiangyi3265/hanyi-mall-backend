package com.ruoyi.auction.live;

import java.math.BigDecimal;
import java.util.*;
import com.alibaba.fastjson2.JSON;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.auction.live.LiveRules.*;

/** Non-secret business configuration. Reading an empty configuration never opens a paid service. */
@Service
public class CommerceFeatureConfig {
    @Autowired LiveStore db;
    @Autowired(required=false) com.ruoyi.auction.service.WechatNoticeClient noticeClient;
    public static final List<String> COMMISSIONS=Arrays.asList("liveCommissionRate","giftCommissionRate","imageCommissionRate");
    public static final List<String> EVENTS=Arrays.asList("sellerOrderPaid","liveStarted","expertAppraisalPaid","customerReportReady","orderShipped","expertBookingConfirmed","supportHandoff");
    private static final List<String> STAFF_RECIPIENTS=Arrays.asList("officialOrderRecipient","supportHandoffRecipient");
    public static Map<String,Object> defaults() {
        Map<String,Object> templates=new LinkedHashMap<>();for(String event:EVENTS)templates.put(event,"");
        return map("imageAppraisalEnabled",false,"normalPrice",null,"urgentPrice",null,
                "normalResponseSeconds",86400,"urgentResponseSeconds",1800,
                "wechatEnabled",false,"wechatAppId","","templates",templates,"officialOrderRecipient","","supportHandoffRecipient","",
                "bonusEnabled",false,"bonusTiers",new ArrayList<>());
    }
    public Map<String,Object> read() { return read(false); }
    Map<String,Object> read(boolean lock) {
        Map<String,Object> row=db.one("SELECT revision,payload FROM auc_feature_config WHERE id=1"+(lock?" FOR UPDATE":""));
        require(row!=null,"业务配置尚未初始化");
        Map<String,Object> out=defaults();out.putAll(JSON.parseObject(String.valueOf(row.get("payload"))));
        // Income settlement also reads these settings without an injected delivery client.
        if(noticeClient==null || !noticeClient.configured(text(out.get("wechatAppId"),40)))
            out.put("wechatEnabled",false);
        out=normalize(out,true);
        Map<String,Object> fees=db.one("SELECT config_value FROM auc_app_config WHERE config_key='business.fees' LIMIT 1");
        Object fallback=com.ruoyi.auction.service.BusinessFees.configuration(fees==null?com.ruoyi.auction.service.BusinessFees.DEFAULT_CONFIG:fees.get("config_value")).get("mallCommissionRate");
        for(String key:COMMISSIONS)if(out.get(key)==null)out.put(key,fallback);
        out.put("capabilities",map("imageAppraisal",true,"wechatNotifications",
                noticeClient!=null && noticeClient.configured(noticeClient.account()),"rechargeBonus",true));
        out.put("revision",row.get("revision"));return out;
    }
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> save(Map<String,Object> body,String actor) {
        Map<String,Object> input=new LinkedHashMap<>(body),previous=read(true);
        for(String key:COMMISSIONS) {
            if(!input.containsKey(key))input.put(key,previous.get(key));
            require(input.get(key)!=null,"请填写三类服务佣金率");
        }
        boolean canEnable=noticeClient!=null && noticeClient.configured(text(input.get("wechatAppId"),40));
        // Role assignments are managed independently through a verified staff ticket.
        for(String key:STAFF_RECIPIENTS) input.put(key,previous.get(key));
        // Older admin clients do not know the handoff template and must not clear it on an unrelated save.
        if(input.get("templates") instanceof Map && !((Map<?,?>)input.get("templates")).containsKey("supportHandoff")) {
            Map<Object,Object> templates=new LinkedHashMap<>((Map<?,?>)input.get("templates"));
            templates.put("supportHandoff",((Map<?,?>)previous.get("templates")).get("supportHandoff"));
            input.put("templates",templates);
        }
        Map<String,Object> clean=normalize(input,canEnable);
        boolean enabling=!Boolean.TRUE.equals(previous.get("wechatEnabled")) && Boolean.TRUE.equals(clean.get("wechatEnabled"));
        for(String key:STAFF_RECIPIENTS) {
            String id=(String)clean.get(key);
            if(!id.isEmpty() && (enabling || !id.equals(previous.get(key)) || !Objects.equals(clean.get("wechatAppId"),previous.get("wechatAppId")))) {
                require(db.count("SELECT COUNT(*) FROM auc_wechat_notice_binding WHERE user_id=? AND appid=?",id,clean.get("wechatAppId"))==1,
                        "接收会员尚未绑定本服务号，请先在商城「我的」绑定");
            }
        }
        Object rev=body.get("revision");require(rev instanceof Number&&new BigDecimal(rev.toString()).scale()<=0&&((Number)rev).longValue()>=0,"配置版本无效，请刷新");
        require(db.update("UPDATE auc_feature_config SET payload=?,revision=revision+1,updated_by=? WHERE id=1 AND revision=?",JSON.toJSONString(clean),actor,rev)==1,"配置已被其他管理员修改，请刷新后重试");
        retargetPendingSupport(previous, clean);
        return read();
    }
    private void retargetPendingSupport(Map<String,Object> previous, Map<String,Object> current) {
        String recipient=(String)current.get("supportHandoffRecipient");
        String oldTemplate=(String)((Map<?,?>)previous.get("templates")).get("supportHandoff");
        String newTemplate=(String)((Map<?,?>)current.get("templates")).get("supportHandoff");
        if (!Boolean.TRUE.equals(previous.get("wechatEnabled")) || !Boolean.TRUE.equals(current.get("wechatEnabled"))
                || !Objects.equals(previous.get("wechatAppId"),current.get("wechatAppId")) || recipient.isEmpty()
                || oldTemplate.isEmpty() || newTemplate.isEmpty()) return;
        // Carry continuity across configuration saves for the live worker. This changes neither the
        // original template nor the status of any in-flight event, including after a worker crash.
        long revision=((Number)previous.get("revision")).longValue();
        db.update("UPDATE auc_wechat_notice_binding b JOIN auc_wechat_notice_event e ON e.binding_id=b.id "+
                "SET e.last_code=CONCAT('CLAIM:',?) WHERE b.appid=? AND b.user_id=? AND e.event_type='supportHandoff' "+
                "AND e.status='sending' AND e.attempts=1 AND e.last_code=CONCAT('CLAIM:',?)",
                revision+1,current.get("wechatAppId"),recipient,revision);
        if(oldTemplate.equals(newTemplate)) return;
        // Preserve the original event and provider idempotency key. A committed attempt may already have reached WeChat.
        db.update("UPDATE auc_wechat_notice_binding b JOIN auc_wechat_notice_event e ON e.binding_id=b.id "+
                "SET e.template_id=? WHERE b.appid=? AND b.user_id=? AND e.event_type='supportHandoff' AND e.template_id=? "+
                "AND e.status='pending' AND e.attempts=0 AND e.first_attempt IS NULL "+
                "AND e.due_at>NOW(3)-INTERVAL 24 HOUR AND e.occurred_at>NOW(3)-INTERVAL 24 HOUR",
                newTemplate,current.get("wechatAppId"),recipient,oldTemplate);
    }
    public static Map<String,Object> normalize(Map<String,Object> b) {
        return normalize(b,false);
    }
    private static Map<String,Object> normalize(Map<String,Object> b,boolean canEnable) {
        Map<String,Object> out=defaults();
        for(String key:COMMISSIONS) {
            Object value=b.get(key);BigDecimal rate=null;
            if(value!=null) {
                try {rate=new BigDecimal(value.toString());}catch(NumberFormatException ex){throw new com.ruoyi.common.exception.ServiceException("服务佣金率格式无效");}
                require(rate.compareTo(BigDecimal.ONE)>=0&&rate.compareTo(new BigDecimal("99"))<=0&&rate.stripTrailingZeros().scale()<=2,"三类服务佣金率须在1%至99%之间，最多两位小数");rate=rate.setScale(2);
            }
            out.put(key,rate);
        }
        for(String flag:Arrays.asList("imageAppraisalEnabled","wechatEnabled","bonusEnabled")) {
            require(b.get(flag) instanceof Boolean,"开关值无效");
            if("wechatEnabled".equals(flag))require(!Boolean.TRUE.equals(b.get(flag))||canEnable,"请先在服务器配置同一服务号并开放发送");
            out.put(flag,b.get(flag));
        }
        BigDecimal normal=price(b.get("normalPrice")),urgent=price(b.get("urgentPrice"));
        require(!Boolean.TRUE.equals(b.get("imageAppraisalEnabled"))||(normal!=null&&urgent!=null),"开启图文鉴宝前请填写普通和加急价格");
        out.put("normalPrice",normal);out.put("urgentPrice",urgent);
        String app=text(b.get("wechatAppId"),40);require(app.isEmpty()||app.matches("wx[0-9a-fA-F]{16}"),"服务号 AppID 格式无效");out.put("wechatAppId",app);
        for(String key:STAFF_RECIPIENTS) {
            String id=text(b.get(key),19);
            require(id.isEmpty() || id.matches("[1-9][0-9]{0,18}") && (id.length()<19 || id.compareTo("9223372036854775807")<=0),"接收人请填写有效的商城会员 ID");
            out.put(key,id);
        }
        require(b.get("templates") instanceof Map,"请填写通知模板");Map<?,?> input=(Map<?,?>)b.get("templates");Map<String,Object> templates=new LinkedHashMap<>();
        for(String e:EVENTS){String id=text(input.get(e),128);require(id.isEmpty()||id.matches("[A-Za-z0-9_-]{10,128}"),"通知模板 ID 格式无效");templates.put(e,id);}
        require(!Boolean.TRUE.equals(b.get("wechatEnabled"))||(!app.isEmpty()&&templates.values().stream().anyMatch(x->!x.toString().isEmpty())),"开启通知前请填写服务号 AppID 和至少一个模板 ID");out.put("templates",templates);
        require(b.get("bonusTiers") instanceof List,"充值赠送档位无效");List<?> raw=(List<?>)b.get("bonusTiers");require(raw.size()<=20,"最多设置20个充值档位");
        TreeMap<BigDecimal,Map<String,Object>> sorted=new TreeMap<>();
        for(Object item:raw){require(item instanceof Map,"充值档位无效");Map<?,?> tier=(Map<?,?>)item;BigDecimal amount=price(tier.get("amount")),bonus=price(tier.get("bonus"));require(amount!=null&&amount.compareTo(BigDecimal.ONE)>=0&&amount.compareTo(new BigDecimal("5000"))<=0&&bonus!=null,"充值金额须为1至5000元，赠送金额须大于0");require(bonus.compareTo(amount)<=0,"赠送金额不能超过充值本金");require(!sorted.containsKey(amount),"充值金额不能重复");sorted.put(amount,map("amount",amount,"bonus",bonus));}
        require(!Boolean.TRUE.equals(b.get("bonusEnabled"))||!sorted.isEmpty(),"开启赠送前请设置档位");out.put("bonusTiers",new ArrayList<>(sorted.values()));return out;
    }
    private static String text(Object value,int max){String s=value==null?"":value.toString().trim();require(s.length()<=max,"配置内容过长");return s;}
    private static BigDecimal price(Object value){if(value==null||value.toString().trim().isEmpty())return null;try{BigDecimal p=new BigDecimal(value.toString());require(p.signum()>0&&p.compareTo(new BigDecimal("5000.00"))<=0&&p.stripTrailingZeros().scale()<=2,"金额须大于0、不超过5000元，最多两位小数");return p.setScale(2);}catch(NumberFormatException ex){throw new com.ruoyi.common.exception.ServiceException("金额格式无效");}}
    public BigDecimal bonusFor(BigDecimal amount) {
        Map<String,Object> c=read();if(!Boolean.TRUE.equals(c.get("bonusEnabled")))return BigDecimal.ZERO;
        for(Object item:(List<?>)c.get("bonusTiers")){Map<?,?>t=(Map<?,?>)item;if(new BigDecimal(t.get("amount").toString()).compareTo(amount)==0)return new BigDecimal(t.get("bonus").toString());}return BigDecimal.ZERO;
    }
}
