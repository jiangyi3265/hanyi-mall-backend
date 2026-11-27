package com.ruoyi.web.controller.auction;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import com.ruoyi.auction.service.AuctionAppService;
import com.ruoyi.auction.service.CommunityPostService;
import com.ruoyi.auction.service.Kuaidi100Service;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.annotation.RateLimiter;
import com.ruoyi.common.enums.LimitType;
import com.ruoyi.common.config.RuoYiConfig;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.StringUtils;
import com.ruoyi.common.utils.file.FileUploadUtils;
import com.ruoyi.common.utils.file.FileUtils;
import com.ruoyi.common.utils.file.MimeTypeUtils;
import com.ruoyi.framework.config.ServerConfig;

/** H5 与微信小程序统一业务 API。 */
@Anonymous
@RestController
@RequestMapping("/app")
public class AuctionAppController
{
    @Autowired
    private AuctionAppService service;

    @Autowired
    private CommunityPostService communityPosts;

    @Autowired
    private Kuaidi100Service kuaidi100;

    @Autowired
    private com.ruoyi.auction.service.PayPalConfiguration displayRates;

    @Autowired
    private ServerConfig serverConfig;

    @PostMapping("/auth/register")
    public AjaxResult register(@RequestBody Map<String, Object> body,
            @RequestHeader(value = "X-Device", required = false) String device)
    {
        return AjaxResult.success(service.register(body, device));
    }

    @PostMapping("/auth/login")
    public AjaxResult login(@RequestBody Map<String, Object> body,
            @RequestHeader(value = "X-Device", required = false) String device)
    {
        return AjaxResult.success(service.login(body, device));
    }

    @PostMapping("/auth/password-reset-request")
    public AjaxResult requestPasswordReset(@RequestBody Map<String, Object> body)
    {
        service.requestPasswordReset(body);
        return AjaxResult.success("申请已提交。平台管理员核验身份后会联系您，请勿重复提交或向他人透露验证码。", null);
    }

    @PostMapping("/auth/logout")
    public AjaxResult logout(@RequestHeader(value = "X-App-Token", required = false) String token)
    {
        service.logout(token);
        return AjaxResult.success();
    }

    @PostMapping("/auth/change-password")
    public AjaxResult changePassword(@RequestHeader(value="X-App-Token",required=false) String token,
            @RequestBody Map<String,Object> body)
    {
        service.changePassword(token,body);
        return AjaxResult.success("密码已修改，请使用新密码重新登录",null);
    }

    @PostMapping("/orders/quote")
    public AjaxResult checkoutQuote(@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object> body) {
        return AjaxResult.success(service.checkoutQuote(token,body));
    }
    @PostMapping("/cart/items")
    public AjaxResult addCartItems(@RequestHeader("X-App-Token") String token,@RequestBody Map<String,Object> body) {
        service.addCartItems(token,body); return AjaxResult.success();
    }

    @GetMapping("/site-display")
    public AjaxResult siteDisplay() { return AjaxResult.success(service.siteDisplay()); }

    /** A public display quote, independent of live-room availability and payment credentials. */
    @GetMapping("/display-rate")
    public AjaxResult displayRate() { return AjaxResult.success(displayRates.displayRate()); }

    @GetMapping("/shops/{merchantId}/poster")
    public AjaxResult shopPoster(@PathVariable Long merchantId,@RequestHeader(value="X-App-Token",required=false) String token) {
        return AjaxResult.success(service.shopPoster(merchantId,token));
    }
    @PutMapping("/shops/{merchantId}/poster")
    public AjaxResult saveShopPoster(@PathVariable Long merchantId,@RequestHeader(value="X-App-Token",required=false) String token,@RequestBody Map<String,Object> body) {
        return AjaxResult.success(service.saveShopPoster(merchantId,token,body));
    }

