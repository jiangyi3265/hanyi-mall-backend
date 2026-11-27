package com.ruoyi.auction.service;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.auction.live.LiveStore;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.common.utils.StringUtils;

/**
 * 运营后台服务。动态SQL所需的表名、列名全部来自此白名单，不接受客户端标识符。
 */
@Service
public class AuctionAdminService
{
    @Autowired private ShopFunds shopFunds;
    @Autowired
    private AuctionMapper mapper;

    @Autowired
    private Kuaidi100Service kuaidi100;

    @Autowired
    private PayPalOrderGuard paypalGuard;

    @Autowired
    private LiveStore liveStore;

    private static final Map<String, ResourceSpec> RESOURCES = buildResources();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final BigDecimal MAX_ACCOUNT_BALANCE = new BigDecimal("999999999999.99");

    public Map<String,Object> platformShop() {
        Map<String,Object> shop=PlatformShop.require(mapper);
        Map<String,Object> funds=shopFunds.account(((Number)shop.get("merchantId")).longValue());
        shop.put("hostRate",funds.get("hostRate"));shop.put("shopFunds",funds);
        shop.put("fees",BusinessFees.configuration(mapper.selectBusinessFeesConfig()));
        return shop;
    }
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> updatePlatformShop(Map<String,Object> body) {
        Map<String,Object> shop=PlatformShop.require(mapper);
        if(mapper.updateMerchantProfile(MerchantProfile.normalize(shop,body))!=1) throw new ServiceException("店铺资料保存失败，请刷新重试");
        if(body.containsKey("hostRate"))shopFunds.rate(((Number)shop.get("merchantId")).longValue(),body.get("hostRate"));
        return platformShop();
    }
    public Map<String,Object> withdrawalQuote(String amount) {
        return BusinessFees.withdrawal(amount,BusinessFees.configuration(mapper.selectBusinessFeesConfig()).get("withdrawalFeeRate"));
    }
    public void changeShopBond(Map<String,Object> body,String operator){shopFunds.changeBond(body.get("amount"),operator);}
    public List<Map<String,Object>> auctionGoods(String keyword,boolean platformShop) {
        Map<String,Object> query=new HashMap<>();
        query.put("keyword",clean(keyword,100));query.put("platformShop",platformShop);
        return mapper.selectAuctionGoodsOptions(query);
    }
    public Map<String,Object> auctionCreateOptions() {
        Map<String,Object> options=new LinkedHashMap<>();
        options.put("ruleConfig",TradeTerms.read(mapper.selectTradeRulesConfig()));
        options.put("fees",BusinessFees.configuration(mapper.selectBusinessFeesConfig()));
        return options;
    }

    public Map<String, Object> dashboard()
    {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("summary", mapper.selectDashboardStats());
        result.put("trend", mapper.selectDashboardTrend());
        result.put("recentOrders", mapper.selectRecentOrders());
        return result;
    }

    public Map<String, Object> metadata()
    {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        for (Map.Entry<String, ResourceSpec> entry : RESOURCES.entrySet())
        {
            Map<String,Object> meta=entry.getValue().toMetadata();
            if ("goods".equals(entry.getKey())) {
                meta.put("categoryOptions", mapper.selectGoodsCategoryOptions());
                meta.put("artCategoryOptions", GoodsVarieties.options(mapper.selectMerchantTypeConfig(GoodsVarieties.KEY)));
                meta.put("merchantOptions",mapper.selectMerchantOptions());
            }
            if ("merchants".equals(entry.getKey())) meta.put("typeOptions", MerchantTypes.read(mapper.selectMerchantTypeConfig(MerchantTypes.KEY), MerchantTypes.DEFAULTS));
            if ("orders".equals(entry.getKey())) meta.put("carrierOptions", ShipmentCarriers.options());
            if ("settings".equals(entry.getKey())) meta.put("displayCatalog", SiteDisplay.catalog());
            result.put(entry.getKey(), meta);
        }
        return result;
    }

    public List<Map<String, Object>> list(String resource, Map<String, Object> filters)
    {
        ResourceSpec spec = spec(resource);
        Map<String, Object> query = new HashMap<String, Object>();
        query.put("table", spec.table);
        query.put("columns", spec.columns);
        query.put("orderBy", spec.orderBy);
        query.put("keywordColumns", spec.keywordColumns);
        query.put("statusColumn", spec.statusColumn);
        query.put("typeColumn", spec.typeColumn);
        query.put("keyword", clean(filters.get("keyword"), 100));
        query.put("status", clean(filters.get("status"), 30));
        query.put("type", clean(filters.get("type"), 30));
        if(Boolean.TRUE.equals(filters.get("platformShop"))) {
            if(!Arrays.asList("goods","auctions","orders","settlements").contains(resource)) throw new ServiceException("官方店铺不支持此管理模块");
            query.put("platformShop",true);
        }
        if ("password_requests".equals(resource)) query.put("type", "password_reset");
        List<Map<String,Object>> records = mapper.selectAdminResource(query);
        if ("members".equals(resource)) {
            String config = mapper.selectMerchantTypeConfig(MemberLevels.CONFIG_KEY);
            for (Map<String,Object> row : records) {
                Map<String,Object> progress = MemberLevels.progress(mapper.selectMemberProgress(longValue(row.get("userId"))), config);
                row.put("memberLevel", progress.get("level"));
                row.put("publishedCount", progress.get("publishedCount"));
                row.put("soldCount", progress.get("soldCount"));
            }
        }
        return records;
    }

    public Map<String, Object> get(String resource, Long id)
    {
        ResourceSpec spec = spec(resource);
        Map<String, Object> record;
        if ("orders".equals(resource))
        {
            // 订单详情需要连同物流数据返回，通用表查询无法表达该关联。
            record = mapper.selectOrder(id, null);
            if (record != null)
            {
                record.put("parameterSnapshots", mapper.selectOrderItems(id));
                List<Map<String,Object>> paid=liveStore.list("SELECT channel,amount,user_id,status FROM auc_payment WHERE order_id=? AND status IN ('success','refunded')",id);
                boolean credit=paid.size()==1 && "gift_credit".equals(paid.get(0).get("channel"));
                record.put("paymentChannel",paid.size()==1?paid.get(0).get("channel"):"");
                record.put("creditRefundEligible",credit && "success".equals(paid.get(0).get("status"))
                    && Arrays.asList("normal","auction").contains(record.get("orderType"))
                    && Arrays.asList("paid","pending_shipment").contains(record.get("status"))
                    && longValue(paid.get(0).get("user_id")).equals(longValue(record.get("userId")))
                    && new BigDecimal(paid.get(0).get("amount").toString()).compareTo(new BigDecimal(record.get("payAmount").toString()))==0
                    && liveStore.count("SELECT COUNT(*) FROM auc_order o JOIN auc_order_settlement s ON s.order_id=o.order_id WHERE o.order_id=? AND s.status='pending' AND o.shipped_at IS NULL AND o.received_at IS NULL AND o.completed_at IS NULL AND NOT EXISTS(SELECT 1 FROM auc_shipment sh WHERE sh.order_id=o.order_id)",id)==1);
                Map<String, Object> review = mapper.selectReviewByOrder(id);
                if (review != null)
                {
                    record.putAll(review);
                }
            }
        }
        else
        {
            Map<String, Object> query = baseCommand(spec, id);
            record = mapper.selectAdminResourceById(query);
        }
        if (record == null)
        {
            throw new ServiceException(spec.title + "记录不存在");
        }
        if ("goods".equals(resource)) ProductSkus.attach(mapper,record);
        if ("settings".equals(resource) && intValue(record.get("isSecret"), 0) == 1)
        {
            record.put("configValue", "");
        }
        if ("password_requests".equals(resource) && !"password_reset".equals(record.get("feedbackType")))
            throw new ServiceException("密码找回申请不存在");
        if (("password_requests".equals(resource) || "feedback".equals(resource)) && "password_reset".equals(record.get("feedbackType")))
        {
            Map<String,Object> member=mapper.selectUserById(Long.valueOf(record.get("userId").toString()));
            if (member != null) {
                record.put("version", member.get("version"));
                record.put("phone", member.get("phone"));
            }
        }
        if ("members".equals(resource))
        {
            record.put("balanceAdjustments", mapper.selectBalanceAdjustments(id));
            record.put("passwordResets", mapper.selectPasswordResetAudits(id));
        }
        if ("content".equals(resource) && "video".equals(record.get("contentType")))
            record.put("relatedGoods", VideoGoodsLinks.find(mapper, record.get("relatedGoodsId")));
        return record;
    }

    public List<Map<String,Object>> videoGoods(String keyword) { return VideoGoodsLinks.choices(mapper, keyword); }

