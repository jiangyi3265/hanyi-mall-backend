package com.ruoyi.auction.live;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.*;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.auction.live.LiveRules.*;

/** Read models for operations and account history. SQL identifiers only come from this whitelist. */
@Service
public class LiveRecords {
    @Autowired LiveStore db;
    @Autowired LiveService live;
    static final int EXPORT_LIMIT=5000;
    static final String ENTRY_COLUMNS="e.id,e.room_id,e.user_id,e.kind,e.status,e.amount,e.order_id,e.duration_seconds,e.report_enabled,e.created_at,e.paid_at,e.invited_at,e.connected_at,e.ended_at,r.title,r.title_en,o.order_no,"
        +"JSON_UNQUOTE(JSON_EXTRACT(e.product_snapshot,'$.name')) AS name,JSON_UNQUOTE(JSON_EXTRACT(e.product_snapshot,'$.name_en')) AS name_en,"
        +"f.status AS refund_status,f.amount AS refund_amount,f.completed_at AS refunded_at,(SELECT c.served_ms FROM live_call_clock c WHERE c.entry_id=e.id) served_ms";
    static final String ENTRY_FROM="live_entry e JOIN live_room r ON r.id=e.room_id LEFT JOIN auc_order o ON o.order_id=e.order_id LEFT JOIN live_refund f ON f.entry_id=e.id";
    static final List<String> ENTRY_STATES=Arrays.asList("pending_payment","waiting","invited","connected","completed","cancelled","refunding","refunded");

