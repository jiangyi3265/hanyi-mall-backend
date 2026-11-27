package com.ruoyi.auction.service;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.auction.live.LiveStore;
import com.ruoyi.auction.mapper.AuctionMapper;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/** Real SQL regression with transaction-rolled-back fixtures in the isolated local database only. */
public final class GoodsDetailChecks
{
    private LiveStore db;
    private AuctionMapper mapper;
    private AuctionAppService app;
    private long merchant;
    private long category;

    public static void main(String[] args) throws Exception
    {
        if (args.length != 1 || !args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))
            throw new IllegalArgumentException("Only loopback:33628/hanyi_live_test is permitted");
        ((ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).setLevel(ch.qos.logback.classic.Level.WARN);
        DriverManagerDataSource source = new DriverManagerDataSource(args[0], "root", "");
        source.setDriverClassName("com.mysql.cj.jdbc.Driver");
        GoodsDetailChecks check = new GoodsDetailChecks();
        check.db = new LiveStore(source);
        SqlSessionFactoryBean factory = new SqlSessionFactoryBean();
        factory.setDataSource(source);
        org.apache.ibatis.session.Configuration configuration = new org.apache.ibatis.session.Configuration();
        configuration.setLocalCacheScope(org.apache.ibatis.session.LocalCacheScope.STATEMENT);
        factory.setConfiguration(configuration);
        factory.setMapperLocations(new ClassPathResource("mapper/auction/AuctionMapper.xml"));
        check.mapper = new SqlSessionTemplate(factory.getObject()).getMapper(AuctionMapper.class);
        check.app = new AuctionAppService();
        Field mapperField = AuctionAppService.class.getDeclaredField("mapper");
        mapperField.setAccessible(true);
        mapperField.set(check.app, check.mapper);
        new TransactionTemplate(new DataSourceTransactionManager(source)).execute(status -> {
            try { check.verify(); return null; }
            finally { status.setRollbackOnly(); }
        });
        System.out.println("PASS: 125 detail images persist and round-trip, omitted update retains, explicit empty clears, auction detail gallery, category-first cross-merchant recommendations, visibility/stock/auction filters, stable pagination and totals; fixture transaction rolled back");
    }

