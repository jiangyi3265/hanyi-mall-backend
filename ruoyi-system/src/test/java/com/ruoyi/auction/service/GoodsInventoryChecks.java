package com.ruoyi.auction.service;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.session.Configuration;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.common.exception.ServiceException;

/** Standalone regression checks with an in-memory mapper, never connects to a database. */
public final class GoodsInventoryChecks
{
    private static final Map<String, Object> goods = map("goodsId", 6L, "merchantId", 2L,
            "title", "Inventory fixture", "price", "500.00", "sizeText", "12 inch",
            "stock", 5, "status", "on_sale", "auditStatus", "approved", "version", 0,
            "weightGrams", "125.500", "artCategory", "陶瓷", "image", "/profile/test.png", "coverImage", "/profile/test.png");
    private static final List<Map<String, Object>> cart = new ArrayList<>();
    private static Map<String, Object> saved;
    private static int cartWrites;
    private static Map<String, Object> storedOrder;
    private static final List<Map<String, Object>> storedItems = new ArrayList<>();
    private static List<Map<String, Object>> adminFields;

    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception
    {
        AuctionMapper mapper = (AuctionMapper) Proxy.newProxyInstance(AuctionMapper.class.getClassLoader(),
                new Class<?>[] { AuctionMapper.class }, (proxy, method, values) -> {
                    switch (method.getName())
                    {
                        case "selectUserByToken": return map("userId", 1L, "status", 1);
                        case "selectMerchantByUser": return map("merchantId", 2L, "status", "approved");
                        case "selectMerchantOptions": return java.util.Collections.singletonList(map("merchantId", 2L,"name","测试店铺"));
                        case "selectGoodsById": case "lockGoodsById": return new HashMap<>(goods);
                        case "selectMerchantTypeConfig": case "lockActiveAuctionForGoods": return null;
                        case "selectGoodsSkus": case "selectReviews": case "selectAddresses": return new ArrayList<>();
                        case "selectCart": return cart;
                        case "lockCartQuantity": return cart.isEmpty() ? null : cart.get(0).get("quantity");
                        case "selectIdempotency": case "selectShipment": case "selectReviewByOrder": return null;
                        case "selectAddress": return map("addressId", 1L, "receiverName", "Fixture");
                        case "decreaseGoodsStock":
                            int count = (Integer) values[1];
                            goods.put("stock", (Integer) goods.get("stock") - count); return 1;
                        case "insertOrder":
                            Map<String, Object> order = (Map<String, Object>) values[0];
                            order.put("orderId", 77L); storedOrder = new HashMap<>(order); return 1;
                        case "insertOrderItem":
                            storedItems.add(new HashMap<>((Map<String, Object>) values[0])); return 1;
                        case "assignShopHost": return 0;
                case "lockTradingMerchant": return "approved";
                        case "selectBusinessFeesConfig": return BusinessFees.DEFAULT_CONFIG;
                        case "retireGoodsSkus": case "syncGoodsSkuMode": case "insertIdempotency": case "clearPurchasedCart": case "snapshotShopOrder": case "insertOrderSettlement": return 1;
                        case "selectOrder": return new HashMap<>(storedOrder);
                        case "selectOrderItems":
                            List<Map<String, Object>> snapshots = new ArrayList<>();
                            for (Map<String, Object> stored : storedItems)
                            {
                                Map<String, Object> snapshot = new HashMap<>(stored);
                                snapshot.put("goodsVersion", stored.get("version"));
                                snapshots.add(snapshot);
                            }
                            return snapshots;
                        case "lockAuctionById": return map("auctionId", 9L, "goodsId", 6L, "winnerUserId", 1L,
                                "status", "running", "currentPrice", "500.00", "version", 0, "endTime", new java.util.Date(0));
                        case "selectAuctionDeposits": return new ArrayList<>();
                        case "finishAuction": case "markWinnerBid": return 1;
                        case "selectAdminResourceById": return new HashMap<>(goods);
                        case "insertAdminResource": case "updateAdminResource":
                            adminFields = (List<Map<String, Object>>) ((Map<?, ?>) values[0]).get("fields"); ((Map<String,Object>)values[0]).put("generatedId",6L); return 1;
                        case "insertSellerGoods": case "updateSellerGoods":
                            saved = new HashMap<>((Map<String, Object>) values[0]); return 1;
                        case "upsertCart": case "updateCart": cartWrites++; return 1;
                        default: throw new AssertionError("Unexpected mapper call: " + method.getName());
                    }
                });
        AuctionAppService service = new AuctionAppService();
        Field mapperField = AuctionAppService.class.getDeclaredField("mapper");
        mapperField.setAccessible(true);
        mapperField.set(service, mapper);

        Map<String, Object> form = map("title", "Inventory fixture", "coverImage", "/profile/test.png",
                "sizeText", "12 inch", "price", "500", "stock", 7, "weightGrams", "125.500", "artCategory", "陶瓷");
        form.put("tradeTerms", map("returnPolicy", "seven_days", "shippingPolicy", "free"));
        List<String> detailImages = new ArrayList<>();
        for (int i = 0; i < 125; i++) detailImages.add("/profile/detail-" + i + ".jpg");
        String detailJson = com.alibaba.fastjson2.JSON.toJSONString(detailImages);
        equal(GoodsParameters.detailImages(detailImages), detailJson);
        equal(GoodsParameters.detailImages(detailJson), detailJson);
        equal(GoodsParameters.detailImages(null), "[]");
        equal(GoodsParameters.detailImages(""), "[]");
        for (String bad : new String[] { "javascript:alert(1)", "//example.com/a.jpg", "/profile/../private.jpg",
                "/profile/%2e%2e/private.jpg", "/profile/%00a.jpg", "/profile/a\\b.jpg", "https://user:pass@example.com/a.jpg",
                "https://example.com/a.mp4", "data:image/png;base64,abc", "/profile/" + String.join("", java.util.Collections.nCopies(250, "a")) + ".jpg" })
            rejected(() -> GoodsParameters.detailImages(java.util.Collections.singletonList(bad)));
        form.put("detailImages", detailImages);
        service.saveSellerGoods("fixture-token", null, form);
        equal(saved.get("detailImages"), detailJson);
        equal(saved.get("detailImagesProvided"), true);
        goods.put("detailImages", detailJson);
        form.remove("detailImages");
        service.saveSellerGoods("fixture-token", 6L, form);
        equal(saved.get("detailImagesProvided"), false);
        form.put("detailImages", java.util.Collections.emptyList());
        service.saveSellerGoods("fixture-token", 6L, form);
        equal(saved.get("detailImages"), "[]");
        form.remove("detailImages");
        for (Object bad : new Object[] { "javascript:alert(1)", "/profile/a.png", "https://example.com/a.exe" })
            rejected(() -> GoodsParameters.video(bad));
        equal(GoodsParameters.video(""), null);
        form.put("videoUrl", "/profile/real.webm");
        service.saveSellerGoods("fixture-token", null, form);
        equal(saved.get("videoUrl"), "/profile/real.webm");
        equal(saved.get("videoProvided"), true);
        form.remove("videoUrl");
        service.saveSellerGoods("fixture-token", 6L, form);
        equal(saved.get("videoProvided"), false);
        form.put("videoUrl", "");
        service.saveSellerGoods("fixture-token", 6L, form);
        equal(saved.get("videoProvided"), true);
        equal(saved.get("videoUrl"), null);
        service.saveSellerGoods("fixture-token", null, form);
        equal(saved.get("stock"), 7);
        equal(saved.get("sizeText"), "12 inch");
        equal(saved.get("weightGrams"), new BigDecimal("125.500"));
        equal(saved.get("artCategory"), "陶瓷");
        equal(saved.get("images"), "[\"/profile/test.png\"]");
        List<String> images = java.util.Arrays.asList("/profile/1.png","/profile/2.png","/profile/3.png","/profile/4.png","/profile/5.png","/profile/6.png","/profile/7.png","/profile/8.png");
        Map<String,Object> multiForm = new HashMap<>(form);
        multiForm.put("images", images); multiForm.put("coverImage", images.get(0));
        service.saveSellerGoods("fixture-token", null, multiForm);
        equal(saved.get("coverImage"), images.get(0));
        equal(saved.get("images"), com.alibaba.fastjson2.JSON.toJSONString(images));
        service.saveSellerGoods("fixture-token", 6L, multiForm);
        goods.put("images", saved.get("images"));
        multiForm.put("coverImage", "/profile/9.png");
        rejected(() -> service.saveSellerGoods("fixture-token", 6L, multiForm));
        multiForm.put("coverImage", ""); multiForm.put("images", new ArrayList<>());
        rejected(() -> service.saveSellerGoods("fixture-token", null, multiForm));
        for (Object invalid : new Object[] { null, "", "0", "-1", "1.0001", "1000000000", "1e3", "12g" })
        {
            Map<String, Object> invalidForm = new HashMap<>(form);
            invalidForm.put("weightGrams", invalid);
            rejected(() -> service.saveSellerGoods("fixture-token", 6L, invalidForm));
        }
        equal(GoodsParameters.weight("0.001"), new BigDecimal("0.001"));
        equal(GoodsParameters.weight("999999999.999"), new BigDecimal("999999999.999"));
        rejected(() -> GoodsVarieties.select(null,"other",null));
        equal(GoodsParameters.category("家居用品"),"家居用品");
        rejected(() -> GoodsParameters.dimensions(""));
        form.put("stock", 0);
        service.saveSellerGoods("fixture-token", 6L, form);
        equal(saved.get("stock"), 0);
        for (Object invalid : new Object[] { -1, 1.5, "abc", "", null, 1000000 })
        {
            form.put("stock", invalid);
            rejected(() -> service.saveSellerGoods("fixture-token", 6L, form));
        }

        Method formValues = AuctionAppService.class.getDeclaredMethod("goodsFormValues", Map.class);
        formValues.setAccessible(true);
        Map<String, Object> returned = (Map<String, Object>) formValues.invoke(null, goods);
        equal(returned.get("库存数量"), 5);
        equal(returned.get("规格（尺幅）"), "12 inch");
        equal(returned.get("尺寸"), "12 inch");
        equal(returned.get("重量（g）"), "125.500");
        equal(returned.get("品种"), "陶瓷");
        equal(returned.get("作品图片"), com.alibaba.fastjson2.JSON.toJSONString(images));
        equal(returned.get("详情图片"), detailJson);
        goods.put("coverImage", images.get(0)); goods.put("image", images.get(0));
        goods.put("stock", 0);
        equal(((Map<?, ?>) formValues.invoke(null, goods)).get("库存数量"), 0);
        goods.put("stock", 5);

        cart.add(map("cartId", 10L, "goodsId", 6L, "quantity", 4));
        rejected(() -> service.addCart("fixture-token", map("goodsId", 6L, "quantity", 2)));
        equal(cartWrites, 0);
        service.addCart("fixture-token", map("goodsId", 6L, "quantity", 1));
        equal(cartWrites, 1);
        rejected(() -> service.updateCart("fixture-token", 10L, map("quantity", 6)));
        rejected(() -> service.updateCart("fixture-token", 10L, map("quantity", 1.5)));
        rejected(() -> service.updateCart("fixture-token", 999L, map("quantity", 1)));
        service.updateCart("fixture-token", 10L, map("quantity", 3));
        goods.put("stock", 0);
        service.updateCart("fixture-token", 10L, map("selected", false));
        rejected(() -> service.addCart("fixture-token", map("goodsId", 6L, "quantity", 1)));
        goods.put("stock", 5);

        Method confirm = AuctionAppService.class.getDeclaredMethod("fillPrivatePage", Map.class, String.class,
                Long.class, String.class, String.class, String.class, boolean.class, Integer.class, Long.class, Map.class);
        confirm.setAccessible(true);
        Map<String, Object> page = new HashMap<>();
        invoke(confirm, service, page, "pages/product/goods_confirm", 6L, "", "", "", false, 3, 1L, null);
        Map<String, Object> hero = (Map<String, Object>) page.get("hero");
        equal(hero.get("quantity"), 3);
        equal(hero.get("unitPrice"), "500.00");
        equal(hero.get("price"), "1500.00");
        if (!page.get("sections").toString().contains("12 inch")) throw new AssertionError("Missing specification");
        rejected(() -> invoke(confirm, service, new HashMap<>(), "pages/product/goods_confirm", 6L, "", "", "", false, 6, 1L, null));
        service.createOrder("fixture-token", "local-snapshot-test", map("goodsId", 6L, "quantity", 3, "addressId", 1L));
        equal(storedOrder.get("payAmount"), new BigDecimal("1500.00"));
        equal(storedItems.get(0).get("sizeText"), "12 inch");
        equal(storedItems.get(0).get("weightGrams"), "125.500");
        equal(storedItems.get(0).get("artCategory"), "陶瓷");
        equal(storedItems.get(0).get("version"), 0);
        goods.put("sizeText", "changed after purchase");
        goods.put("weightGrams", "500.000");
        goods.put("artCategory", "工艺品");
        Method fillOrder = AuctionAppService.class.getDeclaredMethod("fillOrderPage", Map.class, Map.class, boolean.class);
        fillOrder.setAccessible(true);
        Map<String, Object> orderPage = new HashMap<>();
        invoke(fillOrder, service, orderPage, storedOrder, false);
        List<Map<String, Object>> snapshots = (List<Map<String, Object>>) orderPage.get("parameterSnapshots");
        equal(snapshots.get(0).get("sizeText"), "12 inch");
        equal(snapshots.get(0).get("weightGrams"), "125.500");
        equal(snapshots.get(0).get("goodsVersion"), 0);
        AuctionAdminService admin = new AuctionAdminService();
        Field adminMapper = AuctionAdminService.class.getDeclaredField("mapper");
        adminMapper.setAccessible(true); adminMapper.set(admin, mapper);
        Field adminStore = AuctionAdminService.class.getDeclaredField("liveStore");
        adminStore.setAccessible(true);
        adminStore.set(admin, new com.ruoyi.auction.live.LiveStore(new org.springframework.jdbc.datasource.DriverManagerDataSource()) {
            @Override public List<Map<String,Object>> list(String sql, Object... values) { return java.util.Collections.emptyList(); }
        });
        equal(((List<Map<String, Object>>) admin.get("orders", 77L).get("parameterSnapshots")).get(0).get("artCategory"), "陶瓷");
        goods.put("tradeTerms", form.get("tradeTerms"));
        admin.create("goods", map("merchantId", 2L, "title", "Admin fixture", "price", "500", "tradeTerms", form.get("tradeTerms"),
                "coverImage", "/profile/test.png", "sizeText", "12 cm", "weightGrams", "0.001", "artCategory", "工艺品"));
        equal(adminFields.stream().filter(field -> "weight_grams".equals(field.get("name"))).findFirst().get().get("value"), new BigDecimal("0.001"));
        rejected(() -> admin.update("goods", 6L, map("weightGrams", "1.0001")));
        rejected(() -> admin.update("goods", 6L, map("artCategory", "unknown")));
        admin.update("goods", 6L, map("detailImages", detailImages));
        equal(adminFields.stream().filter(field -> "detail_images".equals(field.get("name"))).findFirst().get().get("value"), detailJson);
        admin.update("goods", 6L, map("detailImages", null));
        equal(adminFields.stream().filter(field -> "detail_images".equals(field.get("name"))).findFirst().get().get("value"), "[]");
        admin.update("goods", 6L, map("weightGrams", "500.000"));
        equal(adminFields.stream().anyMatch(field -> "detail_images".equals(field.get("name"))), false);
        equal(adminFields.stream().filter(field -> "images".equals(field.get("name"))).findFirst().get().get("value"), com.alibaba.fastjson2.JSON.toJSONString(images));
        rejected(() -> admin.update("goods", 6L, map("coverImage", "", "images", new ArrayList<>())));
        rejected(() -> admin.update("goods", 6L, map("coverImage", "/profile/9.png")));
        goods.put("weightGrams", null);
        rejected(() -> admin.action("goods", 6L, map("action", "approve"), "fixture"));
        rejected(() -> admin.action("goods", 6L, map("action", "online"), "fixture"));
        admin.action("goods", 6L, map("action", "offline"), "fixture");
        goods.put("weightGrams", "500.000");
        AuctionLifecycleService lifecycle = new AuctionLifecycleService();
        Field lifecycleMapper = AuctionLifecycleService.class.getDeclaredField("mapper");
        lifecycleMapper.setAccessible(true); lifecycleMapper.set(lifecycle, mapper);
        Method settle = AuctionLifecycleService.class.getDeclaredMethod("settleAuction", Long.class);
        settle.setAccessible(true); invoke(settle, lifecycle, 9L);
        equal(storedItems.get(1).get("weightGrams"), "500.000");
        equal(storedItems.get(1).get("sizeText"), "changed after purchase");
        equal(storedItems.get(1).get("artCategory"), "工艺品");
        equal(storedItems.get(1).get("version"), 0);

        Configuration configuration = new Configuration();
        String resource = "mapper/auction/AuctionMapper.xml";
        try (java.io.InputStream xml = GoodsInventoryChecks.class.getClassLoader().getResourceAsStream(resource))
        {
            new XMLMapperBuilder(xml, configuration, resource, configuration.getSqlFragments()).parse();
        }
        String namespace = "com.ruoyi.auction.mapper.AuctionMapper.";
        for (String statement : new String[] { "selectGoodsById", "selectAuctionById" })
            if (!configuration.getMappedStatement(namespace + statement).getBoundSql(map("goodsId",6L,"auctionId",9L)).getSql().contains("detail_images AS detailImages")) throw new AssertionError("Detail gallery missing from " + statement);
        Map<String,Object> legacyUpdate = new HashMap<>(saved);
        legacyUpdate.put("detailImagesProvided", false);
        if (configuration.getMappedStatement(namespace + "updateSellerGoods").getBoundSql(legacyUpdate).getSql().contains("detail_images=")) throw new AssertionError("Legacy update clears detail images");
        legacyUpdate.put("detailImagesProvided", true);
        if (!configuration.getMappedStatement(namespace + "updateSellerGoods").getBoundSql(legacyUpdate).getSql().contains("detail_images=")) throw new AssertionError("Detail images update missing");
        if (!configuration.getMappedStatement(namespace + "selectAuctionById").getBoundSql(map("auctionId",9L)).getSql().contains("g.images")) throw new AssertionError("Auction gallery missing");
        String snapshotSql = configuration.getMappedStatement(namespace + "selectOrderItems").getBoundSql(map("orderId", 77L)).getSql();
        if (!snapshotSql.contains("FROM auc_order_item") || snapshotSql.contains("JOIN")) throw new AssertionError("Snapshot read must not use current goods");
        for (String column : new String[] { "size_text", "weight_grams", "art_category", "goods_version" })
        {
            if (!snapshotSql.contains(column)) throw new AssertionError("Missing snapshot column " + column);
            if (!configuration.getMappedStatement(namespace + "insertOrderItem").getBoundSql(storedItems.get(0)).getSql().contains(column))
                throw new AssertionError("Missing snapshot insert column " + column);
        }
        System.out.println("PASS: parameters/stock round-trip, exact gram validation, cart limits, order totals, ordinary/auction snapshots and MyBatis mappings");
    }

    private static Object invoke(Method method, Object instance, Object... args) throws Exception
    {
        try { return method.invoke(instance, args); }
        catch (InvocationTargetException e) { throw (Exception) e.getCause(); }
    }
    private interface Check { void run() throws Exception; }
    private static void rejected(Check check) throws Exception
    {
        try { check.run(); } catch (ServiceException expected) { return; }
        throw new AssertionError("Expected validation to reject request");
    }
    private static void equal(Object actual, Object expected)
    {
        if (!java.util.Objects.equals(actual, expected)) throw new AssertionError(actual + " != " + expected);
    }
    private static Map<String, Object> map(Object... pairs)
    {
        Map<String, Object> result = new HashMap<>();
        for (int i = 0; i < pairs.length; i += 2) result.put((String) pairs[i], pairs[i + 1]);
        return result;
    }
}
