package com.ruoyi.auction.live;

import com.ruoyi.auction.service.PayPalConfiguration;
import com.ruoyi.auction.service.PlatformShop;
import com.ruoyi.auction.service.ProductSkus;
import com.ruoyi.common.exception.ServiceException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.springframework.core.env.StandardEnvironment;
import static com.ruoyi.auction.live.LiveRules.*;

/** Requires the grouped SKU migration on the project's isolated MySQL fixture. */
public final class ProductSkuGroupChecks extends LiveFlowChecks {
    private long goodsId, main, accessory, address;

    public static void main(String[] args) throws Exception {
        if (args.length != 1 || !args[0].matches("jdbc:mysql://127\\.0\\.0\\.1:33628/hanyi_live_test\\?.*"))
            throw new IllegalArgumentException("Isolated loopback test database required");
        ((ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME))
                .setLevel(ch.qos.logback.classic.Level.WARN);
        ProductSkuGroupChecks test = new ProductSkuGroupChecks();
        test.setup(args[0]);
        set(test.app,"paypalConfig",new PayPalConfiguration(new StandardEnvironment()) {
            @Override public boolean ready() { return false; }
        });
        test.fixtures();
        test.checkout();
        test.concurrentCart();
        test.cartSources();
        test.overseasCart();
        test.pairedOptions();
        System.out.println("PASS grouped SKUs: legacy selection and orders, server prices, distinct frame combinations, shared stock limits, cart quantities, immutable pair snapshots, cancellation, concurrency and cross-shop freight");
    }

    private long goods() {
        return db.insert("INSERT INTO auc_goods(merchant_id,title,cover_image,price,stock,goods_type,status,audit_status,trade_terms) "
                + "VALUES(?,'画心配框测试','/profile/test.jpg',100,8,'normal','on_sale','approved','{}')", PlatformShop.merchantId(mapper));
    }

    private void fixtures() {
        goodsId = goods();
        address = db.insert("INSERT INTO auc_address(user_id,receiver_name,receiver_phone,province,city,district,detail,is_default) "
                + "VALUES(?,'测试','13800000000','北京市','北京市','朝阳区','本地测试',1)", buyer);
        Map<String,Object> frame = map("groupType","accessory","optionName","木框","specText","A","price",5,"stock",3,"image","/profile/frame.jpg");
        Map<String,Object> painting = map("specText","A","price",100,"stock",5);
        denied(() -> ProductSkus.normalize(Collections.singletonList(frame),"normal"));
        List<Map<String,Object>> rows = ProductSkus.normalize(Arrays.asList(frame,painting),"normal");
        eq(rows.get(1).get("groupType"),"main");
        eq(rows.get(1).get("optionName"),"A");
        Map<String,Object> totals = map();
        ProductSkus.totals(totals,rows);
        eq(totals.get("price"),"100.00");
        eq(totals.get("stock"),8);
        run(() -> { ProductSkus.save(mapper,goodsId,rows); return null; });
        accessory = id(rows.get(0).get("skuId"));
        main = id(rows.get(1).get("skuId"));
        Map<String,Object> oldFrame = map("skuId",accessory,"specText","A","price",5,"stock",3);
        List<Map<String,Object>> edited = ProductSkus.normalize(Arrays.asList(oldFrame,painting),"normal",mapper.selectGoodsSkus(goodsId));
        eq(edited.get(0).get("groupType"),"accessory");
        eq(edited.get(0).get("optionName"),"木框");
    }

    private Map<String,Object> item(long skuId, int qty) {
        return map("goodsId",goodsId,"skuId",skuId,"quantity",qty,"price","0.01","optionName","篡改","groupType","main");
    }

    private void add(Map<String,Object> body) {
        run(() -> { app.addCartItems(buyerToken,body); return null; });
    }

