package com.ruoyi.auction.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.common.utils.StringUtils;

/**
 * H5/小程序业务服务。所有改变库存、订单、出价和资金的操作均在事务内完成。
 */
@Service
public class AuctionAppService
{
    @Autowired private ShopFunds shopFunds;
    @org.springframework.beans.factory.annotation.Autowired(required=false) private com.ruoyi.auction.live.LiveStore liveStore;
    @Autowired(required=false)
    private com.ruoyi.auction.live.LiveAuctionGuard liveAuctionGuard;
    private static final Pattern PHONE = Pattern.compile("^1[3-9]\\d{9}$");
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int TOKEN_DAYS = 30;

    @Autowired
    private AuctionMapper mapper;

    @Autowired
    private Kuaidi100Service kuaidi100;

    @Autowired
    private PayPalOrderGuard paypalGuard;
    @Autowired
    private AlipayPaymentService alipayPayments;

    @Autowired
    private PayPalConfiguration paypalConfig;
    @Autowired(required=false) private PhoneVerification phoneVerification;
    @Autowired(required=false) private com.ruoyi.auction.live.LiveAgreements liveAgreements;
    @Autowired(required=false) private com.ruoyi.auction.live.LiveDeposits liveDeposits;
    @Autowired(required=false) private com.ruoyi.auction.live.LiveProxyBids liveProxyBids;
    @Autowired(required=false) private com.ruoyi.auction.live.LiveGiftWallet creditWallet;

    @Transactional(rollbackFor=Exception.class)
    public Map<String, Object> register(Map<String, Object> body, String device)
    {
        String phone = PhoneVerification.phone(body.get("phone"));
        String password = requiredString(body, "password", "请输入密码");
        String nickname = optionalString(body.get("nickname"), "艺友" + phone.substring(phone.length() - 4), 50, "昵称不能超过50个字符");
        if (password.length() < 8 || password.length() > 64)
        {
            throw new ServiceException("密码长度需为8至64位");
        }
        if (mapper.selectUserByPhone(phone) != null)
        {
            throw new ServiceException("该手机号已注册");
        }
        Map<String, Object> user = new HashMap<String, Object>();
        user.put("phone", phone);
        user.put("passwordHash", SecurityUtils.encryptPassword(password));
        user.put("nickname", nickname);
        user.put("avatar", "66681343b565b.png");
        user.put("inviterId", longValue(body.get("inviterId"), null));
        try
        {
            mapper.insertUser(user);
        }
        catch (DuplicateKeyException e)
        {
            throw new ServiceException("该手机号已注册");
        }
        if(phoneVerification!=null&&phoneVerification.enabled())phoneVerification.consume(phone,body.get("phoneProof"),longValue(user.get("userId"),null));
        return issueToken(longValue(user.get("userId"), null), device);
    }

    @Transactional(noRollbackFor = ServiceException.class)
    public Map<String, Object> login(Map<String, Object> body, String device)
    {
        String phone = PhoneVerification.phone(body.get("phone"));
        String password = requiredString(body, "password", "请输入密码");
        if (password.length() > 64)
        {
            throw new ServiceException("手机号或密码错误");
        }
        Map<String, Object> user = mapper.lockUserByPhone(phone);
        if (user == null)
        {
            throw new ServiceException("手机号或密码错误");
        }
        if (intValue(user.get("status"), 0) != 1)
        {
            throw new ServiceException("账号已停用，请联系客服");
        }
        Date lockedUntil = dateValue(user.get("lockedUntil"));
        if (lockedUntil != null && lockedUntil.after(new Date()))
        {
            throw new ServiceException("登录失败次数过多，请15分钟后再试");
        }
        if (!SecurityUtils.matchesPassword(password, string(user.get("passwordHash"), "")))
        {
            int failed = intValue(user.get("failedLoginCount"), 0) + 1;
            mapper.recordLoginFailure(longValue(user.get("userId"), null), failed >= 5);
            throw new ServiceException("手机号或密码错误");
        }
        Long userId = longValue(user.get("userId"), null);
        checkTemporaryPasswordExpiry(user);
        mapper.recordLoginSuccess(userId);
        return issueToken(userId, device);
    }

    /**
     * 提交人工核验找回申请。无论手机号是否存在都返回相同结果，避免账号枚举；
     * 同一账号每天只保留最多三条待处理申请，避免公开入口被滥用。
     */
    public void requestPasswordReset(Map<String, Object> body)
    {
        String phone = PhoneVerification.phone(body.get("phone"));
        String identityNote = requiredString(body, "identityNote", "请填写身份说明", 300, "身份说明不能超过300个字符");
        if (identityNote.length() < 4)
        {
            throw new ServiceException("身份说明至少填写4个字");
        }
        Map<String, Object> user = mapper.selectUserByPhone(phone);
        if (user == null)
        {
            return;
        }
        Long userId = longValue(user.get("userId"), null);
        if (mapper.countRecentPasswordResetRequests(userId) >= 3)
        {
            return;
        }
        Map<String, Object> feedback = new HashMap<String, Object>();
        feedback.put("userId", userId);
        feedback.put("feedbackType", "password_reset");
        feedback.put("content", identityNote);
        feedback.put("images", "[]");
        feedback.put("contact", phone);
        mapper.insertFeedback(feedback);
    }

    public Map<String,Object> phoneStatus(String token) {
        Map<String,Object> u=requireUser(token);long uid=longValue(u.get("userId"),null);String phone=string(u.get("phone"),"");
        return com.ruoyi.auction.live.LiveRules.map("enabled",phoneVerification!=null&&phoneVerification.enabled(),"ready",phoneVerification!=null&&phoneVerification.ready(),"phone",phone,"verified",phoneVerification!=null&&phoneVerification.verified(uid,phone));
    }
    @Transactional(rollbackFor=Exception.class)
    public void verifyAccountPhone(String token,Map<String,Object> body) {
        Map<String,Object> u=requireUser(token);String phone=PhoneVerification.phone(body.get("phone"));
        com.ruoyi.auction.live.LiveRules.require(phone.equals(u.get("phone")),"请验证当前账号的手机号；更换号码请联系客服");
        phoneVerification.consume(phone,body.get("phoneProof"),longValue(u.get("userId"),null));
    }

    public void logout(String token)
    {
        if (StringUtils.isNotEmpty(token))
        {
            mapper.deleteToken(sha256(token));
        }
    }

    public Map<String, Object> requireUser(String token)
    {
        if (StringUtils.isEmpty(token))
        {
            throw new ServiceException("请先登录", 401);
        }
        Map<String, Object> user = mapper.selectUserByToken(sha256(token));
        if (user == null)
        {
            throw new ServiceException("登录状态已过期，请重新登录", 401);
        }
        checkTemporaryPasswordExpiry(user);
        if (intValue(user.get("passwordChangeRequired"), 0) == 1)
            throw new ServiceException("请先修改客服重置的临时密码", 428);
        return user;
    }

    public Map<String, Object> optionalUser(String token)
    {
        Map<String,Object> user=StringUtils.isEmpty(token) ? null : mapper.selectUserByToken(sha256(token));
        return user != null && intValue(user.get("passwordChangeRequired"),0) == 1 ? null : user;
    }

    private void checkTemporaryPasswordExpiry(Map<String,Object> user)
    {
        if (intValue(user.get("passwordChangeRequired"),0) != 1) return;
        Date expires=dateValue(user.get("temporaryPasswordExpiresAt"));
        if (expires == null || !expires.after(new Date()))
            throw new ServiceException("临时密码已过期，请联系客服重新核验重置",401);
    }

    @Transactional(noRollbackFor = ServiceException.class)
    public void changePassword(String token, Map<String,Object> body)
    {
        Map<String,Object> session=StringUtils.isEmpty(token) ? null : mapper.selectUserByToken(sha256(token));
        if (session == null) throw new ServiceException("请先登录",401);
        Long id=longValue(session.get("userId"),null);
        Map<String,Object> user=mapper.lockUserCredentials(id);
        // Recheck under the same user lock used by admin reset/login to reject revoked sessions.
        if (user == null || intValue(user.get("status"),0)!=1 || mapper.lockUserToken(id,sha256(token)) == null) throw new ServiceException("登录已失效，请重新登录",401);
        checkTemporaryPasswordExpiry(user);
        Date locked=dateValue(user.get("lockedUntil"));
        if (locked != null && locked.after(new Date())) throw new ServiceException("验证失败次数过多，请15分钟后再试");
        String current=requiredString(body,"currentPassword","请输入当前或临时密码",64,"密码不能超过64位");
        String password=requiredString(body,"newPassword","请输入新密码",64,"密码不能超过64位");
        if (password.length()<8) throw new ServiceException("新密码长度须为8至64位");
        if (!password.equals(string(body.get("confirmPassword"),""))) throw new ServiceException("两次输入的新密码不一致");
        if (password.equals(current)) throw new ServiceException("新密码不能与当前或临时密码相同");
        if (!SecurityUtils.matchesPassword(current,string(user.get("passwordHash"),""))) {
            mapper.recordLoginFailure(id,intValue(user.get("failedLoginCount"),0)+1 >= 5);
            throw new ServiceException("当前或临时密码不正确");
        }
        if (mapper.changeUserPassword(id,SecurityUtils.encryptPassword(password),intValue(user.get("version"),-1)) != 1)
            throw new IllegalStateException("修改密码失败");
        mapper.deleteUserTokens(id);
    }

    public Map<String, Object> siteDisplay() {
        return SiteDisplay.read(mapper.selectMerchantTypeConfig(SiteDisplay.KEY));
    }

    public Map<String, Object> home(String token)
    {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        Map<String, Object> user = optionalUser(token);
        result.put("siteDisplay", SiteDisplay.read(mapper.selectMerchantTypeConfig(SiteDisplay.KEY)));
        result.put("goods", mapper.selectGoods(query(true, 12)));
        result.put("auctions", mapper.selectAuctions(query(true, 8)));
        result.put("artists", mapper.selectArtists(query(true, 8)));
        Map<String, Object> videoQuery = query(true, 8);
        videoQuery.put("contentType", "video");
        videoQuery.put("playableOnly", true);
        List<Map<String,Object>> linkedVideos = mapper.selectContent(videoQuery);
        for (Map<String,Object> video : linkedVideos) VideoGoodsLinks.attach(mapper, video);
        result.put("videos", linkedVideos);
        Map<String, Object> articleQuery = query(true, 8);
        articleQuery.put("contentType", "article");
        result.put("articles", mapper.selectContent(articleQuery));
        result.put("posts", mapper.selectPosts(query(true, 12)));
        result.put("categories", mapper.selectCategories());
        Map<String, Object> officialShop = mapper.selectPlatformShop();
        result.put("officialShopBanner", officialShop == null ? "" : string(officialShop.get("coverImage"), ""));
        if (user != null)
        {
            Long userId = longValue(user.get("userId"), null);
            result.put("me", mineStats(userId));
            result.put("cart", mapper.selectCart(userId));
            result.put("followingPosts", mapper.selectFollowingPosts(userId));
            List<Map<String, Object>> following = mapper.selectFollowing(userId);
            List<Long> followingUserIds = new ArrayList<Long>();
            for (Map<String, Object> follow : following)
            {
                if ("user".equals(String.valueOf(follow.get("targetType"))))
                {
                    Long targetId = longValue(follow.get("targetId"), null);
                    if (targetId != null)
                    {
                        followingUserIds.add(targetId);
                    }
                }
            }
            result.put("followingUserIds", followingUserIds);
        }
        else
        {
            result.put("followingPosts", new ArrayList<Map<String, Object>>());
            result.put("followingUserIds", new ArrayList<Long>());
        }
        return result;
    }

    public Map<String, Object> pageData(String route, Long id, String keyword, String status, String sort,
            String artistType, String tab, String targetType, boolean cart, Integer quantity, String token)
    {
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        Map<String, Object> q = query(true, 100);
        q.put("keyword", keyword);
        q.put("status", status);
        q.put("sort", sort);
        q.put("artistType", artistType);
        Map<String, Object> user = route != null && requiresLogin(route) ? requireUser(token) : optionalUser(token);
        Long userId = user == null ? null : longValue(user.get("userId"), null);

        if (route == null)
        {
            return data;
        }
        if (requiresLogin(route) && userId == null)
        {
            throw new ServiceException("请先登录", 401);
        }
        if (route.equals("pages/artistysj/articles") || route.equals("pages/artistysj/article_edit"))
        {
            data.put("merchantName", approvedMerchant(userId).get("name"));
        }
        else if (route.endsWith("/artist") || route.endsWith("/artsearch"))
        {
            data.put("items", mapper.selectArtists(q));
        }
        else if (route.endsWith("/artist_detail"))
        {
            Long artistId = requiredPageId(id, "艺术家");
            Map<String, Object> hero = mapper.selectArtistById(artistId);
            if (hero == null || intValue(hero.get("status"), 0) != 1)
            {
                throw new ServiceException("艺术家不存在或已停用");
            }
            data.put("hero", hero);
            String activeTab = Arrays.asList("intro", "works", "posts").contains(tab) ? tab : "intro";
            data.put("profileContent", activeTab);
            if ("works".equals(activeTab))
            {
                Map<String, Object> goodsQuery = query(true, 50);
                goodsQuery.put("artistId", artistId);
                data.put("items", mapper.selectGoods(goodsQuery));
            }
            else if ("posts".equals(activeTab))
            {
                Map<String, Object> postQuery = query(true, 100);
                postQuery.put("artistId", artistId);
                data.put("items", mapper.selectPosts(postQuery));
            }
            else
            {
                data.put("items", new ArrayList<Map<String, Object>>());
                data.put("sections", splitContent(string(hero.get("introduction"), "暂无艺术家简介")));
            }
            data.put("stats", Arrays.asList(
                    triple("粉丝", hero.get("followerCount"), "pages/find/fanslist?status=followers&targetType=artist&id=" + artistId),
                    pair("已售", hero.get("soldCount"))));
            data.put("followed", userId != null && mapper.countFollow(userId, "artist", artistId) > 0);
            List<String> actions = new ArrayList<String>();
            actions.add("关注");
            if (!StringUtils.isEmpty(string(hero.get("videoUrl"), "")))
            {
                actions.add("视频介绍");
            }
            data.put("actions", actions);
        }
        else if ("pages/artinst/bid".equals(route))
        {
            data.put("items", mapper.selectAuctions(q));
        }
        else if (route.endsWith("/bid_detail"))
        {
            Map<String, Object> auction = mapper.selectAuctionById(requiredPageId(id, "拍卖"));
            if (auction == null || StorefrontVisibility.hidden(auction))
            {
                throw new ServiceException("拍卖场次不存在或已删除展示");
            }
            auction = new HashMap<>(auction);
            addDistributionQuote(auction,userId,"auctionCommissionRate");
            data.put("hero", auction);
            decorateAuction(auction, userId);
            data.put("bids", auction.get("bids"));
            data.put("bidding", auction.get("bidding"));
            data.put("activity", auction.get("activity"));
            data.put("price", auction.get("price"));
            data.put("deposit", auction.get("deposit"));
            data.put("step", auction.get("step"));
            data.put("startTime", auction.get("startTime"));
            data.put("endTime", auction.get("endTime"));
            data.put("status", auction.get("status"));
            data.put("sections", Collections.emptyList());
            data.put("ruleLines", AuctionTradeRules.describe(auction.get("ruleSnapshot")));
            data.put("actions", auctionActions(auction));
            putAuctionClock(data, auction);
        }
        else if (route.endsWith("/bid_log"))
        {
            auctionForViewer(requiredPageId(id, "拍卖"), token);
            data.put("items", mapper.selectAuctionBids(id));
        }
        else if (route.endsWith("/dynamic") || route.endsWith("/article_list"))
        {
            q.put("contentType", "article");
            data.put("items", mapper.selectContent(q));
        }
        else if (route.endsWith("/exhibition"))
        {
            q.put("contentType", "exhibition");
            data.put("items", mapper.selectContent(q));
        }
        else if (route.endsWith("/seevideo"))
        {
            q.put("contentType", "video");
            q.put("playableOnly", true);
            data.put("items", mapper.selectContent(q));
        }
        else if (route.endsWith("/see/list"))
        {
            if (userId == null)
            {
                throw new ServiceException("请先登录", 401);
            }
            Map<String, Object> ownVideoQuery = query(false, 100);
            ownVideoQuery.put("contentType", "video");
            ownVideoQuery.put("submitterUserId", userId);
            ownVideoQuery.put("status", status);
            List<Map<String, Object>> ownVideos = mapper.selectContent(ownVideoQuery);
            for (Map<String, Object> video : ownVideos)
            {
                String reviewStatus = string(video.get("status"), "draft");
                String reviewLabel = "pending".equals(reviewStatus) ? "待审核"
                        : "published".equals(reviewStatus) ? "已通过"
                        : "rejected".equals(reviewStatus) ? "未通过"
                        : "offline".equals(reviewStatus) ? "已下线" : "草稿";
                String rejectReason = string(video.get("rejectReason"), "");
                video.put("meta", "rejected".equals(reviewStatus) && !rejectReason.isEmpty()
                        ? reviewLabel + " · " + rejectReason : reviewLabel);
            }
            data.put("items", ownVideos);
        }
        else if (route.endsWith("/see/detail"))
        {
            Map<String, Object> content = mapper.selectContentById(requiredPageId(id, "视频"));
            boolean owner = content != null && userId != null
                    && userId.equals(longValue(content.get("submitterUserId"), null));
            if (content == null || !"video".equals(content.get("contentType"))
                    || (!"published".equals(content.get("status")) && !owner))
            {
                throw new ServiceException("视频不存在或尚未发布");
            }
            if (StringUtils.isEmpty(string(content.get("videoUrl"), "")))
            {
                throw new ServiceException("该视频尚未上传可播放文件");
            }
            if ("published".equals(content.get("status")))
            {
                mapper.increaseContentViews(longValue(content.get("contentId"), null));
            }
            VideoGoodsLinks.attach(mapper, content);
            data.put("hero", content);
            data.put("sections", splitContent(string(content.get("summary"), "")));
            data.put("actions", new ArrayList<String>());
        }
        else if (route.endsWith("/dynamic_detail") || route.endsWith("/article_detail") || route.endsWith("/exhibit_detail"))
        {
            Map<String, Object> content = mapper.selectContentById(requiredPageId(id, "内容"));
            String requiredContentType = route.endsWith("/exhibit_detail") ? "exhibition" : "article";
            String missingMessage = "exhibition".equals(requiredContentType) ? "展览不存在或尚未发布" : "资讯不存在或尚未发布";
            if (content == null || !requiredContentType.equals(content.get("contentType"))
                    || !"published".equals(content.get("status")))
            {
                throw new ServiceException(missingMessage);
            }
            mapper.increaseContentViews(longValue(content.get("contentId"), null));
            data.put("hero", content);
            data.put("sections", splitContent(string(content.get("content"), string(content.get("summary"), ""))));
        }
        else if (route.equals("pages/public/qualifications"))
        {
            q.put("contentType", "qualification");
            data.put("items", mapper.selectContent(q));
        }
        else if (route.endsWith("/store") || route.endsWith("/diy_store"))
        {
            data.put("items", mapper.selectMerchants(q));
        }
        else if (route.endsWith("/store_info") || route.endsWith("/official_store"))
        {
            Long merchantId = route.endsWith("/official_store") ? PlatformShop.merchantId(mapper) : requiredPageId(id, "店铺");
            Map<String, Object> merchant = mapper.selectMerchantById(merchantId);
            if (merchant == null || !"approved".equals(merchant.get("status")))
            {
                throw new ServiceException("艺术机构不存在或尚未开放");
            }
            data.put("hero", merchant);
            Map<String,Object> ownShop=userId==null ? null : mapper.selectMerchantByUser(userId);
            data.put("canEditShop",ownShop!=null && merchantId.equals(longValue(ownShop.get("merchantId"),null)));
            Map<String,Object> official=mapper.selectPlatformShop();
            data.put("officialShop",official!=null && merchantId.equals(longValue(official.get("merchantId"),null)));
            Map<String, Object> goodsQuery = query(true, 50);
            goodsQuery.put("merchantId", merchantId);
            boolean showIntro = "intro".equals(tab);
            boolean showAuctions="auctions".equals(tab);
            if(showAuctions) { data.put("items",mapper.selectAuctions(goodsQuery)); data.put("itemRoute","pages/artinst/bid_detail"); }
            else { goodsQuery.put("goodsType","normal"); data.put("items", showIntro ? Collections.emptyList() : mapper.selectGoods(goodsQuery)); data.put("itemRoute","pages/product/goods_detail"); }
            data.put("profileContent", showIntro ? "intro" : "works");
            data.put("sections", Arrays.asList(string(merchant.get("introduction"), "商家暂未填写店铺介绍")));
            data.put("followed", userId != null && mapper.countFollow(userId, "merchant", merchantId) > 0);
            data.put("actions", Arrays.asList("关注", "联系客服"));
        }
        else if (route.endsWith("/goods_detail"))
        {
            Long goodsId = requiredPageId(id, "作品");
            Map<String, Object> goods = goodsDetail(goodsId, token);
            data.put("hero", goods);
            data.put("reviews", goods.get("reviews"));
            data.put("collected", goods.get("collected"));
            data.put("sections", Arrays.asList(goods.get("description") == null || StringUtils.isEmpty(String.valueOf(goods.get("description")))
                    ? "商家暂未填写详细介绍" : String.valueOf(goods.get("description"))));
        }
        else if (route.endsWith("/goods_evalu"))
        {
            data.put("items", mapper.selectReviews(requiredPageId(id, "作品")));
        }
        else if (route.endsWith("/search") || route.endsWith("/custom"))
        {
            if ("pages/artinst/custom".equals(route))
                data.put("giftBanner", SiteDisplay.giftBanner(mapper.selectMerchantTypeConfig(SiteDisplay.KEY)));
            data.put("items", mapper.selectGoods(q));
        }
        else if (route.endsWith("/diy_index"))
        {
            data.put("items", mapper.selectGoods(q));
        }
        else if (route.endsWith("/classify"))
        {
            data.put("categoryBanner", ((Map<?,?>)siteDisplay().get("images")).get("categoryBanner"));
            data.put("categories", mapper.selectCategories());
            data.put("artists", mapper.selectArtists(query(true, 30)));
        }
        else if (route.endsWith("/find") || route.endsWith("/find_detail"))
        {
            if (route.endsWith("/find_detail"))
            {
                Long postId = requiredPageId(id, "动态");
                Map<String, Object> post = mapper.selectPostById(postId);
                boolean owner = post != null && userId != null && userId.equals(longValue(post.get("userId"), null));
                if (post == null || (!"published".equals(post.get("status")) && !owner))
                {
                    throw new ServiceException("动态不存在或尚未发布");
                }
                Map<String, Object> postHero = new LinkedHashMap<String, Object>(post);
                postHero.put("title", "动态内容");
                postHero.put("meta", string(post.get("author"), "用户") + " · " + string(post.get("date"), ""));
                data.put("hero", postHero);
                data.put("sections", splitContent(string(post.get("content"), "")));
                data.put("comments", mapper.selectComments(postId));
                data.put("followed", userId != null && mapper.countFollow(userId, "user", longValue(post.get("userId"), 0L)) > 0);
                // 动态详情的路由 id 是 postId，不能被当成用户 id 传给关注接口。
                // 发布者查看自己的动态时也不应出现“关注”操作。
                data.put("actions", owner ? Collections.emptyList() : Arrays.asList("关注"));
            }
            else
            {
                data.put("items", mapper.selectPosts(q));
            }
        }
        else if (userId != null)
        {
            fillPrivatePage(data, route, id, status, tab, targetType, cart, quantity, userId, null);
        }
        return data;
    }

