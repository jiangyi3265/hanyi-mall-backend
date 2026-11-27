package com.ruoyi.auction.service;

import java.util.Map;
import com.ruoyi.auction.live.LiveStore;
import com.ruoyi.common.exception.ServiceException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.auction.live.LiveRules.require;
import static com.ruoyi.auction.service.WechatAuthorization.hash;
import static com.ruoyi.auction.service.WechatAuthorization.valid;

@Service
public class WechatNoticeBinding {
    public static final String CALLBACK = "/app/wechat/notices/callback";
    private static final String SITE = "https://www.hanyipaimai.com";
    private final LiveStore db;
    final String appId;
    private final String secret;
    private final boolean enabled;

    public WechatNoticeBinding(LiveStore db,
            @Value("${wechat.notice.app-id:}") String appId,
            @Value("${wechat.notice.app-secret:}") String secret,
            @Value("${wechat.notice.binding-enabled:false}") boolean enabled) {
        this.db = db;
        this.appId = appId;
        this.secret = secret;
        this.enabled = enabled;
    }

    public boolean available() {
        return enabled && appId.matches("wx[0-9a-fA-F]{16}") && !secret.isBlank();
    }

    public Map<String,Object> status(long userId) {
        Map<String,Object> binding = appId.isBlank() ? null : db.one(
                "SELECT id FROM auc_wechat_notice_binding WHERE appid=? AND user_id=?", appId, userId);
        return Map.of("available", available(), "bound", binding != null,
                "bindingRevision", binding == null ? "0" : binding.get("id").toString());
    }

    @Transactional
    public Map<String,String> begin(long userId, String session) {
        require(available(), "服务号绑定暂未开放");
        String state = WechatAuthorization.random();
        String browser = WechatAuthorization.random();
        db.update("DELETE FROM auc_wechat_notice_auth WHERE expires_at <= NOW(3)");
        db.update("INSERT INTO auc_wechat_notice_auth(state_hash,browser_hash,session_hash,user_id,appid,expires_at) " +
                "VALUES(?,?,?,?,?,DATE_ADD(NOW(3),INTERVAL 10 MINUTE)) ON DUPLICATE KEY UPDATE " +
                "state_hash=VALUES(state_hash),browser_hash=VALUES(browser_hash),session_hash=VALUES(session_hash)," +
                "expires_at=VALUES(expires_at),exchanged=0,openid=NULL", hash(state), hash(browser), hash(session), userId, appId);
        String url = "https://open.weixin.qq.com/connect/oauth2/authorize?appid=" + appId +
                "&redirect_uri=" + WechatGateway.encode(SITE + CALLBACK) +
                "&response_type=code&scope=snsapi_base&state=" + state + "#wechat_redirect";
        return Map.of("url", url, "browser", browser);
    }

    public void callback(String state, String browser, String code) {
        valid(state);
        valid(browser);
        require(available() && db.update("UPDATE auc_wechat_notice_auth SET exchanged=1 WHERE state_hash=? " +
                "AND browser_hash=? AND appid=? AND expires_at>NOW(3) AND exchanged=0",
                hash(state), hash(browser), appId) == 1, "微信绑定已过期，请重新发起");
        String openid = exchange(code);
        require(db.update("UPDATE auc_wechat_notice_auth SET openid=? WHERE state_hash=? AND expires_at>NOW(3)",
                openid, hash(state)) == 1, "微信绑定已过期，请重新发起");
    }

    String exchange(String code) {
        return WechatGateway.exchangeOpenid(appId, secret, code);
    }

    @Transactional
    public void complete(long userId, String session, String state, String browser) {
        valid(state);
        valid(browser);
        require(available(), "服务号绑定暂未开放");
        Map<String,Object> row = db.one("SELECT openid FROM auc_wechat_notice_auth WHERE state_hash=? AND " +
                "browser_hash=? AND session_hash=? AND appid=? AND user_id=? AND expires_at>NOW(3) " +
                "AND exchanged=1 AND openid IS NOT NULL FOR UPDATE", hash(state), hash(browser), hash(session), appId, userId);
        require(row != null, "请用发起绑定时登录的会员账号和微信重新操作");
        if (db.count("SELECT COUNT(*) FROM auc_wechat_notice_binding WHERE appid=? AND user_id=? AND openid=?",
                appId, userId, row.get("openid")) == 0) {
            try {
                db.update("INSERT INTO auc_wechat_notice_binding(appid,user_id,openid) VALUES(?,?,?)",
                        appId, userId, row.get("openid"));
            } catch (DuplicateKeyException e) {
                throw new ServiceException("已有其他绑定关系，请先在原会员账号中解除绑定");
            }
        }
        db.update("DELETE FROM auc_wechat_notice_auth WHERE state_hash=?", hash(state));
    }

    @Transactional
    public void unbind(long userId, String expectedRevision) {
        require(expectedRevision != null && expectedRevision.matches("0|[1-9][0-9]{0,18}"),
                "请刷新页面，核对当前绑定微信后再操作");
        // Complete takes the authorization lock before the binding lock as well.
        db.one("SELECT state_hash FROM auc_wechat_notice_auth WHERE appid=? AND user_id=? FOR UPDATE", appId, userId);
        Map<String,Object> binding = db.one(
                "SELECT id FROM auc_wechat_notice_binding WHERE appid=? AND user_id=? FOR UPDATE", appId, userId);
        require(expectedRevision.equals(binding == null ? "0" : binding.get("id").toString()),
                "绑定微信已变更，请核对后再解除绑定");
        db.update("DELETE FROM auc_wechat_notice_auth WHERE appid=? AND user_id=?", appId, userId);
        if (binding != null) db.update("DELETE FROM auc_wechat_notice_binding WHERE id=?", binding.get("id"));
    }
}