    @SuppressWarnings("unchecked")
    private void checkout() {
        Map<String,Object> frameOnly = map("items",Collections.singletonList(item(accessory,2)));
        Map<String,Object> frameQuote = run(() -> app.checkoutQuote(buyerToken,frameOnly));
        eq(((Map<?,?>)frameQuote.get("checkoutQuote")).get("total"),"10.00");
        add(frameOnly);
        eq(mapper.lockCartQuantity(buyer,goodsId,accessory),2);
        db.update("DELETE FROM auc_cart WHERE user_id=? AND goods_id=?",buyer,goodsId);
        Map<String,Object> selection = map("items",Arrays.asList(item(accessory,2),item(main,1)));
        add(selection);
        List<Map<String,Object>> cart = mapper.selectCart(buyer);
        eq(cart.size(),2);
        Map<String,Object> mainRow = cart.stream().filter(row -> "main".equals(row.get("groupType"))).findFirst().get();
        db.update("UPDATE auc_cart SET selected=0 WHERE cart_id=?", mainRow.get("cartId"));
        Map<String,Object> frameCartQuote = run(() -> app.checkoutQuote(buyerToken,map("cart",true)));
        eq(((Map<?,?>)frameCartQuote.get("checkoutQuote")).get("total"),"10.00");
        db.update("UPDATE auc_cart SET selected=1 WHERE cart_id=?", mainRow.get("cartId"));
        Map<String,Object> quote = run(() -> app.checkoutQuote(buyerToken,map("cart",true)));
        eq(((Map<?,?>)quote.get("checkoutQuote")).get("total"),"110.00");
        Map<String,Object> mainOnly = run(() -> app.checkoutQuote(buyerToken,map("items",Collections.singletonList(item(main,1)))));
        eq(((Map<?,?>)mainOnly.get("checkoutQuote")).get("total"),"100.00");
        long otherGoods = goods();
        List<Map<String,Object>> otherRows = ProductSkus.normalize(Collections.singletonList(map("specText","A","price",100,"stock",8)),"normal");
        run(() -> { ProductSkus.save(mapper,otherGoods,otherRows); return null; });
        Map<String,Object> wrongProduct = map("goodsId",otherGoods,"skuId",otherRows.get(0).get("skuId"),"quantity",1);
        wrongProduct.put("accessorySkuId",accessory);
        denied(() -> run(() -> app.checkoutQuote(buyerToken,map("items",List.of(wrongProduct)))));
        denied(() -> run(() -> app.checkoutQuote(buyerToken,map("goodsId",goodsId,"skuId",otherRows.get(0).get("skuId")))));
        selection.put("acceptedGoodsTerms",quote.get("checkoutTerms"));
        selection.put("addressId",address);
        selection.put("quotedTotal","0.03");
        denied(() -> run(() -> app.createOrder(buyerToken,UUID.randomUUID().toString(),selection)));
        frameOnly.put("acceptedGoodsTerms",frameQuote.get("checkoutTerms"));
        frameOnly.put("quotedTotal","10.00");
        frameOnly.put("addressId",address);
        long frameOrder = id(run(() -> app.createOrder(buyerToken,UUID.randomUUID().toString(),frameOnly)).get(0).get("orderId"));
        eq(mapper.selectGoodsSku(goodsId,main).get("stock"),5);
        eq(mapper.selectGoodsSku(goodsId,accessory).get("stock"),1);
        Map<String,Object> frameItem = mapper.selectOrderItems(frameOrder).get(0);
        eq(frameItem.get("groupType"),"accessory");
        eq(frameItem.get("price"),"5.00");
        eq(frameItem.get("quantity"),2);
        run(() -> { app.cancelOrder(buyerToken,frameOrder); return null; });
        eq(mapper.selectGoodsSku(goodsId,accessory).get("stock"),3);
        selection.put("quotedTotal","110.00");
        selection.put("items",Arrays.asList(item(main,1),item(accessory,2)));
        selection.put("cart",true);
        selection.put("acceptedGoodsTerms",run(() -> app.checkoutQuote(buyerToken,selection)).get("checkoutTerms"));
        List<Map<String,Object>> orders = run(() -> app.createOrder(buyerToken,UUID.randomUUID().toString(),selection));
        eq(orders.size(),1);
        eq(orders.get(0).get("goodsAmount"),"110.00");
        eq(mapper.selectCart(buyer).size(),0);
        eq(mapper.selectGoodsSku(goodsId,main).get("stock"),4);
        eq(mapper.selectGoodsSku(goodsId,accessory).get("stock"),1);
        db.update("UPDATE auc_goods_sku SET option_name='新框',price=10,image='/profile/new.jpg' WHERE sku_id=?",accessory);
        List<Map<String,Object>> snapshots = mapper.selectOrderItems(id(orders.get(0).get("orderId")));
        eq(snapshots.size(),2);
        Map<String,Object> frame = snapshots.stream().filter(row -> "accessory".equals(row.get("groupType"))).findFirst().get();
        eq(frame.get("optionName"),"木框");
        eq(frame.get("specText"),"A");
        eq(frame.get("image"),"/profile/frame.jpg");
        eq(frame.get("quantity"),2);
        eq(frame.get("price"),"5.00");
    }