    /** 访客也可以分享已开放店铺；图片必须通过服务端校验后提供普通 HTTPS 地址。 */
    @PostMapping("/shops/{merchantId}/poster/image")
    @RateLimiter(time=60,count=20,limitType=LimitType.IP)
    public AjaxResult exportShopPoster(@PathVariable Long merchantId, MultipartFile file) throws Exception {
        service.shopPoster(merchantId,null);
        AjaxResult result=AjaxResult.success();
        result.put("fileName",ShopPosterImageStore.save(merchantId,file));
        return result;
    }

    @GetMapping("/home")
    public AjaxResult home(@RequestHeader(value = "X-App-Token", required = false) String token)
    {
        return AjaxResult.success(service.home(token));
    }

    @PostMapping("/uploads/images")
    public AjaxResult uploadImage(@RequestHeader("X-App-Token") String token, MultipartFile file) throws Exception
    {
        service.requireUser(token);
        if (file == null || file.isEmpty())
        {
            throw new ServiceException("请选择要上传的图片");
        }
        if (file.getSize() > FileUploadUtils.IMAGE_MAX_SIZE)
        {
            throw new ServiceException("图片不能超过10MB");
        }
        if (!FileUploadUtils.hasAllowedImageSignature(file))
        {
            throw new ServiceException("图片内容与文件类型不匹配");
        }
        String fileName = FileUploadUtils.upload(RuoYiConfig.getUploadPath(), file, MimeTypeUtils.IMAGE_EXTENSION);
        AjaxResult result = AjaxResult.success();
        result.put("url", serverConfig.getUrl() + fileName);
        result.put("fileName", fileName);
        result.put("newFileName", FileUtils.getName(fileName));
        return result;
    }

    @PostMapping("/uploads/videos")
    public AjaxResult uploadVideo(@RequestHeader("X-App-Token") String token, MultipartFile file) throws Exception
    {
        service.requireUser(token);
        if (file == null || file.isEmpty())
        {
            throw new ServiceException("请选择要上传的视频");
        }
        if (!FileUploadUtils.hasAllowedVideoSignature(file))
        {
            throw new ServiceException("视频内容与文件类型不匹配");
        }
        String fileName = FileUploadUtils.upload(RuoYiConfig.getUploadPath(), file, MimeTypeUtils.VIDEO_EXTENSION);
        AjaxResult result = AjaxResult.success();
        result.put("url", serverConfig.getUrl() + fileName);
        result.put("fileName", fileName);
        result.put("newFileName", FileUtils.getName(fileName));
        return result;
    }

