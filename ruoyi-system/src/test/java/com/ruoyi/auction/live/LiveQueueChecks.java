package com.ruoyi.auction.live;

import java.util.*;
import static com.ruoyi.auction.live.LiveRules.*;
import static com.ruoyi.auction.live.LiveFlowChecks.*;
import static com.ruoyi.auction.live.LiveRecordsChecks.rows;

/** Real MySQL queue boundaries, privacy and host scope; synthetic fixtures are rolled back. */
public class LiveQueueChecks {
    @SuppressWarnings("unchecked")
    public static void main(String[] args)throws Exception {
        if(args.length!=1||!args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))throw new IllegalArgumentException("Isolated loopback test database required");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        LiveFlowChecks f=new LiveFlowChecks();f.setup(args[0]);
        f.tx.execute(tx->{
            for(int i=0;i<227;i++)f.db.insert("INSERT INTO live_entry(room_id,user_id,kind,request_key,status,priority,duration_seconds,created_at) VALUES(?,?,'paid',?,'waiting',1,60,'2026-10-20 12:00:00')",f.room,f.user("排队测试"+i),UUID.randomUUID().toString());
            long mine=f.db.insert("INSERT INTO live_entry(room_id,user_id,kind,request_key,status,priority,duration_seconds,created_at) VALUES(?,?,'free',?,'waiting',0,60,'2026-10-20 12:00:00')",f.room,f.buyer,UUID.randomUUID().toString());
            // A history full of later gifts must not hide an active appraisal or report position zero.
            for(int i=0;i<40;i++)f.db.insert("INSERT INTO live_entry(room_id,user_id,kind,request_key,status,duration_seconds) VALUES(?,?,'gift',?,'completed',0)",f.room,f.buyer,UUID.randomUUID().toString());
            f.db.insert("INSERT INTO live_entry(room_id,user_id,kind,request_key,status,priority,duration_seconds) VALUES(?,?,'paid',?,'connected',3,60)",f.room,f.host,UUID.randomUUID().toString());
            Map<String,Object> view=f.live.view(f.room,f.buyerToken,false),current=(Map<String,Object>)view.get("currentEntry");
            eq(current.get("id"),mine);eq(current.get("position"),228);eq(((Map<?,?>)view.get("queueCounts")).get("waiting"),228);
            Map<String,Object> first=f.live.queuePage(f.room,null,false,"",1),last=f.live.queuePage(f.room,null,false,"",12);
            eq(first.get("total"),229);eq(rows(first).size(),20);eq(rows(last).size(),9);
            for(Map<String,Object> row:rows(first)){eq(row.containsKey("user_id"),false);eq(row.containsKey("blocked"),false);}
            eq(rows(first).get(0).get("status"),"connected");eq(rows(first).get(0).get("position"),null);
            Map<String,Object> free=f.live.queuePage(f.room,null,false,"free",1);eq(free.get("total"),1);eq(rows(free).get(0).get("position"),228);
            eq(f.live.queuePage(f.room,null,false,"paid",1).get("total"),228);
            f.db.update("UPDATE live_entry SET pinned=1 WHERE id=?",mine);
            eq(((Map<?,?>)f.live.view(f.room,f.buyerToken,false).get("currentEntry")).get("position"),1);
            eq(rows(f.live.queuePage(f.room,f.hostToken,false,"free",1)).get(0).get("user_id"),f.buyer);
            denied(()->f.live.queuePage(f.room,null,false,"gift",1));denied(()->f.live.queuePage(f.room,null,false,"",0));
            denied(()->f.live.hostRestrictions(f.room,f.buyerToken,1));denied(()->f.live.hostRestrictions(f.room,"invalid",1));
            denied(()->f.live.restrict(0,f.hostToken,false,"",map("userId",f.buyer,"muted",true,"reason","Not allowed")));
            denied(()->f.live.restrict(f.room,f.buyerToken,false,"",map("userId",f.other,"muted",true,"reason","Not host")));
            f.live.restrict(f.room,f.hostToken,false,"",map("userId",f.buyer,"cohost_banned",true,"reason","Host scope test"));
            eq(rows(f.live.queuePage(f.room,f.hostToken,false,"free",1)).get(0).get("cohost_banned"),1);
            for(int i=0;i<24;i++){long uid=f.user("限制测试");f.live.restrict(f.room,f.hostToken,false,"",map("userId",uid,"muted",true,"reason","Pagination fixture"));}
            eq(f.live.hostRestrictions(f.room,f.hostToken,1).get("total"),25);eq(rows(f.live.hostRestrictions(f.room,f.hostToken,2)).size(),5);
            f.live.restrict(f.room,f.hostToken,false,"",map("userId",f.buyer,"reason","Release fixture restriction"));
            eq(f.live.hostRestrictions(f.room,f.hostToken,1).get("total"),24);
            eq(f.db.count("SELECT COUNT(*) FROM live_audit WHERE room_id=? AND action='restrict' AND actor=? AND JSON_EXTRACT(detail,'$.reason')='Release fixture restriction'",f.room,"user:"+f.host),1);
            // Chat moderation: the host mutes and removes by message; viewers never receive author numbers or removed text.
            f.live.chat(f.room,f.otherToken,map("text","违规测试留言"));
            long chatId=id(f.db.one("SELECT id FROM live_event WHERE room_id=? AND kind='chat' AND user_id=? ORDER BY id DESC LIMIT 1",f.room,f.other).get("id"));
            for(Map<String,Object> e:f.live.events(f.room,0))eq(e.containsKey("user_id"),false);
            denied(()->f.live.chatAuthor(f.room,chatId,f.buyerToken,false));denied(()->f.live.removeChat(f.room,chatId,f.buyerToken,false,"",map("reason","Not host")));
            Map<String,Object> author=f.live.chatAuthor(f.room,chatId,f.hostToken,false);eq(author.containsKey("user_id"),false);eq(author.get("nickname"),"测***");eq(author.get("muted"),false);
            denied(()->f.live.restrict(f.room,f.hostToken,false,"",map("eventId",chatId+1000000,"muted",true,"reason","Unknown message")));
            denied(()->f.live.restrict(0,null,true,"test",map("eventId",chatId,"muted",true,"reason","Global scope needs an account number")));
            f.live.restrict(f.room,f.hostToken,false,"",map("eventId",chatId,"muted",true,"reason","Chat moderation test"));
            eq(f.live.chatAuthor(f.room,chatId,f.hostToken,false).get("muted"),true);
            f.db.update("UPDATE live_event SET created_at=DATE_SUB(created_at,INTERVAL 5 SECOND) WHERE id=?",chatId);denied(()->f.live.chat(f.room,f.otherToken,map("text","禁言后发言")));
            f.live.removeChat(f.room,chatId,f.hostToken,false,"",map("reason","Removal test"));f.live.removeChat(f.room,chatId,f.hostToken,false,"",map("reason","Repeat is harmless"));
            List<Map<String,Object>> visible=f.live.events(f.room,0);
            eq(visible.stream().anyMatch(e->id(e.get("id"))==chatId),false);
            eq(visible.stream().filter(e->"retract".equals(e.get("kind"))&&String.valueOf(e.get("payload")).contains(String.valueOf(chatId))).count(),1L);
            eq(f.db.count("SELECT COUNT(*) FROM live_audit WHERE room_id=? AND action='remove_chat' AND subject_id=?",f.room,chatId),1L);
            LiveRecords records=new LiveRecords();records.db=f.db;records.live=f.live;Map<String,String> chatFilter=new HashMap<>();chatFilter.put("roomId",String.valueOf(f.room));chatFilter.put("status","chat_removed");
            Map<String,Object> removed=rows(records.admin("chat",chatFilter)).get(0);eq(removed.get("id"),chatId);eq(removed.get("user_id"),f.other);eq(removed.get("text"),"违规测试留言");
            // Keyword edits are audited; repeating one that changes nothing adds no entry.
            f.live.keyword(map("word","本地检查词"),"queue-check");f.live.keyword(map("word","本地检查词"),"queue-check");f.live.keyword(map("word","本地检查词","remove",true),"queue-check");
            eq(f.db.count("SELECT COUNT(*) FROM live_audit WHERE actor='queue-check' AND action IN ('add_keyword','remove_keyword') AND JSON_UNQUOTE(JSON_EXTRACT(detail,'$.word'))='本地检查词'"),2L);
            // Platform statistics: completed services by date, with the top payer first.
            Map<String,String> today=new HashMap<>();String day=java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString();today.put("startDate",day);today.put("endDate",day);
            long payer=f.user("统计测试");
            f.db.update("INSERT INTO live_entry(room_id,user_id,kind,request_key,status,duration_seconds,amount,points) VALUES(?,?,'paid',?,'completed',60,88888.00,1)",f.room,payer,UUID.randomUUID().toString());
            Map<String,Object> stats=records.stats(today);eq(((List<Map<String,Object>>)stats.get("topPayers")).get(0).get("user_id"),payer);
            require(((List<Map<String,Object>>)stats.get("byKind")).stream().anyMatch(k->"paid".equals(k.get("kind"))&&new java.math.BigDecimal(k.get("earned").toString()).compareTo(new java.math.BigDecimal("88888"))>=0),"统计缺少已完成付费鉴宝");
            Map<String,String> reversed=new HashMap<>();reversed.put("startDate",day);reversed.put("endDate","2000-01-01");denied(()->records.stats(reversed));
            f.db.update("UPDATE live_room SET status='draft' WHERE id=?",f.room);denied(()->f.live.queuePage(f.room,null,false,"",1));
            f.live.queuePage(f.room,f.hostToken,false,"",1);
            denied(()->f.live.events(f.room,0,null));denied(()->f.live.events(f.room,0,f.buyerToken));
            f.live.events(f.room,0,f.hostToken);
            f.db.update("UPDATE live_room SET status='live' WHERE id=?",f.room);
            f.live.events(f.room,0,null);
            f.live.restrict(f.room,f.hostToken,false,"",map("userId",f.buyer,"blocked",true,"reason","Event privacy check"));
            denied(()->f.live.events(f.room,0,f.buyerToken));
            tx.setRollbackOnly();return null;
        });
        System.out.println("PASS: 229-entry queue pagination, exact global position beyond 200, gifts cannot hide active appraisal, pin order, public privacy, draft access, host-scoped restrictions and removal audit, chat moderation by message without exposing author numbers, audited keyword edits, platform statistics; fixtures rolled back");
    }
}