    private void concurrentCart() throws Exception {
        add(map("items",Collections.singletonList(item(main,1))));
        CountDownLatch start = new CountDownLatch(1);
        Callable<Integer> attempt = () -> {
            start.await();
            try { add(map("items",Collections.singletonList(item(accessory,1)))); return 1; }
            catch (ServiceException expected) { return 0; }
        };
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> first = pool.submit(attempt);
            Future<Integer> second = pool.submit(attempt);
            start.countDown();
            eq(first.get()+second.get(),1);
            eq(mapper.lockCartQuantity(buyer,goodsId,accessory),1);
        } finally { pool.shutdownNow(); }
    }

    private void cartSources() {
        // This user has one main and one accessory in the cart after the concurrency check.
        Map<String,Object> direct = map("addressId",address,"items",Collections.singletonList(item(main,1)),"quotedTotal","100.00");
        direct.put("acceptedGoodsTerms",run(() -> app.checkoutQuote(buyerToken,direct)).get("checkoutTerms"));
        run(() -> app.createOrder(buyerToken,UUID.randomUUID().toString(),direct));
        eq(mapper.lockCartQuantity(buyer,goodsId,main),1);   // Older clients send no cart flag.
        eq(mapper.lockCartQuantity(buyer,goodsId,accessory),1);
        direct.put("cart",false);
        direct.put("acceptedGoodsTerms",run(() -> app.checkoutQuote(buyerToken,direct)).get("checkoutTerms"));
        run(() -> app.createOrder(buyerToken,UUID.randomUUID().toString(),direct));
        eq(mapper.lockCartQuantity(buyer,goodsId,main),1);

        Map<String,Object> checkout = map("cart",true,"addressId",address,"items",Arrays.asList(item(main,1),item(accessory,1)),"quotedTotal","110.00");
        checkout.put("acceptedGoodsTerms",run(() -> app.checkoutQuote(buyerToken,checkout)).get("checkoutTerms"));
        db.update("UPDATE auc_cart SET selected=0 WHERE user_id=? AND sku_id=?",buyer,main);
        denied(() -> run(() -> app.createOrder(buyerToken,UUID.randomUUID().toString(),checkout)));
        eq(mapper.lockCartQuantity(buyer,goodsId,accessory),1);
        eq(mapper.selectGoodsSku(goodsId,accessory).get("stock"),1);
        db.update("UPDATE auc_cart SET selected=1 WHERE user_id=? AND sku_id=?",buyer,main);
        // A request that exceeds the selected cart quantity cannot consume any other row.
        checkout.put("items",Arrays.asList(item(main,2),item(accessory,1)));
        checkout.put("quotedTotal","210.00");
        denied(() -> run(() -> app.createOrder(buyerToken,UUID.randomUUID().toString(),checkout)));
        eq(mapper.lockCartQuantity(buyer,goodsId,accessory),1);
        eq(mapper.selectGoodsSku(goodsId,accessory).get("stock"),1);

        checkout.put("items",Arrays.asList(item(main,1),item(accessory,1)));
        checkout.put("quotedTotal","110.00");
        add(map("items",Collections.singletonList(item(main,1)))); // Another tab adds to the quoted row.
        String key = UUID.randomUUID().toString();
        run(() -> app.createOrder(buyerToken,key,checkout));
        run(() -> app.createOrder(buyerToken,key,checkout));
        eq(mapper.lockCartQuantity(buyer,goodsId,main),1);
        eq(mapper.lockCartQuantity(buyer,goodsId,accessory),null);
    }

    private void overseasCart() {
        tx.execute(status -> {
            // Keep the test fee and the two orders private to this transaction.
            db.update("UPDATE auc_app_config SET config_value=? WHERE config_key='delivery.overseas_freight'","{\"enabled\":true,\"fee\":\"30.00\"}");
            long foreignAddress = db.insert("INSERT INTO auc_address(user_id,receiver_name,receiver_phone,country,province,city,district,detail) "
                    + "VALUES(?,'测试','14155550132','美国','WA','Seattle','','test')",other);
            long seller = db.insert("INSERT INTO auc_merchant(user_id,name,status) VALUES(?,'运费测试店','approved')",host);
            long first = goods(), second = goods(), third = goods();
            db.update("UPDATE auc_goods SET merchant_id=? WHERE goods_id=?",seller,third);
            List<Map<String,Object>> items = Arrays.asList(map("goodsId",first,"quantity",1),map("goodsId",second,"quantity",1),map("goodsId",third,"quantity",2));
            app.addCartItems(otherToken,map("items",items));
            Map<String,Object> request = map("cart",true,"addressId",foreignAddress,"items",items);
            Map<String,Object> quote = app.checkoutQuote(otherToken,request);
            eq(((Map<?,?>)quote.get("hero")).get("freightAmount"),"60.00");
            eq(((Map<?,?>)quote.get("checkoutQuote")).get("total"),"460.00");
            request.put("quotedTotal","460.00");
            List<Map<String,Object>> orders = app.createOrder(otherToken,UUID.randomUUID().toString(),request);
            eq(orders.size(),2);
            for (Map<String,Object> order : orders) {
                eq(order.get("freightAmount"),"30.00");
                eq(order.get("payAmount"),"230.00");
            }
            eq(mapper.selectCart(other).size(),0);
            status.setRollbackOnly();
            return null;
        });
    }

    private static Map<String,Object> pair(long goods, long painting, long frame, int quantity) {
        return map("goodsId",goods,"skuId",painting,"accessorySkuId",frame,"quantity",quantity,
                "price","0.01","accessoryPrice","0.01","accessoryLabel","client override");
    }

    private Map<String,Object> matchingFrame(List<Map<String,Object>> items, long frame) {
        return items.stream().filter(row -> id(row.get("accessorySkuId")) == frame).findFirst()
                .orElseThrow(() -> new AssertionError("Missing frame " + frame));
    }

    private void pairedOptions() {
        long canvas = goods();
        List<Map<String,Object>> options = ProductSkus.normalize(Arrays.asList(
                map("groupType","main","specText","30 × 40","price","100.00","stock",5),
                map("groupType","accessory","specText","橡木","sizeText","15mm","price","5.00","stock",3),
                map("groupType","accessory","specText","胡桃木","sizeText","18mm","price","15.50","stock",4)), "normal");
        Map<String,Object> stockTotals = map();
        ProductSkus.totals(stockTotals,options);
        db.update("UPDATE auc_goods SET stock=? WHERE goods_id=?",stockTotals.get("stock"),canvas);
        run(() -> { ProductSkus.save(mapper,canvas,options); return null; });
        long size = id(options.get(0).get("skuId"));
        long oak = id(options.get(1).get("skuId"));
        long walnut = id(options.get(2).get("skuId"));
        long destination = db.insert("INSERT INTO auc_address(user_id,receiver_name,receiver_phone,province,city,district,detail) "
                + "VALUES(?,'测试','13800000000','北京市','北京市','朝阳区','本地测试')",other);
        Map<String,Object> oakPair = pair(canvas,size,oak,1);
        Map<String,Object> walnutPair = pair(canvas,size,walnut,2);

        denied(() -> run(() -> app.checkoutQuote(otherToken,map("items",List.of(pair(canvas,size,accessory,1))))));
        denied(() -> run(() -> app.checkoutQuote(otherToken,map("items",List.of(pair(canvas,size,size,1))))));
        denied(() -> run(() -> app.checkoutQuote(otherToken,map("items",List.of(pair(canvas,oak,walnut,1))))));
        run(() -> { app.addCartItems(otherToken,map("items",List.of(oakPair,walnutPair))); return null; });
        run(() -> { app.addCartItems(otherToken,map("items",List.of(oakPair))); return null; });
        List<Map<String,Object>> cart = mapper.selectCart(other);
        eq(cart.size(),2);
        Map<String,Object> oakRow = matchingFrame(cart,oak);
        Map<String,Object> walnutRow = matchingFrame(cart,walnut);
        eq(oakRow.get("quantity"),2);
        eq(oakRow.get("price"),"105.00");
        eq(walnutRow.get("quantity"),2);
        eq(walnutRow.get("price"),"115.50");
        // There are enough individual walnut frames but only five canvases across both combinations.
        denied(() -> run(() -> { app.updateCart(otherToken,id(walnutRow.get("cartId")),map("quantity",4)); return null; }));
        eq(matchingFrame(mapper.selectCart(other),walnut).get("quantity"),2);

        run(() -> { app.updateCart(otherToken,id(walnutRow.get("cartId")),map("selected",0)); return null; });
        Map<String,Object> buy = map("items",List.of(pair(canvas,size,oak,2)),"cart",true,"addressId",destination);
        Map<String,Object> quote = run(() -> app.checkoutQuote(otherToken,buy));
        eq(((Map<?,?>)quote.get("checkoutQuote")).get("total"),"210.00");
        buy.put("acceptedGoodsTerms",quote.get("checkoutTerms"));
        buy.put("quotedTotal","210.00");
        long order = id(run(() -> app.createOrder(otherToken,UUID.randomUUID().toString(),buy)).get(0).get("orderId"));
        eq(mapper.selectCart(other).size(),1);
        eq(matchingFrame(mapper.selectCart(other),walnut).get("quantity"),2);
        eq(mapper.selectGoodsSku(canvas,size).get("stock"),3);
        eq(mapper.selectGoodsSku(canvas,oak).get("stock"),1);
        eq(mapper.selectGoodsSku(canvas,walnut).get("stock"),4);
        eq(db.count("SELECT stock FROM auc_goods WHERE goods_id=?",canvas),8);
        eq(db.count("SELECT sales FROM auc_goods WHERE goods_id=?",canvas),2);

        db.update("UPDATE auc_goods_sku SET option_name='新名称', price=12.50 WHERE sku_id=?",oak);
        List<Map<String,Object>> lines = mapper.selectOrderItems(order);
        eq(lines.size(),1);
        Map<String,Object> line = matchingFrame(lines,oak);
        eq(line.get("skuId"),size);
        eq(line.get("quantity"),2);
        eq(line.get("price"),"105.00");
        eq(line.get("accessoryPrice"),"5.00");
        String label = String.valueOf(line.get("accessoryLabel"));
        if (!label.contains("橡木") || !label.contains("15mm") || label.contains("新名称"))
            throw new AssertionError("Frame was not saved in order snapshot");
        run(() -> { app.cancelOrder(otherToken,order); return null; });
        eq(mapper.selectGoodsSku(canvas,size).get("stock"),5);
        eq(mapper.selectGoodsSku(canvas,oak).get("stock"),3);
        eq(db.count("SELECT stock FROM auc_goods WHERE goods_id=?",canvas),12);
        eq(db.count("SELECT sales FROM auc_goods WHERE goods_id=?",canvas),0);

        Map<String,Object> bothFrames = map("items",List.of(pair(canvas,size,oak,1),pair(canvas,size,walnut,1)),
                "addressId",destination);
        Map<String,Object> directQuote = run(() -> app.checkoutQuote(otherToken,bothFrames));
        eq(((Map<?,?>)directQuote.get("checkoutQuote")).get("total"),"228.00");
        bothFrames.put("acceptedGoodsTerms",directQuote.get("checkoutTerms"));
        bothFrames.put("quotedTotal","228.00");
        long directOrder = id(run(() -> app.createOrder(otherToken,UUID.randomUUID().toString(),bothFrames)).get(0).get("orderId"));
        List<Map<String,Object>> directLines = mapper.selectOrderItems(directOrder);
        eq(directLines.size(),2);
        eq(matchingFrame(directLines,oak).get("price"),"112.50");
        eq(matchingFrame(directLines,walnut).get("price"),"115.50");
        eq(matchingFrame(mapper.selectCart(other),walnut).get("quantity"),2);
        run(() -> { app.cancelOrder(otherToken,directOrder); return null; });
        eq(mapper.selectGoodsSku(canvas,size).get("stock"),5);
        eq(mapper.selectGoodsSku(canvas,oak).get("stock"),3);
        eq(mapper.selectGoodsSku(canvas,walnut).get("stock"),4);
    }
}
