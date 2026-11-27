package com.ruoyi.web.controller.auction;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.annotation.PreDestroy;
import com.ruoyi.auction.live.*;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.*;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.socket.*;
import org.springframework.web.socket.config.annotation.*;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.util.UriComponentsBuilder;

/** WebSocket sends invalidations only. Every private read still passes HTTP authentication.
 * A room change is pushed as soon as its transaction commits; the sweep only keeps presence current. */
@Configuration
@EnableWebSocket
public class LiveSocket extends TextWebSocketHandler implements WebSocketConfigurer {
    /** Commits inside this gap share one push, so a burst of bids cannot multiply viewer refetches. */
    static final long PUSH_GAP_MS=100;
    @Autowired LiveService live;
    @Autowired LiveStore db;
    @Value("${live.allowed-origins:https://www.hanyipaimai.com}") String origins;
    private static final class Ticket {final long room,expires;final String viewer;Ticket(long room,long expires,String viewer){this.room=room;this.expires=expires;this.viewer=viewer;}}
    private final Map<String,Ticket> tickets=new ConcurrentHashMap<>();
    private final Map<WebSocketSession,long[]> clients=new ConcurrentHashMap<>();
    private final Map<WebSocketSession,String> viewers=new ConcurrentHashMap<>();
    // One thread runs every broadcast, so pushes and sweeps never race on per-session state.
    private final ScheduledExecutorService pusher=Executors.newSingleThreadScheduledExecutor(r->{Thread t=new Thread(r,"live-socket-push");t.setDaemon(true);return t;});
    private final AtomicBoolean queued=new AtomicBoolean();
    private volatile long lastPush;
    public Map<String,Object> issue(long room,String viewer) {
        long now=System.currentTimeMillis();tickets.entrySet().removeIf(e->e.getValue().expires<now);
        LiveRules.require(tickets.size()<5000,"连接繁忙，请稍后重试");
        String token=UUID.randomUUID().toString();tickets.put(token,new Ticket(room,now+30000,viewer));return LiveRules.map("ticket",token);
    }
    @Override public void registerWebSocketHandlers(WebSocketHandlerRegistry registry){registry.addHandler(this,"/app/live/ws").setAllowedOrigins(origins.split(","));}
    @Override public void afterConnectionEstablished(WebSocketSession session)throws Exception {
        String token=UriComponentsBuilder.fromUri(session.getUri()).build().getQueryParams().getFirst("ticket");
        Ticket ticket=token==null?null:tickets.remove(token);
        if(!live.enabled()||ticket==null||ticket.expires<System.currentTimeMillis()||clients.size()>=3000){session.close(CloseStatus.POLICY_VIOLATION);return;}
        session.setTextMessageSizeLimit(256);viewers.put(session,ticket.viewer);clients.put(session,new long[]{ticket.room,-1,System.currentTimeMillis(),-1});
        synchronized(session){session.sendMessage(new TextMessage("{\"changed\":true}"));}
    }
    @Override protected void handleTextMessage(WebSocketSession session,TextMessage message)throws Exception {
        if(!"ping".equals(message.getPayload())){session.close(CloseStatus.NOT_ACCEPTABLE);return;}
        long[] state=clients.get(session);if(state!=null)state[2]=System.currentTimeMillis();
    }
    @Override public void afterConnectionClosed(WebSocketSession session,CloseStatus status){clients.remove(session);viewers.remove(session);}
    @Override public void handleTransportError(WebSocketSession session,Throwable error)throws Exception{clients.remove(session);viewers.remove(session);session.close();}
    /** Runs after the bumping transaction commits (or at once without one); never throws into the committer. */
    @TransactionalEventListener(fallbackExecution=true)
    public void changed(LiveStore.RoomChanged event) {
        if(!queued.compareAndSet(false,true))return;
        try {pusher.schedule(()->{queued.set(false);lastPush=System.currentTimeMillis();broadcast(false);},Math.max(0,lastPush+PUSH_GAP_MS-System.currentTimeMillis()),TimeUnit.MILLISECONDS);}
        catch(RejectedExecutionException stopping){queued.set(false);}
    }
    /** Presence and stale-connection upkeep; also delivers any version change an event missed. */
    @Scheduled(fixedDelay=2000,initialDelay=5000)
    public void sweep() {try{pusher.execute(()->broadcast(true));}catch(RejectedExecutionException stopping){}}
    @PreDestroy public void stop(){pusher.shutdownNow();}
    private void broadcast(boolean sweep) {
        if(!live.enabled()||clients.isEmpty())return;
        try {
            Map<Long,Long> versions=new HashMap<>();Map<Long,Set<String>> online=new HashMap<>();
            for(Map.Entry<WebSocketSession,long[]> entry:clients.entrySet()){long[] c=entry.getValue();String viewer=viewers.get(entry.getKey());if(viewer!=null&&System.currentTimeMillis()-c[2]<=70000)online.computeIfAbsent(c[0],key->new HashSet<>()).add(viewer);}
            for(long[] c:clients.values())if(!versions.containsKey(c[0])){Map<String,Object> r=db.one("SELECT version FROM live_room WHERE id=?",c[0]);if(r!=null)versions.put(c[0],((Number)r.get("version")).longValue());}
            for(Map.Entry<WebSocketSession,long[]> item:clients.entrySet())try {
                WebSocketSession s=item.getKey();long[] c=item.getValue();
                if(!s.isOpen()||System.currentTimeMillis()-c[2]>70000){clients.remove(s);viewers.remove(s);s.close();continue;}
                Long version=versions.get(c[0]);int count=online.getOrDefault(c[0],Collections.emptySet()).size();
                // Presence-only changes wait for the sweep, so join/leave storms never multiply pushes.
                if(version!=null&&(c[1]!=version||sweep&&c[3]!=count)){boolean changed=c[1]!=version;c[1]=version;c[3]=count;synchronized(s){s.sendMessage(new TextMessage("{\"changed\":"+changed+",\"version\":"+version+",\"online\":"+count+"}"));}}
            }catch(Exception failed){clients.remove(item.getKey());viewers.remove(item.getKey());try{item.getKey().close();}catch(Exception ignored){}}
        } catch(RuntimeException failed){LoggerFactory.getLogger(LiveSocket.class).warn("Live socket push failed: {}",failed.getClass().getSimpleName());}
    }
}