    static final class Query {
        String columns,from,sort,date,status; List<String> states=Collections.emptyList();
        final Map<String,String> ids=new LinkedHashMap<>();
        final StringBuilder where=new StringBuilder(" WHERE 1=1");
        final List<Object> args=new ArrayList<>();
        Query(String columns,String from,String sort,String date,String status,String... states){this.columns=columns;this.from=from;this.sort=sort;this.date=date;this.status=status;this.states=Arrays.asList(states);}
        Query id(String key,String column){ids.put(key,column);return this;}
        void and(String sql,Object value){where.append(" AND ").append(sql);args.add(value);}
    }
    Query query(String type,Map<String,String> p) {
        Query q;
        switch(type) {
            case "rooms": q=new Query("r.id,r.title,r.title_en,r.host_user_id,r.mode,r.status,r.created_at,"+LiveDirectory.CATEGORY+" categoryKey,COALESCE(d.recommended,0) recommended,(h.room_id IS NOT NULL) plazaHidden", "live_room r LEFT JOIN live_room_directory d ON d.room_id=r.id LEFT JOIN live_plaza_hidden h ON h.room_id=r.id","r.id DESC","r.created_at","r.status","draft","preview","live","ended","cancelled").id("roomId","r.id").id("userId","r.host_user_id");break;
            case "entries": q=new Query(ENTRY_COLUMNS,ENTRY_FROM,"e.id DESC","e.created_at","e.status",ENTRY_STATES.toArray(new String[0])).id("roomId","e.room_id").id("userId","e.user_id").id("orderId","e.order_id");break;
            case "refunds": q=new Query("f.entry_id,f.order_id,e.room_id,e.user_id,o.order_no,f.channel,f.amount,f.status,f.reason,f.last_error,f.attempts,f.created_at,f.completed_at", "live_refund f JOIN live_entry e ON e.id=f.entry_id LEFT JOIN auc_order o ON o.order_id=f.order_id","f.entry_id DESC","f.created_at","f.status","pending","completed").id("roomId","e.room_id").id("userId","e.user_id").id("orderId","f.order_id");break;
            case "deposits": q=new Query("d.order_id,o.order_no,d.auction_id,d.user_id,d.channel,d.amount,d.status,d.reason,d.last_error,d.attempts,d.created_at,d.completed_at","live_deposit_order d LEFT JOIN auc_order o ON o.order_id=d.order_id","d.order_id DESC","d.created_at","d.status","pending","held","applied","forfeited","refund_pending","refunded","closed","review").id("userId","d.user_id").id("orderId","d.order_id").id("auctionId","d.auction_id");break;
            case "relist": q=new Query("t.auction_id,t.order_id,t.new_auction_id,t.new_room_id,t.status,t.created_at","live_relist t","t.created_at DESC,t.auction_id DESC","t.created_at","t.status","pending","completed").id("orderId","t.order_id");break;
            case "audit": q=new Query("a.id,a.room_id,a.actor,a.action,a.subject_id,a.detail,a.ip,a.created_at","live_audit a","a.id DESC","a.created_at",null).id("roomId","a.room_id");break;
            case "restrictions": q=new Query("b.room_id,b.user_id,b.blocked,b.muted,b.cohost_banned,b.reason,b.operator,r.title", "live_restriction b LEFT JOIN live_room r ON r.id=b.room_id","b.room_id DESC,b.user_id DESC",null,null).id("roomId","b.room_id").id("userId","b.user_id");break;
            case "verification": q=new Query("v.user_id,v.status,v.reference,COALESCE(a.adult,0) adult,v.operator,v.updated_at","live_verification v LEFT JOIN live_age_check a ON a.user_id=v.user_id","v.updated_at DESC,v.user_id DESC","v.updated_at","v.status","approved","rejected").id("userId","v.user_id");break;
            // Removed messages stay listed for review, with their original text.
            case "chat": q=new Query("c.id,c.room_id,c.user_id,u.nickname,JSON_UNQUOTE(JSON_EXTRACT(c.payload,'$.text')) text,c.kind status,c.created_at","live_event c LEFT JOIN auc_user u ON u.user_id=c.user_id","c.id DESC","c.created_at","c.kind","chat","chat_removed").id("roomId","c.room_id").id("userId","c.user_id");q.where.append(" AND c.kind IN ('chat','chat_removed')");break;
            default: throw new com.ruoyi.common.exception.ServiceException("记录类型无效");
        }
        Set<String> supported=new HashSet<>(q.ids.keySet());supported.addAll(Arrays.asList("pageNum","pageSize","_ts"));
        if(q.status!=null)supported.add("status");if(q.date!=null)supported.addAll(Arrays.asList("startDate","endDate"));
        if("entries".equals(type))supported.add("kind");if("audit".equals(type))supported.add("action");if("restrictions".equals(type))supported.add("active");
        require(p.size()<=16,"筛选参数过多");
        for(Map.Entry<String,String> filter:p.entrySet())require(supported.contains(filter.getKey())&&(filter.getValue()==null||filter.getValue().length()<=100),"不支持的筛选条件");
        for(Map.Entry<String,String> filter:q.ids.entrySet()) if(present(p,filter.getKey())) {
            String raw=p.get(filter.getKey());
            // Room 0 is the global scope, never an absent filter.
            long value="roomId".equals(filter.getKey())&&"0".equals(raw)?0:id(raw);
            q.and(filter.getValue()+"=?",value);
        }
        if(present(p,"status")){require(q.status!=null&&q.states.contains(p.get("status")),"状态无效");q.and(q.status+"=?",p.get("status"));}
        if(present(p,"kind")){require("entries".equals(type)&&Arrays.asList("free","paid","gift").contains(p.get("kind")),"类别无效");q.and("e.kind=?",p.get("kind"));}
        if(present(p,"action")){require("audit".equals(type),"不支持此筛选");q.and("a.action=?",text(p.get("action"),50,true));}
        if(present(p,"active")){
            require("restrictions".equals(type)&&Arrays.asList("true","false").contains(p.get("active")),"限制状态无效");
            q.where.append(" AND (b.blocked=1 OR b.muted=1 OR b.cohost_banned=1)").append("true".equals(p.get("active"))?"":"=0");
        }
        if(present(p,"startDate")||present(p,"endDate")){
            require(q.date!=null,"此记录没有日期筛选");
            LocalDate start=date(p.get("startDate")),end=date(p.get("endDate"));
            require(start==null||end==null||!end.isBefore(start),"结束日期不能早于开始日期");
            if(start!=null)q.and(q.date+">=?",Timestamp.valueOf(start.atStartOfDay()));
            if(end!=null)q.and(q.date+"<?",Timestamp.valueOf(end.plusDays(1).atStartOfDay()));
        }
        return q;
    }
    static boolean present(Map<String,String> p,String k){return p.get(k)!=null&&!p.get(k).trim().isEmpty();}
    static LocalDate date(String value){
        if(value==null||value.isEmpty())return null;
        try{require(value.matches("\\d{4}-\\d{2}-\\d{2}"),"日期格式应为年-月-日");LocalDate d=LocalDate.parse(value);require(d.getYear()>=2000&&d.getYear()<=2100,"日期超出范围");return d;}
        catch(DateTimeParseException e){throw new com.ruoyi.common.exception.ServiceException("日期无效");}
    }
    Map<String,Object> page(Query q,Map<String,String> p){
        int page=integer(p.getOrDefault("pageNum","1"),1,100000),size=integer(p.getOrDefault("pageSize","20"),1,100);
        long total=db.count("SELECT COUNT(*) FROM "+q.from+q.where,q.args.toArray());
        List<Object> args=new ArrayList<>(q.args);args.add(size);args.add((page-1)*size);
        List<Map<String,Object>> rows=db.list("SELECT "+q.columns+" FROM "+q.from+q.where+" ORDER BY "+q.sort+" LIMIT ? OFFSET ?",args.toArray());
        normalize(rows);
        return map("rows",rows,"total",total,"pageNum",page,"pageSize",size);
    }
    @Transactional(readOnly=true)
    public Map<String,Object> admin(String type,Map<String,String> params){live.available();return page(query(type,params),params);}
    /** Platform totals for operations: completed services, refunds, call time and the members who paid most. */
    @Transactional(readOnly=true)
    public Map<String,Object> stats(Map<String,String> p){
        live.available();
        LocalDate start=date(p.get("startDate")),end=date(p.get("endDate"));
        require(start==null||end==null||!end.isBefore(start),"结束日期不能早于开始日期");
        StringBuilder where=new StringBuilder(" WHERE 1=1");List<Object> args=new ArrayList<>();
        if(start!=null){where.append(" AND e.created_at>=?");args.add(Timestamp.valueOf(start.atStartOfDay()));}
        if(end!=null){where.append(" AND e.created_at<?");args.add(Timestamp.valueOf(end.plusDays(1).atStartOfDay()));}
        String seconds="COALESCE(SUM(COALESCE((SELECT c.served_ms/1000 FROM live_call_clock c WHERE c.entry_id=e.id),TIMESTAMPDIFF(SECOND,e.connected_at,e.ended_at))),0)";
        Object[] a=args.toArray();
        return map("byKind",db.list("SELECT e.kind,COUNT(*) completed_count,COALESCE(SUM(e.amount),0) earned,"+seconds+" seconds FROM live_entry e"+where+" AND e.status='completed' GROUP BY e.kind ORDER BY e.kind",a),
            "refunds",db.list("SELECT e.kind,COUNT(*) refund_count,COALESCE(SUM(e.amount),0) refunded FROM live_entry e"+where+" AND e.status IN ('refunding','refunded') GROUP BY e.kind ORDER BY e.kind",a),
            "topPayers",db.list("SELECT e.user_id,u.nickname,COUNT(*) paid_count,COALESCE(SUM(e.amount),0) amount,COALESCE(SUM(e.kind='gift'),0) gift_count,COALESCE(SUM(e.kind='paid'),0) appraisal_count FROM live_entry e JOIN auc_user u ON u.user_id=e.user_id"+where+" AND e.status='completed' AND e.amount>0 GROUP BY e.user_id,u.nickname ORDER BY amount DESC,e.user_id LIMIT 20",a),
            "rooms",db.list("SELECT e.room_id,r.title,COALESCE(SUM(e.amount),0) earned,COUNT(*) completed_count,"+seconds+" seconds FROM live_entry e JOIN live_room r ON r.id=e.room_id"+where+" AND e.status='completed' GROUP BY e.room_id,r.title ORDER BY earned DESC,e.room_id DESC LIMIT 20",a));
    }

