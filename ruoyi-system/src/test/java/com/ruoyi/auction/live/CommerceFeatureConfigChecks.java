package com.ruoyi.auction.live;
import java.util.*;
import java.math.BigDecimal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.nio.file.*;
import static com.ruoyi.auction.live.LiveRules.*;
import static com.ruoyi.auction.live.LiveFlowChecks.*;
public class CommerceFeatureConfigChecks {
 public static void main(String[]args)throws Exception {
  if(args.length!=1||!args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))throw new IllegalArgumentException("Isolated database only");
  JdbcTemplate jdbc=new JdbcTemplate(new DriverManagerDataSource(args[0],"root",""));
  String sql=Files.readString(Paths.get("deploy/database/migrations/20261112-commerce-feature-config.sql"));for(int i=0;i<2;i++)for(String s:sql.split(";"))if(!s.trim().isEmpty())jdbc.execute(s);
  LiveStore db=new LiveStore(jdbc.getDataSource());CommerceFeatureConfig c=new CommerceFeatureConfig();set(c,"db",db);
  Map<String,Object> old=jdbc.queryForMap("SELECT * FROM auc_feature_config WHERE id=1");
  try {
   jdbc.update("UPDATE auc_feature_config SET payload='{}',revision=0 WHERE id=1");Map<String,Object>b=c.read();require(!yes(b.get("wechatEnabled"))&&!yes(b.get("imageAppraisalEnabled"))&&!yes(b.get("bonusEnabled")),"Empty configuration must be disabled");
   b.put("normalPrice","10.01");b.put("urgentPrice","25.00");b.put("wechatAppId","wx0123456789abcdef");b.put("bonusTiers",Arrays.asList(map("amount","100.00","bonus","10.00")));b.put("secret","never-persist");
   Map<String,Object> templates=new HashMap<>();for(String e:CommerceFeatureConfig.EVENTS)templates.put(e,"valid_template_"+e);b.put("templates",templates);c.save(b,"test");
   require(!c.read().containsKey("secret"),"Allowlist removes secret fields");eq(c.bonusFor(new BigDecimal("100")),BigDecimal.ZERO);denied(()->c.save(b,"stale"));b.putAll(c.read());
   for(String flag:Arrays.asList("wechatEnabled")){b.put(flag,true);denied(()->c.save(b,"test"));b.put(flag,false);}
   b.put("imageAppraisalEnabled",true);b.putAll(c.save(b,"test"));require(yes(c.read().get("imageAppraisalEnabled")),"Configured image appraisal can open");b.put("normalPrice",null);denied(()->c.save(b,"test"));b.put("normalPrice","10.01");b.put("imageAppraisalEnabled",false);
   b.put("bonusEnabled",true);b.putAll(c.save(b,"test"));eq(c.bonusFor(new BigDecimal("100")),new BigDecimal("10.00"));eq(c.bonusFor(new BigDecimal("99.99")),BigDecimal.ZERO);
   // Even an old/manual DB value cannot advertise an unwired service as available.
   String saved=jdbc.queryForObject("SELECT payload FROM auc_feature_config WHERE id=1",String.class);
   jdbc.update("UPDATE auc_feature_config SET payload=JSON_SET(payload,'$.wechatEnabled',true,'$.imageAppraisalEnabled',true,'$.bonusEnabled',true) WHERE id=1");
   Map<String,Object> safe=c.read();for(String flag:Arrays.asList("wechatEnabled"))require(!yes(safe.get(flag)),"Unwired service must remain closed");
   require(yes(((Map<?,?>)safe.get("capabilities")).get("imageAppraisal"))&&yes(((Map<?,?>)safe.get("capabilities")).get("rechargeBonus")),"Capabilities explicitly describe available integration");jdbc.update("UPDATE auc_feature_config SET payload=? WHERE id=1",saved);
   b.put("bonusTiers",Arrays.asList(map("amount",100,"bonus",10),map("amount","100.0","bonus",20)));denied(()->c.save(b,"test"));b.put("bonusTiers",Arrays.asList(map("amount",10,"bonus",11)));denied(()->c.save(b,"test"));b.put("bonusTiers",List.of());b.put("bonusEnabled",false);
   for(Object p:Arrays.asList(-1,0,"1.001","NaN",5001)){b.put("normalPrice",p);denied(()->c.save(b,"test"));}b.put("normalPrice",10);b.put("wechatAppId","https://wrong.example");denied(()->c.save(b,"test"));b.put("wechatAppId","");
   templates.put("orderShipped","bad!");b.put("templates",templates);denied(()->c.save(b,"test"));templates.put("orderShipped","");c.save(b,"test");
   System.out.println("PASS configuration: repeatable migration, disabled defaults, price bounds, ID validation, template format, disabled capabilities, stored parameters, duplicate rejection, secret allowlist and optimistic concurrency");
  }finally{jdbc.update("UPDATE auc_feature_config SET payload=?,revision=?,updated_by=? WHERE id=1",old.get("payload"),old.get("revision"),old.get("updated_by"));}
 }
}