    @GetMapping("/page")
    public AjaxResult page(@RequestParam String route, @RequestParam(required = false) Long liveRoom,
            @RequestParam(required = false) Long id,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) String artistType,
            @RequestParam(required = false) String tab,
            @RequestParam(required = false) String targetType,
            @RequestParam(defaultValue = "false") boolean cart,
            @RequestParam(defaultValue = "1") Integer quantity,
            @RequestHeader(value = "X-App-Token", required = false) String token)
    {
        if (liveRoom != null && ("pages/artistysj/goods_add".equals(route) || "pages/bid/bid_add".equals(route)))
            return AjaxResult.success(service.liveItemForm(token, liveRoom, route, id));
        return AjaxResult.success(service.pageData(route, id, keyword, status, sort, artistType, tab, targetType, cart, quantity, token));
    }

    @GetMapping("/goods")
    public AjaxResult goods(@RequestParam(required = false) String keyword,
            @RequestParam(required = false) String sort,
            @RequestParam(defaultValue = "50") int limit)
    {
        return AjaxResult.success(service.goods(keyword, sort, limit));
    }

    @GetMapping("/goods/{goodsId}")
    public AjaxResult goodsDetail(@PathVariable Long goodsId,
            @RequestHeader(value = "X-App-Token", required = false) String token)
    {
        return AjaxResult.success(service.goodsDetail(goodsId, token));
    }

    @GetMapping("/goods/{goodsId}/related")
    public AjaxResult relatedGoods(@PathVariable Long goodsId,
            @RequestParam(defaultValue = "1") int pageNum,
            @RequestParam(defaultValue = "8") int pageSize)
    {
        return AjaxResult.success(service.relatedGoods(goodsId, pageNum, pageSize));
    }

    @PostMapping("/goods/{goodsId}/poster/image")
    @RateLimiter(time=60,count=10,limitType=LimitType.IP)
    public AjaxResult exportProductPoster(@PathVariable Long goodsId, MultipartFile file) throws Exception {
        // Only publicly viewable goods can be shared; private and unapproved listings remain protected.
        service.goodsDetail(goodsId,null);
        AjaxResult result=AjaxResult.success();
        result.put("fileName",ShopPosterImageStore.saveProduct(goodsId,file));
        return result;
    }

    @GetMapping("/cart")
    public AjaxResult cart(@RequestHeader("X-App-Token") String token)
    {
        return AjaxResult.success(service.cart(token));
    }

    @PostMapping("/cart")
    public AjaxResult addCart(@RequestHeader("X-App-Token") String token, @RequestBody Map<String, Object> body)
    {
        service.addCart(token, body);
        return AjaxResult.success();
    }

    @PutMapping("/cart/{cartId}")
    public AjaxResult updateCart(@RequestHeader("X-App-Token") String token, @PathVariable Long cartId,
            @RequestBody Map<String, Object> body)
    {
        service.updateCart(token, cartId, body);
        return AjaxResult.success();
    }

    @DeleteMapping("/cart/{cartId}")
    public AjaxResult deleteCart(@RequestHeader("X-App-Token") String token, @PathVariable Long cartId)
    {
        service.deleteCart(token, cartId);
        return AjaxResult.success();
    }

    @GetMapping("/addresses")
    public AjaxResult addresses(@RequestHeader("X-App-Token") String token)
    {
        return AjaxResult.success(service.addresses(token));
    }

    @PostMapping("/addresses")
    public AjaxResult addAddress(@RequestHeader("X-App-Token") String token, @RequestBody Map<String, Object> body)
    {
        return AjaxResult.success(service.saveAddress(token, null, body));
    }

    @PutMapping("/addresses/{addressId}")
    public AjaxResult updateAddress(@RequestHeader("X-App-Token") String token, @PathVariable Long addressId,
            @RequestBody Map<String, Object> body)
    {
        return AjaxResult.success(service.saveAddress(token, addressId, body));
    }

    @DeleteMapping("/addresses/{addressId}")
    public AjaxResult deleteAddress(@RequestHeader("X-App-Token") String token, @PathVariable Long addressId)
    {
        service.deleteAddress(token, addressId);
        return AjaxResult.success();
    }

    @PostMapping("/orders")
    public AjaxResult createOrder(@RequestHeader("X-App-Token") String token,
            @RequestHeader("Idempotency-Key") String idempotencyKey, @RequestBody Map<String, Object> body)
    {
        if (idempotencyKey != null && idempotencyKey.startsWith("live-shop:"))
            return AjaxResult.error("请从直播间橱窗提交订单");
        return AjaxResult.success(service.createOrder(token, idempotencyKey, body));
    }

    @GetMapping("/orders")
    public AjaxResult orders(@RequestHeader("X-App-Token") String token,
            @RequestParam(required = false) String status)
    {
        return AjaxResult.success(service.orders(token, status));
    }

    @GetMapping("/orders/{orderId}")
    public AjaxResult order(@RequestHeader("X-App-Token") String token, @PathVariable Long orderId)
    {
        return AjaxResult.success(service.order(token, orderId));
    }

    @PostMapping("/orders/{orderId}/cancel")
    public AjaxResult cancelOrder(@RequestHeader("X-App-Token") String token, @PathVariable Long orderId)
    {
        service.cancelOrder(token, orderId);
        return AjaxResult.success();
    }

    @PostMapping("/orders/{orderId}/confirm")
    public AjaxResult confirmOrder(@RequestHeader("X-App-Token") String token, @PathVariable Long orderId)
    {
        service.confirmReceipt(token, orderId);
        return AjaxResult.success();
    }

    @PostMapping("/orders/{orderId}/reviews")
    public AjaxResult review(@RequestHeader("X-App-Token") String token, @PathVariable Long orderId,
            @RequestBody Map<String, Object> body)
    {
        service.review(token, orderId, body);
        return AjaxResult.success();
    }

    @PostMapping("/orders/{orderId}/payments")
    public AjaxResult payment(@RequestHeader("X-App-Token") String token, @PathVariable Long orderId,
            @RequestBody Map<String, Object> body)
    {
        return AjaxResult.success(service.createPayment(token, orderId, body));
    }

    @PostMapping("/payments/callback/{channel}")
    public AjaxResult paymentCallback(@PathVariable String channel,
            @RequestHeader(value = "X-Payment-Signature", required = false) String signature,
            @RequestBody String payload)
    {
        if (!Arrays.asList("wechat", "alipay").contains(channel))
        {
            throw new ServiceException("不支持的支付回调渠道");
        }
        String secret = System.getenv("AUCTION_PAYMENT_CALLBACK_SECRET");
        if (StringUtils.isEmpty(secret))
        {
            throw new ServiceException("未配置支付回调密钥");
        }
        if (!validHmac(payload, signature, secret))
        {
            throw new ServiceException("支付回调签名无效", 401);
        }
        Map<String, Object> body;
        try
        {
            @SuppressWarnings("unchecked")
            Map<String, Object> parsed = com.alibaba.fastjson2.JSON.parseObject(payload, Map.class);
            body = parsed;
        }
        catch (Exception e)
        {
            throw new ServiceException("支付回调内容格式无效");
        }
        if (body == null || body.get("paymentNo") == null || body.get("providerTradeNo") == null
                || StringUtils.isEmpty(String.valueOf(body.get("paymentNo")))
                || StringUtils.isEmpty(String.valueOf(body.get("providerTradeNo"))))
        {
            throw new ServiceException("支付回调缺少必要参数");
        }
        String paymentNo = String.valueOf(body.get("paymentNo"));
        String providerTradeNo = String.valueOf(body.get("providerTradeNo"));
        return AjaxResult.success(service.paymentCallback(channel, paymentNo, providerTradeNo, payload));
    }

    @GetMapping("/auctions")
    public AjaxResult auctions(@RequestParam(required = false) String status)
    {
        return AjaxResult.success(service.auctions(status));
    }

    @GetMapping("/auctions/{auctionId}")
    public AjaxResult auction(@PathVariable Long auctionId, @RequestHeader(value="X-App-Token", required=false) String token)
    {
        return AjaxResult.success(service.auctionForViewer(auctionId, token));
    }

    @PostMapping("/auctions/{auctionId}/deposit")
    public AjaxResult deposit(@RequestHeader("X-App-Token") String token, @PathVariable Long auctionId,
            @RequestBody(required = false) Map<String, Object> body)
    {
        return AjaxResult.success(service.payDeposit(token, auctionId, body == null ? java.util.Collections.emptyMap() : body));
    }

    @GetMapping("/auctions/{auctionId}/participation")
    public AjaxResult participation(@RequestHeader("X-App-Token") String token, @PathVariable Long auctionId,
            @RequestParam(required = false) Long addressId)
    {
        return AjaxResult.success(service.participation(token, auctionId, addressId));
    }

    @PostMapping("/auctions/{auctionId}/bids")
    public AjaxResult bid(@RequestHeader("X-App-Token") String token, @PathVariable Long auctionId,
            @RequestBody Map<String, Object> body, HttpServletRequest request)
    {
        return AjaxResult.success(service.bid(token, auctionId, body, LiveClientIp.read(request)));
    }

    @PostMapping("/favorites/{targetType}/{targetId}")
    public AjaxResult favorite(@RequestHeader("X-App-Token") String token, @PathVariable String targetType,
            @PathVariable Long targetId)
    {
        return AjaxResult.success(Collections.singletonMap("active", service.toggleFavorite(token, targetType, targetId)));
    }

    @PostMapping("/follows/{targetType}/{targetId}")
    public AjaxResult follow(@RequestHeader("X-App-Token") String token, @PathVariable String targetType,
            @PathVariable Long targetId)
    {
        return AjaxResult.success(Collections.singletonMap("active", service.toggleFollow(token, targetType, targetId)));
    }

    @PostMapping("/posts")
    public AjaxResult post(@RequestHeader("X-App-Token") String token, @RequestBody Map<String, Object> body)
    {
        return AjaxResult.success(service.createPost(token, body));
    }

    @PostMapping("/posts/{postId}/comments")
    public AjaxResult comment(@RequestHeader("X-App-Token") String token, @PathVariable Long postId,
            @RequestBody Map<String, Object> body)
    {
        return AjaxResult.success(communityPosts.comment(token, postId, body));
    }

    @PostMapping("/posts/{postId}/like")
    public AjaxResult like(@RequestHeader("X-App-Token") String token, @PathVariable Long postId)
    {
        return AjaxResult.success(Collections.singletonMap("active", communityPosts.like(token, postId)));
    }

    @DeleteMapping("/posts/{postId}")
    public AjaxResult deletePost(@RequestHeader("X-App-Token") String token, @PathVariable Long postId)
    {
        communityPosts.deleteOwn(token, postId);
        return AjaxResult.success();
    }

    @GetMapping("/me")
    public AjaxResult me(@RequestHeader("X-App-Token") String token)
    {
        return AjaxResult.success(service.me(token));
    }

    @PutMapping("/me")
    public AjaxResult updateMe(@RequestHeader("X-App-Token") String token, @RequestBody Map<String, Object> body)
    {
        return AjaxResult.success(service.updateProfile(token, body));
    }

    @GetMapping("/seller/dashboard")
    public AjaxResult sellerDashboard(@RequestHeader("X-App-Token") String token)
    {
        return AjaxResult.success(service.sellerDashboard(token));
    }

    @GetMapping("/seller/goods")
    public AjaxResult sellerGoods(@RequestHeader("X-App-Token") String token)
    {
        return AjaxResult.success(service.sellerGoods(token));
    }

    @PostMapping("/live/rooms/{roomId}/goods")
    public AjaxResult addRoomGoods(@RequestHeader("X-App-Token") String token, @PathVariable long roomId,
            @RequestBody Map<String,Object> body) {
        return AjaxResult.success(service.addRoomGoods(token, roomId, body));
    }

    @PostMapping("/seller/funds/{action}")
    public AjaxResult shopFunds(@RequestHeader("X-App-Token") String token,@PathVariable String action,@RequestBody Map<String,Object> body) {
        return AjaxResult.success(service.shopFundsAction(token,action,body));
    }

    @PostMapping("/seller/goods")
    public AjaxResult addSellerGoods(@RequestHeader("X-App-Token") String token,
            @RequestBody Map<String, Object> body)
    {
        return AjaxResult.success(service.saveSellerGoods(token, null, body));
    }

    @PutMapping("/seller/goods/{goodsId}")
    public AjaxResult updateSellerGoods(@RequestHeader("X-App-Token") String token, @PathVariable Long goodsId,
            @RequestBody Map<String, Object> body)
    {
        return AjaxResult.success(service.saveSellerGoods(token, goodsId, body));
    }

    @PostMapping("/seller/goods/{goodsId}/visibility")
    public AjaxResult changeSellerStorefront(@RequestHeader("X-App-Token") String token,@PathVariable Long goodsId,@RequestBody Map<String,Object> body) {
        service.changeSellerStorefront(token,goodsId,body);
        return AjaxResult.success();
    }

    @PostMapping("/seller/goods/{goodsId}/convert-auction")
    public AjaxResult convertSellerGoods(@RequestHeader("X-App-Token") String token, @PathVariable Long goodsId)
    {
        service.convertSellerGoodsToAuction(token, goodsId);
        return AjaxResult.success();
    }

    @PostMapping("/seller/artists")
    public AjaxResult addSellerArtist(@RequestHeader("X-App-Token") String token,
            @RequestBody Map<String, Object> body)
    {
        return AjaxResult.success(service.createSellerArtist(token, body));
    }

    @PutMapping("/seller/artist")
    public AjaxResult updateSellerArtist(@RequestHeader("X-App-Token") String token,
            @RequestBody Map<String, Object> body)
    {
        return AjaxResult.success(service.updateSellerArtist(token, body));
    }

    @PutMapping("/seller/profile")
    public AjaxResult updateSellerProfile(@RequestHeader("X-App-Token") String token,
            @RequestBody Map<String, Object> body)
    {
        return AjaxResult.success(service.updateMerchantProfile(token, body));
    }

    @PostMapping("/seller/auctions")
    public AjaxResult addSellerAuction(@RequestHeader("X-App-Token") String token,
            @RequestBody Map<String, Object> body)
    {
        return AjaxResult.success(service.createSellerAuction(token, body));
    }

    @GetMapping("/seller/orders")
    public AjaxResult sellerOrders(@RequestHeader("X-App-Token") String token,
            @RequestParam(required = false) String status)
    {
        return AjaxResult.success(service.sellerOrders(token, status));
    }

    @PostMapping("/seller/orders/{orderId}/ship")
    public AjaxResult shipSellerOrder(@RequestHeader("X-App-Token") String token, @PathVariable Long orderId,
            @RequestBody Map<String, Object> body)
    {
        Map<String, Object> shipment = service.shipSellerOrder(token, orderId, body);
        kuaidi100.trigger(orderId);
        return AjaxResult.success(shipment);
    }

    /** Kuaidi100 calls this public endpoint when a subscribed waybill changes. */
    @PostMapping("/logistics/kuaidi100/callback")
    public Map<String, Object> kuaidi100Callback(
            @RequestParam(required = false) Long shipmentId,
            @RequestParam(required = false) String param,
            @RequestParam(required = false) String sign)
    {
        kuaidi100.callback(shipmentId, null, null, param, sign);
        Map<String, Object> response = new java.util.LinkedHashMap<String, Object>();
        response.put("result", true);
        response.put("returnCode", "200");
        response.put("code", 200);
        response.put("message", "成功");
        return response;
    }

    @PostMapping("/feedback")
    public AjaxResult feedback(@RequestHeader("X-App-Token") String token, @RequestBody Map<String, Object> body)
    {
        return AjaxResult.success(service.submitFeedback(token, body));
    }

    @PostMapping("/merchant-applications")
    public AjaxResult merchantApplication(@RequestHeader("X-App-Token") String token,
            @RequestBody Map<String, Object> body)
    {
        return AjaxResult.success(service.applyMerchant(token, body));
    }

    @PostMapping("/withdrawals")
    public AjaxResult withdrawal(@RequestHeader("X-App-Token") String token, @RequestBody Map<String, Object> body)
    {
        return AjaxResult.success(service.withdraw(token, body));
    }

    @GetMapping("/withdrawals")
    public AjaxResult withdrawals(@RequestHeader("X-App-Token") String token)
    {
        return AjaxResult.success(service.withdrawals(token));
    }

    @GetMapping("/wallet")
    public AjaxResult wallet(@RequestHeader("X-App-Token") String token)
    {
        return AjaxResult.success(service.wallet(token));
    }

    @DeleteMapping("/footprints")
    public AjaxResult clearFootprints(@RequestHeader("X-App-Token") String token)
    {
        service.clearFootprints(token);
        return AjaxResult.success();
    }

    private static boolean validHmac(String payload, String signature, String secret)
    {
        if (StringUtils.isEmpty(signature))
        {
            return false;
        }
        try
        {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] expected = toHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8))).getBytes(StandardCharsets.US_ASCII);
            return MessageDigest.isEqual(expected, signature.toLowerCase().getBytes(StandardCharsets.US_ASCII));
        }
        catch (Exception e)
        {
            return false;
        }
    }

    private static String toHex(byte[] bytes)
    {
        StringBuilder result = new StringBuilder();
        for (byte value : bytes)
        {
            result.append(String.format("%02x", value));
        }
        return result.toString();
    }
}
