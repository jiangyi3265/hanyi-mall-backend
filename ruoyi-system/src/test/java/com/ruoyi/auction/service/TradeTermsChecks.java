package com.ruoyi.auction.service;

import java.lang.reflect.*;
import java.math.BigDecimal;
import java.util.*;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.auction.mapper.AuctionMapper;
import com.ruoyi.common.exception.ServiceException;

/** Local in-memory regression only: never logs into or writes to a deployed service. */
public final class TradeTermsChecks
{
    static Map<String,Object> map(Object... pairs) {
        Map<String,Object> m = new HashMap<>(); for (int i=0;i<pairs.length;i+=2) m.put((String)pairs[i],pairs[i+1]); return m;
    }
    static BigDecimal decimal(Object n) { return new BigDecimal(String.valueOf(n)); }
    static void money(Object a, String expected) { if(decimal(a).compareTo(decimal(expected))!=0) throw new AssertionError(a+" != "+expected); }
    static void equal(Object a,Object b) { if(!Objects.equals(a,b)) throw new AssertionError(a+" != "+b); }
    static void reject(Runnable r) { try { r.run(); } catch(ServiceException e) { return; } throw new AssertionError("Expected rejection"); }
    static <T> T service(Class<T> c, AuctionMapper mapper) throws Exception {
        T s=c.getDeclaredConstructor().newInstance(); Field f=c.getDeclaredField("mapper"); f.setAccessible(true); f.set(s,mapper);
        try {
            Field guard=c.getDeclaredField("paypalGuard"); guard.setAccessible(true);
            guard.set(s,new PayPalOrderGuard(){ @Override public boolean storageReady(){return false;} });
        } catch (NoSuchFieldException noPaymentFlow) { }
        return s;
    }
    static Map<String,Object> config(String refundAt) { return map("enabled",true,"base","start_price","refundAt",refundAt,"paymentHours","24","penaltyPercent","25"); }
    static String terms(String shipping) { return TradeTerms.normalize(map("returnPolicy","seven_days","shippingPolicy",shipping,"fee","12.50","remoteProvinces",Arrays.asList("西藏自治区","新疆维吾尔自治区"))); }

