package com.ruoyi.auction.service;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import com.ruoyi.auction.mapper.AuctionMapper;
import static com.ruoyi.auction.service.TradeTermsChecks.*;

/** In-memory regression for the admin balance action. It never connects to a database or deployed API. */
public final class AdminBalanceAdjustmentChecks
{
    public static void main(String[] args) throws Exception
    {
        Fixture fixture = new Fixture();
        AuctionAdminService service = service(AuctionAdminService.class, fixture.mapper);

        reject(() -> service.update("members", 7L, map("frozenBalance", "0")));
        reject(() -> service.update("members", 7L, map("balance", "999")));
        equal(fixture.balanceWrites, 0);

        for (Map<String, Object> invalid : java.util.Arrays.asList(
                map("action", "adjust_balance", "direction", "other", "amount", "1", "reason", "测试余额调整"),
                map("action", "adjust_balance", "direction", "credit", "amount", "0", "reason", "测试余额调整"),
                map("action", "adjust_balance", "direction", "credit", "amount", "1.001", "reason", "测试余额调整"),
                map("action", "adjust_balance", "direction", "credit", "amount", "1", "reason", "短")))
        {
            reject(() -> service.action("members", 7L, invalid, "admin"));
        }
        reject(() -> service.action("members", 7L,
                map("action", "adjust_balance", "direction", "credit", "amount", "1", "reason", "测试余额调整"), ""));
        equal(fixture.balanceWrites, 0);

        service.action("members", 7L,
                map("action", "adjust_balance", "direction", "credit", "amount", "10.25", "reason", "多人竞拍测试充值", "expectedVersion", 3), "admin");
        money(fixture.user.get("balance"), "60.25");
        money(fixture.user.get("frozenBalance"), "20.00");
        equal(fixture.balanceWrites, 1);
        equal(fixture.adjustments.size(), 1);
        equal(fixture.wallet.size(), 1);
        Map<String, Object> credit = fixture.adjustments.get(0);
        equal(credit.get("direction"), "credit");
        money(credit.get("amount"), "10.25");
        money(credit.get("balanceBefore"), "50.00");
        money(credit.get("balanceAfter"), "60.25");
        equal(credit.get("reason"), "多人竞拍测试充值");
        equal(credit.get("operator"), "admin");
        equal(fixture.wallet.get(0).get("txType"), "admin_credit");
        reject(() -> service.action("members", 7L,
                map("action", "adjust_balance", "direction", "credit", "amount", "10.25", "reason", "多人竞拍测试充值", "expectedVersion", 3), "admin"));
        reject(() -> service.action("members", 7L,
                map("action", "adjust_balance", "direction", "credit", "amount", "10.25", "reason", "缺失版本不可调整"), "admin"));
        equal(fixture.balanceWrites, 1);

        service.action("members", 7L,
                map("action", "adjust_balance", "direction", "debit", "amount", "20.25", "reason", "回收多人竞拍测试余额", "expectedVersion", 4), "finance_admin");
        money(fixture.user.get("balance"), "40.00");
        money(fixture.user.get("frozenBalance"), "20.00");
        Map<String, Object> debit = fixture.adjustments.get(1);
        money(debit.get("balanceBefore"), "60.25");
        money(debit.get("balanceAfter"), "40.00");
        equal(debit.get("operator"), "finance_admin");
        equal(fixture.wallet.get(1).get("txType"), "admin_debit");

        reject(() -> service.action("members", 7L,
                map("action", "adjust_balance", "direction", "debit", "amount", "40.01", "reason", "测试余额超额扣减", "expectedVersion", 5), "admin"));
        money(fixture.user.get("balance"), "40.00");
        equal(fixture.balanceWrites, 2);
        equal(fixture.adjustments.size(), 2);
        equal(fixture.wallet.size(), 2);

        Map<String, Object> detail = service.get("members", 7L);
        equal(((List<?>) detail.get("balanceAdjustments")).size(), 2);
        System.out.println("PASS: admin balance credit/debit is validated, audited, visible in history, and never changes frozen balance");
    }

    @SuppressWarnings("unchecked")
    static final class Fixture implements InvocationHandler
    {
        final Map<String, Object> user = map("id", 7L, "userId", 7L, "phone", "13800000000",
                "nickname", "测试会员", "balance", new BigDecimal("50.00"),
                "frozenBalance", new BigDecimal("20.00"), "version", 3, "status", 1);
        final List<Map<String, Object>> adjustments = new ArrayList<Map<String, Object>>();
        final List<Map<String, Object>> wallet = new ArrayList<Map<String, Object>>();
        int balanceWrites;
        final AuctionMapper mapper = (AuctionMapper) Proxy.newProxyInstance(AuctionMapper.class.getClassLoader(),
                new Class[] { AuctionMapper.class }, this);

        @Override
        public Object invoke(Object proxy, Method method, Object[] args)
        {
            switch (method.getName())
            {
                case "selectAdminResourceById":
                case "lockUserBalanceById":
                    return new HashMap<String, Object>(user);
                case "selectBalanceAdjustments":
                    return new ArrayList<Map<String, Object>>(adjustments);
                case "selectPasswordResetAudits":
                    return new ArrayList<Map<String, Object>>();
                case "adjustUserBalance":
                    money(args[1], String.valueOf(user.get("balance")));
                    equal(args[3], user.get("version"));
                    user.put("balance", args[2]);
                    user.put("version", ((Integer) user.get("version")) + 1);
                    balanceWrites++;
                    return 1;
                case "insertBalanceAdjustment":
                {
                    Map<String, Object> entry = new HashMap<String, Object>((Map<String, Object>) args[0]);
                    long id = adjustments.size() + 1L;
                    ((Map<String, Object>) args[0]).put("adjustmentId", id);
                    entry.put("adjustmentId", id);
                    adjustments.add(entry);
                    return 1;
                }
                case "insertWalletTx":
                    wallet.add(new HashMap<String, Object>((Map<String, Object>) args[0]));
                    return 1;
                default:
                    throw new AssertionError("Unexpected mapper call: " + method.getName());
            }
        }
    }
}