    public Map<String,Object> liveItemForm(String token, long roomId, String route, Long id) {
        if (!Arrays.asList("pages/artistysj/goods_add", "pages/bid/bid_add").contains(route))
            throw new ServiceException("不支持此直播间表单");
        Long uid = userId(token);
        Map<String,Object> merchant = liveMerchant(roomId, uid, id);
        Map<String,Object> data = new LinkedHashMap<>();
        fillPrivatePage(data, route, id, null, null, null, false, 1, uid, merchant);
        return data;
    }

    private Map<String,Object> liveMerchant(long roomId, Long uid, Long goodsId) {
        Map<String,Object> merchant = mapper.selectLiveMerchantForHost(roomId, uid, goodsId);
        if (merchant == null) throw new ServiceException("当前账号未关联该直播间，或所属店铺不可用");
        return merchant;
    }

    private void fillPrivatePage(Map<String, Object> data, String route, Long id, String status,
            String tab, String targetType, boolean cart, Integer quantity, Long userId, Map<String,Object> roomMerchant)
    {
        if (route.startsWith("pages/artistysj/") || route.startsWith("pages/store/") || isSellerBidRoute(route))
        {
            Map<String, Object> merchant = roomMerchant == null ? approvedMerchant(userId) : roomMerchant;
            Long merchantId = longValue(merchant.get("merchantId"), null);
            data.put("merchant", merchant);
            if (roomMerchant == null) data.put("me", mineStats(userId));
            if (route.endsWith("/index"))
            {
                data.put("stats", sellerStats(merchantId));
                data.put("orderCounts", mapper.selectOrderCounts(fields("merchantId", merchantId)));
            }
            else if (route.endsWith("/goods") || route.endsWith("/store_goods")
                    || route.endsWith("/work") || route.endsWith("/works"))
            {
                Map<String, Object> sellerQuery = query(false, 100);
                sellerQuery.put("merchantId", merchantId);
                sellerQuery.put("status", status);
                data.put("items", mapper.selectGoods(sellerQuery));
            }
            else if (route.endsWith("/artistysj"))
            {
                Map<String, Object> artistQuery = query(false, 100);
                artistQuery.put("merchantId", merchantId);
                artistQuery.put("status", status);
                data.put("items", mapper.selectArtists(artistQuery));
            }
            else if (route.endsWith("/goods_add"))
            {
                Map<String, Object> artistQuery = query(false, 100);
                artistQuery.put("merchantId", merchantId);
                data.put("artistOptions", mapper.selectArtists(artistQuery));
                data.put("canSetDistributionRate", roomMerchant == null || userId.equals(longValue(merchant.get("userId"),null)));
                data.put("categoryOptions", mapper.selectGoodsCategoryOptions());
                data.put("artCategoryOptions", GoodsVarieties.options(mapper.selectMerchantTypeConfig(GoodsVarieties.KEY)));
                Map<String,Object> fees=BusinessFees.configuration(mapper.selectBusinessFeesConfig());
                data.put("sellerCommissionNotice", BusinessFees.sellerNotice("normal",fees.get("mallCommissionRate"))+" "+BusinessFees.sellerNotice("auction",fees.get("auctionCommissionRate")));
                if (id != null)
                {
                    Map<String, Object> goods = mapper.selectGoodsById(id);
                    if (goods == null || !merchantId.equals(longValue(goods.get("merchantId"), null)))
                    {
                        throw new ServiceException("作品不存在或无权编辑");
                    }
                    data.put("title", "编辑作品");
                    ProductSkus.attach(mapper, goods);
                    Map<String,Object> form=goodsFormValues(goods); form.put("skus",goods.get("skus")); form.put("version",goods.get("version"));
                    if(Boolean.FALSE.equals(data.get("canSetDistributionRate")))form.remove("分销佣金比例（%）");
                    data.put("formValues", form);
                    data.put("storefrontHidden", StorefrontVisibility.hidden(goods));
                }
            }
            else if (route.endsWith("/artistysj/edit"))
            {
                Map<String, Object> artist = mapper.selectFirstArtistByMerchant(merchantId);
                data.put("artist", artist);
                if (artist != null)
                {
                    data.put("formValues", artistFormValues(artist));
                }
            }
            else if (route.endsWith("/store/edit"))
            {
                Map<String,Object> values=merchantFormValues(merchant);
                values.put("代播提成比例（%）",shopFunds.account(merchantId).get("hostRate"));
                data.put("formValues", values);
            }
            else if (route.endsWith("/order") || route.endsWith("/order_list"))
            {
                Map<String, Object> orderQuery = query(false, 100);
                orderQuery.put("merchantId", merchantId);
                orderQuery.put("status", status);
                data.put("items", mapper.selectOrders(orderQuery));
                data.put("orderCounts", mapper.selectOrderCounts(orderQuery));
            }
            else if (route.endsWith("/order_detail") || route.endsWith("/order_fahuo") || route.endsWith("/wuliu"))
            {
                Map<String, Object> order = mapper.selectOrder(requiredPageId(id, "订单"), null);
                if (order == null || !merchantId.equals(longValue(order.get("merchantId"), null)))
                {
                    throw new ServiceException("订单不存在或无权查看");
                }
                if (route.endsWith("/wuliu")) kuaidi100.refreshIfDue(longValue(order.get("orderId"), null));
                fillOrderPage(data, order, true);
                if (route.endsWith("/wuliu")) data.put("actions", new ArrayList<String>());
                if (route.endsWith("/order_fahuo"))
                {
                    data.put("carrierOptions", ShipmentCarriers.options());
                    String orderStatus = string(order.get("status"), "");
                    if (!("pending_shipment".equals(orderStatus) || "paid".equals(orderStatus)))
                    {
                        throw new ServiceException("当前订单状态不能发货");
                    }
                    data.put("formValues", shipmentFormValues(order, mapper.selectShipment(longValue(order.get("orderId"), null))));
                }
            }
            else if (route.endsWith("/bid_list"))
            {
                Map<String, Object> auctionQuery = query(false, 100);
                auctionQuery.put("merchantId", merchantId);
                auctionQuery.put("status", status);
                data.put("items", mapper.selectAuctions(auctionQuery));
            }
            else if (route.endsWith("/bid_add"))
            {
                Map<String, Object> goodsQuery = query(false, 100);
                goodsQuery.put("merchantId", merchantId);
                data.put("goodsOptions", mapper.selectGoods(goodsQuery));
                data.put("auctionRuleConfig", TradeTerms.read(mapper.selectTradeRulesConfig()));
                Map<String,Object> fees=BusinessFees.configuration(mapper.selectBusinessFeesConfig());
                data.put("sellerCommissionNotice", BusinessFees.sellerNotice("auction",fees.get("auctionCommissionRate")));
            }
            else if (route.endsWith("/store_find"))
            {
                data.put("items", new ArrayList<Map<String, Object>>());
            }
            return;
        }

        if (route.endsWith("/cart"))
        {
            data.put("items", mapper.selectCart(userId));
        }
        else if (route.endsWith("/product/order"))
        {
            Map<String, Object> q = query(false, 100);
            q.put("userId", userId);
            q.put("status", status);
            data.put("items", mapper.selectOrders(q));
            data.put("orderCounts", mapper.selectOrderCounts(q));
        }
        else if (route.endsWith("/record_log"))
        {
            data.put("items", filterByValue(mapper.selectUserAuctionBids(userId), "status", status));
        }
        else if (route.endsWith("/deposit_log"))
        {
            data.put("items", filterByValue(mapper.selectUserDeposits(userId), "status", status));
        }
        else if (route.endsWith("/order_detail") || route.endsWith("/record_detail")
                || route.endsWith("/record_confirm") || route.endsWith("/order_evaluate")
                || route.endsWith("/wuliu"))
        {
            // Keep buyer scoping explicit even if this private dispatcher is reused.
            if (userId == null) throw new ServiceException("请先登录", 401);
            Map<String, Object> order = mapper.selectOrder(requiredPageId(id, "订单"), userId);
            if (order == null)
            {
                throw new ServiceException("订单不存在或无权查看");
            }
            if (route.endsWith("/wuliu"))
            {
                // The provider allows at most one live query per waybill every 30 minutes.
                // The scheduled worker and the provider callback do the normal updates;
                // opening the page only schedules a rate-limited fallback refresh.
                kuaidi100.refreshIfDue(longValue(order.get("orderId"), null));
            }
            fillOrderPage(data, order, false);
            if (route.endsWith("/order_evaluate"))
            {
                data.put("formValues", fields("订单编号", order.get("orderId"), "评分", 5));
                data.put("actions", Arrays.asList("发布"));
            }
            else if (route.endsWith("/record_confirm"))
            {
                data.put("actions", Arrays.asList("立即付款"));
            }
            else if (route.endsWith("/wuliu"))
            {
                data.put("actions", new ArrayList<String>());
            }
        }
        else if (route.endsWith("/address_list"))
        {
            data.put("items", addressItems(userId));
        }
        else if (route.endsWith("/address_add") && id != null)
        {
            Map<String, Object> address = mapper.selectAddress(id, userId);
            if (address == null)
            {
                throw new ServiceException("地址不存在");
            }
            data.put("title", "编辑地址");
            data.put("formValues", addressFormValues(address));
        }
        else if (route.endsWith("/fav"))
        {
            data.put("items", mapper.selectFavorites(userId));
        }
        else if (route.endsWith("/footprint"))
        {
            data.put("items", mapper.selectFootprints(userId));
        }
        else if (route.endsWith("/d_log") || route.endsWith("/earnings_log"))
        {
            if ("shop_income".equals(status)) {
                data.put("title","店铺货款提现记录");
                data.put("items",shopFunds.withdrawals(userId));
            } else if ("live_income".equals(status))
            {
                data.put("title", "直播服务收入明细");
                data.put("items", new com.ruoyi.auction.live.LiveIncome(liveStore).summary(userId).get("items"));
            }
            else
            {
            List<Map<String, Object>> transactions = mapper.selectWalletTransactions(userId);
            // “提现记录”需要展示同一笔提现的冻结与退回等全生命周期流水，
            // 不能仅按单一交易类型过滤，否则驳回退回会被错误隐藏。
            data.put("items", route.endsWith("/d_log")
                    ? ("withdrawal".equals(status) ? filterByValue(transactions, "relatedType", "withdrawal")
                            : filterByValue(transactions, "txType", status))
                    : transactions);
            }
        }
        else if (route.endsWith("/withdrawal"))
        {
            Map<String, Object> mine = mineStats(userId);
            data.put("me", mine);
            data.put("withdrawalFeeRate", BusinessFees.configuration(mapper.selectBusinessFeesConfig()).get("withdrawalFeeRate"));
            data.put("liveIncome",new com.ruoyi.auction.live.LiveIncome(liveStore).summary(userId));
            data.put("formValues", fields("账户余额", "￥" + string(mine.get("balance"), "0.00")));
        }
        else if (route.endsWith("/feedback_list"))
        {
            List<Map<String, Object>> feedbackItems = filterByValue(mapper.selectFeedback(userId), "status", status);
            for (Map<String, Object> feedback : feedbackItems)
            {
                String existingMeta = string(feedback.get("meta"), "");
                int dateOffset = existingMeta.indexOf(" · ");
                String datePart = dateOffset >= 0 ? existingMeta.substring(dateOffset) : "";
                feedback.put("meta", "resolved".equals(string(feedback.get("status"), "pending"))
                        ? "已回复" + datePart : "待处理" + datePart);
            }
            data.put("items", feedbackItems);
        }
        else if (route.endsWith("/team"))
        {
            data.put("items", mapper.selectTeamMembers(userId, "indirect".equals(status)));
        }
        else if (route.endsWith("/find_add"))
        {
            Map<String, Object> merchant = mapper.selectMerchantByUser(userId);
            if (merchant != null && "approved".equals(merchant.get("status")))
            {
                Map<String, Object> goodsQuery = query(true, 100);
                goodsQuery.put("merchantId", merchant.get("merchantId"));
                data.put("goodsOptions", mapper.selectGoods(goodsQuery));
            }
            else
            {
                data.put("goodsOptions", new ArrayList<Map<String, Object>>());
            }
        }
        else if (route.endsWith("/fanslist"))
        {
            if ("followers".equals(status))
            {
                String followerType = Arrays.asList("artist", "merchant", "user").contains(targetType)
                        ? targetType : "user";
                Long targetId = id == null ? userId : id;
                data.put("items", mapper.selectFollowers(followerType, targetId));
            }
            else
            {
                Long profileUserId = id == null ? userId : id;
                List<Map<String, Object>> following = mapper.selectFollowing(profileUserId);
                data.put("items", ("artist".equals(status) || "merchant".equals(status))
                        ? filterByValue(following, "targetType", status) : following);
            }
        }
        else if (route.endsWith("/find_info"))
        {
            Long profileUserId = id == null ? userId : id;
            boolean ownProfile = profileUserId.equals(userId);
            Map<String, Object> account = mapper.selectMineStats(profileUserId);
            if (account == null)
            {
                throw new ServiceException("用户主页不存在");
            }
            // Public profile responses must never reuse the private account object.
            Map<String, Object> profile = fields("userId", account.get("userId"),
                    "nickname", account.get("nickname"), "avatar", account.get("avatar"),
                    "profileIntro", account.get("profileIntro"), "favoriteCount", account.get("favoriteCount"),
                    "followingCount", account.get("followingCount"), "followerCount", account.get("followerCount"),
                    "postCount", account.get("postCount"));
            profile.put("title", profile.get("nickname"));
            profile.put("image", profile.get("avatar"));
            String profileIntro = string(profile.get("profileIntro"), "").trim();
            profile.put("meta", profileIntro.isEmpty() ? "平台用户 · 分享艺术生活" : profileIntro);
            // 公开主页只显示已通过审核的动态；作者本人必须能看到全部投稿和审核进度。
            if (ownProfile)
            {
                profile.put("postCount", mapper.countPostsByUser(profileUserId));
            }
            data.put("hero", profile);
            data.put("stats", Arrays.asList(
                    pair("收藏", profile.get("favoriteCount")),
                    triple("关注", profile.get("followingCount"), "pages/find/fanslist?status=following&id=" + profileUserId),
                    triple("粉丝", profile.get("followerCount"), "pages/find/fanslist?status=followers&targetType=user&id=" + profileUserId),
                    pair("动态", profile.get("postCount"))));
            String activeTab = Arrays.asList("works", "posts").contains(tab) ? tab : "works";
            data.put("profileContent", activeTab);
            if ("posts".equals(activeTab))
            {
                Map<String, Object> postQuery = query(!ownProfile, 100);
                postQuery.put("userId", profileUserId);
                List<Map<String, Object>> posts = mapper.selectPosts(postQuery);
                if (ownProfile)
                {
                    decorateOwnPosts(posts);
                }
                data.put("items", posts);
            }
            else
            {
                Map<String, Object> merchant = mapper.selectMerchantByUser(profileUserId);
                if (merchant != null && "approved".equals(merchant.get("status")))
                {
                    Map<String, Object> goodsQuery = query(true, 100);
                    goodsQuery.put("merchantId", merchant.get("merchantId"));
                    data.put("items", mapper.selectGoods(goodsQuery));
                }
                else
                {
                    data.put("items", new ArrayList<Map<String, Object>>());
                }
            }
            data.put("actions", profileUserId.equals(userId) ? Arrays.asList("编辑资料", "发动态") : Arrays.asList("关注"));
            data.put("followed", !profileUserId.equals(userId) && mapper.countFollow(userId, "user", profileUserId) > 0);
        }
        else if (route.endsWith("/set_info"))
        {
            Map<String, Object> profile = mapper.selectUserById(userId);
            data.put("formValues", fields("修改头像", profile.get("avatar"), "昵称", profile.get("nickname"),
                    "个人简介", profile.get("profileIntro"), "性别", profile.get("gender")));
        }
        else if (route.endsWith("/goods_confirm"))
        {
            Map<String, Object> goods;
            if (cart)
            {
                List<Map<String, Object>> selectedItems = new ArrayList<Map<String, Object>>();
                for (Map<String, Object> item : mapper.selectCart(userId))
                {
                    if (bool(item.get("selected"))) selectedItems.add(item);
                }
                if (selectedItems.isEmpty()) throw new ServiceException("请先勾选需要结算的作品");
                goods = new LinkedHashMap<String, Object>(selectedItems.get(0));
                BigDecimal total = BigDecimal.ZERO;
                for (Map<String, Object> item : selectedItems)
                {
                    total = total.add(decimal(item.get("subtotal")));
                }
                goods.put("title", selectedItems.size() == 1 ? goods.get("title")
                        : string(goods.get("title"), "作品") + " 等 " + selectedItems.size() + " 件作品");
                goods.put("meta", "已选 " + selectedItems.size() + " 件作品");
                goods.put("price", total.setScale(2, RoundingMode.HALF_UP).toPlainString());
                data.put("items", selectedItems);
            }
            else
            {
                goods = goodsDetail(requiredPageId(id, "作品"), null);
                int count = positiveInt(quantity, 1, 99, "购买数量须为1至99的整数");
                if (!"on_sale".equals(goods.get("status")) || intValue(goods.get("stock"), 0) < count)
                {
                    throw new ServiceException("作品库存不足或已下架，请返回重新选择数量");
                }
                goods.put("unitPrice", goods.get("price"));
                goods.put("quantity", count);
                goods.put("price", decimal(goods.get("unitPrice")).multiply(BigDecimal.valueOf(count))
                        .setScale(2, RoundingMode.HALF_UP).toPlainString());
            }
            List<Map<String, Object>> addresses = mapper.selectAddresses(userId);
            List<Map<String, Object>> checkoutItems = cart ? (List<Map<String, Object>>) data.get("items") : Arrays.asList(goods);
            List<Map<String, Object>> terms = new ArrayList<>();
            BigDecimal freight = BigDecimal.ZERO;
            Map<String, Object> checkoutAddress = addresses.isEmpty() ? null : forDelivery(addresses.get(0));
            Set<Object> overseasMerchants = new HashSet<>();
            for (Map<String, Object> item : checkoutItems)
            {
                Map<String, Object> source = cart ? mapper.selectGoodsById(longValue(item.get("goodsId"), null)) : item;
                if (source == null) throw new ServiceException("作品已失效，请重新选择");
                if (checkoutAddress != null && !OverseasFreight.overseas(checkoutAddress)) freight = freight.add(TradeTerms.freight(source.get("tradeTerms"), checkoutAddress, intValue(item.get("quantity"), 1)));
                else if (checkoutAddress != null && checkoutAddress.get("overseasFreight") != null && overseasMerchants.add(source.get("merchantId"))) freight = freight.add(decimal(checkoutAddress.get("overseasFreight")));
                terms.add(fields("goodsId", source.get("goodsId"), "version", source.get("version"), "title", source.get("title"),
                        "requiresConfirmation", !TradeTerms.read(source.get("tradeTerms")).isEmpty(), "lines", TradeTerms.describe(source.get("tradeTerms"))));
            }
            goods.put("freightAmount", freight);
            goods.put("payAmount", decimal(goods.get("price")).add(freight));
            data.put("checkoutTerms", terms);
            data.put("checkoutQuote", fields("addressId", checkoutAddress == null ? null : checkoutAddress.get("addressId"), "total", goods.get("payAmount")));
            data.put("hero", goods);
            data.put("sections", orderConfirmationSections(goods, addresses));
        }
        else if (route.endsWith("/choose_goods"))
        {
            Map<String, Object> merchant = approvedMerchant(userId);
            Map<String, Object> goodsQuery = query(false, 100);
            goodsQuery.put("merchantId", merchant.get("merchantId"));
            data.put("items", mapper.selectGoods(goodsQuery));
        }
        else if (route.endsWith("/apply"))
        {
            data.put("merchantTypeOptions", MerchantTypes.read(mapper.selectMerchantTypeConfig(MerchantTypes.KEY), MerchantTypes.DEFAULTS));
            data.put("merchantArtTypeOptions", MerchantTypes.read(mapper.selectMerchantTypeConfig(MerchantTypes.ART_KEY), MerchantTypes.ART_DEFAULTS));
            Map<String, Object> merchant = mapper.selectMerchantByUser(userId);
            if (merchant != null && "rejected".equals(merchant.get("status")))
            {
                data.put("formValues", merchantApplicationFormValues(merchant));
            }
        }
        else if (route.endsWith("/apply_info"))
        {
            Map<String, Object> merchant = mapper.selectMerchantByUser(userId);
            data.put("merchant", merchant);
            if (merchant == null)
            {
                data.put("hero", fields("title", "尚未申请入驻", "meta", "提交资料后由平台审核", "image", "666a691b322d6.jpg"));
                data.put("actions", Arrays.asList("申请入驻"));
            }
            else
            {
                // 审核状态页是平台业务状态，不复用商家资料中的头像或旧背景图。
                // 这些素材常为头像、活动海报等非横幅内容，放大后会破坏页面层次。
                data.put("hero", fields("title", merchantStatusTitle(merchant), "meta", merchantStatusMeta(merchant),
                        "image", merchantStatusHeroImage(merchant)));
                data.put("actions", "approved".equals(merchant.get("status"))
                        ? Arrays.asList("进入艺术家管理", "进入机构管理") : new ArrayList<String>());
            }
        }
        else if (route.endsWith("/diy_share"))
        {
            Map<String, Object> mine = mapper.selectMineStats(userId);
            data.put("hero", fields("title", "邀请好友加入"+SiteDisplay.read(mapper.selectMerchantTypeConfig(SiteDisplay.KEY)).get("siteName"), "meta", "邀请码：" + userId,
                    "image", "bg1.png", "shareCode", String.valueOf(userId)));
        }
        else if (route.endsWith("/mybalance") || route.endsWith("/diy_my") || route.endsWith("/member_level"))
        {
            data.put("me", mineStats(userId));
        }
    }