    public static void main(String[] args) throws Exception {
        reject(() -> TradeTerms.normalize(null));
        reject(() -> TradeTerms.normalize(map("returnPolicy","excluded","returnReason","不退","shippingPolicy","free")));
        for (String fee : Arrays.asList("", "-1", "1e2", "1.001", "0")) reject(() -> TradeTerms.normalize(map("returnPolicy","seven_days","shippingPolicy","paid","fee",fee)));
        reject(() -> TradeTerms.normalize(map("returnPolicy","seven_days","shippingPolicy","remote","fee","10","remoteProvinces",Arrays.asList("随意地区"))));
        money(TradeTerms.freight(terms("free"), map("province","北京市"),3),"0");
        money(TradeTerms.freight(terms("paid"), map("province","北京市"),3),"37.50");
        money(TradeTerms.freight(terms("remote"), map("province","北京市"),3),"0");
        money(TradeTerms.freight(terms("remote"), map("province","西藏自治区"),3),"37.50");
        reject(() -> TradeTerms.freight(terms("remote"), map("province","西藏"),1));
        money(TradeTerms.freight(null, null,2),"0");
        reject(() -> GoodsParameters.images(null));
        equal(GoodsParameters.images("[\"cover.png\"]"), "[\"cover.png\"]");
        reject(() -> GoodsParameters.images(Arrays.asList(map("url","cover.png"))));
        reject(() -> GoodsParameters.images(Arrays.asList("1","2","3","4","5","6","7","8","9")));
        equal(GoodsParameters.images(Arrays.asList("1","2","3","4","5","6","7","8")), "[\"1\",\"2\",\"3\",\"4\",\"5\",\"6\",\"7\",\"8\"]");
        Map<String,Object> legacyImages = map("coverImage","cover.png");
        GoodsParameters.normalizeImages(legacyImages);
        equal(legacyImages.get("images"), "[\"cover.png\"]");
        reject(() -> GoodsParameters.normalizeImages(map("coverImage","", "images",Collections.emptyList())));
        reject(() -> GoodsParameters.images("not json"));
        Fixture policy = new Fixture("paid");
        reject(() -> AuctionTradeRules.ensureGoodsEditable(policy.mapper,6L));
        policy.auction.put("status","cancelled"); AuctionTradeRules.ensureGoodsEditable(policy.mapper,6L);
        reject(() -> AuctionTradeRules.create(map("enabled",false),"10",decimal("1000"),policy.goods));
        reject(() -> AuctionTradeRules.configuration(map("enabled",true)));
        for (String ratio : Arrays.asList("4.99","20.01","10.001","NaN")) reject(() -> AuctionTradeRules.create(config("paid"),ratio,decimal("1000"),policy.goods));
        money(AuctionTradeRules.create(config("paid"),"5",decimal("1000"),policy.goods).get("depositAmount"),"50");
        money(AuctionTradeRules.create(config("paid"),"20",decimal("1000"),policy.goods).get("depositAmount"),"200");

        Fixture f = new Fixture("paid"); AuctionAppService app=service(AuctionAppService.class,f.mapper);
        Map<String,Object> q=app.participation("1",9L,1L);
        money(q.get("freightAmount"),"12.50");
        reject(() -> app.payDeposit("1",9L)); equal(f.deposits.size(),0);
        reject(() -> app.payDeposit("1",9L,map("accepted",true,"addressId",1L,"freightAmount","0"))); equal(f.deposits.size(),0);
        reject(() -> app.payDeposit("1",9L,map("accepted",true,"addressId",99L,"freightAmount","12.50")));
        Map<String,Object> accept=map("accepted",true,"addressId",1L,"freightAmount","12.50");
        Fixture expired=new Fixture("paid"); expired.auction.put("endTime",new Date(0));
        AuctionAppService expiredApp=service(AuctionAppService.class,expired.mapper);
        reject(() -> expiredApp.payDeposit("1",9L,accept));
        equal(expired.deposits.size(),0);
        app.payDeposit("1",9L,accept); app.payDeposit("1",9L,accept);
        equal(f.deposits.size(),1); money(f.users.get(1L).get("frozenBalance"),"100");
        app.payDeposit("2",9L,accept);
        // Changing current merchandise or address does not change accepted auction terms.
        f.goods.put("tradeTerms",terms("free")); f.address.put("detail","changed after deposit");
        AuctionLifecycleService lifecycle=service(AuctionLifecycleService.class,f.mapper);
        lifecycle.advanceAuctions(); lifecycle.advanceAuctions();
        equal(f.orderCount,1); money(f.order.get("payAmount"),"1512.50"); money(f.order.get("discountAmount"),"0");
        money(f.users.get(2L).get("frozenBalance"),"0"); money(f.users.get(2L).get("balance"),"10000");
        money(f.users.get(1L).get("frozenBalance"),"100");
        if(!String.valueOf(f.order.get("addressSnapshot")).contains("original address")) throw new AssertionError("Address was not frozen");
        if(!String.valueOf(f.items.get(0).get("tradeTerms")).contains("paid")) throw new AssertionError("Shipping was not frozen");
        app.createPayment("1",77L,map("channel","balance"));
        money(f.users.get(1L).get("balance"),"8487.50"); money(f.users.get(1L).get("frozenBalance"),"0");
        int writes=f.ledger.size(); reject(() -> app.createPayment("1",77L,map("channel","balance")));
        DepositSettlement.onOrder(f.mapper,f.order,"paid"); equal(f.ledger.size(),writes);

        Fixture received=new Fixture("received"); AuctionAppService receivedApp=service(AuctionAppService.class,received.mapper);
        receivedApp.payDeposit("1",9L,accept); service(AuctionLifecycleService.class,received.mapper).advanceAuctions();
        receivedApp.createPayment("1",77L,map("channel","balance")); money(received.users.get(1L).get("frozenBalance"),"100");
        DepositSettlement.onOrder(received.mapper,received.order,"received"); money(received.users.get(1L).get("frozenBalance"),"0");

        for (String action : Arrays.asList("forfeit_deposit","refund_deposit")) {
            Fixture review=new Fixture("paid"); AuctionAppService reviewApp=service(AuctionAppService.class,review.mapper);
            reviewApp.payDeposit("1",9L,accept); service(AuctionLifecycleService.class,review.mapper).advanceAuctions();
            reviewApp.cancelOrder("1",77L); equal(review.deposits.get(0).get("status"),"review");
            money(review.users.get(1L).get("balance"),"9900"); money(review.users.get(1L).get("frozenBalance"),"100");
            Map<String,Object> record=new HashMap<>(review.deposits.get(0));
            reject(() -> DepositSettlement.resolve(review.mapper,record,action,"", "fixture"));
            DepositSettlement.resolve(review.mapper,record,action,"Local test verified evidence", "fixture");
            reject(() -> DepositSettlement.resolve(review.mapper,record,action,"Repeated request", "fixture"));
            money(review.users.get(1L).get("frozenBalance"),"0");
            money(review.users.get(1L).get("balance"),action.equals("forfeit_deposit") ? "9975" : "10000");
        }
        DepositSettlement.onOrder(f.mapper,map("auctionRules",null),"cancelled"); // Legacy remains unchanged.

        Fixture cancelled=new Fixture("paid"); AuctionAppService cancelApp=service(AuctionAppService.class,cancelled.mapper);
        cancelApp.payDeposit("1",9L,accept); cancelApp.payDeposit("2",9L,accept);
        DepositSettlement.cancelAuction(cancelled.mapper,9L); DepositSettlement.cancelAuction(cancelled.mapper,9L);
        for (Map<String,Object> user : cancelled.users.values()) { money(user.get("balance"),"10000"); money(user.get("frozenBalance"),"0"); }
        equal(cancelled.ledger.size(),4);
        Fixture failed=new Fixture("paid"); service(AuctionAppService.class,failed.mapper).payDeposit("1",9L,accept);
        failed.auction.put("winnerUserId",null); service(AuctionLifecycleService.class,failed.mapper).advanceAuctions();
        equal(failed.orderCount,0); money(failed.users.get(1L).get("balance"),"10000");

        Fixture timeout=new Fixture("paid"); service(AuctionAppService.class,timeout.mapper).payDeposit("1",9L,accept);
        AuctionLifecycleService timeJobs=service(AuctionLifecycleService.class,timeout.mapper);
        timeJobs.advanceAuctions(); timeout.order.put("paymentDeadline",new Date(0));
        timeJobs.advanceOrders(); timeJobs.advanceOrders();
        equal(timeout.order.get("status"),"cancelled"); equal(timeout.deposits.get(0).get("status"),"review");
        money(timeout.users.get(1L).get("frozenBalance"),"100"); money(timeout.users.get(1L).get("balance"),"9900");

        Fixture normal=new Fixture("paid"); AuctionAppService shop=service(AuctionAppService.class,normal.mapper);
        Map<String,Object> body=map("goodsId",6L,"quantity",2,"addressId",1L,"quotedTotal","2025.00","acceptedGoodsTerms",Arrays.asList(map("goodsId",6L,"version",0)));
        Map<String,Object> wrong=new HashMap<>(body); wrong.put("quotedTotal","2000");
        reject(() -> shop.createOrder("1","invalid-quote",wrong)); equal(normal.goods.get("stock"),5);
        wrong.put("quotedTotal","2025.00"); wrong.put("acceptedGoodsTerms",Arrays.asList(map("goodsId",6L,"version",9)));
        reject(() -> shop.createOrder("1","stale-terms",wrong)); equal(normal.goods.get("stock"),5);
        shop.createOrder("1","normal-order",body); money(normal.order.get("payAmount"),"2025.00");
        money(normal.order.get("freightAmount"),"25.00"); equal(normal.items.get(0).get("termsConfirmed"),1);
        System.out.println("Trade terms checks passed: freight, bounds, snapshots, consent, no offset, refunds, manual penalties, duplicate safety, legacy.");
    }