    @Transactional(readOnly=true)
    public Map<String,Object> mine(String token,Map<String,String> params){
        live.available();long uid=live.user(token);
        // Ignore other users/scopes supplied by the client. Identity is always taken from the token.
        Map<String,String> filters=new HashMap<>();for(String key:Arrays.asList("kind","status","pageNum","pageSize"))if(params.containsKey(key))filters.put(key,params.get(key));
        Query q=query("entries",filters);q.and("e.user_id=?",uid);
        return page(q,filters);
    }
    @Transactional(readOnly=true)
    public Map<String,Object> detail(String token,long eid){
        live.available();long uid=live.user(token);
        Map<String,Object> row=db.one("SELECT "+ENTRY_COLUMNS+",CASE WHEN e.status='completed' AND e.report_enabled=1 THEN e.report ELSE NULL END AS report,CASE WHEN e.status='completed' AND e.report_enabled=1 THEN e.report_en ELSE NULL END AS report_en FROM "+ENTRY_FROM+" WHERE e.id=? AND e.user_id=?",eid,uid);
        require(row!=null,"记录不存在或无权查看");normalize(Collections.singletonList(row));return row;
    }
    @Transactional(readOnly=true)
    public Map<String,Object> adminEntry(long eid){
        live.available();Map<String,Object> row=db.one("SELECT id,room_id,report,report_en,report_enabled,status FROM live_entry WHERE id=?",eid);
        require(row!=null,"记录不存在");return row;
    }
    @Transactional(rollbackFor=Exception.class)
    public byte[] export(String type,Map<String,String> params,String actor){
        live.available();Query q=query(type,params);
        List<Map<String,Object>> rows=db.list("SELECT "+q.columns+" FROM "+q.from+q.where+" ORDER BY "+q.sort+" LIMIT "+(EXPORT_LIMIT+1),q.args.toArray());
        require(rows.size()<=EXPORT_LIMIT,"导出最多5000条，请缩小筛选范围后重试");
        StringBuilder out=new StringBuilder("\uFEFF");
        if(!rows.isEmpty()){
            List<String> keys=new ArrayList<>(rows.get(0).keySet());
            appendCsv(out,keys);
            for(Map<String,Object> row:rows){List<String> values=new ArrayList<>();for(String key:keys)values.add(csvValue(row.get(key)));appendCsv(out,values);}
        }
        live.audit(0,actor,"export_records",0L,map("type",type,"count",rows.size(),"filters",params),"");
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }
    static void normalize(List<Map<String,Object>> rows){for(Map<String,Object> row:rows)for(Map.Entry<String,Object> e:row.entrySet())if(e.getValue() instanceof java.util.Date||e.getValue() instanceof LocalDateTime)e.setValue(epoch(e.getValue()));}
    static String csvValue(Object value){if(value==null)return "";if(value instanceof Timestamp)return ((Timestamp)value).toLocalDateTime().toString().replace('T',' ');return value.toString();}
    static String csvCell(String text){
        // Quote delimiters/newlines and neutralize spreadsheet formula prefixes, including leading whitespace.
        String stripped=text.stripLeading();if((!stripped.isEmpty()&&( "=+-@".indexOf(stripped.charAt(0))>=0||text.charAt(0)=='\t'||text.charAt(0)=='\r'||text.charAt(0)=='\n'))||text.matches("\\d{16,}"))text="'"+text;
        return "\""+text.replace("\"","\"\"")+"\"";
    }
    static void appendCsv(StringBuilder out,List<String> values){for(int i=0;i<values.size();i++){if(i>0)out.append(',');out.append(csvCell(values.get(i)));}out.append("\r\n");}
}