    public List<Map<String, Object>> goods(String keyword, String sort, int limit)
    {
        Map<String, Object> q = query(true, limit);
        q.put("keyword", keyword);
        q.put("sort", sort);
        return mapper.selectGoods(q);
    }

    public Map<String, Object> goodsDetail(Long goodsId, String token)
    {
        Map<String, Object> goods = mapper.selectGoodsById(goodsId);
        if (goods == null || StorefrontVisibility.hidden(goods) || !"approved".equals(goods.get("auditStatus")))
        {
            throw new ServiceException("作品不存在或已下架");
        }
        goods = new HashMap<>(goods);
        goods.remove("distributionRate");
        Map<String, Object> user = optionalUser(token);
        if (user != null)
        {
            Long userId = longValue(user.get("userId"), null);
            addDistributionQuote(goods,userId,"auction".equals(goods.get("goodsType"))?"auctionCommissionRate":"mallCommissionRate");
            mapper.upsertFootprint(userId, "goods", goodsId);
            goods.put("collected", mapper.countFavorite(userId, "goods", goodsId) > 0);
        }
        ProductSkus.attach(mapper, goods);
        goods.put("reviews", mapper.selectReviews(goodsId));
        return goods;
    }

    private void addDistributionQuote(Map<String,Object> item,Long viewerId,String feeKey) {
        if(viewerId==null || item.get("goodsId")==null || item.get("price")==null)return;
        BigDecimal rate=mapper.selectDistributionQuoteRate(longValue(item.get("goodsId"),null),viewerId);
        if(rate==null)return;
        BigDecimal fee=(BigDecimal)BusinessFees.configuration(mapper.selectBusinessFeesConfig()).get(feeKey);
        item.put("distributionQuote",fields("rate",rate,"amount",BusinessFees.distributionEstimate(decimal(item.get("price")),fee,rate)));
    }

    public Map<String, Object> relatedGoods(Long goodsId, int pageNum, int pageSize)
    {
        if (pageNum < 1 || pageSize < 1 || pageSize > 24)
            throw new ServiceException("分页参数不正确");
        Map<String, Object> source = mapper.selectGoodsById(goodsId);
        if (source == null || StorefrontVisibility.hidden(source) || !"approved".equals(source.get("auditStatus")))
            throw new ServiceException("作品不存在或已下架");
        Map<String, Object> parameters = new HashMap<>();
        parameters.put("goodsId", goodsId);
        parameters.put("categoryId", source.get("categoryId"));
        parameters.put("artCategory", source.get("artCategory"));
        parameters.put("offset", (long) (pageNum - 1) * pageSize);
        parameters.put("limit", pageSize);
        return fields("items", mapper.selectRelatedGoods(parameters), "total", mapper.countRelatedGoods(parameters),
                "pageNum", pageNum, "pageSize", pageSize);
    }

    public List<Map<String, Object>> cart(String token)
    {
        return mapper.selectCart(userId(token));
    }

    @Transactional(rollbackFor = Exception.class)
    public void addCart(String token, Map<String, Object> body)
    {
        Long userId = userId(token);
        addCartRow(userId, body);
    }

    private void addCartRow(Long userId, Map<String,Object> body) {
        Long goodsId = requiredLong(body, "goodsId", "请选择作品");
        int quantity = positiveInt(body.get("quantity"), 1, 99, "购买数量不正确");
        Map<String, Object> goods = mapper.lockGoodsById(goodsId);
        // Use a current read after the goods lock, not the transaction's earlier snapshot.
        Long skuId = ProductSkus.id(body.get("skuId"));
        Long accessoryId = ProductSkus.id(body.get("accessorySkuId"));
        if (goods != null) goods = ProductSkus.select(mapper, goods, skuId, accessoryId);
        Integer cartQuantity = mapper.lockCartQuantity(userId, goodsId, skuId, accessoryId);
        long totalQuantity = (long) quantity + (cartQuantity == null ? 0 : cartQuantity);
        if (goods == null || StorefrontVisibility.hidden(goods) || !"approved".equals(goods.get("auditStatus"))
                || !"on_sale".equals(goods.get("status")) || intValue(goods.get("stock"), 0) < totalQuantity)
        {
            throw new ServiceException("购物车累计数量超过库存或作品已下架");
        }
        if (totalQuantity > 99) throw new ServiceException("同一作品购物车数量不能超过99件");
        if ("auction".equals(goods.get("goodsType"))) throw new ServiceException("拍卖商品请从竞拍入口参与");
        checkCartParts(userId, goods, quantity);
        mapper.upsertCart(userId, goodsId, skuId, quantity, accessoryId);
    }

    private void checkCartParts(Long userId, Map<String,Object> item, int increment) {
        Long goodsId=ProductSkus.id(item.get("goodsId"));
        Long skuId=ProductSkus.id(item.get("skuId"));
        if (increment<=0 || skuId==0) return;
        if (mapper.cartComponentQuantity(userId,goodsId,skuId)+increment > ProductSkus.count(item.getOrDefault("mainStock",item.get("stock"))))
            throw new ServiceException("购物车累计数量超过所选规格库存");
        Long accessoryId=ProductSkus.id(item.get("accessorySkuId"));
        if (accessoryId>0 && mapper.cartComponentQuantity(userId,goodsId,accessoryId)+increment > ProductSkus.count(item.get("accessoryStock")))
            throw new ServiceException("购物车累计数量超过所选辅材库存");
    }

    @Transactional(rollbackFor = Exception.class)
    public void updateCart(String token, Long cartId, Map<String, Object> body)
    {
        Long userId = userId(token);
        Integer quantity = body.containsKey("quantity") ? positiveInt(body.get("quantity"), 1, 99, "购买数量不正确") : null;
        Integer selected = body.containsKey("selected") ? (bool(body.get("selected")) ? 1 : 0) : null;
        if (quantity != null)
        {
            Map<String, Object> cartItem = null;
            for (Map<String, Object> item : mapper.selectCart(userId))
            {
                if (cartId.equals(longValue(item.get("cartId"), null))) { cartItem = item; break; }
            }
            if (cartItem == null) throw new ServiceException("购物车记录不存在");
            Map<String, Object> goods = mapper.lockGoodsById(longValue(cartItem.get("goodsId"), null));
            if (goods != null) goods = ProductSkus.select(mapper, goods, cartItem.get("skuId"),cartItem.get("accessorySkuId"));
            if (goods == null || StorefrontVisibility.hidden(goods) || !"on_sale".equals(goods.get("status")) || !"approved".equals(goods.get("auditStatus"))
                    || intValue(goods.get("stock"), 0) < quantity)
            {
                throw new ServiceException("购买数量超过库存或作品已下架");
            }
            if (ProductSkus.id(goods.get("skuId"))>0) {
                Integer current=mapper.lockCartQuantity(userId,ProductSkus.id(goods.get("goodsId")),
                        ProductSkus.id(goods.get("skuId")),ProductSkus.id(goods.get("accessorySkuId")));
                if (current==null) throw new ServiceException("购物车记录不存在");
                checkCartParts(userId,goods,quantity-current);
            }
        }
        if (mapper.updateCart(cartId, userId, quantity, selected) == 0)
        {
            throw new ServiceException("购物车记录不存在");
        }
    }

    public void deleteCart(String token, Long cartId)
    {
        mapper.deleteCart(cartId, userId(token));
    }

