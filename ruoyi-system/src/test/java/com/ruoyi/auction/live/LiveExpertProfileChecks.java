package com.ruoyi.auction.live;

import java.util.*;
import static com.ruoyi.auction.live.LiveRules.*;
import static com.ruoyi.auction.live.LiveFlowChecks.*;

/** Isolated DB only. All expert/room writes roll back. */
public class LiveExpertProfileChecks {
 public static void main(String[] args)throws Exception {
  if(args.length!=1||!args[0].startsWith("jdbc:mysql://127.0.0.1:33628/hanyi_live_test?"))throw new IllegalArgumentException("Local test DB only");
  ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
  LiveFlowChecks f=new LiveFlowChecks();f.setup(args[0]);
  f.tx.execute(tx->{try{check(f);return null;}finally{tx.setRollbackOnly();}});
  System.out.println("PASS: expert ownership, public text/images, cross-room profile reuse, version conflict, draft isolation, image URL validation, host reassignment and input limits");
 }
 static void check(LiveFlowChecks f) {
  LiveExpertProfile p=new LiveExpertProfile();p.db=f.db;p.live=f.live;
  eq(p.read(f.room,f.hostToken).get("editable"),true);
  eq(p.read(f.room,f.buyerToken).get("editable"),false);
  String image="/profile/upload/2026/11/15/expert-test_1.jpg";
  Map<String,Object> input=map("introduction","古陶瓷鉴定\n从业经历与鉴定方向 <script>literal text</script>","images",Arrays.asList(image),"revision",0);
  denied(()->p.save(f.room,f.buyerToken,input));
  Map<String,Object> saved=p.save(f.room,f.hostToken,input);
  eq(saved.get("revision"),1);eq(p.read(f.room,f.buyerToken).get("introduction"),input.get("introduction"));
  eq(p.read(f.room,f.buyerToken).get("images"),Arrays.asList(image));
  denied(()->p.save(f.room,f.hostToken,input)); // stale editor cannot overwrite
  Map<String,Object> bad=new HashMap<>(input);bad.put("revision",1);
  for(String url:Arrays.asList("https://outside.test/a.jpg","/app/live/appraisals/1/details/1","/profile/upload/2026/11/15/../../secret.jpg","/profile/upload/2026/11/15/a.svg","/profile/upload/2026/11/15/a.jpg?x=1")){
   bad.put("images",Arrays.asList(url));denied(()->p.save(f.room,f.hostToken,bad));
  }
  bad.put("images",Arrays.asList(image,image));denied(()->p.save(f.room,f.hostToken,bad));
  bad.put("images",Collections.nCopies(5,image));denied(()->p.save(f.room,f.hostToken,bad));
  bad.put("images",Collections.emptyList());bad.put("introduction",String.join("",Collections.nCopies(2001,"字")));denied(()->p.save(f.room,f.hostToken,bad));
  long second=id(f.live.saveRoom(null,map("title","另一专家场次","title_en","Second session","host_user_id",f.host),"test").get("id"));
  eq(p.read(second,f.hostToken).get("introduction"),input.get("introduction"));
  denied(()->p.read(second,f.buyerToken));
  f.db.update("UPDATE live_room SET host_user_id=? WHERE id=?",f.other,f.room);
  denied(()->p.save(f.room,f.hostToken,map("revision",1,"introduction","forged","images",Collections.emptyList())));
  eq(p.read(f.room,f.otherToken).get("introduction"),"");
  eq(p.save(second,f.hostToken,map("revision",1,"introduction","","images",Collections.emptyList())).get("revision"),2);
 }
}
