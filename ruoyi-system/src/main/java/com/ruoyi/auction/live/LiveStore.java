package com.ruoyi.auction.live;

import java.sql.*;
import java.util.*;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

/** Fixed SQL only; caller owns the transaction. No user supplied table/column names. */
@Repository
public class LiveStore {
    /** Published for every live_room version bump; the socket pushes once the surrounding transaction commits. */
    public static final class RoomChanged {}
    private static final RoomChanged CHANGED=new RoomChanged();
    private static final Pattern ROOM_VERSION=Pattern.compile("^\\s*UPDATE\\s+live_room\\b.*\\bversion\\s*=\\s*(\\w+\\.)?version\\s*\\+\\s*1",Pattern.CASE_INSENSITIVE|Pattern.DOTALL);
    public final JdbcTemplate jdbc;
    @Autowired ApplicationEventPublisher events; // null when checks build the store without Spring
    public LiveStore(DataSource source) { jdbc=new JdbcTemplate(source); }
    static boolean bumpsRoom(String sql) { return ROOM_VERSION.matcher(sql).find(); }
    public List<Map<String,Object>> list(String sql,Object... args) { return jdbc.queryForList(sql,args); }
    public Map<String,Object> one(String sql,Object... args) { List<Map<String,Object>> rows=list(sql,args); return rows.isEmpty()?null:rows.get(0); }
    public long count(String sql,Object... args) { Long n=jdbc.queryForObject(sql,Long.class,args);return n==null?0:n; }
    public int update(String sql,Object... args) { int n=jdbc.update(sql,args); if(n>0&&events!=null&&bumpsRoom(sql))events.publishEvent(CHANGED); return n; }
    public long insert(String sql,Object... args) {
        GeneratedKeyHolder key=new GeneratedKeyHolder();
        jdbc.update(connection->{PreparedStatement s=connection.prepareStatement(sql,Statement.RETURN_GENERATED_KEYS);
            for(int i=0;i<args.length;i++) s.setObject(i+1,args[i]);return s;},key);
        return Objects.requireNonNull(key.getKey()).longValue();
    }
    public long now() { return jdbc.queryForObject("SELECT CAST(UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3))*1000 AS UNSIGNED)",Long.class); }
}