    public List<Map<String, Object>> addresses(String token)
    {
        return mapper.selectAddresses(userId(token));
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> saveAddress(String token, Long addressId, Map<String, Object> body)
    {
        Long userId = userId(token);
        Map<String, Object> existing = null;
        List<Map<String, Object>> existingAddresses = mapper.selectAddresses(userId);
        if (addressId != null)
        {
            existing = mapper.selectAddress(addressId, userId);
            if (existing == null)
            {
                throw new ServiceException("地址不存在");
            }
        }
        Map<String, Object> address = new HashMap<String, Object>();
        address.put("addressId", addressId);
        address.put("userId", userId);
        address.put("receiverName", requiredString(body, "receiverName", "请输入收货人", 50, "收货人不能超过50个字符"));
        String receiverPhone = requiredString(body, "receiverPhone", "请输入收货手机号");
        try
        {
            // Same rule as account phones, so overseas buyers can give a +country-code number.
            receiverPhone = PhoneVerification.phone(receiverPhone);
        }
        catch (ServiceException e)
        {
            throw new ServiceException("收货手机号请填写11位国内手机号，或带+国家区号的境外号码");
        }
        address.put("receiverPhone", receiverPhone);
        // Clients that do not send a country (the mini program) keep the address's current one.
        String country = (body.containsKey("country") ? string(body.get("country"), "") : string(existing == null ? null : existing.get("country"), "")).trim();
        if (Arrays.asList("中国", "中国大陆", "China", "CN").contains(country)) country = "";
        if (country.length() > 60) throw new ServiceException("国家或地区不能超过60个字符");
        address.put("country", country);
        if (country.isEmpty())
        {
            address.put("province", requiredString(body, "province", "请选择省份", 50, "省份不能超过50个字符"));
            address.put("city", requiredString(body, "city", "请选择城市", 50, "城市不能超过50个字符"));
            address.put("district", requiredString(body, "district", "请选择区县", 50, "区县不能超过50个字符"));
        }
        else
        {
            // Many countries have no state or district, so only the city is required.
            String state = string(body.get("province"), "").trim(), area = string(body.get("district"), "").trim();
            if (state.length() > 50 || area.length() > 50) throw new ServiceException("州或省不能超过50个字符");
            address.put("province", state);
            address.put("city", requiredString(body, "city", "请填写城市", 50, "城市不能超过50个字符"));
            address.put("district", area);
        }
        if (string(body.get("postalCode"), "").trim().length() > 10) throw new ServiceException("邮编不能超过10个字符");
        address.put("detail", requiredString(body, "detail", "请输入详细地址", 255, "详细地址不能超过255个字符"));
        address.put("postalCode", string(body.get("postalCode"), null));
        int isDefault = body.containsKey("isDefault")
                ? (bool(body.get("isDefault")) ? 1 : 0)
                : intValue(existing == null ? null : existing.get("isDefault"), 0);
        if (addressId == null && existingAddresses.isEmpty())
        {
            isDefault = 1;
        }
        address.put("isDefault", isDefault);
        if (intValue(address.get("isDefault"), 0) == 1)
        {
            mapper.clearDefaultAddress(userId);
        }
        if (addressId == null)
        {
            mapper.insertAddress(address);
        }
        else if (mapper.updateAddress(address) == 0)
        {
            throw new ServiceException("地址不存在");
        }
        if (isDefault == 0 && existing != null && intValue(existing.get("isDefault"), 0) == 1)
        {
            List<Map<String, Object>> remaining = mapper.selectAddresses(userId);
            boolean hasDefault = remaining.stream().anyMatch(item -> intValue(item.get("isDefault"), 0) == 1);
            if (!hasDefault && !remaining.isEmpty())
            {
                Map<String, Object> replacement = remaining.stream()
                        .filter(item -> !addressId.equals(longValue(item.get("addressId"), null)))
                        .findFirst().orElse(remaining.get(0));
                mapper.setDefaultAddress(longValue(replacement.get("addressId"), null), userId);
                if (addressId.equals(longValue(replacement.get("addressId"), null)))
                {
                    address.put("isDefault", 1);
                }
            }
        }
        return address;
    }

    @Transactional(rollbackFor = Exception.class)
    public void deleteAddress(String token, Long addressId)
    {
        Long userId = userId(token);
        Map<String, Object> existing = mapper.selectAddress(addressId, userId);
        if (existing == null)
        {
            throw new ServiceException("地址不存在");
        }
        mapper.deleteAddress(addressId, userId);
        if (intValue(existing.get("isDefault"), 0) == 1)
        {
            List<Map<String, Object>> remaining = mapper.selectAddresses(userId);
            if (!remaining.isEmpty())
            {
                mapper.setDefaultAddress(longValue(remaining.get(0).get("addressId"), null), userId);
            }
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public List<Map<String, Object>> createOrder(String token, String idempotencyKey, Map<String, Object> body)
    {
        Long userId = userId(token);
        if (StringUtils.isEmpty(idempotencyKey) || idempotencyKey.length() > 80)
        {
            throw new ServiceException("缺少有效的幂等键");
        }
        Map<String, Object> previous = mapper.selectIdempotency(userId, "create_order", idempotencyKey);
        if (previous != null)
        {
            return loadOrdersByReferences(userId, string(previous.get("resultReference"), ""));
        }
        Long addressId = requiredLong(body, "addressId", "请选择收货地址");
        Map<String, Object> address = forDelivery(mapper.selectAddress(addressId, userId));
        if (address == null)
        {
            throw new ServiceException("收货地址不存在");
        }
        List<Map<String, Object>> requested = ProductSkus.requests(requestedItems(body));
        Map<Long, List<Map<String, Object>>> byMerchant = new LinkedHashMap<Long, List<Map<String, Object>>>();
        for (Map<String, Object> request : requested)
        {
            Long goodsId = requiredLong(request, "goodsId", "请选择作品");
            int quantity = positiveInt(request.get("quantity"), 1, 99, "购买数量不正确");
            Map<String, Object> goods = mapper.lockGoodsById(goodsId);
            if (goods == null || StorefrontVisibility.hidden(goods) || !"on_sale".equals(goods.get("status")) || !"approved".equals(goods.get("auditStatus")))
            {
                throw new ServiceException("作品已下架：" + goodsId);
            }
            goods = ProductSkus.select(mapper, goods, request.get("skuId"), request.get("accessorySkuId"));
            if (intValue(goods.get("stock"), 0) < quantity)
            {
                throw new ServiceException("作品库存不足：" + goods.get("title"));
            }
            if ("auction".equals(goods.get("goodsType"))) throw new ServiceException("拍卖作品请从竞拍入口参与");
            boolean hasTerms = !TradeTerms.read(goods.get("tradeTerms")).isEmpty();
            if (hasTerms || ProductSkus.enabled(goods))
            {
                Object accepted = body.get("acceptedGoodsTerms");
                boolean matched = false;
                if (accepted instanceof List) for (Object entry : (List<?>) accepted)
                {
                    if (!(entry instanceof Map)) continue;
                    Map<?, ?> confirmation = (Map<?, ?>) entry;
                    if (goodsId.equals(longValue(confirmation.get("goodsId"), null))
                            && String.valueOf(goods.get("version")).equals(String.valueOf(confirmation.get("version")))) matched = true;
                }
                if (!matched) throw new ServiceException("请重新确认商品最新价格、配送和售后规则：" + goods.get("title"));
            }
            goods.put("termsConfirmed", hasTerms ? 1 : 0);
            BigDecimal price = decimal(goods.get("price"));
            goods.put("goodsId", goodsId);
            goods.put("quantity", quantity);
            goods.put("totalAmount", price.multiply(new BigDecimal(quantity)).setScale(2, RoundingMode.HALF_UP));
            Long merchantId = longValue(goods.get("merchantId"), null);
            if (!byMerchant.containsKey(merchantId))
            {
                byMerchant.put(merchantId, new ArrayList<Map<String, Object>>());
            }
            byMerchant.get(merchantId).add(goods);
        }
        for (List<Map<String,Object>> list:byMerchant.values()) {
            applyItemFreight(list,address);
        }
        BigDecimal quotedTotal = BigDecimal.ZERO;
        boolean needsQuote = false;
        for (List<Map<String, Object>> list : byMerchant.values()) for (Map<String, Object> item : list)
        {
            quotedTotal = quotedTotal.add(decimal(item.get("totalAmount"))).add(decimal(item.get("itemFreight")));
            needsQuote |= intValue(item.get("termsConfirmed"), 0) == 1 || ProductSkus.enabled(item);
        }
        if ((needsQuote || body.get("quotedTotal") != null)
                && (body.get("quotedTotal") == null || decimal(body.get("quotedTotal")).compareTo(quotedTotal) != 0))
            throw new ServiceException("订单金额或运费已变化，请返回确认页重新核对");
        for (List<Map<String, Object>> list : byMerchant.values()) for (Map<String, Object> item : list)
        {
            if (bool(body.get("cart"))) {
                Long gid = longValue(item.get("goodsId"), null);
                Long skuId = ProductSkus.id(item.get("skuId"));
                int quantity = ProductSkus.count(item.get("quantity"));
                Long accessoryId=ProductSkus.id(item.get("accessorySkuId"));
                if (mapper.deletePurchasedCartQuantity(userId, gid, skuId, quantity, accessoryId) != 1
                        && mapper.subtractPurchasedCartQuantity(userId, gid, skuId, quantity, accessoryId) != 1)
                    throw new ServiceException("购物车勾选或数量已变化，请返回购物车重新确认");
            }
            ProductSkus.reserve(mapper, item);
        }
        List<Map<String, Object>> orders = new ArrayList<Map<String, Object>>();
        List<String> references = new ArrayList<String>();
        for (Map.Entry<Long, List<Map<String, Object>>> entry : byMerchant.entrySet())
        {
            BigDecimal goodsAmount = BigDecimal.ZERO, freightAmount = BigDecimal.ZERO;
            for (Map<String, Object> item : entry.getValue())
            {
                goodsAmount = goodsAmount.add(decimal(item.get("totalAmount")));
                freightAmount = freightAmount.add(decimal(item.get("itemFreight")));
            }
            Map<String, Object> order = new HashMap<String, Object>();
            order.put("orderNo", businessNo("YZ"));
            order.put("userId", userId);
            order.put("merchantId", entry.getKey());
            order.put("auctionId", null);
            order.put("orderType", "normal");
            order.put("status", "pending_payment");
            order.put("goodsAmount", goodsAmount);
            order.put("freightAmount", freightAmount);
            order.put("discountAmount", BigDecimal.ZERO);
            order.put("payAmount", goodsAmount.add(freightAmount));
            order.put("addressSnapshot", JSON.toJSONString(address));
            order.put("buyerRemark", string(body.get("buyerRemark"), null));
            mapper.insertOrder(order);
            OrderSettlement.snapshot(mapper, order);
            for (Map<String, Object> item : entry.getValue())
            {
                item.put("orderId", order.get("orderId"));
                mapper.insertOrderItem(item);
            }
            references.add(String.valueOf(order.get("orderId")));
            order.put("items", entry.getValue());
            orders.add(order);
        }
        Map<String, Object> idempotency = new HashMap<String, Object>();
        idempotency.put("userId", userId);
        idempotency.put("requestKey", idempotencyKey);
        idempotency.put("operation", "create_order");
        idempotency.put("resultReference", join(references, ","));
        idempotency.put("expiresAt", Timestamp.valueOf(LocalDateTime.now().plusDays(1)));
        mapper.insertIdempotency(idempotency);
        return orders;
    }

    @Transactional(rollbackFor = Exception.class)
    public void addCartItems(String token, Map<String,Object> body) {
        Long uid = userId(token);
        for (Map<String,Object> item : ProductSkus.requests(requestedItems(body))) {
            addCartRow(uid, item);
        }
    }

    /** Stamps the current overseas fee on a foreign address; while delivery is closed the freight calculation refuses it. */
    private Map<String,Object> forDelivery(Map<String,Object> address) {
        if(OverseasFreight.overseas(address)) {
            java.math.BigDecimal fee=OverseasFreight.fee(mapper.selectMerchantTypeConfig(OverseasFreight.CONFIG_KEY));
            if(fee!=null) address.put("overseasFreight",fee);
        }
        return address;
    }
    private void applyItemFreight(List<Map<String,Object>> items, Map<String,Object> address) {
        if(OverseasFreight.overseas(address)) {
            Set<Long> chargedMerchants = new HashSet<>();
            BigDecimal parcelFee = OverseasFreight.charged(address);
            for (Map<String,Object> item : items) {
                Long merchantId = longValue(item.get("merchantId"), null);
                item.put("itemFreight", chargedMerchants.add(merchantId) ? parcelFee : BigDecimal.ZERO);
            }
            return;
        }
        Map<Long,Integer> quantities=new LinkedHashMap<>();
        for(Map<String,Object> item:items) { Long id=longValue(item.get("goodsId"),null); quantities.put(id,quantities.getOrDefault(id,0)+intValue(item.get("quantity"),1)); }
        Set<Long> used=new HashSet<>();
        for(Map<String,Object> item:items) { Long id=longValue(item.get("goodsId"),null); item.put("itemFreight",used.add(id) && address!=null?TradeTerms.freight(item.get("tradeTerms"),address,quantities.get(id)):BigDecimal.ZERO); }
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String,Object> checkoutQuote(String token, Map<String,Object> body) {
        Long uid=userId(token);
        List<Map<String,Object>> addresses=mapper.selectAddresses(uid);
        Map<String,Object> address=addresses.isEmpty() ? null : forDelivery(addresses.get(0));
        if(body.get("addressId")!=null) { address=forDelivery(mapper.selectAddress(requiredLong(body,"addressId","请选择收货地址"),uid)); if(address==null) throw new ServiceException("收货地址不存在"); }
        List<Map<String,Object>> requested;
        if(bool(body.get("cart"))) { requested=new ArrayList<>(); for(Map<String,Object> row:mapper.selectCart(uid)) if(intValue(row.get("selected"),0)==1) requested.add(row); }
        else requested=requestedItems(body);
        requested=ProductSkus.requests(requested);
        if(requested.isEmpty()) throw new ServiceException("请选择要结算的商品");
        List<Map<String,Object>> items=new ArrayList<>(); Map<Long,Map<String,Object>> terms=new LinkedHashMap<>();
        Map<Long,Integer> requestedTotals=new HashMap<>(), partTotals=new HashMap<>(); Set<Long> merchants=new HashSet<>();
        for(Map<String,Object> request:requested) {
            Long gid=longValue(request.get("goodsId"),null); int qty=intValue(request.get("quantity"),1);
            Map<String,Object> goods=mapper.lockGoodsById(gid);
            if(goods==null || StorefrontVisibility.hidden(goods) || !"on_sale".equals(goods.get("status")) || !"approved".equals(goods.get("auditStatus")) || !"normal".equals(goods.get("goodsType"))) throw new ServiceException("商品不可购买，请返回重新选择");
            long skuId=ProductSkus.id(request.get("skuId")), accessoryId=ProductSkus.id(request.get("accessorySkuId"));
            Map<String,Object> item=ProductSkus.select(mapper,goods,skuId,accessoryId);
            int total=requestedTotals.merge(gid,accessoryId>0?qty*2:qty,Integer::sum);
            if(intValue(item.get("stock"),0)<qty || intValue(goods.get("stock"),0)<total) throw new ServiceException("所选商品规格库存不足："+goods.get("title"));
            if(skuId>0 && partTotals.merge(skuId,qty,Integer::sum)>ProductSkus.count(item.getOrDefault("mainStock",item.get("stock"))))
                throw new ServiceException("所选商品规格库存不足："+goods.get("title"));
            if(accessoryId>0 && partTotals.merge(accessoryId,qty,Integer::sum)>ProductSkus.count(item.get("accessoryStock")))
                throw new ServiceException("所选辅材库存不足："+goods.get("title"));
            item.put("quantity",qty); item.put("totalAmount",decimal(item.get("price")).multiply(new BigDecimal(qty))); items.add(item);
            boolean needs=!TradeTerms.read(goods.get("tradeTerms")).isEmpty();
            terms.put(gid,fields("goodsId",gid,"version",goods.get("version"),"title",goods.get("title"),"requiresConfirmation",needs,"lines",TradeTerms.describe(goods.get("tradeTerms"))));
            merchants.add(longValue(goods.get("merchantId"),null));
        }
        applyItemFreight(items,address);
        BigDecimal total=BigDecimal.ZERO,freight=BigDecimal.ZERO; for(Map<String,Object> item:items) { total=total.add(decimal(item.get("totalAmount"))); freight=freight.add(decimal(item.get("itemFreight"))); }
        Map<String,Object> hero=new HashMap<>(items.get(0)); hero.put("price",total); hero.put("freightAmount",freight); hero.put("payAmount",total.add(freight));
        hero.put("title",items.size()==1?hero.get("title"):hero.get("title")+" 等"+items.size()+"种商品");
        hero.put("meta","已选 "+items.size()+" 种商品规格 · "+merchants.size()+" 个店铺");
        Map<String,Object> shop=mapper.selectPlatformShop();
        boolean official=shop!=null && merchants.size()==1 && merchants.contains(longValue(shop.get("merchantId"),null));
        boolean supported=official;
        if (!official && paypalConfig.companyCollection()) {
            supported=true;
            for (Long merchantId:merchants) {
                Map<String,Object> merchant=mapper.selectMerchantById(merchantId);
                if (merchant==null || !"approved".equals(merchant.get("status"))) { supported=false; break; }
            }
        }
        boolean paypalReady=supported && paypalConfig.ready() && paypalGuard.storageReady() && total.add(freight).signum()>0;
        Map<String,Object> paypal=fields("eligible",paypalReady,"reason",paypalReady ? "" : !supported ? (paypalConfig.companyCollection() ? "该店铺暂不支持海外支付" : "海外支付目前仅支持官方自营订单") : "海外支付暂不可用，请选择其他付款方式");
        boolean alipayReady=official && alipayPayments!=null && alipayPayments.ready() && total.add(freight).signum()>0 && total.add(freight).compareTo(new BigDecimal("99999999.99"))<=0;
        Map<String,Object> alipay=fields("eligible",alipayReady,"reason",alipayReady ? "" : !official ? "支付宝目前支持官方自营商品" : "支付宝暂不可用，请选择其他付款方式");
        return fields("hero",hero,"items",items,"checkoutTerms",new ArrayList<>(terms.values()),"checkoutQuote",fields("addressId",address==null?null:address.get("addressId"),"total",total.add(freight)),"sections",orderConfirmationSections(hero,addresses),"shopCount",merchants.size(),"paymentMethods",fields("paypal",paypal,"alipay",alipay));
    }

    public List<Map<String, Object>> orders(String token, String status)
    {
        Map<String, Object> q = query(false, 100);
        q.put("userId", userId(token));
        q.put("status", status);
        return mapper.selectOrders(q);
    }

    public Map<String, Object> order(String token, Long orderId)
    {
        Long userId = userId(token);
        Map<String, Object> order = mapper.selectOrder(orderId, userId);
        if (order == null)
        {
            throw new ServiceException("订单不存在");
        }
        order.put("items", mapper.selectOrderItems(orderId));
        order.put("shipment", mapper.selectShipment(orderId));
        return order;
    }

    @Transactional(rollbackFor = Exception.class)
    public void cancelOrder(String token, Long orderId)
    {
        Long userId = userId(token);
        Map<String, Object> order = mapper.lockOrder(orderId, userId);
        requireStatus(order, "pending_payment", "当前订单不能取消");
        paypalGuard.requireNoPendingPayment(orderId);
        if (mapper.updateOrderStatus(orderId, "pending_payment", "cancelled", "cancelled_at", intValue(order.get("version"), 0)) == 0)
        {
            throw new ServiceException("订单状态已变化，请刷新");
        }
        for (Map<String, Object> item : mapper.selectOrderItems(orderId))
        {
            ProductSkus.restore(mapper, item);
        }
        DepositSettlement.onOrder(mapper, order, "cancelled");
        mapper.cancelOrderSettlement(orderId);
    }

    @Transactional(rollbackFor = Exception.class)
    public void confirmReceipt(String token, Long orderId)
    {
        Long userId = userId(token);
        Map<String, Object> order = mapper.lockOrder(orderId, userId);
        requireStatus(order, "shipped", "当前订单不能确认收货");
        paypalGuard.requireFulfillmentAllowed(orderId);
        if (mapper.updateOrderStatus(orderId, "shipped", "received", "received_at", intValue(order.get("version"), 0)) == 0)
        {
            throw new ServiceException("订单状态已变化，请刷新");
        }
        DepositSettlement.onOrder(mapper, order, "received");
        OrderSettlement.receive(mapper, order);
    }

    @Transactional(rollbackFor = Exception.class)
    public void review(String token, Long orderId, Map<String, Object> body)
    {
        Long userId = userId(token);
        Map<String, Object> order = mapper.lockOrder(orderId, userId);
        requireStatus(order, "received", "当前订单不能评价");
        List<Map<String, Object>> items = mapper.selectOrderItems(orderId);
        if (items.isEmpty())
        {
            throw new ServiceException("订单明细不存在");
        }
        Map<String, Object> review = new HashMap<String, Object>();
        review.put("orderId", orderId);
        review.put("goodsId", items.get(0).get("goodsId"));
        review.put("userId", userId);
        review.put("score", positiveInt(body.get("score"), 1, 5, "评分需为1至5分"));
        review.put("content", requiredString(body, "content", "请输入评价内容"));
        review.put("images", jsonArray(body.get("images")));
        mapper.insertReview(review);
        if (mapper.updateOrderStatus(orderId, "received", "completed", "completed_at", intValue(order.get("version"), 0)) == 0)
        {
            throw new ServiceException("订单状态已变化，请刷新");
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> createPayment(String token, Long orderId, Map<String, Object> body)
    {
        Long userId = userId(token);
        String channel = string(body.get("channel"), "balance");
        if ("wechat".equals(channel)) throw new ServiceException("请通过微信专用付款入口支付");
        if ("alipay".equals(channel)) throw new ServiceException("请通过支付宝专用付款入口支付");
        if (!Arrays.asList("balance", "wechat", "alipay", "gift_credit").contains(channel))
        {
            throw new ServiceException("不支持的支付方式");
        }
        Map<String, Object> order = mapper.lockOrder(orderId, userId);
        requireStatus(order, "pending_payment", "订单无需重复支付");
        if (com.ruoyi.auction.live.LiveGiftWallet.ORDER_TYPE.equals(order.get("orderType")))
            throw new ServiceException("充值订单请通过微信或支付宝付款，不可使用余额充值");
        paypalGuard.requireNoPendingPayment(orderId);
        if (order.get("paymentDeadline") instanceof java.util.Date && ((java.util.Date) order.get("paymentDeadline")).before(new java.util.Date()))
            throw new ServiceException("已超过本订单公示的付款期限，请联系客服核查");
        BigDecimal amount = decimal(order.get("payAmount"));
        Map<String, Object> payment = new HashMap<String, Object>();
        payment.put("paymentNo", businessNo("PAY"));
        payment.put("orderId", orderId);
        payment.put("userId", userId);
        payment.put("channel", channel);
        payment.put("amount", amount);
        payment.put("status", "pending");
        mapper.insertPayment(payment);
        if ("gift_credit".equals(channel))
        {
            if (creditWallet == null) throw new ServiceException("充值余额暂未开放");
            creditWallet.spend(order);
            if (mapper.markPaymentSuccess(string(payment.get("paymentNo"), ""), string(payment.get("paymentNo"), ""), "gift_credit") != 1
                    || mapper.updateOrderStatus(orderId, "pending_payment", "pending_shipment", "paid_at", intValue(order.get("version"), 0)) != 1)
                throw new ServiceException("充值余额支付状态冲突，已回滚");
            payment.put("status", "success");
            DepositSettlement.onOrder(mapper, order, "paid");
            return payment;
        }
        if ("balance".equals(channel))
        {
            Map<String, Object> user = mapper.selectUserById(userId);
            if (mapper.debitUserBalance(userId, amount, intValue(user.get("version"), 0)) == 0)
            {
                throw new ServiceException("账户余额不足");
            }
            mapper.markPaymentSuccess(string(payment.get("paymentNo"), ""), string(payment.get("paymentNo"), ""), "balance");
            if (mapper.updateOrderStatus(orderId, "pending_payment", "pending_shipment", "paid_at", intValue(order.get("version"), 0)) == 0)
            {
                throw new ServiceException("订单状态已变化，请刷新");
            }
            Map<String, Object> tx = walletTx(userId, "payment", "expense", amount,
                    decimal(user.get("balance")).subtract(amount), "order", orderId, "订单支付 " + order.get("orderNo"));
            mapper.insertWalletTx(tx);
            payment.put("status", "success");
            DepositSettlement.onOrder(mapper, order, "paid");
            return payment;
        }
        payment.put("integrationRequired", true);
        payment.put("message", "请在生产环境配置" + ("wechat".equals(channel) ? "微信支付" : "支付宝") + "商户参数");
        return payment;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean paymentCallback(String channel, String paymentNo, String providerTradeNo, String payload)
    {
        if ("wechat".equals(channel)) throw new ServiceException("微信付款必须通过专用验签通知接口确认");
        if ("alipay".equals(channel)) throw new ServiceException("支付宝必须通过专用验签通知接口确认");
        Map<String, Object> payment = mapper.selectPaymentByNo(paymentNo);
        if (payment == null)
        {
            throw new ServiceException("支付单不存在");
        }
        if ("paypal".equals(payment.get("channel")))
            throw new ServiceException("PayPal付款必须通过专用验签确认接口");
        if (!Arrays.asList("wechat", "alipay").contains(channel) || !channel.equals(payment.get("channel")))
            throw new ServiceException("支付回调渠道不匹配");
        if ("success".equals(payment.get("status")))
        {
            return true;
        }
        Long orderId = longValue(payment.get("orderId"), null);
        Long userId = longValue(payment.get("userId"), null);
        Map<String, Object> order = mapper.lockOrder(orderId, userId);
        if (order == null || !"pending_payment".equals(order.get("status")))
            throw new ServiceException("订单已变化，请人工核验支付回调");
        paypalGuard.requireNoPendingPayment(orderId);
        if (mapper.markPaymentSuccess(paymentNo, providerTradeNo, payload) == 0) return false;
        {
            if (mapper.updateOrderStatus(orderId, "pending_payment", "pending_shipment", "paid_at", intValue(order.get("version"), 0)) != 1)
                throw new ServiceException("订单状态已变化，请核验支付回调");
            DepositSettlement.onOrder(mapper, order, "paid");
        }
        return true;
    }

    public List<Map<String, Object>> auctions(String status)
    {
        Map<String, Object> q = query(true, 100);
        q.put("status", status);
        return mapper.selectAuctions(q);
    }

    public Map<String, Object> auction(Long auctionId)
    {
        return auctionForViewer(auctionId, null);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> auctionForViewer(Long auctionId, String token)
    {
        Map<String, Object> result = visibleAuctionForViewer(auctionId, token);
        if (result == null)
        {
            throw new ServiceException("拍卖不存在或已删除展示");
        }
        return result;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> visibleAuctionForViewer(Long auctionId, String token)
    {
        Map<String, Object> result = mapper.selectAuctionById(auctionId);
        if (result == null || StorefrontVisibility.hidden(result)) return null;
        putAuctionClock(result, result);
        Map<String, Object> viewer = optionalUser(token);
        decorateAuction(result, viewer == null ? null : longValue(viewer.get("userId"), null));
        result.put("ruleLines", AuctionTradeRules.describe(result.get("ruleSnapshot")));
        return result;
    }

    private void decorateAuction(Map<String,Object> auction, Long viewerId)
    {
        Long id = longValue(auction.get("auctionId"), null);
        Map<String,Object> deposit = viewerId == null ? null : mapper.selectDeposit(id, viewerId);
        boolean deposited = deposit != null && "frozen".equals(deposit.get("status"));
        boolean leading = viewerId != null && viewerId.equals(longValue(auction.get("winnerUserId"), null));
        boolean owner = viewerId != null && viewerId.equals(longValue(auction.get("sellerUserId"), null));
        String status = string(auction.get("status"), "");
        Date start = dateValue(auction.get("startTime")), end = dateValue(auction.get("endTime")), now = new Date();
        boolean running = "running".equals(status) && start != null && !start.after(now) && end != null && end.after(now);
        String hint = viewerId == null ? "请先登录，缴纳保证金后参与出价"
            : owner ? "不能参与自己店铺拍品的竞价"
            : !deposited ? "保证金未缴纳，不能参与出价，请先缴纳保证金"
            : leading ? "您当前领先，请等待其他买家出价后再加价"
            : "保证金已缴纳，可参与出价";
        if (!running) hint = ("preview".equals(status) || ("running".equals(status) && start != null && start.after(now))) ? "拍卖尚未开始；开拍后须先缴纳保证金才能出价"
            : "running".equals(status) ? "拍卖已到结束时间，正在确认结果" : "本场拍卖已结束，不能继续出价";
        Map<String,Object> bidding = new LinkedHashMap<>();
        bidding.put("depositPaid", deposited); bidding.put("leading", leading); bidding.put("owner", owner);
        bidding.put("canBid", running && viewerId != null && deposited && !leading && !owner); bidding.put("hint", hint);
        if (viewerId != null && !deposited && liveDeposits != null) bidding.put("depositPayment", liveDeposits.pending(id, viewerId));
        auction.put("bidding", bidding);
        auction.put("bids", mapper.selectAuctionBids(id));
        auction.put("actions", auctionActions(auction));
        // This tag reflects actual recent multi-buyer activity, never synthetic urgency.
        String phase = "running".equals(status) && !running ? (start != null && start.after(now) ? "preview" : "settling") : status;
        auction.put("activity", running && intValue(auction.get("recentBidCount"),0) >= 3 && intValue(auction.get("recentBidderCount"),0) >= 2 ? "competitive" : phase);
        auction.remove("sellerUserId");
    }

    public Map<String, Object> participation(String token, Long auctionId, Long addressId)
    {
        Long memberId=userId(token);
        Map<String,Object> deposit=mapper.selectDeposit(auctionId,memberId);
        if (deposit != null && "frozen".equals(deposit.get("status"))) {
            Map<String,Object> paid=new LinkedHashMap<>();
            paid.put("depositPaid",true); paid.put("requiresConfirmation",false);
            paid.put("message","保证金已交，请勿重复缴纳");
            return paid;
        }
        return participationQuote(memberId, mapper.selectAuctionById(auctionId), addressId);
    }

    private Map<String, Object> participationQuote(Long userId, Map<String, Object> auction, Long addressId)
    {
        if (auction == null) throw new ServiceException("拍卖不存在");
        Map<String, Object> rules = TradeTerms.read(auction.get("ruleSnapshot"));
        Map<String, Object> quote = new LinkedHashMap<>();
        quote.put("lines", AuctionTradeRules.describe(rules));
        quote.put("amount", rules.isEmpty() ? auction.get("deposit") : rules.get("depositAmount"));
        quote.put("requiresConfirmation", !rules.isEmpty());
        if(com.ruoyi.auction.live.LiveAuctionGuard.isLive(auction)&&liveAgreements!=null)quote.put("liveTerms",liveAgreements.bundle());
        if (!rules.isEmpty())
        {
            List<Map<String, Object>> addresses = mapper.selectAddresses(userId);
            Map<String, Object> address = forDelivery(addressId == null ? (addresses.isEmpty() ? null : addresses.get(0)) : mapper.selectAddress(addressId, userId));
            if (address == null) throw new ServiceException("参拍前请先添加并选择收货地址");
            BigDecimal freight = TradeTerms.freight(rules.get("goodsTerms"), address, 1);
            quote.put("addressId", address.get("addressId"));
            quote.put("deliveryAddress", address);
            quote.put("freightAmount", freight);
            quote.put("goodsTermsLines", TradeTerms.describe(rules.get("goodsTerms")));
            quote.put("goodsTerms", rules.get("goodsTerms"));
        }
        return quote;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> payDeposit(String token, Long auctionId)
    {
        return payDeposit(token, auctionId, Collections.emptyMap());
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> payDeposit(String token, Long auctionId, Map<String, Object> body)
    {
        Long userId = userId(token);
        Map<String, Object> auction = mapper.lockAuctionById(auctionId);
        Map<String, Object> existing = mapper.selectDeposit(auctionId, userId);
        if (liveAuctionGuard != null) liveAuctionGuard.check(auction, userId, false);
        if (existing != null && "frozen".equals(existing.get("status")))
        {
            existing.put("alreadyPaid",true);
            return existing;
        }
        if (existing != null) throw new ServiceException("该场次已有保证金记录，请刷新查看处理状态");
        if (auction == null || !Arrays.asList("preview", "running").contains(string(auction.get("status"), "")))
        {
            throw new ServiceException("当前拍卖不能缴纳保证金");
        }
        Map<String,Object> ownMerchant = mapper.selectMerchantByUser(userId);
        if (ownMerchant != null && Objects.equals(longValue(ownMerchant.get("merchantId"),null), longValue(auction.get("merchantId"),null)))
            throw new ServiceException("不能参与自己店铺拍品的竞价");
        Date depositEndTime = dateValue(auction.get("endTime"));
        if (depositEndTime == null || !depositEndTime.after(new Date())) throw new ServiceException("拍卖已结束或时间异常，不能缴纳保证金");
        BigDecimal amount = decimal(auction.get("depositAmount"));
        Map<String, Object> accepted = TradeTerms.read(auction.get("ruleSnapshot"));
        if (!accepted.isEmpty())
        {
            if (!Boolean.TRUE.equals(body.get("accepted"))) throw new ServiceException("请阅读并确认参拍、售后和配送规则");
            Long addressId = requiredLong(body, "addressId", "请选择参拍收货地址");
            Map<String, Object> quote = participationQuote(userId, auction, addressId);
            if (body.get("freightAmount") == null || decimal(body.get("freightAmount")).compareTo(decimal(quote.get("freightAmount"))) != 0)
                throw new ServiceException("运费已变化，请重新确认参拍规则");
            accepted.put("deliveryAddress", quote.get("deliveryAddress"));
            accepted.put("freightAmount", quote.get("freightAmount"));
        }
        Map<String, Object> user = mapper.selectUserById(userId);
        if(com.ruoyi.auction.live.LiveAuctionGuard.isLive(auction)&&liveAgreements!=null){liveAgreements.accept(userId,"auction",body.get("termsVersion"),Boolean.TRUE.equals(body.get("accepted")));accepted.put("termsVersion",body.get("termsVersion"));}
        // Deposits are paid through checkout and returned to the original route; bidding opens once payment is confirmed.
        // Legacy auctions without confirmed rules keep the frozen balance their buyers agreed to.
        if(liveDeposits!=null && amount.signum()>0 && (com.ruoyi.auction.live.LiveAuctionGuard.isLive(auction)||!accepted.isEmpty())) {
            Long sourceRoom=longValue(body.get("sourceRoomId"),null);
            if(sourceRoom!=null) {
                if(mapper.countStoreAuctionLink(auctionId,sourceRoom)!=1)
                    throw new ServiceException("本场拍品链接已变更，请返回直播间重新选择");
                accepted.put("sourceRoomId",sourceRoom);
            }
            return liveDeposits.start(userId,auction,amount,accepted);
        }
        if (mapper.freezeUserBalance(userId, amount, intValue(user.get("version"), 0)) == 0)
        {
            throw new ServiceException("余额不足，无法缴纳保证金");
        }
        Map<String, Object> deposit = new HashMap<String, Object>();
        deposit.put("auctionId", auctionId);
        deposit.put("userId", userId);
        deposit.put("amount", amount);
        deposit.put("acceptedRules", accepted.isEmpty() ? null : JSON.toJSONString(accepted));
        mapper.insertDeposit(deposit);
        mapper.insertWalletTx(walletTx(userId, "deposit_freeze", "freeze", amount,
                decimal(user.get("balance")).subtract(amount), "auction", auctionId, "竞拍保证金"));
        deposit.put("status", "frozen");
        return deposit;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> bid(String token, Long auctionId, Map<String, Object> body)
    {
        return bid(token, auctionId, body, "");
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> bid(String token, Long auctionId, Map<String, Object> body, String ip)
    {
        Long userId = userId(token);
        Map<String,Object> result=bidForUser(userId,auctionId,body,ip,false);
        if(liveProxyBids!=null) {
            liveProxyBids.schedule(auctionId);
            liveProxyBids.annotate(auctionId,result);
            Map<String,Object> latest=mapper.lockAuctionById(auctionId);
            if(com.ruoyi.auction.live.LiveAuctionGuard.isLive(latest))putAuctionClock(result,latest);
        }
        return result;
    }

    public Map<String,Object> liveProxy(String token,Long aid) {
        return liveProxyBids.mine(aid,userId(token));
    }
    public Map<String,Object> liveProxy(String token,Long aid,Long roomId) {
        return liveProxyBids.mine(aid,userId(token),roomId);
    }
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> configureLiveProxy(String token,Long aid,Map<String,Object>b,String ip) {
        long uid=userId(token);Map<String,Object> a=mapper.lockAuctionById(aid);
        liveProxyBids.configure(a,uid,b,ip);
        liveProxyBids.schedule(aid);
        return liveProxyBids.mine(aid,uid);
    }
    @Transactional(rollbackFor=Exception.class)
    public boolean respondToLiveProxy(Long aid) {
        return liveProxyBids.respond(aid,(member,amount)->bidForUser(member,aid,
                com.ruoyi.auction.live.LiveRules.map("amount",amount),"",true));
    }
    private Map<String,Object> bidForUser(Long userId,Long auctionId,Map<String,Object> body,String ip,boolean automatic) {
        Map<String, Object> auction = mapper.lockAuctionById(auctionId);
        if (liveAuctionGuard != null) liveAuctionGuard.check(auction, userId, true);
        if (auction == null || !"running".equals(auction.get("status")))
        {
            throw new ServiceException("拍卖尚未开始或已经结束");
        }
        Date now = new Date();
        Date startTime = dateValue(auction.get("startTime"));
        Date endTime = dateValue(auction.get("endTime"));
        if (startTime == null || endTime == null)
        {
            throw new ServiceException("拍卖时间数据异常");
        }
        if (startTime.after(now) || !endTime.after(now))
        {
            throw new ServiceException("不在有效出价时间内");
        }
        Map<String, Object> deposit = mapper.selectDeposit(auctionId, userId);
        if (deposit == null || !"frozen".equals(deposit.get("status")))
        {
            throw new ServiceException("保证金未缴纳，不能参与出价，请先缴纳保证金");
        }
        if (!automatic && userId.equals(longValue(auction.get("winnerUserId"), null)))
            throw new ServiceException("您当前领先，请等待其他买家出价后再加价");
        Map<String,Object> ownMerchant = mapper.selectMerchantByUser(userId);
        if (ownMerchant != null && Objects.equals(longValue(ownMerchant.get("merchantId"),null), longValue(auction.get("merchantId"),null)))
            throw new ServiceException("不能参与自己店铺拍品的竞价");
        BigDecimal minimum = decimal(auction.get("currentPrice")).add(decimal(auction.get("bidIncrement")));
        BigDecimal amount = TradeTerms.money(body.get("amount"), "出价金额须为有效金额，最多两位小数");
        if (amount.compareTo(minimum) < 0)
        {
            throw new ServiceException("本次出价不得低于 " + minimum.toPlainString() + " 元");
        }
        // Only validated bids reach this point. The row lock serializes price and deadline together.
        Date originalEndTime = dateValue(auction.get("originalEndTime"));
        Date nextEndTime = com.ruoyi.auction.live.LiveAuctionGuard.isLive(auction)
                ? new Date(com.ruoyi.auction.live.LiveRules.extendedEnd(endTime.getTime(), now.getTime()))
                : AuctionExtension.nextEnd(originalEndTime, endTime, now);
        mapper.markBidsOutbid(auctionId);
        Map<String, Object> bid = new HashMap<String, Object>();
        bid.put("auctionId", auctionId);
        bid.put("userId", userId);
        bid.put("amount", amount);
        bid.put("bidNo", businessNo("BID"));
        mapper.insertBid(bid);
        Long sourceRoomId=longValue(body.get("sourceRoomId"),null);
        if(automatic && !com.ruoyi.auction.live.LiveAuctionGuard.isLive(auction)) {
            Map<String,Object> source=liveStore.one("SELECT source_room_id FROM live_proxy_bid WHERE auction_id=? AND user_id=? FOR UPDATE",auctionId,userId);
            if(source==null||source.get("source_room_id")==null)throw new ServiceException("代理出价的直播间关联已失效");
            sourceRoomId=longValue(source.get("source_room_id"),null);
        }
        if (sourceRoomId != null && mapper.recordStoreBidOrigin(longValue(bid.get("bidId"),null),sourceRoomId) != 1)
            throw new ServiceException("本场拍品链接已变更，请返回直播间重新选择");
        int updated=automatic
            ? mapper.updateAuctionProxyBid(auctionId, amount, userId, intValue(auction.get("version"),0),new Timestamp(nextEndTime.getTime()).toLocalDateTime())
            : mapper.updateAuctionBid(auctionId, amount, userId, intValue(auction.get("version"),0),new Timestamp(nextEndTime.getTime()).toLocalDateTime());
        if (updated == 0)
        {
            throw new ServiceException("已有新的出价，请刷新后重试");
        }
        bid.put("status", "leading");
        bid.put("extended", nextEndTime.after(endTime));
        auction.put("endTime", nextEndTime);
        if (originalEndTime == null) auction.put("originalEndTime", endTime);
        putAuctionClock(bid, auction);
        if (liveAuctionGuard != null) liveAuctionGuard.auditBid(auction, userId, bid, ip, automatic);
        if(automatic&&liveStore!=null)liveStore.update("INSERT INTO live_audit(room_id,actor,action,subject_id,detail,ip) SELECT room_id,?,'proxy_bid',?,'{}','' FROM live_lot WHERE auction_id=?","user:"+userId,bid.get("bidId"),auctionId);
        return bid;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean toggleFavorite(String token, String targetType, Long targetId)
    {
        validateTargetType(targetType);
        Long userId = userId(token);
        boolean exists = mapper.countFavorite(userId, targetType, targetId) > 0;
        if (exists)
        {
            mapper.toggleFavoriteDelete(userId, targetType, targetId);
            return false;
        }
        mapper.toggleFavoriteInsert(userId, targetType, targetId);
        return true;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean toggleFollow(String token, String targetType, Long targetId)
    {
        if (!Arrays.asList("artist", "merchant", "user").contains(targetType))
        {
            throw new ServiceException("不支持的关注类型");
        }
        Long userId = userId(token);
        if (targetId == null)
        {
            throw new ServiceException("关注对象不能为空");
        }
        if ("user".equals(targetType) && userId.equals(targetId))
        {
            throw new ServiceException("不能关注自己");
        }
        if (("artist".equals(targetType) && mapper.selectArtistById(targetId) == null)
                || ("merchant".equals(targetType) && mapper.selectMerchantById(targetId) == null)
                || ("user".equals(targetType) && mapper.selectUserById(targetId) == null))
        {
            throw new ServiceException("关注对象不存在");
        }
        boolean exists = mapper.countFollow(userId, targetType, targetId) > 0;
        if (exists)
        {
            mapper.toggleFollowDelete(userId, targetType, targetId);
            if ("artist".equals(targetType))
            {
                mapper.syncArtistFollowerCount(targetId);
            }
            return false;
        }
        mapper.toggleFollowInsert(userId, targetType, targetId);
        if ("artist".equals(targetType))
        {
            mapper.syncArtistFollowerCount(targetId);
        }
        return true;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> createPost(String token, Map<String, Object> body)
    {
        Long userId = userId(token);
        Long relatedGoodsId = longValue(body.get("relatedGoodsId"), null);
        if (relatedGoodsId != null)
        {
            Map<String, Object> goods = mapper.selectGoodsById(relatedGoodsId);
            Map<String, Object> merchant = mapper.selectMerchantByUser(userId);
            if (goods == null || merchant == null
                    || !longValue(merchant.get("merchantId"), -1L).equals(longValue(goods.get("merchantId"), -2L)))
            {
                throw new ServiceException("只能关联自己店铺的作品");
            }
            if (StorefrontVisibility.hidden(goods) || !"approved".equals(goods.get("auditStatus")) || !"on_sale".equals(goods.get("status")))
            {
                throw new ServiceException("关联作品审核通过并上架后才能发布动态");
            }
        }
        Map<String, Object> post = new HashMap<String, Object>();
        post.put("userId", userId);
        post.put("content", optionalString(requiredString(body, "content", "请输入动态内容"), null, 2000, "动态内容不能超过2000个字符"));
        post.put("images", jsonArray(body.get("images")));
        String videoUrl = optionalString(body.get("videoUrl"), null, 255, "视频地址不能超过255个字符");
        if (videoUrl != null && !videoUrl.matches("(?i)^(https?://[^\\s]+|/profile/[^\\s]+)\\.(mp4|webm|mov|m4v|ogg|ogv)(\\?[^\\s]*)?$"))
        {
            throw new ServiceException("请上传有效的视频文件");
        }
        post.put("videoUrl", videoUrl);
        post.put("relatedGoodsId", relatedGoodsId);
        mapper.insertPost(post);
        post.put("status", "pending");
        return post;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> comment(String token, Long postId, Map<String, Object> body)
    {
        Map<String, Object> comment = new HashMap<String, Object>();
        comment.put("postId", postId);
        comment.put("userId", userId(token));
        comment.put("parentId", longValue(body.get("parentId"), null));
        comment.put("content", requiredString(body, "content", "请输入评论内容"));
        mapper.insertComment(comment);
        mapper.increasePostComments(postId);
        return comment;
    }

    @Transactional(rollbackFor = Exception.class)
    public boolean likePost(String token, Long postId)
    {
        Long userId = userId(token);
        int inserted = mapper.insertPostLike(postId, userId);
        if (inserted > 0)
        {
            mapper.updatePostLikeCount(postId, 1);
            return true;
        }
        mapper.deletePostLike(postId, userId);
        mapper.updatePostLikeCount(postId, -1);
        return false;
    }

    public Map<String, Object> me(String token)
    {
        return mineStats(userId(token));
    }

    public Map<String,Object> shopPoster(Long merchantId,String token) {
        Map<String,Object> shop=mapper.selectMerchantById(merchantId);
        if(shop==null || !"approved".equals(shop.get("status"))) throw new ServiceException("店铺不存在或尚未开放");
        Map<String,Object> viewer=optionalUser(token);
        Map<String,Object> own=viewer==null?null:mapper.selectMerchantByUser(longValue(viewer.get("userId"),null));
        return fields("merchantId",merchantId,"name",shop.get("title"),"canEdit",own!=null && merchantId.equals(longValue(own.get("merchantId"),null)),
                "config",ShopPoster.read(mapper.selectShopPosterConfig(merchantId)));
    }

    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> saveShopPoster(Long merchantId,String token,Map<String,Object> body) {
        Long viewer=userId(token);Map<String,Object> own=approvedMerchant(viewer);
        if(!merchantId.equals(longValue(own.get("merchantId"),null))) throw new ServiceException("只能修改自己的店铺海报",403);
        Map<String,Object> config=ShopPoster.normalize(body);
        if(mapper.updateShopPosterConfig(merchantId,viewer,JSON.toJSONString(config))!=1) throw new ServiceException("店铺海报保存失败，请刷新重试");
        return shopPoster(merchantId,token);
    }

    private Map<String, Object> mineStats(Long userId)
    {
        Map<String, Object> result = mapper.selectMineStats(userId);
        if(shopFunds!=null)result.put("shopFunds",shopFunds.mine(userId));
        if(liveStore!=null)result.put("liveIncome",new com.ruoyi.auction.live.LiveIncome(liveStore).balance(userId));
        result.put("membership", MemberLevels.progress(mapper.selectMemberProgress(userId), mapper.selectMerchantTypeConfig(MemberLevels.CONFIG_KEY)));
        Map<String, Object> merchant = mapper.selectMerchantByUser(userId);
        if (merchant != null)
        {
            result.put("merchantStatus", merchant.get("status"));
            result.put("merchantId", merchant.get("merchantId"));
            result.put("merchantType", merchant.get("merchantType"));
        }
        return result;
    }

    public Map<String, Object> updateProfile(String token, Map<String, Object> body)
    {
        Long userId = userId(token);
        Map<String, Object> current = mapper.selectUserById(userId);
        Map<String, Object> profile = new HashMap<String, Object>();
        profile.put("userId", userId);
        profile.put("nickname", requiredString(body, "nickname", "请输入昵称", 50, "昵称不能超过50个字符"));
        profile.put("realName", optionalString(nonBlank(body.get("realName"), string(current.get("realName"), null)),
                null, 50, "真实姓名不能超过50个字符"));
        profile.put("gender", genderValue(body.get("gender"), intValue(current.get("gender"), 0)));
        profile.put("profileIntro", optionalString(body.get("profileIntro"),
                string(current.get("profileIntro"), null), 200, "个人简介不能超过200个字符"));
        profile.put("avatar", optionalString(nonBlank(body.get("avatar"), string(current.get("avatar"), null)),
                null, 255, "头像地址不能超过255个字符"));
        mapper.updateUserProfile(profile);
        return mineStats(userId);
    }

    public Map<String, Object> sellerDashboard(String token)
    {
        Long userId = userId(token);
        Map<String, Object> merchant = approvedMerchant(userId);
        Long merchantId = longValue(merchant.get("merchantId"), null);
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        Map<String, Object> goodsQuery = query(false, 200);
        goodsQuery.put("merchantId", merchantId);
        List<Map<String, Object>> goods = mapper.selectGoods(goodsQuery);
        Map<String, Object> orderQuery = query(false, 200);
        orderQuery.put("merchantId", merchantId);
        List<Map<String, Object>> orders = mapper.selectOrders(orderQuery);
        int pendingShipment = 0;
        BigDecimal paidAmount = BigDecimal.ZERO;
        for (Map<String, Object> order : orders)
        {
            String status = string(order.get("status"), "");
            if ("pending_shipment".equals(status) || "paid".equals(status))
            {
                pendingShipment++;
            }
            if (!"pending_payment".equals(status) && !"cancelled".equals(status))
            {
                paidAmount = paidAmount.add(decimal(order.get("payAmount")));
                if (AuctionTradeRules.offsetsPayment(order.get("auctionRules"))) paidAmount = paidAmount.add(decimal(order.get("discountAmount")));
            }
        }
        result.put("merchant", merchant);
        result.put("goodsCount", goods.size());
        result.put("orderCount", orders.size());
        result.put("pendingShipment", pendingShipment);
        result.put("paidAmount", paidAmount);
        result.put("recentOrders", orders.subList(0, Math.min(8, orders.size())));
        return result;
    }

    public List<Map<String, Object>> sellerGoods(String token)
    {
        Map<String, Object> merchant = approvedMerchant(userId(token));
        Map<String, Object> query = query(false, 200);
        query.put("merchantId", merchant.get("merchantId"));
        return mapper.selectGoods(query);
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> saveSellerGoods(String token, Long goodsId, Map<String, Object> body)
    {
        return saveGoodsForMerchant(approvedMerchant(userId(token)), goodsId, body);
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String,Object> addRoomGoods(String token, long roomId, Map<String,Object> body) {
        Long uid = userId(token);
        Map<String,Object> merchant = liveMerchant(roomId, uid, null);
        if (!uid.equals(longValue(merchant.get("userId"), null)) && BusinessFees.distributionRate(body.get("distributionRate")) != null)
            throw new ServiceException("只有供货店可以设置分销佣金");
        return saveGoodsForMerchant(merchant, null, body);
    }

    private Map<String,Object> saveGoodsForMerchant(Map<String,Object> merchant, Long goodsId, Map<String,Object> body) {
        List<Map<String,Object>> previousSkus = Collections.emptyList();
        Object previousCategory=null;
        Map<String,Object> current = null;
        if (goodsId != null) {
            current=mapper.lockGoodsById(goodsId);
            if(current==null || !String.valueOf(current.get("merchantId")).equals(String.valueOf(merchant.get("merchantId")))) throw new ServiceException("无权编辑此商品");
            if (ProductSkus.enabled(current)) {
                if (!body.containsKey("skus")) throw new ServiceException("请使用支持多规格的商品编辑页");
                previousSkus = mapper.selectGoodsSkus(goodsId);
            }
            AuctionTradeRules.ensureGoodsEditable(mapper, goodsId);
            previousCategory=current.get("artCategory");
        }
        List<Map<String,Object>> skuRows = ProductSkus.normalize(body.getOrDefault("skus", Collections.emptyList()),
                string(body.get("goodsType"), "normal"), previousSkus);
        if (current != null && body.containsKey("skus")) ProductSkus.checkEdit(mapper,current,body.get("version"),!skuRows.isEmpty());
        body=new HashMap<>(body); ProductSkus.totals(body,skuRows);
        Map<String, Object> goods = new HashMap<String, Object>();
        goods.put("goodsId", goodsId);
        goods.put("merchantId", merchant.get("merchantId"));
        goods.put("artistId", longValue(body.get("artistId"), null));
        goods.put("categoryId", longValue(body.get("categoryId"), null));
        goods.put("title", requiredString(body, "title", "请输入作品名称", 120, "作品名称不能超过120个字符"));
        goods.put("subtitle", optionalString(body.get("subtitle"), null, 255, "作品简介不能超过255个字符"));
        goods.put("coverImage", optionalString(body.get("coverImage"), null, 255, "作品封面地址不能超过255个字符"));
        goods.put("images", body.get("images"));
        goods.put("videoProvided", body.containsKey("videoUrl"));
        goods.put("videoUrl", GoodsParameters.video(body.get("videoUrl")));
        GoodsParameters.normalizeImages(goods);
        goods.put("description", optionalString(body.get("description"), null, 10000, "详情描述不能超过10000个字符"));
        goods.put("detailImagesProvided", body.containsKey("detailImages"));
        if (goodsId == null || body.containsKey("detailImages"))
            goods.put("detailImages", GoodsParameters.detailImages(body.get("detailImages")));
        goods.put("material", optionalString(body.get("material"), null, 80, "材质不能超过80个字符"));
        goods.put("sizeText", GoodsParameters.dimensions(body.get("sizeText")));
        goods.put("weightGrams", GoodsParameters.weight(body.get("weightGrams")));
        goods.put("artCategory", GoodsVarieties.select(mapper.selectMerchantTypeConfig(GoodsVarieties.KEY),body.get("artCategory"),previousCategory));
        goods.put("tradeTerms", TradeTerms.normalize(body.get("tradeTerms")));
        goods.put("sceneText", optionalString(body.get("sceneText"), null, 80, "场景不能超过80个字符"));
        goods.put("subjectText", optionalString(body.get("subjectText"), null, 80, "题材不能超过80个字符"));
        BigDecimal price = decimal(body.get("price"));
        if (price.compareTo(new BigDecimal("0.01")) < 0)
        {
            throw new ServiceException("作品价格必须大于0元");
        }
        goods.put("price", price);
        BigDecimal marketPrice = decimal(body.get("marketPrice"));
        goods.put("distributionRate", BusinessFees.distributionRate(body.get("distributionRate")));
        goods.put("distributionRateProvided", body.containsKey("distributionRate"));
        goods.put("marketPrice", marketPrice.signum() == 0 ? null : marketPrice);
        requiredString(body, "stock", "请输入库存数量");
        goods.put("stock", positiveInt(body.get("stock"), 0, 999999, "库存数量须为0至999999的整数"));
        String goodsType = string(body.get("goodsType"), "normal");
        if (!Arrays.asList("normal", "auction").contains(goodsType))
        {
            throw new ServiceException("作品类型不正确");
        }
        goods.put("goodsType", goodsType);
        if (goodsId == null)
        {
            mapper.insertSellerGoods(goods);
        }
        else if (mapper.updateSellerGoods(goods) == 0)
        {
            throw new ServiceException("作品不存在、无权编辑或当前状态不可修改");
        }
        ProductSkus.save(mapper, longValue(goods.get("goodsId"), null), skuRows);
        goods.put("status", "draft");
        goods.put("auditStatus", "pending");
        return goods;
    }

    public Map<String, Object> createSellerArtist(String token, Map<String, Object> body)
    {
        Map<String, Object> merchant = approvedMerchant(userId(token));
        Map<String, Object> artist = new HashMap<String, Object>();
        artist.put("merchantId", merchant.get("merchantId"));
        artist.put("name", requiredString(body, "name", "请输入艺术家姓名", 80, "艺术家姓名不能超过80个字符"));
        artist.put("avatar", requiredString(body, "avatar", "请上传艺术家头像", 255, "艺术家头像地址不能超过255个字符"));
        artist.put("coverImage", optionalString(body.get("coverImage"), string(body.get("avatar"), null), 255, "艺术家背景图地址不能超过255个字符"));
        artist.put("artistType", optionalString(body.get("artistType"), "artist", 40, "艺术家分类不能超过40个字符"));
        artist.put("title", optionalString(body.get("title"), null, 100, "艺术头衔不能超过100个字符"));
        artist.put("introduction", optionalString(body.get("introduction"), null, 10000, "艺术家简介不能超过10000个字符"));
        artist.put("videoUrl", optionalString(body.get("videoUrl"), null, 255, "艺术家视频地址不能超过255个字符"));
        mapper.insertSellerArtist(artist);
        return artist;
    }

    public Map<String, Object> updateSellerArtist(String token, Map<String, Object> body)
    {
        Map<String, Object> merchant = approvedMerchant(userId(token));
        Long merchantId = longValue(merchant.get("merchantId"), null);
        Map<String, Object> existing = mapper.selectFirstArtistByMerchant(merchantId);
        if (existing == null)
        {
            return createSellerArtist(token, body);
        }
        Map<String, Object> artist = new HashMap<String, Object>();
        artist.put("artistId", existing.get("artistId"));
        artist.put("merchantId", merchantId);
        artist.put("name", optionalString(nonBlank(body.get("name"), string(existing.get("name"), null)),
                null, 80, "艺术家姓名不能超过80个字符"));
        artist.put("avatar", optionalString(nonBlank(body.get("avatar"), string(existing.get("avatar"), null)),
                null, 255, "艺术家头像地址不能超过255个字符"));
        artist.put("coverImage", optionalString(body.containsKey("coverImage") ? body.get("coverImage") : existing.get("coverImage"),
                null, 255, "艺术家背景图地址不能超过255个字符"));
        artist.put("artistType", optionalString(nonBlank(body.get("artistType"), string(existing.get("artistType"), "artist")),
                "artist", 40, "艺术家分类不能超过40个字符"));
        artist.put("title", optionalString(nonBlank(body.get("title"), string(existing.get("title"), null)),
                null, 100, "艺术头衔不能超过100个字符"));
        artist.put("introduction", optionalString(nonBlank(body.get("introduction"), string(existing.get("introduction"), null)),
                null, 10000, "艺术家简介不能超过10000个字符"));
        artist.put("videoUrl", optionalString(nonBlank(body.get("videoUrl"), string(existing.get("videoUrl"), null)),
                null, 255, "艺术家视频地址不能超过255个字符"));
        mapper.updateSellerArtist(artist);
        return artist;
    }

    @Transactional(rollbackFor = Exception.class)
    public void changeSellerStorefront(String token,Long goodsId,Map<String,Object> body) {
        if(!(body.get("hidden") instanceof Boolean)) throw new ServiceException("请选择删除或恢复展示");
        Map<String,Object> merchant=approvedMerchant(userId(token));
        StorefrontVisibility.change(mapper,goodsId,longValue(merchant.get("merchantId"),null),Boolean.TRUE.equals(body.get("hidden")));
    }

    public Map<String, Object> updateMerchantProfile(String token, Map<String, Object> body)
    {
        Map<String,Object> current=approvedMerchant(userId(token));
        if(mapper.updateMerchantProfile(MerchantProfile.normalize(current,body))!=1) throw new ServiceException("店铺资料保存失败，请刷新重试");
        if(body.containsKey("hostRate"))shopFunds.rate(longValue(current.get("merchantId"),null),body.get("hostRate"));
        return mapper.selectMerchantByUser(userId(token));
    }

    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> shopFundsAction(String token, String action, Map<String,Object> body) {
        long uid=userId(token);
        if("bond".equals(action))shopFunds.payBond(uid,body.get("amount"));
        else if("close".equals(action))shopFunds.close(uid);
        else throw new ServiceException("无效的店铺操作");
        return shopFunds.mine(uid);
    }

    @Transactional(rollbackFor=Exception.class)
    public void convertSellerGoodsToAuction(String token,Long goodsId) {
        Map<String,Object> merchant=approvedMerchant(userId(token));
        Long merchantId=((Number)merchant.get("merchantId")).longValue();
        Map<String,Object> goods=mapper.lockGoodsById(goodsId);
        if(goods==null || !merchantId.equals(((Number)goods.get("merchantId")).longValue())) throw new ServiceException("作品不存在或无权操作");
        if(ProductSkus.enabled(goods)) throw new ServiceException("多规格商品不能直接转为拍卖，请先改为单规格");
        AuctionTradeRules.ensureGoodsEditable(mapper,goodsId);
        if(mapper.convertGoodsToAuction(goodsId,merchantId)!=1) throw new ServiceException("仅有库存的商城藏品可转为拍卖");
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> createSellerAuction(String token, Map<String, Object> body)
    {
        return createAuctionForMerchant(approvedMerchant(userId(token)),body);
    }

    /** Internal live-only entry. Rechecks admin binding and host while holding the room lock. */
    @Transactional(rollbackFor = Exception.class)
    public Map<String,Object> createRoomAuction(String token,long roomId,Map<String,Object> body) {
        Long uid=userId(token);
        Long goodsId = requiredLong(body,"goodsId","请输入作品编号");
        mapper.lockGoodsById(goodsId);
        return createAuctionForMerchant(liveMerchant(roomId,uid,goodsId),body);
    }
    private Map<String,Object> createAuctionForMerchant(Map<String,Object> merchant,Map<String,Object> body) {
        Long goodsId = requiredLong(body, "goodsId", "请输入作品编号");
        Map<String, Object> goods = mapper.lockGoodsById(goodsId);
        if (goods == null || !longValue(merchant.get("merchantId"), -1L).equals(longValue(goods.get("merchantId"), -2L)))
        {
            throw new ServiceException("作品不存在或无权操作");
        }
        if (StorefrontVisibility.hidden(goods) || !"approved".equals(goods.get("auditStatus")) || !"on_sale".equals(goods.get("status")))
        {
            throw new ServiceException("作品审核通过并上架后才能发布拍卖");
        }
        if (!"auction".equals(goods.get("goodsType"))) throw new ServiceException("请先将作品交易方式设为拍卖，并等待审核通过");
        if (intValue(goods.get("stock"), 0) < 1) throw new ServiceException("作品没有可用库存，不能创建拍卖");
        BigDecimal startPrice = decimal(body.get("startPrice"));
        Map<String, Object> newRules = AuctionTradeRules.createFromRequest(mapper.selectTradeRulesConfig(), body, startPrice, goods);
        BigDecimal depositAmount = decimal(newRules.get("depositAmount"));
        BigDecimal bidIncrement = decimal(body.get("bidIncrement"));
        if (startPrice.signum() <= 0 || depositAmount.signum() < 0 || bidIncrement.signum() <= 0)
        {
            throw new ServiceException("起拍价、保证金或加价幅度不正确");
        }
        LocalDateTime startTime = requiredDateTime(body.get("startTime"), "起拍时间格式应为 yyyy-MM-dd HH:mm:ss");
        LocalDateTime endTime = requiredDateTime(body.get("endTime"), "结束时间格式应为 yyyy-MM-dd HH:mm:ss");
        LocalDateTime now = LocalDateTime.now();
        if (startTime.isBefore(now.minusSeconds(30)))
        {
            throw new ServiceException("起拍时间不能早于当前时间");
        }
        if (!endTime.isAfter(startTime) || !endTime.isAfter(now))
        {
            throw new ServiceException("结束时间必须晚于起拍时间且不能早于当前时间");
        }
        Map<String, Object> auction = new HashMap<String, Object>();
        auction.put("goodsId", goodsId);
        auction.put("startPrice", startPrice);
        auction.put("depositAmount", depositAmount);
        auction.put("depositRatio", newRules.get("ratio"));
        auction.put("ruleSnapshot", JSON.toJSONString(newRules));
        auction.put("bidIncrement", bidIncrement);
        auction.put("startTime", startTime);
        auction.put("endTime", endTime);
        try
        {
            mapper.insertSellerAuction(auction);
        }
        catch (DuplicateKeyException e)
        {
            throw new ServiceException("该作品已经创建过拍卖");
        }
        auction.put("status", "preview");
        return auction;
    }

    public List<Map<String, Object>> sellerOrders(String token, String status)
    {
        Map<String, Object> merchant = approvedMerchant(userId(token));
        Map<String, Object> query = query(false, 200);
        query.put("merchantId", merchant.get("merchantId"));
        query.put("status", status);
        return mapper.selectOrders(query);
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> shipSellerOrder(String token, Long orderId, Map<String, Object> body)
    {
        Map<String, Object> merchant = approvedMerchant(userId(token));
        Map<String, Object> order = mapper.selectOrderForMerchant(orderId, longValue(merchant.get("merchantId"), null));
        if (order == null || !("pending_shipment".equals(order.get("status")) || "paid".equals(order.get("status"))))
        {
            throw new ServiceException("订单不存在、无权操作或当前状态不能发货");
        }
        paypalGuard.requireFulfillmentAllowed(orderId);
        if (com.ruoyi.auction.live.LiveCommerce.liveOrder(order.get("orderType"))) throw new ServiceException("直播服务订单无需物流发货");
        Map<String, Object> shipment = ShipmentCarriers.shipment(body);
        shipment.put("orderId", orderId);
        mapper.insertShipment(shipment);
        String fromStatus = string(order.get("status"), "pending_shipment");
        if (mapper.updateOrderStatus(orderId, fromStatus, "shipped", "shipped_at", intValue(order.get("version"), 0)) == 0)
        {
            throw new ServiceException("订单状态已变化，请刷新后重试");
        }
        shipment.put("status", "shipped");
        return shipment;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> submitFeedback(String token, Map<String, Object> body)
    {
        Map<String, Object> feedback = new HashMap<String, Object>();
        feedback.put("userId", userId(token));
        feedback.put("feedbackType", optionalString(body.get("feedbackType"), "suggestion", 64, "反馈类别不能超过64个字符"));
        feedback.put("content", requiredString(body, "content", "请输入反馈内容", 1000, "反馈内容不能超过1000个字符"));
        feedback.put("images", jsonArray(body.get("images")));
        String contact = optionalString(body.get("contact"), null, 20, "联系方式不能超过20个字符");
        if (contact != null && contact.trim().isEmpty()) contact=null;
        if ("activity_registration".equals(feedback.get("feedbackType"))) {
            if (contact == null || !PHONE.matcher(contact).matches()) throw new ServiceException("请在报名联系方式中填写正确的11位手机号");
            Long exhibitionId=longValue(body.get("contentId"),null);
            Map<String,Object> exhibition=exhibitionId==null ? null : mapper.selectContentById(exhibitionId);
            if (exhibition==null || !"exhibition".equals(exhibition.get("contentType")) || !"published".equals(exhibition.get("status")))
                throw new ServiceException("展览不存在或尚未发布，请刷新页面");
            String content="展览报名 #"+exhibitionId+"："+exhibition.get("title");
            Long memberId=longValue(feedback.get("userId"),null);
            mapper.lockUserBalanceById(memberId);
            if (mapper.findExhibitionRegistration(memberId,content) != null) {
                feedback.clear();feedback.put("alreadySubmitted",true);return feedback;
            }
            feedback.put("content",content);
        }
        if (contact != null && !PHONE.matcher(contact).matches())
        {
            throw new ServiceException("请输入正确的11位联系方式");
        }
        feedback.put("contact", contact);
        mapper.insertFeedback(feedback);
        feedback.put("status", "pending");
        return feedback;
    }

    public Map<String, Object> applyMerchant(String token, Map<String, Object> body)
    {
        Long userId = userId(token);
        Map<String, Object> existing = mapper.selectMerchantByUser(userId);
        if (existing != null && !"rejected".equals(existing.get("status")))
        {
            throw new ServiceException("已有入驻申请正在处理或已通过");
        }
        Map<String, Object> merchant = new HashMap<String, Object>();
        merchant.put("userId", userId);
        String merchantType = string(body.get("merchantType"), "artist");
        if (!MerchantTypes.contains(mapper.selectMerchantTypeConfig(MerchantTypes.KEY), MerchantTypes.DEFAULTS, merchantType))
        {
            throw new ServiceException("入驻类型不正确");
        }
        merchant.put("merchantType", merchantType);
        String artType = string(body.get("artistType"), "");
        if (!artType.isEmpty() && !MerchantTypes.contains(mapper.selectMerchantTypeConfig(MerchantTypes.ART_KEY), MerchantTypes.ART_DEFAULTS, artType)) throw new ServiceException("请从选项中选择艺术家类型");
        merchant.put("artistType", optionalString(body.get("artistType"), null, 64, "艺术家类型不能超过64个字符"));
        merchant.put("name", requiredString(body, "name", "请输入艺术家姓名、机构名称或商家名称", 100, "名称不能超过100个字符"));
        merchant.put("contactName", requiredString(body, "contactName", "请输入联系人", 50, "联系人不能超过50个字符"));
        String contactPhone = requiredString(body, "contactPhone", "请输入联系电话");
        if (!contactPhone.matches("^1[3-9]\\d{9}$"))
        {
            throw new ServiceException("请输入正确的11位联系电话");
        }
        merchant.put("contactPhone", contactPhone);
        merchant.put("region", optionalString(body.get("region"), null, 100, "地区不能超过100个字符"));
        merchant.put("licenseNo", optionalString(body.get("licenseNo"), null, 100, "资质编号不能超过100个字符"));
        merchant.put("licenseImages", jsonArray(body.get("licenseImages")));
        merchant.put("introduction", string(body.get("introduction"), null));
        merchant.put("logo", optionalString(body.get("logo"), null, 255, "机构头像地址不能超过255个字符"));
        merchant.put("coverImage", optionalString(body.get("coverImage"), null, 255, "背景图地址不能超过255个字符"));
        merchant.put("videoUrl", optionalString(body.get("videoUrl"), null, 255, "视频地址不能超过255个字符"));
        mapper.insertMerchantApplication(merchant);
        merchant.put("status", "pending");
        return merchant;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> withdraw(String token, Map<String, Object> body)
    {
        return withdrawForUser(userId(token),body);
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String,Object> requestOfficialWithdrawal(Map<String,Object> input) {
        Map<String,Object> shop=PlatformShop.require(mapper);
        Map<String,Object> body=new HashMap<>(input);
        body.put("fundSource","shop_income");
        return withdrawForUser(((Number)shop.get("userId")).longValue(),body);
    }

    private Map<String,Object> withdrawForUser(Long userId,Map<String,Object> body) {
        String source=string(body.get("fundSource"),"balance");
        if(!Arrays.asList("balance","live_income","shop_income").contains(source))throw new ServiceException("提现资金来源无效");
        boolean liveIncome="live_income".equals(source);
        Map<String,Object> quote = liveIncome?com.ruoyi.auction.live.LiveIncome.quote(body.get("amount")):BusinessFees.withdrawal(body.get("amount"),BusinessFees.configuration(mapper.selectBusinessFeesConfig()).get("withdrawalFeeRate"));
        BusinessFees.confirmWithdrawal(body, quote);
        BigDecimal amount = (BigDecimal)quote.get("amount");
        String account = requiredString(body, "bankAccount", "请输入银行卡号").replaceAll("\\s+", "");
        if (account.length() < 10 || account.length() > 32)
        {
            throw new ServiceException("银行卡号格式不正确");
        }
        Map<String, Object> user = mapper.selectUserById(userId);
        if ("balance".equals(source) && mapper.freezeUserBalance(userId, amount, intValue(user.get("version"), 0)) == 0)
        {
            throw new ServiceException("可提现余额不足");
        }
        Map<String, Object> withdrawal = new HashMap<String, Object>();
        withdrawal.put("withdrawalNo", businessNo("WD"));
        withdrawal.put("userId", userId);
        withdrawal.put("amount", amount);
        withdrawal.putAll(quote);
        withdrawal.put("accountName", requiredString(body, "accountName", "请输入开户姓名", 80, "开户姓名不能超过80个字符"));
        withdrawal.put("bankName", requiredString(body, "bankName", "请输入银行名称", 100, "银行名称不能超过100个字符"));
        withdrawal.put("bankAccountMasked", maskBankAccount(account));
        withdrawal.put("bankAccountCipher", encryptSensitive(account));
        mapper.insertWithdrawal(withdrawal);
        if("shop_income".equals(source))shopFunds.freeze(userId,longValue(withdrawal.get("withdrawalId"),null),amount);
        else if(liveIncome)new com.ruoyi.auction.live.LiveIncome(liveStore).freeze(userId,longValue(withdrawal.get("withdrawalId"),null),amount);
        else mapper.insertWalletTx(walletTx(userId, "withdrawal", "freeze", amount,
                decimal(user.get("balance")).subtract(amount), "withdrawal",
                longValue(withdrawal.get("withdrawalId"), null), "提现申请：金额"+amount+"，手续费"+quote.get("feeAmount")+"（"+BusinessFees.percent(quote.get("feeRate"))+"%），到账"+quote.get("netAmount")));
        withdrawal.remove("bankAccountCipher");
        withdrawal.put("status", "pending");
        withdrawal.put("fundSource",source);
        return withdrawal;
    }

    public List<Map<String, Object>> withdrawals(String token)
    {
        return mapper.selectWithdrawals(userId(token));
    }

    public List<Map<String, Object>> wallet(String token)
    {
        return mapper.selectWalletTransactions(userId(token));
    }

    public void clearFootprints(String token)
    {
        mapper.clearFootprints(userId(token));
    }

    private Map<String, Object> issueToken(Long userId, String device)
    {
        mapper.deleteExpiredTokens();
        byte[] entropy = new byte[32];
        RANDOM.nextBytes(entropy);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(entropy) + "." + UUID.randomUUID().toString();
        Map<String, Object> token = new HashMap<String, Object>();
        token.put("userId", userId);
        token.put("tokenHash", sha256(raw));
        token.put("device", string(device, "web"));
        token.put("expiresAt", Timestamp.valueOf(LocalDateTime.now().plusDays(TOKEN_DAYS)));
        mapper.insertToken(token);
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("token", raw);
        result.put("expiresAt", token.get("expiresAt"));
        Map<String,Object> member=mapper.selectUserById(userId);
        boolean mustChange=intValue(member.get("passwordChangeRequired"),0)==1;
        result.put("requiresPasswordChange",mustChange);
        result.put("user", mustChange ? Collections.singletonMap("userId",userId) : mineStats(userId));
        return result;
    }

    public Long userId(String token)
    {
        return longValue(requireUser(token).get("userId"), null);
    }

    private Map<String, Object> approvedMerchant(Long userId)
    {
        Map<String, Object> merchant = mapper.selectMerchantByUser(userId);
        if (merchant == null)
        {
            throw new ServiceException("请先提交商家入驻申请");
        }
        if (!"approved".equals(merchant.get("status")))
        {
            throw new ServiceException("商家资质尚未审核通过");
        }
        return merchant;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> requestedItems(Map<String, Object> body)
    {
        Object value = body.get("items");
        if (value instanceof List && !((List<?>) value).isEmpty())
        {
            List<Map<String, Object>> items = new ArrayList<Map<String, Object>>();
            for (Object item : (List<?>) value)
            {
                if (!(item instanceof Map))
                {
                    throw new ServiceException("订单明细格式不正确");
                }
                items.add((Map<String, Object>) item);
            }
            return items;
        }
        Map<String, Object> item = new HashMap<String, Object>();
        item.put("goodsId", body.get("goodsId"));
        item.put("quantity", body.get("quantity"));
        item.put("skuId", body.get("skuId"));
        item.put("accessorySkuId", body.get("accessorySkuId"));
        return Arrays.asList(item);
    }

    private List<Map<String, Object>> loadOrdersByReferences(Long userId, String references)
    {
        List<Map<String, Object>> orders = new ArrayList<Map<String, Object>>();
        if (StringUtils.isEmpty(references))
        {
            return orders;
        }
        for (String id : references.split(","))
        {
            Map<String, Object> order = mapper.selectOrder(Long.valueOf(id), userId);
            if (order != null)
            {
                order.put("items", mapper.selectOrderItems(Long.valueOf(id)));
                orders.add(order);
            }
        }
        return orders;
    }

    private static Map<String, Object> walletTx(Long userId, String type, String direction, BigDecimal amount,
            BigDecimal balanceAfter, String relatedType, Long relatedId, String remark)
    {
        Map<String, Object> tx = new HashMap<String, Object>();
        tx.put("txNo", businessNo("TX"));
        tx.put("userId", userId);
        tx.put("txType", type);
        tx.put("direction", direction);
        tx.put("amount", amount);
        tx.put("balanceAfter", balanceAfter);
        tx.put("relatedType", relatedType);
        tx.put("relatedId", relatedId);
        tx.put("remark", remark);
        return tx;
    }

    private static Map<String, Object> query(boolean publicOnly, int limit)
    {
        Map<String, Object> query = new HashMap<String, Object>();
        query.put("publicOnly", publicOnly);
        query.put("limit", Math.max(1, Math.min(limit, 200)));
        return query;
    }

    private static List<Map<String, Object>> filterByValue(List<Map<String, Object>> items, String key, String value)
    {
        if (StringUtils.isEmpty(value))
        {
            return items;
        }
        List<Map<String, Object>> filtered = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> item : items)
        {
            if (value.equals(string(item.get(key), "")))
            {
                filtered.add(item);
            }
        }
        return filtered;
    }

    private static boolean requiresLogin(String route)
    {
        return route.startsWith("pages/my/")
                || route.startsWith("pages/artistysj/")
                || route.startsWith("pages/store/")
                || route.startsWith("pages/bid/")
                || route.equals("pages/index/cart")
                || route.equals("pages/find/find_add")
                || route.equals("pages/find/find_info")
                || route.equals("pages/find/fanslist")
                || route.equals("pages/product/address_add")
                || route.equals("pages/product/address_list")
                || route.equals("pages/product/goods_confirm")
                || route.equals("pages/product/order")
                || route.equals("pages/product/order_detail")
                || route.equals("pages/product/order_evaluate")
                || route.equals("pages/product/wuliu")
                || route.equals("pages/see/choose_goods")
                || route.equals("pages/diy/diy_share");
    }

    private static boolean isSellerBidRoute(String route)
    {
        return route.equals("pages/bid/index") || route.equals("pages/bid/bid_add")
                || route.equals("pages/bid/bid_list") || route.equals("pages/bid/order");
    }

    private static Long requiredPageId(Long id, String resource)
    {
        if (id == null || id <= 0)
        {
            throw new ServiceException("缺少" + resource + "编号，请从列表重新进入");
        }
        return id;
    }

    private List<List<Object>> sellerStats(Long merchantId)
    {
        Map<String, Object> goodsQuery = query(false, 200);
        goodsQuery.put("merchantId", merchantId);
        List<Map<String, Object>> goods = mapper.selectGoods(goodsQuery);
        Map<String, Object> counts = mapper.selectOrderCounts(fields("merchantId", merchantId));
        int onSale = 0;
        int pendingShipment = intValue(counts.get("pendingShipment"), 0);
        int completed = intValue(counts.get("completed"), 0);
        for (Map<String, Object> goodsItem : goods)
        {
            if ("on_sale".equals(goodsItem.get("status")) && "approved".equals(goodsItem.get("auditStatus")))
            {
                onSale++;
            }
        }
        return Arrays.asList(pair("作品", goods.size()), pair("在售", onSale),
                pair("待发货", pendingShipment), pair("已完成", completed));
    }

    private void fillOrderPage(Map<String, Object> data, Map<String, Object> order, boolean seller)
    {
        Long orderId = longValue(order.get("orderId"), null);
        List<Map<String, Object>> items = mapper.selectOrderItems(orderId);
        Map<String, Object> shipment = mapper.selectShipment(orderId);
        if (com.ruoyi.auction.live.LiveCommerce.liveOrder(order.get("orderType")) && liveStore!=null) {
            data.put("liveContext",com.ruoyi.auction.live.LiveGiftWallet.ORDER_TYPE.equals(order.get("orderType"))
                    ? liveStore.one("SELECT room_id,status,'recharge' kind FROM auc_credit_recharge WHERE order_id=?",order.get("orderId"))
                    : com.ruoyi.auction.live.LiveDeposits.ORDER_TYPE.equals(order.get("orderType"))
                    ? liveStore.one("SELECT l.room_id,d.auction_id,d.status,'deposit' kind,k.room_id source_room_id FROM live_deposit_order d LEFT JOIN live_lot l ON l.auction_id=d.auction_id LEFT JOIN live_room_auction_link k ON k.auction_id=d.auction_id AND k.room_id=CAST(JSON_UNQUOTE(JSON_EXTRACT(d.accepted_rules,'$.sourceRoomId')) AS UNSIGNED) WHERE d.order_id=?",order.get("orderId"))
                    : liveStore.one("SELECT e.id entry_id,e.room_id,e.status,e.kind,a.urgency FROM live_entry e "+
                            "LEFT JOIN live_image_appraisal a ON e.kind='image' AND a.entry_id=e.id WHERE e.order_id=?",orderId));
            // Only the authenticated buyer's delivered gift can become a one-shot
            // receipt on their return from checkout. Never replay another viewer's history.
            if(!seller && "live_gift".equals(order.get("orderType")) && "completed".equals(order.get("status"))) {
                Map<String,Object> entry=liveStore.one("SELECT id,room_id,product_snapshot,ended_at FROM live_entry WHERE order_id=? AND user_id=? AND kind='gift' AND status='completed'",orderId,order.get("userId"));
                Map<String,Object> context=(Map<String,Object>)data.get("liveContext");
                if(entry!=null&&context!=null){
                    Map<String,Object> snapshot=JSON.parseObject(string(entry.get("product_snapshot"),"{}"));
                    Map<String,Object> product=new LinkedHashMap<>();
                    for(String key:Arrays.asList("name","name_en","image","animation_url","effect","effect_seconds","priority"))product.put(key,snapshot.get(key));
                    Map<String,Object> receipt=new LinkedHashMap<>();receipt.put("entryId",entry.get("id"));receipt.put("orderId",orderId);receipt.put("roomId",entry.get("room_id"));receipt.put("product",product);
                    receipt.put("endedAt",com.ruoyi.auction.live.LiveRules.epoch(entry.get("ended_at")));
                    context.put("giftReceipt",receipt);
                }
            }
        }
        if (liveStore!=null && "normal".equals(order.get("orderType"))) {
            Map<String,Object> shopContext=liveStore.one("SELECT room_id,'shop' kind FROM live_shop_order WHERE order_id=?",orderId);
            if(shopContext!=null)data.put("liveContext",shopContext);
        }
        data.put("order", order);
        data.put("orderContact", orderContact(order));
        data.put("items", items);
        data.put("shipment", shipment);
        data.put("parameterSnapshots", items);
        for (Map<String, Object> item : items) item.put("termsLines", com.ruoyi.auction.live.LiveCommerce.liveOrder(order.get("orderType"))
                ? Arrays.asList(com.ruoyi.auction.live.LiveGiftWallet.ORDER_TYPE.equals(order.get("orderType")) ? com.ruoyi.auction.live.LiveGiftWallet.RULES : com.ruoyi.auction.live.LiveDeposits.ORDER_TYPE.equals(order.get("orderType")) ? "竞拍保证金，无需物流配送。未中拍或流拍自动原路退回；中拍抵扣货款；中拍后取消或逾期未付按参拍规则处理。" : "直播服务订单，无需物流配送。付费鉴宝未在付款后5分钟内接通自动原路退款；已接通争议请联系客服。") : TradeTerms.describe(item.get("tradeTerms")));
        if (!items.isEmpty())
        {
            data.put("hero", items.get(0));
        }
        List<String> sections = new ArrayList<String>();
        sections.add("订单状态：" + (com.ruoyi.auction.live.LiveCommerce.liveOrder(order.get("orderType")) && "pending_shipment".equals(order.get("status")) ? (com.ruoyi.auction.live.LiveDeposits.ORDER_TYPE.equals(order.get("orderType")) ? "保证金已缴纳，返回拍品页或直播间即可出价" : "已付款，返回直播间查看服务状态") : com.ruoyi.auction.live.LiveDeposits.ORDER_TYPE.equals(order.get("orderType")) && "completed".equals(order.get("status")) ? "保证金已抵扣货款或按规则处理" : orderStatusLabel(order.get("status"))));
        sections.add("订单编号：" + string(order.get("orderNo"), ""));
        sections.add("商品金额：￥" + string(order.get("goodsAmount"), "0.00"));
        sections.add("运费：￥" + string(order.get("freightAmount"), "0.00"));
        if (order.get("auctionRules") != null) sections.addAll(AuctionTradeRules.describe(order.get("auctionRules")));
        if (order.get("paymentDeadline") != null) sections.add("付款截止：" + order.get("paymentDeadline"));
        if (AuctionTradeRules.offsetsPayment(order.get("auctionRules")))
        {
            sections.add("保证金抵扣货款：￥" + string(order.get("discountAmount"), "0.00"));
            sections.add(("pending_payment".equals(order.get("status")) ? "待付尾款（含运费）：￥" : "订单尾款（含运费）：￥") + string(order.get("payAmount"), "0.00"));
        }
        else sections.add("实付金额：￥" + string(order.get("payAmount"), "0.00"));
        if (shipment != null)
        {
            sections.add("物流信息：" + string(shipment.get("carrierName"), "") + " "
                    + string(shipment.get("trackingNo"), ""));
        }
        data.put("sections", sections);
        data.put("actions", com.ruoyi.auction.live.LiveCommerce.liveOrder(order.get("orderType")) && seller ? Collections.emptyList() : orderActions(string(order.get("status"), ""), seller));
    }

    private static List<String> orderActions(String status, boolean seller)
    {
        if (seller)
        {
            return Arrays.asList("pending_shipment", "paid").contains(status)
                    ? Arrays.asList("订单发货") : new ArrayList<String>();
        }
        if ("pending_payment".equals(status))
        {
            return Arrays.asList("取消订单", "去支付");
        }
        if ("shipped".equals(status))
        {
            return Arrays.asList("查看物流", "确认收货");
        }
        if ("received".equals(status))
        {
            return Arrays.asList("发表评价");
        }
        return new ArrayList<String>();
    }

    private static List<String> auctionActions(Map<String, Object> auction)
    {
        String auctionStatus = string(auction.get("status"), "");
        if ("preview".equals(auctionStatus) || "running".equals(auctionStatus))
        {
            return Arrays.asList("出价记录", "缴纳保证金", "出个价");
        }
        return Arrays.asList("出价记录");
    }

    private static String orderStatusLabel(Object value)
    {
        String status = string(value, "");
        Map<String, String> labels = new HashMap<String, String>();
        labels.put("pending_payment", "待付款");
        labels.put("paid", "已付款");
        labels.put("pending_shipment", "待发货");
        labels.put("shipped", "待收货");
        labels.put("received", "待评价");
        labels.put("completed", "已完成");
        labels.put("cancelled", "已取消");
        labels.put("refunding", "退款中");
        labels.put("refunded", "已退款");
        return labels.containsKey(status) ? labels.get(status) : status;
    }

    private static Map<String, Object> goodsFormValues(Map<String, Object> goods)
    {
        return fields("作品名称", goods.get("title"), "作品简介", goods.get("subtitle"),
                "售价", goods.get("price"), "市场价", goods.get("marketPrice"), "分销佣金比例（%）", goods.get("distributionRate"),
                "关联艺术家", goods.get("artistId"), "场景", goods.get("sceneText"),
                "尺幅", goods.get("sizeText"), "规格（尺幅）", goods.get("sizeText"),
                "尺寸", goods.get("sizeText"), "重量（g）", goods.get("weightGrams"), "品种", goods.get("artCategory"),
                "库存数量", goods.get("stock"), "题材", goods.get("subjectText"),
                "上传图片", goods.get("image"), "封面图", goods.get("image"), "作品图片", goods.get("images"), "藏品实拍视频（可选）", goods.get("videoUrl"),
                "材质", goods.get("material"), "分类", goods.get("categoryId"), "交易方式", goods.get("goodsType"),
                "交易规则", TradeTerms.read(goods.get("tradeTerms")), "详情描述", goods.get("description"),
                "详情图片", goods.get("detailImages"));
    }

    private static Map<String, Object> artistFormValues(Map<String, Object> artist)
    {
        return fields("艺术家姓名", artist.get("name"), "艺术家头像", artist.get("avatar"),
                "背景图", artist.get("coverImage"), "顶部横幅图", artist.get("coverImage"), "艺术头衔", artist.get("title"),
                "艺术家分类", artist.get("artistType"), "艺术家介绍", artist.get("introduction"),
                "视频介绍", artist.get("videoUrl"));
    }

    private static Map<String, Object> merchantFormValues(Map<String, Object> merchant)
    {
        return fields("店铺名称", merchant.get("name"), "店铺头像", merchant.get("logo"),
                "店铺封面", merchant.get("coverImage"), "顶部横幅图", merchant.get("coverImage"), "店铺实拍视频", merchant.get("videoUrl"),
                "店铺简介", merchant.get("introduction"),
                "机构名称", merchant.get("name"), "机构头像", merchant.get("logo"),
                "联系姓名", merchant.get("contactName"), "联系电话", merchant.get("contactPhone"),
                "所在地区", merchant.get("region"), "机构介绍", merchant.get("introduction"));
    }

    private static Map<String, Object> merchantApplicationFormValues(Map<String, Object> merchant)
    {
        return fields("入驻类型", merchant.get("merchantType"), "艺术家 / 艺术机构", merchant.get("name"), "入驻名称", merchant.get("name"),
                "联系姓名", merchant.get("contactName"), "联系电话", merchant.get("contactPhone"),
                "艺术家类型", merchant.get("artistType"), "详细地址", merchant.get("region"), "上传头像", merchant.get("logo"),
                "背景图", merchant.get("coverImage"), "视频介绍", merchant.get("videoUrl"),
                "个人介绍", merchant.get("introduction"));
    }

    private static Map<String, Object> shipmentFormValues(Map<String, Object> order, Map<String, Object> shipment)
    {
        Map<String, Object> contact = orderContact(order);
        String recipient = (contact.get("receiverName") + " " + contact.get("receiverPhone") + " " + contact.get("address")).trim();
        return fields("订单编号", order.get("orderId"), "收货信息", recipient.isEmpty() ? "订单未保存收货信息，请联系买家确认。" : recipient,
                "快递公司", shipment == null ? "" : shipment.get("carrierName"),
                "快递单号", shipment == null ? "" : shipment.get("trackingNo"));
    }

    /** Delivery details are taken only from the order snapshot, never the current address book. */
    private static Map<String, Object> orderContact(Map<String, Object> order)
    {
        Map<?, ?> address = Collections.emptyMap();
        Object snapshot = order.get("addressSnapshot");
        if (snapshot instanceof Map) address = (Map<?, ?>) snapshot;
        else if (snapshot != null)
        {
            try
            {
                Object parsed = JSON.parse(snapshot.toString());
                if (parsed instanceof Map) address = (Map<?, ?>) parsed;
            }
            catch (RuntimeException ignored) { /* A missing legacy snapshot must not break the order page. */ }
        }
        List<String> parts = new ArrayList<String>();
        for (String key : Arrays.asList("country", "province", "city", "district", "detail"))
        {
            String part = string(address.get(key), "").trim();
            if (!part.isEmpty()) parts.add(part);
        }
        return fields("buyerNickname", string(order.get("buyerNickname"), ""),
                "receiverName", string(address.get("receiverName"), ""),
                "receiverPhone", string(address.get("receiverPhone"), ""),
                "address", String.join(" ", parts));
    }

    private static List<String> orderConfirmationSections(Map<String, Object> goods,
            List<Map<String, Object>> addresses)
    {
        List<String> sections = new ArrayList<String>();
        if (addresses.isEmpty())
        {
            sections.add("配送地址：请先添加收货地址");
        }
        else
        {
            Map<String, Object> address = addresses.get(0);
            sections.add("配送地址：" + addressRegion(address) + string(address.get("detail"), ""));
        }
        if (goods.containsKey("unitPrice"))
        {
            sections.add("尺寸：" + string(goods.get("sizeText"), "未填写"));
            sections.add("重量：" + (goods.get("weightGrams") == null ? "未填写" : goods.get("weightGrams") + " g"));
            sections.add("品种：" + string(goods.get("artCategory"), "未填写"));
            sections.add("购买数量：" + goods.get("quantity") + " 件，单价：￥" + goods.get("unitPrice"));
        }
        sections.add("商品合计：￥" + string(goods.get("price"), "0.00"));
        sections.add(addresses.isEmpty() ? "运费：选择收货地址后计算" : "运费：￥" + string(goods.get("freightAmount"), "0.00"));
        sections.add("应付合计：￥" + string(goods.get("payAmount"), string(goods.get("price"), "0.00")));
        return sections;
    }

    private static String merchantStatusTitle(Map<String, Object> merchant)
    {
        String status = string(merchant.get("status"), "pending");
        if ("approved".equals(status)) return "已通过入驻审核";
        if ("rejected".equals(status)) return "入驻申请已退回";
        if ("disabled".equals(status)) return "商家账号已停用";
        return "入驻资料审核中";
    }

    private static String merchantStatusMeta(Map<String, Object> merchant)
    {
        String status = string(merchant.get("status"), "pending");
        if ("approved".equals(status)) return "可进入管理中心维护作品、拍卖和订单";
        if ("rejected".equals(status)) return "退回原因：" + string(merchant.get("rejectReason"), "请完善资料后重新提交");
        if ("disabled".equals(status)) return "请联系平台运营人员处理";
        return "平台将在资料核验完成后更新结果";
    }

    /** 状态页使用经过裁切验证的艺术空间横幅，不复用头像、商品图或活动海报。 */
    private String merchantStatusHeroImage(Map<String, Object> merchant)
    {
        String status = string(merchant.get("status"), "pending");
        if ("approved".equals(status))
        {
            Object banner = ((Map<?, ?>) siteDisplay().get("images")).get("approvedMerchantBanner");
            return banner == null ? "666a67e668402.jpg" : banner.toString();
        }
        if ("rejected".equals(status)) return "666a673aa3049.jpg";
        if ("disabled".equals(status)) return "666a69b573ff6.jpg";
        return "66762585c8242.jpg";
    }

    private static Map<String, Object> fields(Object... entries)
    {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        for (int index = 0; index + 1 < entries.length; index += 2)
        {
            result.put(String.valueOf(entries[index]), entries[index + 1]);
        }
        return result;
    }

    /** 为作者自己查看的动态补充审核状态；这些字段不会返回给其他访问者。 */
    private static void decorateOwnPosts(List<Map<String, Object>> posts)
    {
        for (Map<String, Object> post : posts)
        {
            String status = string(post.get("status"), "pending");
            if ("published".equals(status))
            {
                continue;
            }
            String label = "pending".equals(status) ? "审核中 · 仅自己可见"
                    : "rejected".equals(status) ? "未通过 · 仅自己可见"
                    : "已下线 · 仅自己可见";
            String rejectReason = string(post.get("rejectReason"), "");
            post.put("reviewStatus", status);
            post.put("reviewLabel", "rejected".equals(status) && !rejectReason.isEmpty()
                    ? label + "：" + rejectReason : label);
        }
    }

    private List<Map<String, Object>> addressItems(Long userId)
    {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> address : mapper.selectAddresses(userId))
        {
            Map<String, Object> item = new LinkedHashMap<String, Object>(address);
            String prefix = intValue(address.get("isDefault"), 0) == 1 ? "默认 · " : "";
            item.put("title", string(address.get("receiverName"), "") + "  " + string(address.get("receiverPhone"), ""));
            item.put("meta", prefix + addressRegion(address) + string(address.get("detail"), ""));
            item.put("image", "6660254ec4d20.png");
            result.add(item);
        }
        return result;
    }

    private static Map<String, Object> addressFormValues(Map<String, Object> address)
    {
        Map<String, Object> values = new LinkedHashMap<String, Object>();
        values.put("收货人", address.get("receiverName"));
        values.put("手机号码", address.get("receiverPhone"));
        values.put("所在地区", addressRegion(address).trim());
        values.put("国家或地区", address.get("country"));
        values.put("邮编", address.get("postalCode"));
        values.put("省份", address.get("province"));
        values.put("城市", address.get("city"));
        values.put("区县", address.get("district"));
        values.put("详细地址", address.get("detail"));
        values.put("设为默认地址", intValue(address.get("isDefault"), 0) == 1 ? "true" : "false");
        return values;
    }

    private static String addressRegion(Map<String, Object> address)
    {
        String province = string(address.get("province"), "");
        String city = string(address.get("city"), "");
        String district = string(address.get("district"), "");
        String country = string(address.get("country"), "");
        return (country.isEmpty() ? "" : country + " ") + province + " " + ("市辖区".equals(city) ? "" : city + " ") + district + " ";
    }

    private static void putAuctionClock(Map<String, Object> target, Map<String, Object> auction)
    {
        Date start = dateValue(auction.get("startTime"));
        Date end = dateValue(auction.get("endTime"));
        target.put("serverNow", System.currentTimeMillis());
        target.put("startAt", start == null ? null : start.getTime());
        target.put("endAt", end == null ? null : end.getTime());
        Date original = dateValue(auction.get("originalEndTime"));
        if (original == null) original = end;
        if (end != null && original != null && !com.ruoyi.auction.live.LiveAuctionGuard.isLive(auction)) {
            long extendedSeconds = Math.max(0, (end.getTime() - original.getTime()) / 1000);
            Map<String,Object> extension = new LinkedHashMap<>();
            extension.put("originalEndAt", original.getTime());
            extension.put("maximumEndAt", original.getTime() + AuctionExtension.MAX_MS);
            extension.put("extendedSeconds", extendedSeconds);
            extension.put("summary", extendedSeconds == 0 ? "最后5分钟有效出价触发延时，累计最多延长30分钟"
                : "已累计延长" + (extendedSeconds / 60) + "分" + (extendedSeconds % 60) + "秒 / 最多30分钟");
            extension.put("limitReached", end.getTime() >= original.getTime() + AuctionExtension.MAX_MS);
            extension.put("rule", AuctionExtension.RULE);
            target.put("extension", extension);
        }
    }

    private static void requireStatus(Map<String, Object> record, String status, String message)
    {
        if (record == null || !status.equals(record.get("status")))
        {
            throw new ServiceException(message);
        }
    }

    private static void validateTargetType(String targetType)
    {
        if (!Arrays.asList("goods", "artist", "content").contains(targetType))
        {
            throw new ServiceException("不支持的收藏类型");
        }
    }

    private static Long requiredLong(Map<String, Object> body, String key, String message)
    {
        Long value = longValue(body.get(key), null);
        if (value == null || value <= 0)
        {
            throw new ServiceException(message);
        }
        return value;
    }

    private static String requiredString(Map<String, Object> body, String key, String message)
    {
        String value = string(body.get(key), "").trim();
        if (value.length() == 0)
        {
            throw new ServiceException(message);
        }
        if (value.length() > 2000)
        {
            throw new ServiceException("输入内容过长");
        }
        return value;
    }

    private static String requiredString(Map<String, Object> body, String key, String message, int maxLength, String tooLongMessage)
    {
        String value = requiredString(body, key, message);
        if (value.length() > maxLength)
        {
            throw new ServiceException(tooLongMessage);
        }
        return value;
    }

    private static String optionalString(Object value, String fallback, int maxLength, String tooLongMessage)
    {
        String text = string(value, fallback);
        if (text != null && text.length() > maxLength)
        {
            throw new ServiceException(tooLongMessage);
        }
        return text;
    }

    private static int positiveInt(Object value, int min, int max, String message)
    {
        try
        {
            int number = value == null ? min : new BigDecimal(String.valueOf(value).trim()).intValueExact();
            if (number < min || number > max) throw new ServiceException(message);
            return number;
        }
        catch (ArithmeticException | NumberFormatException e)
        {
            throw new ServiceException(message);
        }
    }

    private static int intValue(Object value, int fallback)
    {
        if (value == null)
        {
            return fallback;
        }
        try
        {
            return value instanceof Number ? ((Number) value).intValue() : Integer.parseInt(String.valueOf(value));
        }
        catch (NumberFormatException e)
        {
            return fallback;
        }
    }

    private static int genderValue(Object value, int fallback)
    {
        String text = string(value, "").trim();
        if ("男".equals(text) || "male".equalsIgnoreCase(text) || "1".equals(text))
        {
            return 1;
        }
        if ("女".equals(text) || "female".equalsIgnoreCase(text) || "2".equals(text))
        {
            return 2;
        }
        if (text.length() == 0 || "保密".equals(text) || "unknown".equalsIgnoreCase(text) || "0".equals(text))
        {
            return text.length() == 0 ? fallback : 0;
        }
        throw new ServiceException("性别选项不正确");
    }

    private static Long longValue(Object value, Long fallback)
    {
        if (value == null)
        {
            return fallback;
        }
        try
        {
            return value instanceof Number ? ((Number) value).longValue() : Long.valueOf(String.valueOf(value));
        }
        catch (NumberFormatException e)
        {
            return fallback;
        }
    }

    private static BigDecimal decimal(Object value)
    {
        if (value == null || String.valueOf(value).trim().length() == 0)
        {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        try
        {
            BigDecimal amount = new BigDecimal(String.valueOf(value).trim());
            if (amount.scale() > 2)
            {
                throw new ServiceException("金额最多保留两位小数");
            }
            if (amount.abs().compareTo(new BigDecimal("999999999999.99")) > 0)
            {
                throw new ServiceException("金额不能超过999999999999.99元");
            }
            return amount.setScale(2, RoundingMode.HALF_UP);
        }
        catch (NumberFormatException e)
        {
            throw new ServiceException("金额格式不正确");
        }
    }

    private static boolean bool(Object value)
    {
        return value != null && (Boolean.TRUE.equals(value) || "true".equalsIgnoreCase(String.valueOf(value)) || "1".equals(String.valueOf(value)));
    }

    private static String string(Object value, String fallback)
    {
        return value == null ? fallback : String.valueOf(value);
    }

    private static String nonBlank(Object value, String fallback)
    {
        String text = string(value, "").trim();
        return text.length() == 0 ? fallback : text;
    }

    private static Date dateValue(Object value)
    {
        if (value instanceof Date)
        {
            return (Date) value;
        }
        if (value instanceof LocalDateTime)
        {
            return Timestamp.valueOf((LocalDateTime) value);
        }
        if (value != null)
        {
            try
            {
                return Timestamp.valueOf(String.valueOf(value).replace('T', ' '));
            }
            catch (IllegalArgumentException e)
            {
                return null;
            }
        }
        return null;
    }

    private static LocalDateTime requiredDateTime(Object value, String message)
    {
        String text = string(value, "").trim().replace('T', ' ');
        if (text.length() == 16)
        {
            text += ":00";
        }
        try
        {
            return LocalDateTime.parse(text.replace(' ', 'T'));
        }
        catch (IllegalArgumentException e)
        {
            throw new ServiceException(message);
        }
    }

    private static Long defaultId(Long value, Long fallback)
    {
        return value == null || value <= 0 ? fallback : value;
    }

    private static List<String> splitContent(String content)
    {
        if (StringUtils.isEmpty(content))
        {
            return new ArrayList<String>();
        }
        return Arrays.asList(content.split("(?:\\r?\\n)+"));
    }

    private static List<Object> pair(String label, Object value)
    {
        return Arrays.<Object>asList(label, value == null ? 0 : value);
    }

    private static List<Object> triple(String label, Object value, String route)
    {
        return Arrays.<Object>asList(label, value == null ? 0 : value, route);
    }

    private static String jsonArray(Object value)
    {
        if (value == null)
        {
            return "[]";
        }
        return value instanceof String && ((String) value).startsWith("[") ? (String) value : JSON.toJSONString(value);
    }

    private static String businessNo(String prefix)
    {
        long time = System.currentTimeMillis();
        int random = 100000 + RANDOM.nextInt(900000);
        return prefix + time + random;
    }

    private static String sha256(String input)
    {
        try
        {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : digest)
            {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        }
        catch (Exception e)
        {
            throw new IllegalStateException("无法生成令牌摘要", e);
        }
    }

    private static String maskBankAccount(String account)
    {
        return account.length() <= 8 ? "****" : account.substring(0, 4) + " **** **** " + account.substring(account.length() - 4);
    }

    private static String encryptSensitive(String plain)
    {
        String secret = System.getenv("AUCTION_DATA_KEY");
        if (StringUtils.isEmpty(secret))
        {
            throw new ServiceException("平台尚未配置敏感信息加密密钥，请联系管理员");
        }
        try
        {
            byte[] key = MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8));
            byte[] iv = new byte[12];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] packed = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, packed, 0, iv.length);
            System.arraycopy(encrypted, 0, packed, iv.length, encrypted.length);
            return Base64.getEncoder().encodeToString(packed);
        }
        catch (Exception e)
        {
            throw new ServiceException("敏感信息加密失败");
        }
    }

    private static String join(List<String> values, String separator)
    {
        StringBuilder result = new StringBuilder();
        for (String value : values)
        {
            if (result.length() > 0)
            {
                result.append(separator);
            }
            result.append(value);
        }
        return result.toString();
    }
}