    @SuppressWarnings("unchecked")
    private void verify()
    {
        merchant = db.insert("INSERT INTO auc_merchant(name,status) VALUES('Detail test merchant','approved')");
        long otherMerchant = db.insert("INSERT INTO auc_merchant(name,status) VALUES('Other detail merchant','approved')");
        long disabledMerchant = db.insert("INSERT INTO auc_merchant(name,status) VALUES('Disabled detail merchant','disabled')");
        category = db.insert("INSERT INTO auc_category(name,category_type) VALUES('Detail regression','goods')");
        long otherCategory = db.insert("INSERT INTO auc_category(name,category_type) VALUES('Other regression','goods')");
        List<String> urls = new ArrayList<>();
        for (int i = 0; i < 125; i++) urls.add("/profile/detail-test-" + i + ".jpg");
        String detailJson = GoodsParameters.detailImages(urls);
        Map<String, Object> goods = fields("merchantId", merchant, "categoryId", category, "title", "Detail SQL fixture",
                "coverImage", "/profile/cover.jpg", "images", "[\"/profile/cover.jpg\"]", "detailImages", detailJson,
                "description", "Detailed text", "price", "25.00", "stock", 2, "goodsType", "normal", "artCategory", "陶瓷");
        mapper.insertSellerGoods(goods);
        long sourceId = ((Number) goods.get("goodsId")).longValue();
        equal(mapper.selectGoodsById(sourceId).get("detailImages"), detailJson);
        goods.put("detailImagesProvided", false);
        goods.put("detailImages", "[]");
        mapper.updateSellerGoods(goods);
        equal(mapper.selectGoodsById(sourceId).get("detailImages"), detailJson);
        goods.put("detailImagesProvided", true);
        mapper.updateSellerGoods(goods);
        equal(mapper.selectGoodsById(sourceId).get("detailImages"), "[]");
        goods.put("detailImages", detailJson);
        mapper.updateSellerGoods(goods);
        db.update("UPDATE auc_goods SET audit_status='approved',status='on_sale' WHERE goods_id=?", sourceId);

        long sameShop = goods(merchant, category, "normal", "on_sale", "approved", 2, 0);
        long otherShop = goods(otherMerchant, category, "normal", "on_sale", "approved", 2, 0);
        // A matching taxonomy category takes priority over a different variety name.
        db.update("UPDATE auc_goods SET art_category='国画' WHERE goods_id=?", otherShop);
        goods(merchant, category, "normal", "draft", "approved", 2, 0);
        goods(merchant, category, "normal", "on_sale", "pending", 2, 0);
        goods(merchant, category, "normal", "off_sale", "approved", 2, 0);
        goods(merchant, category, "normal", "sold_out", "approved", 2, 0);
        goods(merchant, category, "normal", "on_sale", "approved", 0, 0);
        goods(merchant, category, "normal", "on_sale", "approved", 2, 1);
        goods(disabledMerchant, category, "normal", "on_sale", "approved", 2, 0);
        long wrongCategory = goods(otherMerchant, otherCategory, "normal", "on_sale", "approved", 2, 0);
        long upcoming = goods(merchant, category, "auction", "on_sale", "approved", 1, 0);
        long auctionId = auction(upcoming, "preview", true);
        db.update("UPDATE auc_goods SET detail_images=? WHERE goods_id=?", detailJson, upcoming);
        equal(mapper.selectAuctionById(auctionId).get("detailImages"), detailJson);
        long running = goods(merchant, category, "auction", "on_sale", "approved", 1, 0);
        auction(running, "running", true);
        long expired = goods(merchant, category, "auction", "on_sale", "approved", 1, 0);
        auction(expired, "running", false);
        long failed = goods(merchant, category, "auction", "on_sale", "approved", 1, 0);
        auction(failed, "failed", false);
        goods(merchant, category, "auction", "on_sale", "approved", 1, 0);

        Map<String, Object> firstPage = app.relatedGoods(sourceId, 1, 2);
        equal(firstPage.get("total"), 4L);
        List<Map<String, Object>> first = (List<Map<String, Object>>) firstPage.get("items");
        List<Map<String, Object>> second = (List<Map<String, Object>>) app.relatedGoods(sourceId, 2, 2).get("items");
        equal(first.size(), 2);
        equal(second.size(), 2);
        equal(JSON.toJSONString(first), JSON.toJSONString(app.relatedGoods(sourceId, 1, 2).get("items")));
        List<Map<String, Object>> all = new ArrayList<>(first);
        all.addAll(second);
        HashSet<Long> actual = new HashSet<>();
        for (Map<String, Object> item : all)
        {
            actual.add(((Number) item.get("goodsId")).longValue());
            if (item.containsKey("detailImages")) throw new AssertionError("Recommendation leaks large detail gallery");
        }
        equal(actual, new HashSet<>(java.util.Arrays.asList(sameShop, otherShop, upcoming, running)));
        equal(((List<?>) app.relatedGoods(sourceId, 3, 2).get("items")).size(), 0);

        // No category configured: match the variety, across category boundaries.
        db.update("UPDATE auc_goods SET category_id=NULL,art_category='Unique test variety' WHERE goods_id=?", sourceId);
        db.update("UPDATE auc_goods SET art_category='Unique test variety' WHERE goods_id=?", wrongCategory);
        Map<String, Object> fallback = app.relatedGoods(sourceId, 1, 8);
        equal(fallback.get("total"), 1L);
        equal(((List<Map<String, Object>>) fallback.get("items")).get(0).get("goodsId"), wrongCategory);
        db.update("UPDATE auc_goods SET art_category=NULL WHERE goods_id=?", sourceId);
        equal(app.relatedGoods(sourceId, 1, 8).get("total"), 0L);
    }

    private long goods(long owner, long goodsCategory, String type, String status, String audit, int stock, int hidden)
    {
        return db.insert("INSERT INTO auc_goods(merchant_id,category_id,title,cover_image,price,stock,goods_type,status,audit_status,storefront_hidden,art_category,created_at) VALUES(?,?,'Related fixture','/profile/related.jpg',10,?,?,?,?,?,'陶瓷','2026-01-01 00:00:00')",
                owner, goodsCategory, stock, type, status, audit, hidden);
    }

    private long auction(long goodsId, String status, boolean future)
    {
        return db.insert("INSERT INTO auc_auction(goods_id,start_price,current_price,bid_increment,deposit_amount,start_time,end_time,status) VALUES(?,10,10,1,1,NOW(),DATE_ADD(NOW(),INTERVAL ? DAY),?)", goodsId, future ? 1 : -1, status);
    }

    private static Map<String, Object> fields(Object... entries)
    {
        Map<String, Object> result = new HashMap<>();
        for (int i = 0; i < entries.length; i += 2) result.put((String) entries[i], entries[i + 1]);
        return result;
    }

    private static void equal(Object actual, Object expected)
    {
        if (!String.valueOf(actual).equals(String.valueOf(expected))) throw new AssertionError(actual + " != " + expected);
    }
}