    /** Admin logistics uses the same stored route and rate-limited refresh as buyer logistics. */
    public Map<String, Object> orderLogistics(Long id, boolean refresh, boolean platformShop)
    {
        Map<String, Object> order = mapper.selectOrder(id, null);
        if (order == null || (platformShop
                && !PlatformShop.merchantId(mapper).equals(longValue(order.get("merchantId")))))
        {
            throw new ServiceException("订单不存在或不属于官方店铺");
        }
        // Validate the requested order scope before any provider access.
        if (refresh) kuaidi100.refreshIfDue(id);
        Map<String, Object> result = new LinkedHashMap<>();
        Map<String, Object> summary = new LinkedHashMap<>();
        for (String key : Arrays.asList("orderId", "orderNo", "status")) summary.put(key, order.get(key));
        result.put("order", summary);
        Map<String, Object> stored = mapper.selectShipment(id);
        Map<String, Object> shipment = null;
        if (stored != null)
        {
            // Keep an explicit public-field list even if the mapper gains provider credentials later.
            shipment = new LinkedHashMap<>();
            for (String key : Arrays.asList("shipmentId", "orderId", "carrierCode", "carrierName",
                    "trackingNo", "traceJson", "traceState", "shippedAt", "lastQueriedAt",
                    "lastPushedAt", "updatedAt")) shipment.put(key, stored.get(key));
            shipment.put("traceMessage", StringUtils.isEmpty(clean(stored.get("traceMessage"), 255))
                    ? "" : "暂未取得新的运输记录，请稍后刷新");
        }
        result.put("shipment", shipment);
        return result;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> create(String resource, Map<String, Object> body)
    {
        ResourceSpec spec = spec(resource);
        if (!spec.createAllowed)
        {
            throw new ServiceException("该模块不允许直接新增记录");
        }
        validateDirectWorkflowFields(resource, body);
        if ("goods".equals(resource))
        {
            body = new HashMap<>(body);
            if(Boolean.TRUE.equals(body.get("platformShop"))) body.put("merchantId",PlatformShop.merchantId(mapper));
            Long merchantId;
            try { merchantId=Long.valueOf(required(body,"merchantId","请选择所属店铺")); } catch(NumberFormatException e) { throw new ServiceException("请选择有效店铺"); }
            if(mapper.selectMerchantOptions().stream().noneMatch(m->merchantId.equals(((Number)m.get("merchantId")).longValue())))
                throw new ServiceException("请选择已通过审核且有结算账户的店铺");
            ProductSkus.totals(body,ProductSkus.normalize(body.getOrDefault("skus",Collections.emptyList()),String.valueOf(body.getOrDefault("goodsType","normal"))));
            GoodsParameters.normalizeImages(body);
            body.put("artCategory",GoodsVarieties.select(mapper.selectMerchantTypeConfig(GoodsVarieties.KEY),body.get("artCategory"),null));
        }
        if ("auctions".equals(resource))
        {
            body = new HashMap<>(body);
            Long goodsId = Long.valueOf(required(body, "goodsId", "请选择拍卖作品"));
            Map<String, Object> goods = mapper.lockGoodsById(goodsId);
            if(Boolean.TRUE.equals(body.get("platformShop")) && (goods==null || !PlatformShop.merchantId(mapper).equals(((Number)goods.get("merchantId")).longValue())))
                throw new ServiceException("请选择官方店铺的藏品");
            if(mapper.lockActiveAuctionForGoods(goodsId)!=null) throw new ServiceException("该藏品已有拍卖场次，请勿重复发布");
            if (goods == null || StorefrontVisibility.hidden(goods) || !"approved".equals(goods.get("auditStatus")) || !"on_sale".equals(goods.get("status")))
                throw new ServiceException("请选择审核通过且在售的作品");
            if (!"auction".equals(goods.get("goodsType"))) throw new ServiceException("作品交易方式须设置为拍卖，不能同时按商城商品销售");
            if (intValue(goods.get("stock"), 0) < 1) throw new ServiceException("作品没有可用库存，不能创建拍卖");
            BigDecimal start = TradeTerms.money(body.get("startPrice"), "请填写有效起拍价");
            Map<String, Object> rules = AuctionTradeRules.createFromRequest(mapper.selectTradeRulesConfig(), body, start, goods);
            body.put("depositAmount", rules.get("depositAmount"));
            body.put("ruleSnapshot", com.alibaba.fastjson2.JSON.toJSONString(rules));
            body.put("currentPrice", start);
            try {
                java.time.LocalDateTime startTime = java.time.LocalDateTime.parse(String.valueOf(body.get("startTime")).replace(' ', 'T'));
                java.time.LocalDateTime endTime = java.time.LocalDateTime.parse(String.valueOf(body.get("endTime")).replace(' ', 'T'));
                if (startTime.isBefore(java.time.LocalDateTime.now().minusSeconds(30)) || !endTime.isAfter(startTime)) throw new IllegalArgumentException();
            } catch (RuntimeException e) { throw new ServiceException("起拍时间不能早于当前时间，结束时间须晚于起拍时间"); }
        }
        if ("content".equals(resource)) body = VideoGoodsLinks.normalize(mapper, body, Collections.emptyMap());
        validateCreate(resource, body);
        Map<String, Object> command = baseCommand(spec, null);
        command.put("fields", normalizeFields(spec, body, false));
        if ("auctions".equals(resource)) {
            // Server-owned baseline. It is not an editable field and cannot be supplied by clients.
            @SuppressWarnings("unchecked")
            List<Map<String,Object>> fields = (List<Map<String,Object>>) command.get("fields");
            Map<String,Object> baseline = new HashMap<>();
            baseline.put("name", "original_end_time");
            baseline.put("value", body.get("endTime"));
            fields.add(baseline);
        }
        if (((List<?>) command.get("fields")).isEmpty())
        {
            throw new ServiceException("没有可保存的字段");
        }
        mapper.insertAdminResource(command);
        if ("goods".equals(resource)) ProductSkus.save(mapper,((Number)command.get("generatedId")).longValue(),ProductSkus.normalize(body.getOrDefault("skus",Collections.emptyList()),String.valueOf(body.getOrDefault("goodsType","normal"))));
        return command;
    }

    @Transactional(rollbackFor = Exception.class)
    public void update(String resource, Long id, Map<String, Object> body)
    {
        if ("content".equals(resource)) {
            mapper.lockContent(id);
            Map<String,Object> submitted=get(resource,id);
            if ("article".equals(submitted.get("contentType")) && submitted.get("submitterUserId")!=null)
                throw new ServiceException("商家投稿请使用审核或驳回，修改后由商家重新提交");
        }
        if ("auctions".equals(resource) || "deposit_reviews".equals(resource) || "settlements".equals(resource)) throw new ServiceException("交易规则和资金记录不可直接修改，请使用对应业务操作");
        if ("members".equals(resource) && (body.containsKey("balance") || body.containsKey("frozenBalance")
                || body.containsKey("frozen_balance")))
        {
            throw new ServiceException("会员余额不能直接修改；请使用余额调整功能，冻结余额只能由原业务流程处理");
        }
        if("members".equals(resource) && PlatformShop.ACCOUNT_PHONE.equals(get(resource,id).get("phone")))
            throw new ServiceException("官方店铺结算账户由系统维护，请进入官方店铺管理");
        validateDirectWorkflowFields(resource, body);
        List<Map<String,Object>> editedSkus = Collections.emptyList();
        if ("goods".equals(resource))
        {
            Map<String,Object> locked=mapper.lockGoodsById(id);
            if(locked==null) throw new ServiceException("商品不存在");
            if(ProductSkus.enabled(locked) && !body.containsKey("skus")) throw new ServiceException("请使用支持多规格的商品编辑页");
            Map<String, Object> merged = new HashMap<>(get(resource, id));
            if(body.containsKey("merchantId") && !String.valueOf(merged.get("merchantId")).equals(String.valueOf(body.get("merchantId")))) throw new ServiceException("藏品所属店铺不可更改，请在目标店铺新增藏品");
            @SuppressWarnings("unchecked")
            List<Map<String,Object>> previousSkus = (List<Map<String,Object>>)merged.get("skus");
            merged.putAll(body);
            editedSkus = ProductSkus.normalize(merged.getOrDefault("skus",Collections.emptyList()), String.valueOf(merged.get("goodsType")), previousSkus);
            if (body.containsKey("skus")) ProductSkus.checkEdit(mapper,locked,body.get("version"),!editedSkus.isEmpty());
            ProductSkus.totals(merged,editedSkus);
            GoodsParameters.validate(merged);
            GoodsVarieties.select(mapper.selectMerchantTypeConfig(GoodsVarieties.KEY),merged.get("artCategory"),locked.get("artCategory"));
            TradeTerms.normalize(merged.get("tradeTerms"));
            GoodsParameters.normalizeImages(merged);
            body = new HashMap<>(body);
            body.put("images", merged.get("images"));
            body.put("coverImage", merged.get("coverImage"));
            body.put("price",merged.get("price")); body.put("stock",merged.get("stock"));
        }
        if ("content".equals(resource)) body = VideoGoodsLinks.normalize(mapper, body, get(resource, id));
        updateInternal(resource, id, body);
        if("goods".equals(resource) && body.containsKey("skus")) ProductSkus.save(mapper,id,editedSkus);
    }

    private void updateInternal(String resource, Long id, Map<String, Object> body)
    {
        if ("goods".equals(resource)) AuctionTradeRules.ensureGoodsEditable(mapper, id);
        ResourceSpec spec = spec(resource);
        Map<String, Object> current = get(resource, id);
        if ("settings".equals(resource) && "shop.bond_amount".equals(current.get("configKey"))) {
            shopFunds.changeBond(body.get("configValue"),SecurityUtils.getUsername());
            return;
        }
        if ("settings".equals(resource) && BusinessFees.CONFIG_KEY.equals(current.get("configKey"))) {
            Map<String,Object> fees = BusinessFees.configuration(body.get("configValue"));
            if (body.get("expectedFeeConfig") == null) throw new ServiceException("请重新打开费率配置后保存");
            String value=com.alibaba.fastjson2.JSON.toJSONString(fees);
            if (mapper.updateBusinessFeesConfig(id,String.valueOf(body.get("expectedFeeConfig")),value,SecurityUtils.getUsername()) != 1)
                throw new ServiceException("费率已被更新，请关闭并重新打开后核对");
            return;
        }
        if ("settings".equals(resource) && GoodsVarieties.KEY.equals(current.get("configKey"))) {
            if (body.get("configValue")==null) throw new ServiceException("请填写品种配置");
            String value=com.alibaba.fastjson2.JSON.toJSONString(GoodsVarieties.read(body.get("configValue")));
            if (body.get("expectedVarieties") == null || mapper.updateGoodsVarietiesConfig(id,String.valueOf(body.get("expectedVarieties")),value,SecurityUtils.getUsername()) != 1)
                throw new ServiceException("品种配置已变化，请重新打开后保存");
            return;
        }
        // Secret values are deliberately omitted from the detail response.  An
        // unchanged secret therefore arrives as an empty form field; never let
        // that placeholder overwrite the stored value on an unrelated save.
        if ("settings".equals(resource)
                && intValue(current.get("isSecret"), 0) == 1
                && StringUtils.isEmpty(clean(body.get("configValue"), 500)))
        {
            body = new HashMap<String, Object>(body);
            body.remove("configValue");
        }
        if ("settings".equals(resource) && body.containsKey("configValue"))
        {
            if (SiteDisplay.KEY.equals(current.get("configKey"))) {
                Object raw=body.get("configValue");
                Map<String,Object> config=SiteDisplay.read(raw);
                Map<?,?> supplied=raw instanceof Map?(Map<?,?>)raw:com.alibaba.fastjson2.JSON.parseObject(String.valueOf(raw));
                // Older name-only editors must not erase a configured banner.
                if(!supplied.containsKey("images")) config.put("images",SiteDisplay.read(current.get("configValue")).get("images"));
                body.put("configValue",com.alibaba.fastjson2.JSON.toJSONString(config));
            }
            if (MemberLevels.CONFIG_KEY.equals(current.get("configKey")))
                body.put("configValue", com.alibaba.fastjson2.JSON.toJSONString(MemberLevels.rules(body.get("configValue"))));
            validateConfigValue(current, body.get("configValue"));
        }
        Map<String, Object> command = baseCommand(spec, id);
        List<Map<String, Object>> fields = normalizeFields(spec, body, true);
        if (fields.isEmpty())
        {
            throw new ServiceException("没有可更新的字段");
        }
        command.put("fields", fields);
        if (mapper.updateAdminResource(command) == 0)
        {
            throw new ServiceException("更新失败，请刷新后重试");
        }
    }

    private static void validateConfigValue(Map<String, Object> current, Object rawValue)
    {
        if (BusinessFees.CONFIG_KEY.equals(current.get("configKey"))) BusinessFees.configuration(rawValue);
        if (OverseasFreight.CONFIG_KEY.equals(current.get("configKey"))) OverseasFreight.configuration(rawValue);
        if (MerchantTypes.KEY.equals(current.get("configKey")) || MerchantTypes.ART_KEY.equals(current.get("configKey"))) MerchantTypes.read(String.valueOf(rawValue), "[]");
        if (AuctionTradeRules.CONFIG_KEY.equals(current.get("configKey")))
        {
            Map<String, Object> config = TradeTerms.read(rawValue);
            if (!(config.get("enabled") instanceof Boolean)) throw new ServiceException("请选择新拍卖规则是否启用");
            if (Boolean.TRUE.equals(config.get("enabled"))) AuctionTradeRules.configuration(config);
        }
        String valueType = String.valueOf(current.get("valueType")).trim().toLowerCase();
        String value = clean(rawValue, 500);
        if ("number".equals(valueType))
        {
            if (!value.matches("[1-9]\\d{0,8}"))
            {
                throw new ServiceException("数字配置必须填写 1 到 999999999 的整数");
            }
        }
        else if ("boolean".equals(valueType) && !Arrays.asList("true", "false").contains(value))
        {
            throw new ServiceException("开关配置只能选择启用或停用");
        }
    }

    private void forceRemoveGoods(Long goodsId) {
        if (mapper.lockGoodsById(goodsId) == null) throw new ServiceException("商品不存在");
        Map<String,Object> auction;
        while ((auction = mapper.lockActiveAuctionForGoods(goodsId)) != null) {
            Long auctionId = ((Number) auction.get("auctionId")).longValue();
            liveStore.update("UPDATE auc_auction SET status='cancelled',version=version+1 WHERE auction_id=?",auctionId);
            liveStore.update("UPDATE live_room SET active_auction_id=NULL,version=version+1 WHERE active_auction_id=?",auctionId);
            liveStore.update("DELETE FROM live_proxy_response WHERE auction_id=?",auctionId);
            liveStore.update("UPDATE live_proxy_bid SET active=0 WHERE auction_id=? AND active=1",auctionId);
            DepositSettlement.cancelAuction(mapper,auctionId);
        }
        liveStore.update("UPDATE auc_goods SET status=IF(status='sold_out','sold_out','off_sale'),storefront_hidden=1,version=version+1 "
                + "WHERE goods_id=? AND (storefront_hidden=0 OR status NOT IN ('off_sale','sold_out'))",goodsId);
    }

    @Transactional(rollbackFor = Exception.class)
    public void remove(String resource, Long id)
    {
        ResourceSpec spec = spec(resource);
        if (!spec.deleteAllowed)
        {
            throw new ServiceException("该模块保留审计记录，不允许物理删除");
        }
        Map<String, Object> current = get(resource, id);
        if (current.get("status") != null && !Arrays.asList("draft", "rejected", "offline", "disabled").contains(String.valueOf(current.get("status"))))
        {
            throw new ServiceException("请先停用或下线后再删除");
        }
        mapper.deleteAdminResource(baseCommand(spec, id));
    }

    @Transactional(rollbackFor = Exception.class)
    public void action(String resource, Long id, Map<String, Object> body, String operator)
    {
        String action = clean(body.get("action"), 30);
        if ("content".equals(resource)) mapper.lockContent(id);
        if ("withdrawals".equals(resource)) liveStore.one("SELECT withdrawal_id FROM auc_withdrawal WHERE withdrawal_id=? FOR UPDATE",id);
        Map<String, Object> record = get(resource, id);
        if ("goods".equals(resource) && "force_remove".equals(action)) {
            forceRemoveGoods(id);
            return;
        }
        if(("goods".equals(resource)||"auctions".equals(resource)) && ("remove_display".equals(action)||"restore_display".equals(action))) {
            Long goodsId="goods".equals(resource)?id:((Number)record.get("goodsId")).longValue();
            StorefrontVisibility.change(mapper,goodsId,null,"remove_display".equals(action));
            return;
        }

        if("members".equals(resource) && PlatformShop.ACCOUNT_PHONE.equals(record.get("phone")))
            throw new ServiceException("官方店铺结算账户不支持会员操作，请进入官方店铺管理");
        if (("password_requests".equals(resource) || "feedback".equals(resource)) && "reset_password".equals(action))
        {
            if (!"password_reset".equals(record.get("feedbackType"))) throw new ServiceException("不是密码找回申请");
            Map<String,Object> command=new HashMap<>(body);
            command.put("requestId", id);
            resetMemberPassword(Long.valueOf(record.get("userId").toString()), command, operator);
            return;
        }
        if ("password_requests".equals(resource)) { unsupported(); return; }
        if ("members".equals(resource))
        {
            if ("adjust_balance".equals(action))
            {
                adjustMemberBalance(id, body, operator);
                return;
            }
            if ("reset_password".equals(action))
            {
                Map<String,Object> command=new HashMap<>(body);
                command.remove("requestId");
                resetMemberPassword(id, command, operator);
                return;
            }
            unsupported();
        }
        if ("deposit_reviews".equals(resource))
        {
            DepositSettlement.resolve(mapper, record, action, clean(body.get("reason"), 500), operator);
            return;
        }
        if ("merchants".equals(resource))
        {
            if (Arrays.asList("closing","closed").contains(mapper.lockTradingMerchant(id)))
                throw new ServiceException("退店中的店铺或已退店店铺不能变更审核状态");
            if ("approve".equals(action))
            {
                updateInternal(resource, id, fields("status", "approved", "rejectReason", null));
                if ("artist".equals(String.valueOf(record.get("merchantType")))
                        && mapper.selectFirstArtistByMerchant(id) == null)
                {
                    Map<String, Object> artist = new HashMap<String, Object>();
                    artist.put("merchantId", id);
                    artist.put("name", record.get("name"));
                    artist.put("avatar", record.get("logo"));
                    artist.put("coverImage", record.get("coverImage"));
                    artist.put("artistType", record.get("artistType") == null ? "artist" : record.get("artistType"));
                    artist.put("title", null);
                    artist.put("introduction", record.get("introduction"));
                    artist.put("videoUrl", record.get("videoUrl"));
                    mapper.insertSellerArtist(artist);
                }
            }
            else if ("reject".equals(action))
            {
                updateInternal(resource, id, fields("status", "rejected", "rejectReason", required(body, "reason", "请输入驳回原因")));
            }
            else if ("disable".equals(action))
            {
                updateInternal(resource, id, fields("status", "disabled"));
            }
            else
            {
                unsupported();
            }
            return;
        }
        if ("goods".equals(resource))
        {
            if("convert_auction".equals(action)) {
                AuctionTradeRules.ensureGoodsEditable(mapper,id);
                if(mapper.convertGoodsToAuction(id,((Number)record.get("merchantId")).longValue())!=1)
                    throw new ServiceException("仅有库存的商城藏品可转为拍卖");
                return;
            }
            if ("approve".equals(action) || "online".equals(action)) {
                if (!"approved".equals(mapper.lockTradingMerchant(((Number)record.get("merchantId")).longValue())))
                    throw new ServiceException("店铺已停止交易");
                GoodsParameters.validate(record); TradeTerms.normalize(record.get("tradeTerms")); GoodsParameters.normalizeImages(new HashMap<>(record));
            }
            if ("approve".equals(action))
            {
                updateInternal(resource, id, fields("auditStatus", "approved", "status", "on_sale", "rejectReason", null));
            }
            else if ("reject".equals(action))
            {
                updateInternal(resource, id, fields("auditStatus", "rejected", "status", "draft", "rejectReason", required(body, "reason", "请输入驳回原因")));
            }
            else if ("offline".equals(action) || "online".equals(action))
            {
                updateInternal(resource, id, fields("status", "online".equals(action) ? "on_sale" : "off_sale"));
            }
            else
            {
                unsupported();
            }
            return;
        }
        if ("orders".equals(resource))
        {
            record = mapper.lockOrder(id, longValue(record.get("userId")));
            if (record == null) throw new ServiceException("订单不存在");
            if (com.ruoyi.auction.live.LiveCommerce.liveOrder(record.get("orderType"))) throw new ServiceException("直播服务无需物流发货，请在直播与鉴宝管理中处理");
            paypalGuard.requireFulfillmentAllowed(id);
            if (!"ship".equals(action) || !Arrays.asList("paid", "pending_shipment").contains(String.valueOf(record.get("status"))))
            {
                throw new ServiceException("当前订单不能发货");
            }
            Map<String, Object> shipment = ShipmentCarriers.shipment(body);
            shipment.put("orderId", id);
            mapper.insertShipment(shipment);
            int changed = mapper.updateOrderStatus(id, String.valueOf(record.get("status")), "shipped", "shipped_at", intValue(record.get("version"), 0));
            if (changed == 0)
            {
                throw new ServiceException("订单状态已变化，请刷新");
            }
            return;
        }
        if ("withdrawals".equals(resource))
        {
            String current = String.valueOf(record.get("status"));
            Long userId = longValue(record.get("userId"));
            BigDecimal amount = new BigDecimal(String.valueOf(record.get("amount")));
            if ("approve".equals(action) && "pending".equals(current))
            {
                updateInternal(resource, id, fields("status", "approved", "reviewedBy", operator, "reviewedAt", new java.util.Date()));
            }
            else if ("pay".equals(action) && "approved".equals(current))
            {
                if (!new com.ruoyi.auction.live.LiveIncome(liveStore).finish(id,true) && !shopFunds.finish(id,true) && mapper.deductFrozenBalance(userId, amount) == 0)
                {
                    throw new ServiceException("冻结余额不足，无法完成打款");
                }
                updateInternal(resource, id, fields("status", "paid", "reviewedBy", operator, "reviewedAt", new java.util.Date()));
            }
            else if ("reject".equals(action) && Arrays.asList("pending", "approved").contains(current))
            {
                if(new com.ruoyi.auction.live.LiveIncome(liveStore).finish(id,false)||shopFunds.finish(id,false)) {
                    updateInternal(resource,id,fields("status","rejected","rejectReason",required(body,"reason","请输入驳回原因"),"reviewedBy",operator,"reviewedAt",new java.util.Date()));
                    return;
                }
                if (mapper.releaseFrozenBalance(userId, amount) == 0)
                {
                    throw new ServiceException("冻结余额不足，无法退回");
                }
                Map<String, Object> user = mapper.selectUserById(userId);
                if (user == null || user.get("balance") == null)
                {
                    throw new ServiceException("会员余额数据异常");
                }
                mapper.insertWalletTx(walletTx(userId, "withdrawal_release", "unfreeze", amount,
                        new BigDecimal(String.valueOf(user.get("balance"))), "withdrawal", id,
                        "提现驳回退回 " + String.valueOf(record.get("withdrawalNo"))));
                updateInternal(resource, id, fields("status", "rejected", "rejectReason", required(body, "reason", "请输入驳回原因"), "reviewedBy", operator, "reviewedAt", new java.util.Date()));
            }
            else
            {
                throw new ServiceException("当前提现状态不支持该操作");
            }
            return;
        }
        if ("posts".equals(resource))
        {
            if ("publish".equals(action))
            {
                updateInternal(resource, id, fields("status", "published", "rejectReason", null));
            }
            else if ("reject".equals(action))
            {
                updateInternal(resource, id, fields("status", "rejected", "rejectReason", required(body, "reason", "请输入驳回原因")));
            }
            else if ("hide".equals(action))
            {
                updateInternal(resource, id, fields("status", "hidden"));
            }
            else
            {
                unsupported();
            }
            return;
        }
        if ("content".equals(resource))
        {
            String current = String.valueOf(record.get("status"));
            if ("article".equals(record.get("contentType")) && record.get("submitterUserId")!=null)
                MerchantArticles.requireVersion(record,body.get("expectedSubmissionVersion"));
            if ("publish".equals(action) && Arrays.asList("draft", "pending", "rejected", "offline").contains(current))
            {
                if (StringUtils.isEmpty(clean(record.get("title"), 150)))
                {
                    throw new ServiceException("内容标题不能为空");
                }
                if ("video".equals(String.valueOf(record.get("contentType"))))
                {
                    if (StringUtils.isEmpty(clean(record.get("coverImage"), 500)))
                    {
                        throw new ServiceException("视频缺少封面图，不能审核发布");
                    }
                    if (StringUtils.isEmpty(clean(record.get("videoUrl"), 500)))
                    {
                        throw new ServiceException("视频缺少可播放文件，不能审核发布");
                    }
                }
                updateInternal(resource, id, fields("status", "published", "publishedAt", new java.util.Date(), "rejectReason", null));
            }
            else if ("reject".equals(action) && Arrays.asList("draft", "pending").contains(current))
            {
                updateInternal(resource, id, fields("status", "rejected", "rejectReason", required(body, "reason", "请输入驳回原因")));
            }
            else if ("offline".equals(action) && "published".equals(current))
            {
                updateInternal(resource, id, fields("status", "offline"));
            }
            else
            {
                throw new ServiceException("当前内容状态不支持该操作");
            }
            return;
        }
        if ("feedback".equals(resource))
        {
            if (!"reply".equals(action))
            {
                unsupported();
            }
            updateInternal(resource, id, fields("status", "resolved", "reply", required(body, "reply", "请输入回复内容"), "repliedAt", new java.util.Date()));
            return;
        }
        if ("auctions".equals(resource))
        {
            if ("restart".equals(action))
            {
                restartCancelledAuction(id, body);
            }
            else if ("start".equals(action) && "preview".equals(record.get("status")))
            {
                // A live lot starts only in its room, where the countdown, extension and room push apply.
                if (com.ruoyi.auction.live.LiveAuctionGuard.isLive(mapper.lockAuctionById(id)))
                {
                    throw new ServiceException("直播拍品须由主播在直播间开拍");
                }
                updateInternal(resource, id, fields("status", "running"));
            }
            else if ("cancel".equals(action) && Arrays.asList("preview", "running").contains(String.valueOf(record.get("status"))))
            {
                Map<String, Object> locked = mapper.lockAuctionById(id);
                if (locked == null || !Arrays.asList("preview", "running").contains(String.valueOf(locked.get("status")))) throw new ServiceException("拍卖状态已变化，请刷新");
                updateInternal(resource, id, fields("status", "cancelled"));
                DepositSettlement.cancelAuction(mapper, id);
            }
            else
            {
                throw new ServiceException("当前拍卖状态不支持该操作");
            }
            return;
        }
        throw new ServiceException("该模块没有可执行的业务动作");
    }

    private void restartCancelledAuction(Long id, Map<String, Object> body)
    {
        Map<String, Object> auction = mapper.lockAuctionById(id);
        if (auction == null || !"cancelled".equals(auction.get("status"))
                || intValue(body.get("expectedVersion"), -1) != intValue(auction.get("version"), 0))
            throw new ServiceException("场次状态已变化，请刷新后查看");
        if (com.ruoyi.auction.live.LiveAuctionGuard.isLive(auction))
            throw new ServiceException("直播间专属拍品请在直播间管理中处理");
        java.time.LocalDateTime start;
        java.time.LocalDateTime end;
        try {
            start = java.time.LocalDateTime.parse(required(body, "startTime", "请选择开始时间").replace(' ', 'T'));
            end = java.time.LocalDateTime.parse(required(body, "endTime", "请选择结束时间").replace(' ', 'T'));
        } catch (java.time.format.DateTimeParseException e) {
            throw new ServiceException("请填写有效的起止时间");
        }
        if (!start.isAfter(java.time.LocalDateTime.now()) || !end.isAfter(start))
            throw new ServiceException("请选择将来的开始时间，结束时间须晚于开始时间");
        if (mapper.restartCancelledAuction(id, start, end) != 1)
            throw new ServiceException("仅可重启在售且有库存的普通拍品，场次须无出价、保证金、委托或订单记录");
    }

    private void adjustMemberBalance(Long userId, Map<String, Object> body, String operator)
    {
        String direction = clean(body.get("direction"), 10);
        if (!Arrays.asList("credit", "debit").contains(direction))
        {
            throw new ServiceException("请选择增加余额或扣减余额");
        }
        String rawAmount = clean(body.get("amount"), 30);
        if (StringUtils.isEmpty(rawAmount) || !rawAmount.matches("\\d{1,12}(\\.\\d{1,2})?"))
        {
            throw new ServiceException("调整金额须为大于0且最多两位小数的金额");
        }
        BigDecimal amount = new BigDecimal(rawAmount).setScale(2);
        if (amount.signum() <= 0 || amount.compareTo(MAX_ACCOUNT_BALANCE) > 0)
        {
            throw new ServiceException("调整金额须在0.01至999999999999.99元之间");
        }
        String reason = clean(body.get("reason"), 255);
        if (StringUtils.isEmpty(reason) || reason.length() < 4)
        {
            throw new ServiceException("请填写至少4个字的余额调整原因");
        }
        String administrator = clean(operator, 64);
        if (StringUtils.isEmpty(administrator))
        {
            throw new ServiceException("无法识别操作管理员，请重新登录");
        }

        Map<String, Object> user = mapper.lockUserBalanceById(userId);
        if (user == null || user.get("balance") == null || user.get("version") == null)
        {
            throw new ServiceException("会员余额数据异常");
        }
        // A locked server-side version alone does not prevent a replay from applying twice.
        // Bind the operation to the account snapshot the administrator confirmed.
        String expectedVersion = clean(body.get("expectedVersion"), 12);
        if (expectedVersion == null || !expectedVersion.matches("\\d{1,10}")
                || !expectedVersion.equals(String.valueOf(user.get("version"))))
        {
            throw new ServiceException("会员余额已变化或操作已提交，请重新打开余额调整后核对");
        }
        BigDecimal balanceBefore = new BigDecimal(String.valueOf(user.get("balance"))).setScale(2);
        BigDecimal balanceAfter = "credit".equals(direction)
                ? balanceBefore.add(amount) : balanceBefore.subtract(amount);
        if (balanceAfter.signum() < 0)
        {
            throw new ServiceException("可用余额不足，不能扣减至负数");
        }
        if (balanceAfter.compareTo(MAX_ACCOUNT_BALANCE) > 0)
        {
            throw new ServiceException("调整后余额超过账户允许上限");
        }
        if (mapper.adjustUserBalance(userId, balanceBefore, balanceAfter, intValue(user.get("version"), -1)) != 1)
        {
            throw new ServiceException("会员余额已变化，请刷新后重试");
        }

        Map<String, Object> adjustment = new HashMap<String, Object>();
        adjustment.put("adjustmentNo", businessNo("BA"));
        adjustment.put("userId", userId);
        adjustment.put("direction", direction);
        adjustment.put("amount", amount);
        adjustment.put("balanceBefore", balanceBefore);
        adjustment.put("balanceAfter", balanceAfter);
        adjustment.put("reason", reason);
        adjustment.put("operator", administrator);
        if (mapper.insertBalanceAdjustment(adjustment) != 1 || adjustment.get("adjustmentId") == null)
        {
            throw new ServiceException("余额调整审计记录写入失败");
        }

        String type = "credit".equals(direction) ? "admin_credit" : "admin_debit";
        String walletDirection = "credit".equals(direction) ? "income" : "expense";
        String remark = ("credit".equals(direction) ? "后台余额增加：" : "后台余额扣减：") + reason;
        if (mapper.insertWalletTx(walletTx(userId, type, walletDirection, amount, balanceAfter,
                "balance_adjustment", longValue(adjustment.get("adjustmentId")), remark)) != 1)
        {
            throw new ServiceException("会员资金流水写入失败");
        }
    }

    private void resetMemberPassword(Long userId, Map<String, Object> body, String operator)
    {
        String password = required(body, "newPassword", "请输入新密码");
        if (password.length() < 8 || password.length() > 64)
        {
            throw new ServiceException("新密码长度须为8至64位");
        }
        if (!password.equals(String.valueOf(body.get("confirmPassword"))))
        {
            throw new ServiceException("两次输入的新密码不一致");
        }
        String reason = clean(body.get("reason"), 255);
        if (StringUtils.isEmpty(reason) || reason.length() < 4)
        {
            throw new ServiceException("请填写至少4个字的核验依据");
        }
        if (StringUtils.isEmpty(clean(operator, 64)))
        {
            throw new ServiceException("无法识别操作管理员，请重新登录");
        }
        Map<String, Object> user = mapper.lockUserBalanceById(userId);
        if (user == null || user.get("version") == null)
        {
            throw new ServiceException("会员不存在或数据异常");
        }
        if (body.get("expectedVersion") == null || intValue(body.get("expectedVersion"), -1) != intValue(user.get("version"), -2))
            throw new ServiceException("会员资料已变化，请关闭并重新打开重置窗口");
        if (body.get("requestId") != null)
        {
            Map<String,Object> request=mapper.lockPasswordRequest(Long.valueOf(body.get("requestId").toString()));
            if (request == null || !userId.toString().equals(String.valueOf(request.get("userId"))) || !"pending".equals(request.get("status")))
                throw new ServiceException("该找回申请已处理，请刷新列表");
        }
        if (mapper.resetUserPassword(userId, SecurityUtils.encryptPassword(password),
                intValue(user.get("version"), -1)) != 1)
        {
            throw new ServiceException("会员资料已变化，请刷新后重试");
        }
        mapper.deleteUserTokens(userId);
        Map<String,Object> audit=new HashMap<>();
        audit.put("userId",userId); audit.put("requestId",body.get("requestId"));
        audit.put("operator",operator); audit.put("reason",reason);
        if (mapper.insertPasswordResetAudit(audit) != 1) throw new ServiceException("密码重置审计记录写入失败");
        mapper.completePasswordRequests(userId);
    }

    private static Map<String, ResourceSpec> buildResources()
    {
        Map<String, ResourceSpec> map = new LinkedHashMap<String, ResourceSpec>();
        map.put("members", new ResourceSpec("会员", "auc_user", "user_id",
            "user_id AS id,user_id AS userId,phone,nickname,avatar,real_name AS realName,gender,balance,frozen_balance AS frozenBalance,status,version,last_login_at AS lastLoginAt,created_at AS createdAt,updated_at AS updatedAt",
            "created_at DESC", cols("user_id", "phone", "nickname", "real_name"), "status", null,
            editable("nickname", "real_name", "gender", "status"), false, false,
            columns(col("userId", "ID", "number"), col("phone", "手机号", "text"), col("nickname", "昵称", "text"), col("memberLevel", "会员星级", "stars"), col("publishedCount", "发布藏品数", "number"), col("soldCount", "卖出件数", "number"), col("gender", "性别", "gender"), col("balance", "余额", "money"), col("frozenBalance", "冻结", "money"), col("status", "状态", "status"), col("createdAt", "注册时间", "datetime"))));
        map.put("merchants", new ResourceSpec("商家", "auc_merchant", "merchant_id",
            "merchant_id AS id,merchant_id AS merchantId,user_id AS userId,merchant_type AS merchantType,artist_type AS artistType,name,logo,cover_image AS coverImage,video_url AS videoUrl,contact_name AS contactName,contact_phone AS contactPhone,region,license_no AS licenseNo,license_images AS licenseImages,introduction,commission_rate AS commissionRate,status,reject_reason AS rejectReason,created_at AS createdAt,updated_at AS updatedAt",
            "created_at DESC", cols("name", "contact_name", "contact_phone", "region"), "status", "merchant_type",
            editable("merchant_type", "artist_type", "name", "logo", "cover_image", "video_url", "contact_name", "contact_phone", "region", "license_no", "license_images", "introduction", "status", "reject_reason"), true, false,
            columns(col("merchantId", "ID", "number"), col("name", "名称", "text"), col("merchantType", "类型", "type"), col("contactName", "联系人", "text"), col("contactPhone", "电话", "text"), col("commissionRate", "佣金率", "percent"), col("status", "审核状态", "status"), col("createdAt", "申请时间", "datetime"))));
        map.put("artists", new ResourceSpec("艺术家", "auc_artist", "artist_id",
            "artist_id AS id,artist_id AS artistId,merchant_id AS merchantId,name,avatar,cover_image AS coverImage,artist_type AS artistType,title,introduction,video_url AS videoUrl,(SELECT COUNT(*) FROM auc_follow af WHERE af.target_type='artist' AND af.target_id=auc_artist.artist_id) AS followerCount,sold_count AS soldCount,status,created_at AS createdAt,updated_at AS updatedAt",
            "created_at DESC", cols("name", "title", "artist_type"), "status", "artist_type",
            editable("merchant_id", "name", "avatar", "cover_image", "artist_type", "title", "introduction", "video_url", "status"), true, true,
            columns(col("artistId", "ID", "number"), col("name", "姓名", "text"), col("artistType", "门类", "type"), col("title", "头衔", "text"), col("followerCount", "粉丝", "number"), col("soldCount", "成交", "number"), col("status", "状态", "status"))));
        map.put("categories", new ResourceSpec("分类", "auc_category", "category_id",
            "category_id AS id,category_id AS categoryId,parent_id AS parentId,category_type AS categoryType,name,image,sort_no AS sortNo,status,created_at AS createdAt",
            "category_type ASC,sort_no ASC", cols("name"), "status", "category_type",
            editable("parent_id", "category_type", "name", "image", "sort_no", "status"), true, true,
            columns(col("categoryId", "ID", "number"), col("categoryType", "维度", "type"), col("name", "名称", "text"), col("sortNo", "排序", "number"), col("status", "状态", "status"))));
        map.put("goods", new ResourceSpec("作品", "auc_goods", "goods_id",
            "goods_id AS id,goods_id AS goodsId,has_skus AS hasSkus,storefront_hidden AS storefrontHidden,merchant_id AS merchantId,artist_id AS artistId,category_id AS categoryId,title,subtitle,cover_image AS image,cover_image AS coverImage,images,video_url AS videoUrl,description,detail_images AS detailImages,material,size_text AS sizeText,CAST(weight_grams AS CHAR) AS weightGrams,distribution_rate AS distributionRate,art_category AS artCategory,trade_terms AS tradeTerms,scene_text AS sceneText,subject_text AS subjectText,price,market_price AS marketPrice,stock,sales,goods_type AS goodsType,status,audit_status AS auditStatus,reject_reason AS rejectReason,version,created_at AS createdAt,updated_at AS updatedAt",
            "created_at DESC", cols("title", "subtitle"), "status", "goods_type",
            editable("merchant_id", "artist_id", "category_id", "title", "subtitle", "cover_image", "images", "video_url", "description", "detail_images", "material", "size_text", "weight_grams", "distribution_rate", "art_category", "trade_terms", "scene_text", "subject_text", "price", "market_price", "stock", "goods_type", "status", "audit_status", "reject_reason"), true, false,
            columns(col("goodsId", "ID", "number"), col("title", "作品", "text"), col("goodsType", "交易方式", "type"), col("price", "售价", "money"), col("stock", "库存", "number"), col("sales", "销量", "number"), col("auditStatus", "审核", "status"), col("status", "销售状态", "status"))));
        map.put("auctions", new ResourceSpec("竞拍", "auc_auction", "auction_id",
            "auction_id AS id,auction_id AS auctionId,goods_id AS goodsId,(SELECT storefront_hidden FROM auc_goods g WHERE g.goods_id=auc_auction.goods_id) AS storefrontHidden,(SELECT title FROM auc_goods g WHERE g.goods_id=auc_auction.goods_id) AS goodsTitle,(SELECT cover_image FROM auc_goods g WHERE g.goods_id=auc_auction.goods_id) AS image,start_price AS startPrice,current_price AS currentPrice,bid_increment AS bidIncrement,deposit_amount AS depositAmount,deposit_ratio AS depositRatio,rule_snapshot AS ruleSnapshot,start_time AS startTime,end_time AS endTime,status,winner_user_id AS winnerUserId,bid_count AS bidCount,version,created_at AS createdAt,updated_at AS updatedAt",
            "created_at DESC", cols("auction_id", "goods_id"), "status", null,
            editable("goods_id", "start_price", "current_price", "bid_increment", "deposit_amount", "deposit_ratio", "rule_snapshot", "start_time", "end_time", "status"), true, false,
            columns(col("auctionId", "场次", "number"), col("image", "拍品", "image"), col("goodsTitle", "藏品名称", "text"), col("currentPrice", "当前价", "money"), col("depositAmount", "保证金", "money"), col("bidCount", "出价", "number"), col("startTime", "开始", "datetime"), col("endTime", "结束", "datetime"), col("status", "状态", "status"))));
        map.put("orders", new ResourceSpec("订单", "auc_order", "order_id",
            "order_id AS id,order_id AS orderId,order_no AS orderNo,user_id AS userId,merchant_id AS merchantId,auction_id AS auctionId,order_type AS orderType,status,goods_amount AS goodsAmount,freight_amount AS freightAmount,discount_amount AS discountAmount,pay_amount AS payAmount,auction_rules AS auctionRules,payment_deadline AS paymentDeadline,buyer_remark AS buyerRemark,version,paid_at AS paidAt,shipped_at AS shippedAt,received_at AS receivedAt,created_at AS createdAt,updated_at AS updatedAt",
            "created_at DESC", cols("order_no"), "status", "order_type",
            editable("buyer_remark"), false, false,
            columns(col("orderNo", "订单号", "text"), col("orderType", "类型", "type"), col("payAmount", "支付金额", "money"), col("status", "状态", "status"), col("paidAt", "支付时间", "datetime"), col("createdAt", "下单时间", "datetime"))));
        map.put("withdrawals", new ResourceSpec("提现", "auc_withdrawal", "withdrawal_id",
            "withdrawal_id AS id,withdrawal_id AS withdrawalId,withdrawal_no AS withdrawalNo,user_id AS userId,CASE WHEN EXISTS(SELECT 1 FROM live_income_withdrawal liw WHERE liw.withdrawal_id=auc_withdrawal.withdrawal_id) THEN '直播服务净收入' WHEN EXISTS(SELECT 1 FROM auc_shop_fund_withdrawal sw WHERE sw.withdrawal_id=auc_withdrawal.withdrawal_id) THEN '店铺货款' ELSE '账户余额' END AS fundSourceLabel,amount,fee_rate AS feeRate,fee_amount AS feeAmount,COALESCE(net_amount,amount) AS netAmount,account_name AS accountName,bank_name AS bankName,bank_account_masked AS bankAccountMasked,status,reject_reason AS rejectReason,reviewed_by AS reviewedBy,reviewed_at AS reviewedAt,created_at AS createdAt,updated_at AS updatedAt",
            "created_at DESC", cols("withdrawal_no", "account_name", "bank_name"), "status", null,
            editable("status", "reject_reason", "reviewed_by", "reviewed_at"), false, false,
            columns(col("withdrawalNo", "申请单号", "text"), col("fundSourceLabel", "资金来源", "text"), col("accountName", "账户名", "text"), col("bankName", "银行", "text"), col("bankAccountMasked", "账号", "text"), col("amount", "申请金额", "money"), col("feeAmount", "手续费", "money"), col("netAmount", "应打款金额", "money"), col("status", "状态", "status"), col("createdAt", "申请时间", "datetime"))));
        map.put("content", new ResourceSpec("内容", "auc_content", "content_id",
            "content_id AS id,content_id AS contentId,submitter_user_id AS submitterUserId,submission_version AS submissionVersion,content_type AS contentType,title,cover_image AS coverImage,cover_image AS image,gallery_images AS galleryImages,summary,content,author,video_url AS videoUrl,related_goods_id AS relatedGoodsId,location,start_time AS startTime,end_time AS endTime,view_count AS viewCount,sort_no AS sortNo,status,reject_reason AS rejectReason,published_at AS publishedAt,created_at AS createdAt,updated_at AS updatedAt",
            "sort_no ASC,created_at DESC", cols("title", "author", "summary"), "status", "content_type",
            editable("content_type", "title", "cover_image", "gallery_images", "summary", "content", "author", "video_url", "related_goods_id", "location", "start_time", "end_time", "sort_no", "status", "reject_reason", "published_at"), true, true,
            columns(col("contentId", "ID", "number"), col("contentType", "类型", "type"), col("image", "封面", "image"), col("title", "标题", "text"), col("author", "作者", "text"), col("videoUrl", "视频", "video"), col("viewCount", "浏览", "number"), col("status", "状态", "status"), col("publishedAt", "发布时间", "datetime"))));
        map.put("posts", new ResourceSpec("动态", "auc_post", "post_id",
            "post_id AS id,post_id AS postId,user_id AS userId,content,images,video_url AS videoUrl,related_goods_id AS relatedGoodsId,"
                + "(SELECT g.title FROM auc_goods g WHERE g.goods_id=auc_post.related_goods_id LIMIT 1) AS relatedGoodsTitle,"
                + "(SELECT g.cover_image FROM auc_goods g WHERE g.goods_id=auc_post.related_goods_id LIMIT 1) AS relatedGoodsImage,"
                + "(SELECT g.price FROM auc_goods g WHERE g.goods_id=auc_post.related_goods_id LIMIT 1) AS relatedGoodsPrice,"
                + "(SELECT g.status FROM auc_goods g WHERE g.goods_id=auc_post.related_goods_id LIMIT 1) AS relatedGoodsStatus,"
                + "like_count AS likeCount,comment_count AS commentCount,status,reject_reason AS rejectReason,created_at AS createdAt,updated_at AS updatedAt",
            "created_at DESC", cols("content"), "status", null,
            editable("status", "reject_reason"), false, false,
            columns(col("postId", "ID", "number"), col("userId", "会员", "number"), col("content", "内容", "text"), col("videoUrl", "视频", "video"), col("likeCount", "点赞", "number"), col("commentCount", "评论", "number"), col("status", "审核", "status"), col("createdAt", "发布时间", "datetime"))));
        map.put("feedback", new ResourceSpec("反馈", "auc_feedback", "feedback_id",
            "feedback_id AS id,feedback_id AS feedbackId,user_id AS userId,feedback_type AS feedbackType,content,contact,reply,status,replied_at AS repliedAt,created_at AS createdAt,updated_at AS updatedAt",
            "created_at DESC", cols("content", "contact"), "status", "feedback_type",
            editable("reply", "status", "replied_at"), false, false,
            columns(col("feedbackId", "ID", "number"), col("feedbackType", "类型", "type"), col("content", "反馈内容", "text"), col("contact", "联系方式", "text"), col("status", "状态", "status"), col("createdAt", "提交时间", "datetime"))));
        map.put("password_requests", new ResourceSpec("密码找回申请", "auc_feedback", "feedback_id",
            "feedback_id AS id,feedback_id AS feedbackId,user_id AS userId,feedback_type AS feedbackType,content,contact,reply,status,replied_at AS repliedAt,created_at AS createdAt",
            "CASE WHEN status='pending' THEN 0 ELSE 1 END,created_at DESC", cols("user_id","content","contact"), "status", "feedback_type",
            editable(), false, false,
            columns(col("feedbackId","申请 ID","number"),col("userId","会员 ID","number"),col("contact","手机号","text"),col("content","身份说明","text"),col("status","处理状态","status"),col("createdAt","提交时间","datetime"))));
        map.put("settings", new ResourceSpec("配置", "auc_app_config", "config_id",
            "config_id AS id,config_id AS configId,config_key AS configKey,CASE WHEN is_secret=1 THEN '••••••••' ELSE config_value END AS configValue,value_type AS valueType,description,is_secret AS isSecret,updated_by AS updatedBy,updated_at AS updatedAt",
            "config_key ASC", cols("config_key", "description"), null, "value_type",
            editable("config_value", "description"), false, false,
            columns(col("configKey", "配置键", "text"), col("configValue", "配置值", "text"), col("valueType", "类型", "type"), col("description", "说明", "text"), col("updatedAt", "更新时间", "datetime"))));
        map.put("deposit_reviews", new ResourceSpec("保证金核验", "auc_deposit", "deposit_id",
            "deposit_id AS id,deposit_id AS depositId,auction_id AS auctionId,user_id AS userId,amount,status,accepted_rules AS acceptedRules,review_reason AS reviewReason,forfeited_amount AS forfeitedAmount,reviewed_by AS reviewedBy,reviewed_at AS reviewedAt,created_at AS createdAt",
            "updated_at DESC", cols("deposit_id", "auction_id", "user_id"), "status", null, editable(), false, false,
            columns(col("depositId", "ID", "number"), col("auctionId", "场次", "number"), col("userId", "会员", "number"), col("amount", "保证金", "money"), col("forfeitedAmount", "已扣罚", "money"), col("status", "状态", "status"), col("reviewReason", "核验说明", "text"))));
        map.put("settlements", new ResourceSpec("商家结算", "auc_order_settlement", "order_id",
            "order_id AS id,order_id AS orderId,order_no AS orderNo,merchant_id AS merchantId,seller_user_id AS sellerUserId,order_type AS orderType,gross_amount AS grossAmount,freight_amount AS freightAmount,commission_base AS commissionBase,commission_rate AS commissionRate,commission_amount AS commissionAmount,net_amount AS netAmount,(SELECT f.host_amount FROM auc_shop_fund_order f WHERE f.order_id=auc_order_settlement.order_id) AS hostShare,(SELECT net_amount-f.host_amount FROM auc_shop_fund_order f WHERE f.order_id=auc_order_settlement.order_id) AS storeShare,status,created_at AS createdAt,settled_at AS settledAt",
            "created_at DESC,order_id DESC", cols("order_no", "merchant_id", "seller_user_id"), "status", "order_type", editable(), false, false,
            columns(col("orderNo", "订单号", "text"), col("merchantId", "商家 ID", "number"), col("sellerUserId", "收款会员", "number"), col("orderType", "订单类型", "type"), col("grossAmount", "应结货款", "money"), col("commissionAmount", "佣金", "money"), col("netAmount", "扣佣后合计", "money"), col("hostShare", "代播提成", "money"), col("storeShare", "店铺所得", "money"), col("status", "结算状态", "status"), col("settledAt", "入账时间", "datetime"))));
        return Collections.unmodifiableMap(map);
    }

    private static ResourceSpec spec(String resource)
    {
        ResourceSpec spec = RESOURCES.get(resource);
        if (spec == null)
        {
            throw new ServiceException("不支持的管理模块");
        }
        return spec;
    }

    private static Map<String, Object> baseCommand(ResourceSpec spec, Long id)
    {
        Map<String, Object> command = new HashMap<String, Object>();
        command.put("table", spec.table);
        command.put("pk", spec.pk);
        command.put("columns", spec.columns);
        command.put("id", id);
        return command;
    }

    /**
     * 审核、上下架、物流、提现与发布状态只能由 action 接口改变。否则普通编辑接口
     * 会绕过状态机，导致未审核内容直接在用户端可见。
     */
    private static void validateDirectWorkflowFields(String resource, Map<String, Object> body)
    {
        Set<String> protectedFields = new LinkedHashSet<String>();
        if ("merchants".equals(resource)) protectedFields.addAll(Arrays.asList("status", "rejectReason"));
        if ("goods".equals(resource)) protectedFields.addAll(Arrays.asList("status", "auditStatus", "rejectReason"));
        if ("auctions".equals(resource)) protectedFields.add("status");
        if ("withdrawals".equals(resource)) protectedFields.addAll(Arrays.asList("status", "rejectReason", "reviewedBy", "reviewedAt"));
        if ("posts".equals(resource)) protectedFields.addAll(Arrays.asList("status", "rejectReason"));
        if ("content".equals(resource)) protectedFields.addAll(Arrays.asList("status", "rejectReason", "publishedAt"));
        if ("feedback".equals(resource)) protectedFields.addAll(Arrays.asList("status", "reply"));
        for (String field : protectedFields)
        {
            if (body.containsKey(field))
            {
                throw new ServiceException("请通过业务操作更新" + fieldLabel(field));
            }
        }
    }

    private static void validateCreate(String resource, Map<String, Object> body)
    {
        if ("merchants".equals(resource)) required(body, "name", "请输入商家名称");
        if ("artists".equals(resource)) required(body, "name", "请输入艺术家姓名");
        if ("categories".equals(resource)) required(body, "name", "请输入分类名称");
        if ("goods".equals(resource))
        {
            positiveId(body, "merchantId", "所属商家必须大于 0");
            required(body, "title", "请输入作品名称");
            required(body, "coverImage", "请上传作品封面图");
            positiveDecimal(body, "price", "售价必须大于 0");
            GoodsParameters.validate(body);
            TradeTerms.normalize(body.get("tradeTerms"));
        }
        if ("auctions".equals(resource))
        {
            positiveId(body, "goodsId", "拍卖作品必须大于 0");
            positiveDecimal(body, "startPrice", "起拍价必须大于 0");
            positiveDecimal(body, "currentPrice", "当前价必须大于 0");
            positiveDecimal(body, "bidIncrement", "加价幅度必须大于 0");
            required(body, "depositAmount", "请输入保证金");
            required(body, "startTime", "请选择起拍时间");
            required(body, "endTime", "请选择结束时间");
        }
        if ("content".equals(resource))
        {
            String type = required(body, "contentType", "请选择内容类型");
            if (!Arrays.asList("article", "exhibition", "video", "banner", "notice", "qualification").contains(type))
            {
                throw new ServiceException("内容类型不正确");
            }
            required(body, "title", "请输入内容标题");
        }
    }

    private static void positiveDecimal(Map<String, Object> body, String key, String message)
    {
        try
        {
            if (new BigDecimal(required(body, key, message)).signum() <= 0)
            {
                throw new ServiceException(message);
            }
        }
        catch (NumberFormatException e)
        {
            throw new ServiceException(message);
        }
    }

    private static void positiveId(Map<String, Object> body, String key, String message)
    {
        try
        {
            if (Long.parseLong(required(body, key, message)) <= 0)
            {
                throw new ServiceException(message);
            }
        }
        catch (NumberFormatException e)
        {
            throw new ServiceException(message);
        }
    }

    private static String fieldLabel(String field)
    {
        if ("nickname".equals(field)) return "昵称";
        if ("realName".equals(field)) return "真实姓名";
        if ("name".equals(field)) return "名称";
        if ("title".equals(field)) return "标题";
        if ("subtitle".equals(field)) return "副标题";
        if ("contactName".equals(field)) return "联系人";
        if ("contactPhone".equals(field)) return "联系电话";
        if ("buyerRemark".equals(field)) return "买家备注";
        if ("configValue".equals(field)) return "配置值";
        if ("status".equals(field)) return "状态";
        if ("auditStatus".equals(field)) return "审核状态";
        if ("rejectReason".equals(field)) return "驳回原因";
        if ("publishedAt".equals(field)) return "发布时间";
        if ("reviewedBy".equals(field)) return "审核人";
        if ("reply".equals(field)) return "回复内容";
        return field;
    }

    private static int maxLength(String table, String field)
    {
        if ("trade_terms".equals(field) || "rule_snapshot".equals(field)) return 10000;
        if ("auc_user".equals(table))
        {
            if ("nickname".equals(field) || "real_name".equals(field)) return 50;
            if ("status".equals(field)) return 20;
        }
        if ("auc_merchant".equals(table))
        {
            if ("merchant_type".equals(field)) return 20;
            if ("artist_type".equals(field)) return 64;
            if ("name".equals(field) || "region".equals(field) || "license_no".equals(field)) return 100;
            if ("contact_name".equals(field)) return 50;
            if ("contact_phone".equals(field)) return 20;
            if ("logo".equals(field) || "cover_image".equals(field) || "video_url".equals(field)) return 255;
            if ("introduction".equals(field) || "license_images".equals(field)) return 10000;
        }
        if ("auc_artist".equals(table))
        {
            if ("name".equals(field)) return 80;
            if ("artist_type".equals(field)) return 40;
            if ("title".equals(field)) return 100;
            if ("avatar".equals(field) || "cover_image".equals(field) || "video_url".equals(field)) return 255;
            if ("introduction".equals(field)) return 10000;
        }
        if ("auc_category".equals(table))
        {
            if ("category_type".equals(field)) return 20;
            if ("name".equals(field)) return 80;
            if ("image".equals(field)) return 255;
        }
        if ("auc_goods".equals(table))
        {
            if ("title".equals(field)) return 120;
            if ("subtitle".equals(field)) return 255;
            if ("cover_image".equals(field)) return 255;
            if ("material".equals(field) || "size_text".equals(field) || "scene_text".equals(field) || "subject_text".equals(field)) return 80;
            if ("goods_type".equals(field) || "status".equals(field) || "audit_status".equals(field)) return 20;
            if ("images".equals(field) || "description".equals(field)) return 10000;
            if ("detail_images".equals(field)) return Integer.MAX_VALUE;
            if ("reject_reason".equals(field)) return 255;
        }
        if ("auc_order".equals(table) && "buyer_remark".equals(field)) return 500;
        if ("auc_withdrawal".equals(table))
        {
            if ("reject_reason".equals(field)) return 255;
            if ("reviewed_by".equals(field)) return 64;
        }
        if ("auc_content".equals(table))
        {
            if ("gallery_images".equals(field)) return 3000;
            if ("content_type".equals(field)) return 30;
            if ("title".equals(field)) return 150;
            if ("cover_image".equals(field) || "video_url".equals(field)) return 255;
            if ("summary".equals(field)) return 500;
            if ("author".equals(field)) return 100;
            if ("location".equals(field)) return 200;
            if ("status".equals(field)) return 20;
            if ("reject_reason".equals(field)) return 255;
            if ("content".equals(field)) return 10000;
        }
        if ("auc_post".equals(table) && "reject_reason".equals(field)) return 255;
        if ("auc_feedback".equals(table))
        {
            if ("reply".equals(field)) return 1000;
            if ("status".equals(field)) return 20;
        }
        if ("auc_app_config".equals(table))
        {
            if ("config_value".equals(field)) return 40000;
            if ("description".equals(field)) return 255;
        }
        return 10000;
    }

    private List<Map<String, Object>> normalizeFields(ResourceSpec spec, Map<String, Object> body, boolean update)
    {
        List<Map<String, Object>> fields = new ArrayList<Map<String, Object>>();
        for (Map.Entry<String, String> allowed : spec.editable.entrySet())
        {
            if (!body.containsKey(allowed.getKey()))
            {
                continue;
            }
            Object value = body.get(allowed.getKey());
            if ("auc_content".equals(spec.table) && Arrays.asList("start_time", "end_time").contains(allowed.getValue())
                    && value instanceof String && ((String) value).trim().isEmpty()) value = null;
            if ("auc_goods".equals(spec.table))
            {
                if ("size_text".equals(allowed.getValue())) value = GoodsParameters.dimensions(value);
                if ("distribution_rate".equals(allowed.getValue())) value = BusinessFees.distributionRate(value);
                if ("weight_grams".equals(allowed.getValue())) value = GoodsParameters.weight(value);
                if ("art_category".equals(allowed.getValue())) value = GoodsParameters.category(value);
                if ("trade_terms".equals(allowed.getValue())) value = TradeTerms.normalize(value);
                if ("images".equals(allowed.getValue())) value = GoodsParameters.images(value);
                if ("detail_images".equals(allowed.getValue())) value = GoodsParameters.detailImages(value);
                if ("video_url".equals(allowed.getValue())) value = GoodsParameters.video(value);
            }
            if ("auc_goods".equals(spec.table) && Arrays.asList("artist_id","category_id").contains(allowed.getValue()) && (value==null || String.valueOf(value).trim().isEmpty())) value=null;
            if ("gender".equals(allowed.getValue()))
            {
                int gender = intValue(value, -1);
                if (gender < 0 || gender > 2)
                {
                    throw new ServiceException("性别只能选择保密、男或女");
                }
                value = gender;
            }
            if ("merchant_type".equals(allowed.getValue()))
            {
                String merchantType = clean(value, 30);
                if (!MerchantTypes.contains(mapper.selectMerchantTypeConfig(MerchantTypes.KEY), MerchantTypes.DEFAULTS, merchantType))
                {
                    throw new ServiceException("请选择后台配置的入驻类型");
                }
                value = merchantType;
            }
            if ("category_type".equals(allowed.getValue()))
            {
                String categoryType = clean(value, 30);
                if (!Arrays.asList("scene", "size", "subject").contains(categoryType))
                {
                    throw new ServiceException("分类维度只能选择场景、尺幅或题材");
                }
                value = categoryType;
            }
            if ("goods_type".equals(allowed.getValue()))
            {
                String goodsType = clean(value, 20);
                if (!Arrays.asList("normal", "auction").contains(goodsType))
                {
                    throw new ServiceException("交易方式只能选择直接购买或拍卖作品");
                }
                value = goodsType;
            }
            if ("gallery_images".equals(allowed.getValue())) value = ContentGallery.normalize(value);
            if ("content_type".equals(allowed.getValue()))
            {
                String contentType = clean(value, 30);
                if (!Arrays.asList("article", "exhibition", "video", "banner", "notice", "qualification").contains(contentType))
                {
                    throw new ServiceException("内容类型不正确");
                }
                value = contentType;
            }
            if ("auc_merchant".equals(spec.table) && "status".equals(allowed.getValue()))
            {
                String merchantStatus = clean(value, 30);
                if (!Arrays.asList("pending", "approved", "rejected", "disabled").contains(merchantStatus))
                {
                    throw new ServiceException("商家审核状态不正确");
                }
                value = merchantStatus;
            }
            if (value instanceof String && ((String) value).length() > maxLength(spec.table, allowed.getValue()))
            {
                throw new ServiceException(fieldLabel(allowed.getKey()) + "不能超过" + maxLength(spec.table, allowed.getValue()) + "个字符");
            }
            Map<String, Object> field = new HashMap<String, Object>();
            field.put("name", allowed.getValue());
            field.put("value", value);
            fields.add(field);
        }
        if (!update && fields.isEmpty())
        {
            throw new ServiceException("请填写记录内容");
        }
        return fields;
    }

    private static Map<String, Object> fields(Object... values)
    {
        Map<String, Object> result = new HashMap<String, Object>();
        for (int i = 0; i + 1 < values.length; i += 2)
        {
            result.put(String.valueOf(values[i]), values[i + 1]);
        }
        return result;
    }

    private static Map<String, String> editable(String... databaseFields)
    {
        Map<String, String> result = new LinkedHashMap<String, String>();
        for (String database : databaseFields)
        {
            result.put(camel(database), database);
        }
        return result;
    }

    private static List<String> cols(String... values)
    {
        return Arrays.asList(values);
    }

    @SafeVarargs
    private static List<Map<String, Object>> columns(Map<String, Object>... values)
    {
        return Arrays.asList(values);
    }

    private static Map<String, Object> col(String prop, String label, String type)
    {
        Map<String, Object> value = new LinkedHashMap<String, Object>();
        value.put("prop", prop);
        value.put("label", label);
        value.put("type", type);
        return value;
    }

    private static String camel(String value)
    {
        StringBuilder result = new StringBuilder();
        boolean upper = false;
        for (char c : value.toCharArray())
        {
            if (c == '_')
            {
                upper = true;
            }
            else
            {
                result.append(upper ? Character.toUpperCase(c) : c);
                upper = false;
            }
        }
        return result.toString();
    }

    private static String clean(Object value, int max)
    {
        if (value == null)
        {
            return null;
        }
        String result = String.valueOf(value).trim();
        return result.length() > max ? result.substring(0, max) : result;
    }

    private static String required(Map<String, Object> body, String key, String message)
    {
        String result = clean(body.get(key), 1000);
        if (StringUtils.isEmpty(result))
        {
            throw new ServiceException(message);
        }
        return result;
    }

    private static int intValue(Object value, int fallback)
    {
        try
        {
            return value == null ? fallback : Integer.parseInt(String.valueOf(value));
        }
        catch (NumberFormatException e)
        {
            return fallback;
        }
    }

    private static Long longValue(Object value)
    {
        try
        {
            return value == null ? null : Long.valueOf(String.valueOf(value));
        }
        catch (NumberFormatException e)
        {
            throw new ServiceException("记录数据异常");
        }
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

    private static String businessNo(String prefix)
    {
        long time = System.currentTimeMillis();
        int random = 100000 + RANDOM.nextInt(900000);
        return prefix + time + random;
    }

    private static void unsupported()
    {
        throw new ServiceException("不支持的业务操作");
    }

    private static final class ResourceSpec
    {
        private final String title;
        private final String table;
        private final String pk;
        private final String columns;
        private final String orderBy;
        private final List<String> keywordColumns;
        private final String statusColumn;
        private final String typeColumn;
        private final Map<String, String> editable;
        private final boolean createAllowed;
        private final boolean deleteAllowed;
        private final List<Map<String, Object>> displayColumns;

        private ResourceSpec(String title, String table, String pk, String columns, String orderBy,
                List<String> keywordColumns, String statusColumn, String typeColumn, Map<String, String> editable,
                boolean createAllowed, boolean deleteAllowed, List<Map<String, Object>> displayColumns)
        {
            this.title = title;
            this.table = table;
            this.pk = pk;
            this.columns = columns;
            this.orderBy = orderBy;
            this.keywordColumns = new ArrayList<String>(new LinkedHashSet<String>(keywordColumns));
            this.statusColumn = statusColumn;
            this.typeColumn = typeColumn;
            this.editable = editable;
            this.createAllowed = createAllowed;
            this.deleteAllowed = deleteAllowed;
            this.displayColumns = displayColumns;
        }

        private Map<String, Object> toMetadata()
        {
            Map<String, Object> value = new LinkedHashMap<String, Object>();
            value.put("title", title);
            value.put("columns", displayColumns);
            value.put("editableFields", new ArrayList<String>(editable.keySet()));
            value.put("createAllowed", createAllowed);
            value.put("deleteAllowed", deleteAllowed);
            value.put("hasStatus", statusColumn != null);
            value.put("hasType", typeColumn != null);
            return value;
        }
    }
}