    @SuppressWarnings("unchecked")
    static final class Fixture implements InvocationHandler {
        final Map<Long,Map<String,Object>> users=new HashMap<>();
        final List<Map<String,Object>> deposits=new ArrayList<>(), items=new ArrayList<>(), ledger=new ArrayList<>();
        final Map<String,Object> goods=map("goodsId",6L,"merchantId",3L,"title","Fixture","image","test.png","price","1000.00","stock",5,"version",0,"goodsType","normal","status","on_sale","auditStatus","approved","tradeTerms",terms("paid"));
        final Map<String,Object> address=map("addressId",1L,"province","北京市","city","市辖区","district","海淀区","detail","original address");
        final Map<String,Object> auction; Map<String,Object> order; int orderCount;
        final AuctionMapper mapper=(AuctionMapper)Proxy.newProxyInstance(AuctionMapper.class.getClassLoader(),new Class[]{AuctionMapper.class},this);
        Fixture(String refundAt) {
            users.put(1L,map("balance",decimal("10000"),"frozenBalance",decimal("0"),"version",0)); users.put(2L,new HashMap<>(users.get(1L)));
            auction=map("auctionId",9L,"goodsId",6L,"winnerUserId",1L,"status","running","endTime",new Date(System.currentTimeMillis()+3600000),"version",0,"currentPrice","1500.00","depositAmount","100.00","ruleSnapshot",JSON.toJSONString(AuctionTradeRules.create(config(refundAt),"10",decimal("1000"),goods)));
        }
        public Object invoke(Object p,Method method,Object[] a) {
            switch(method.getName()) {
                case "selectUserByToken": return map("userId",String.valueOf(a[0]).startsWith("d4735e3a") ? 2L : 1L,"status",1);
                case "selectUserById": return new HashMap<>(users.get((Long)a[0]));
                case "selectMerchantByUser": return null; // Fixture users are buyers, not the seller.
                case "selectAuctionById": case "lockAuctionById": return new HashMap<>(auction);
                case "lockActiveAuctionForGoods": return Arrays.asList("running","preview").contains(auction.get("status")) ? new HashMap<>(auction) : null;
                case "selectGoodsById": case "lockGoodsById": return new HashMap<>(goods);
                case "selectAddresses": return Arrays.asList(new HashMap<>(address));
                case "selectAddress": return Long.valueOf(1).equals(a[0]) ? new HashMap<>(address) : null;
                case "selectDeposit": return deposits.stream().filter(d -> d.get("userId").equals(a[1])).findFirst().orElse(null);
                case "insertDeposit": { Map<String,Object> d=new HashMap<>((Map<String,Object>)a[0]); d.put("depositId",(long)deposits.size()+1); d.put("status","frozen"); deposits.add(d); return 1; }
                case "selectAuctionDeposits": { List<Map<String,Object>> ds=new ArrayList<>(); for(Map<String,Object>d:deposits)if("frozen".equals(d.get("status")))ds.add(new HashMap<>(d)); return ds; }
                case "freezeUserBalance": case "releaseFrozenBalance": case "deductFrozenBalance": case "debitUserBalance": {
                    Map<String,Object> u=users.get((Long)a[0]); BigDecimal amount=(BigDecimal)a[1],balance=decimal(u.get("balance")),frozen=decimal(u.get("frozenBalance"));
                    String op=method.getName(); boolean sourceBalance=op.equals("freezeUserBalance")||op.equals("debitUserBalance");
                    if((sourceBalance?balance:frozen).compareTo(amount)<0)return 0;
                    u.put("balance",op.equals("releaseFrozenBalance")?balance.add(amount):sourceBalance?balance.subtract(amount):balance);
                    u.put("frozenBalance",op.equals("freezeUserBalance")?frozen.add(amount):sourceBalance?frozen:frozen.subtract(amount)); return 1;
                }
                case "updateDepositStatus": case "markDepositReview": case "resolveDepositReview": {
                    Map<String,Object> command=method.getName().equals("resolveDepositReview")?(Map<String,Object>)a[0]:null;
                    Object id=command==null?a[0]:command.get("depositId"); String from=command!=null?"review":method.getName().equals("markDepositReview")?"frozen":(String)a[1];
                    for(Map<String,Object>d:deposits)if(d.get("depositId").equals(id)&&d.get("status").equals(from)){d.put("status",command!=null?command.get("status"):method.getName().equals("markDepositReview")?"review":a[2]);return 1;} return 0;
                }
                case "insertWalletTx": ledger.add(new HashMap<>((Map<String,Object>)a[0])); return 1;
                case "selectAuctionsToStart": return new ArrayList<>();
                case "selectOrdersToAutoClose": return order!=null && "pending_payment".equals(order.get("status")) && ((Date)order.get("paymentDeadline")).before(new Date()) ? Arrays.asList(order) : new ArrayList<>();
                case "selectOrdersToAutoReceive": return new ArrayList<>();
                // These deposit/settlement fixtures explicitly simulate arrival of the deadline.
                case "selectAuctionsToFinish": auction.put("endTime",new Date(0)); return "running".equals(auction.get("status"))?Arrays.asList(map("auctionId",9L)):new ArrayList<>();
                case "finishAuction": auction.put("status",a[1]); return 1;
                case "decreaseGoodsStock": goods.put("stock",(Integer)goods.get("stock")-(Integer)a[1]); return 1;
                case "increaseGoodsStock": goods.put("stock",(Integer)goods.get("stock")+(Integer)a[1]); return 1;
                case "insertOrder": order=(Map<String,Object>)a[0];order.put("orderId",77L); orderCount++;return 1;
                // This fixture isolates trade/deposit rules; seller settlement has its own SQL/API checks.
                case "selectBusinessFeesConfig": return BusinessFees.DEFAULT_CONFIG;
                case "assignShopHost": return 0;
                case "lockTradingMerchant": return "approved";
                case "snapshotShopOrder": case "insertOrderSettlement": case "cancelOrderSettlement": return 1;
                case "lockOrderSettlement": return null;
                case "insertOrderItem": items.add(new HashMap<>((Map<String,Object>)a[0]));return 1;
                case "selectOrderItems": return items;
                case "lockOrder": return new HashMap<>(order);
                case "updateOrderStatus": if(!a[1].equals(order.get("status")))return 0; order.put("status",a[2]);return 1;
                case "selectIdempotency": return null;
                case "insertPayment": case "markPaymentSuccess": case "markWinnerBid": case "insertIdempotency": case "clearPurchasedCart": return 1;
                default: throw new AssertionError("Unexpected mapper: "+method.getName());
            }
        }
    }
}
