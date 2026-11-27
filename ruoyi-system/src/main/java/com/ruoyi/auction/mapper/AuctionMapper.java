package com.ruoyi.auction.mapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Param;

/**
 * 拍卖商城统一数据访问层。关键交易写入由服务层事务编排。
 */
public interface AuctionMapper
{
    List<Map<String, Object>> selectRelatedGoods(Map<String, Object> query);
    long countRelatedGoods(Map<String, Object> query);
    int forfeitLiveDeposit(@org.apache.ibatis.annotations.Param("depositId") Long depositId);
    String selectShopPosterConfig(@Param("merchantId") Long merchantId);
    int updateShopPosterConfig(@Param("merchantId") Long merchantId,@Param("userId") Long userId,@Param("config") String config);
    int updateStorefrontVisibility(@Param("goodsId") Long goodsId,@Param("hidden") int hidden);
    String lockTradingMerchant(@Param("merchantId") Long merchantId);
    int snapshotShopOrder(@Param("oid") Long oid);
    int recordStoreBidOrigin(@Param("bidId") Long bidId,@Param("rid") Long rid);
    int countStoreAuctionLink(@Param("aid") Long aid,@Param("rid") Long rid);
    List<Map<String,Object>> storeProxyCandidates(@Param("aid") Long aid);
    int assignShopHost(@Param("oid") Long oid,@Param("rid") Long rid);
    Map<String,Object> shopOrderSplit(@Param("oid") Long oid);
    int creditShop(@Param("mid") Long mid,@Param("amount") BigDecimal amount);
    int creditShopHost(@Param("uid") Long uid,@Param("amount") BigDecimal amount);
    int recordShopHostIncome(@Param("oid") Long oid,@Param("uid") Long uid,@Param("amount") BigDecimal amount);
    int insertOrderSettlement(@Param("orderId") Long orderId, @Param("auctionCommissionRate") BigDecimal auctionCommissionRate, @Param("mallCommissionRate") BigDecimal mallCommissionRate);
    String selectBusinessFeesConfig();
    Long findExhibitionRegistration(@Param("userId") Long userId, @Param("content") String content);
    int updateGoodsVarietiesConfig(@Param("id") Long id, @Param("expected") String expected, @Param("value") String value, @Param("operator") String operator);
    int updateBusinessFeesConfig(@Param("id") Long id, @Param("expected") String expected, @Param("value") String value, @Param("operator") String operator);
    Map<String, Object> lockOrderSettlement(@Param("orderId") Long orderId);
    Map<String, Object> selectSettlementPayment(@Param("orderId") Long orderId);
    int completeOrderSettlement(@Param("orderId") Long orderId);
    int cancelOrderSettlement(@Param("orderId") Long orderId);
    int queueDepositRefund(@Param("orderId") Long orderId, @Param("reason") String reason);
    int settleDepositOrder(@Param("orderId") Long orderId, @Param("status") String status);
    int completeDepositOrder(@Param("orderId") Long orderId);
    int flagDepositOrder(@Param("orderId") Long orderId, @Param("message") String message);
    String selectTradeRulesConfig();
    String selectMerchantTypeConfig(@org.apache.ibatis.annotations.Param("key") String key);

    int markDepositReview(@Param("depositId") Long depositId, @Param("reason") String reason);

    int resolveDepositReview(Map<String, Object> command);

    Map<String, Object> selectUserByPhone(@Param("phone") String phone);

    Map<String, Object> lockUserByPhone(@Param("phone") String phone);
    Map<String, Object> lockUserCredentials(@Param("userId") Long userId);
    Map<String, Object> lockUserToken(@Param("userId") Long userId,@Param("tokenHash") String tokenHash);
    Map<String, Object> lockPasswordRequest(@Param("requestId") Long requestId);
    int completePasswordRequests(@Param("userId") Long userId);
    int insertPasswordResetAudit(Map<String, Object> audit);
    List<Map<String, Object>> selectPasswordResetAudits(@Param("userId") Long userId);
    int changeUserPassword(@Param("userId") Long userId, @Param("passwordHash") String passwordHash,
            @Param("version") Integer version);

    Map<String, Object> selectUserById(@Param("userId") Long userId);

    Map<String, Object> lockUserBalanceById(@Param("userId") Long userId);

    int adjustUserBalance(@Param("userId") Long userId, @Param("balanceBefore") BigDecimal balanceBefore,
            @Param("balanceAfter") BigDecimal balanceAfter, @Param("version") Integer version);

    int insertBalanceAdjustment(Map<String, Object> adjustment);

    List<Map<String, Object>> selectBalanceAdjustments(@Param("userId") Long userId);

    int updateUserProfile(Map<String, Object> profile);

    int insertUser(Map<String, Object> user);

    int recordLoginSuccess(@Param("userId") Long userId);

    int recordLoginFailure(@Param("userId") Long userId, @Param("lock") boolean lock);

    int insertToken(Map<String, Object> token);

    Map<String, Object> selectUserByToken(@Param("tokenHash") String tokenHash);

    int deleteToken(@Param("tokenHash") String tokenHash);

    int deleteExpiredTokens();

    int deleteUserTokens(@Param("userId") Long userId);

    int resetUserPassword(@Param("userId") Long userId, @Param("passwordHash") String passwordHash,
            @Param("version") Integer version);

    int countRecentPasswordResetRequests(@Param("userId") Long userId);

    List<Map<String, Object>> selectGoods(Map<String, Object> query);

    java.math.BigDecimal selectDistributionQuoteRate(@Param("goodsId") Long goodsId, @Param("viewerId") Long viewerId);

    Map<String, Object> selectGoodsById(@Param("goodsId") Long goodsId);

    Map<String, Object> lockGoodsById(@Param("goodsId") Long goodsId);

    Map<String, Object> lockActiveAuctionForGoods(@Param("goodsId") Long goodsId);

    int decreaseGoodsStock(@Param("goodsId") Long goodsId, @Param("quantity") Integer quantity,
            @Param("version") Integer version);

    int increaseGoodsStock(@Param("goodsId") Long goodsId, @Param("quantity") Integer quantity);

    List<Map<String, Object>> selectCategories();
    List<Map<String, Object>> selectGoodsCategoryOptions();

    List<Map<String, Object>> selectArtists(Map<String, Object> query);

    Map<String, Object> selectArtistById(@Param("artistId") Long artistId);

    List<Map<String, Object>> selectMerchants(Map<String, Object> query);

    Map<String, Object> selectMerchantById(@Param("merchantId") Long merchantId);

    List<Map<String, Object>> selectAuctions(Map<String, Object> query);

    Map<String, Object> selectAuctionById(@Param("auctionId") Long auctionId);

    Map<String, Object> lockAuctionById(@Param("auctionId") Long auctionId);

    int restartCancelledAuction(@Param("auctionId") Long auctionId,
        @Param("startTime") java.time.LocalDateTime startTime, @Param("endTime") java.time.LocalDateTime endTime);

    List<Map<String, Object>> selectAuctionBids(@Param("auctionId") Long auctionId);

    List<Map<String, Object>> selectUserAuctionBids(@Param("userId") Long userId);

    Map<String, Object> selectDeposit(@Param("auctionId") Long auctionId, @Param("userId") Long userId);

    List<Map<String, Object>> selectUserDeposits(@Param("userId") Long userId);

    int insertDeposit(Map<String, Object> deposit);

    int freezeUserBalance(@Param("userId") Long userId, @Param("amount") BigDecimal amount,
            @Param("version") Integer version);

    int debitUserBalance(@Param("userId") Long userId, @Param("amount") BigDecimal amount,
            @Param("version") Integer version);

    int releaseFrozenBalance(@Param("userId") Long userId, @Param("amount") BigDecimal amount);

    int deductFrozenBalance(@Param("userId") Long userId, @Param("amount") BigDecimal amount);

    int insertWalletTx(Map<String, Object> transaction);

    int markBidsOutbid(@Param("auctionId") Long auctionId);

    int insertBid(Map<String, Object> bid);

    int updateAuctionBid(@Param("auctionId") Long auctionId, @Param("amount") BigDecimal amount,
            @Param("userId") Long userId, @Param("version") Integer version, @Param("endTime") java.time.LocalDateTime endTime);

    int updateAuctionProxyBid(@Param("auctionId") Long auctionId, @Param("amount") BigDecimal amount,
            @Param("userId") Long userId, @Param("version") Integer version, @Param("endTime") java.time.LocalDateTime endTime);

    List<Map<String, Object>> selectAuctionsToStart();

    List<Map<String, Object>> selectAuctionsToFinish();

    int startAuction(@Param("auctionId") Long auctionId);

    int finishAuction(@Param("auctionId") Long auctionId, @Param("status") String status,
            @Param("version") Integer version);

    int markWinnerBid(@Param("auctionId") Long auctionId, @Param("userId") Long userId);

    List<Map<String, Object>> selectAuctionDeposits(@Param("auctionId") Long auctionId);

    int updateDepositStatus(@Param("depositId") Long depositId, @Param("fromStatus") String fromStatus,
            @Param("toStatus") String toStatus);

    List<Map<String, Object>> selectContent(Map<String, Object> query);

    Map<String, Object> selectContentById(@Param("contentId") Long contentId);

    int increaseContentViews(@Param("contentId") Long contentId);

    List<Map<String, Object>> selectPosts(Map<String, Object> query);

    List<Map<String, Object>> selectFollowingPosts(@Param("userId") Long userId);

    int countPostsByUser(@Param("userId") Long userId);

    Map<String, Object> selectPostById(@Param("postId") Long postId);

    List<Map<String, Object>> selectComments(@Param("postId") Long postId);

    int insertPost(Map<String, Object> post);

    int insertComment(Map<String, Object> comment);

    int increasePostComments(@Param("postId") Long postId);

    int insertPostLike(@Param("postId") Long postId, @Param("userId") Long userId);

    int deletePostLike(@Param("postId") Long postId, @Param("userId") Long userId);

    int updatePostLikeCount(@Param("postId") Long postId, @Param("delta") Integer delta);

    List<Map<String, Object>> selectCart(@Param("userId") Long userId);

    default Integer lockCartQuantity(Long userId, Long goodsId, Long skuId) {
        return lockCartQuantity(userId, goodsId, skuId, 0L);
    }
    Integer lockCartQuantity(@Param("userId") Long userId, @Param("goodsId") Long goodsId, @Param("skuId") Long skuId,
                             @Param("accessorySkuId") Long accessorySkuId);
    int cartComponentQuantity(@Param("userId") Long userId, @Param("goodsId") Long goodsId, @Param("skuId") Long skuId);

    int upsertCart(@Param("userId") Long userId, @Param("goodsId") Long goodsId, @Param("skuId") Long skuId,
            @Param("quantity") Integer quantity, @Param("accessorySkuId") Long accessorySkuId);

    int updateCart(@Param("cartId") Long cartId, @Param("userId") Long userId,
            @Param("quantity") Integer quantity, @Param("selected") Integer selected);

    int deleteCart(@Param("cartId") Long cartId, @Param("userId") Long userId);

    int deletePurchasedCartQuantity(@Param("userId") Long userId, @Param("goodsId") Long goodsId,
                                    @Param("skuId") Long skuId, @Param("quantity") int quantity, @Param("accessorySkuId") Long accessorySkuId);
    int subtractPurchasedCartQuantity(@Param("userId") Long userId, @Param("goodsId") Long goodsId,
                                      @Param("skuId") Long skuId, @Param("quantity") int quantity, @Param("accessorySkuId") Long accessorySkuId);

    List<Map<String, Object>> selectAddresses(@Param("userId") Long userId);

    Map<String, Object> selectAddress(@Param("addressId") Long addressId, @Param("userId") Long userId);

    int clearDefaultAddress(@Param("userId") Long userId);

    int setDefaultAddress(@Param("addressId") Long addressId, @Param("userId") Long userId);

    int insertAddress(Map<String, Object> address);

    int updateAddress(Map<String, Object> address);

    int deleteAddress(@Param("addressId") Long addressId, @Param("userId") Long userId);

    int insertOrder(Map<String, Object> order);

    int insertOrderItem(Map<String, Object> item);

    List<Map<String, Object>> selectOrders(Map<String, Object> query);

    Map<String, Object> selectOrderCounts(Map<String, Object> query);

    Map<String, Object> selectOrder(@Param("orderId") Long orderId, @Param("userId") Long userId);

    Map<String, Object> lockOrder(@Param("orderId") Long orderId, @Param("userId") Long userId);

    List<Map<String, Object>> selectOrderItems(@Param("orderId") Long orderId);

    int updateOrderStatus(@Param("orderId") Long orderId, @Param("fromStatus") String fromStatus,
            @Param("toStatus") String toStatus, @Param("timeColumn") String timeColumn,
            @Param("version") Integer version);

    List<Map<String, Object>> selectOrdersToAutoClose();

    List<Map<String, Object>> selectOrdersToAutoReceive();

    int insertPayment(Map<String, Object> payment);

    Map<String, Object> selectPaymentByNo(@Param("paymentNo") String paymentNo);

    int markPaymentSuccess(@Param("paymentNo") String paymentNo, @Param("providerTradeNo") String providerTradeNo,
            @Param("payload") String payload);

    int insertShipment(Map<String, Object> shipment);

    Map<String, Object> selectShipment(@Param("orderId") Long orderId);

    int insertReview(Map<String, Object> review);

    List<Map<String, Object>> selectReviews(@Param("goodsId") Long goodsId);

    Map<String, Object> selectReviewByOrder(@Param("orderId") Long orderId);

    Map<String, Object> selectIdempotency(@Param("userId") Long userId, @Param("operation") String operation,
            @Param("requestKey") String requestKey);

    int insertIdempotency(Map<String, Object> entry);

    int toggleFavoriteInsert(@Param("userId") Long userId, @Param("targetType") String targetType,
            @Param("targetId") Long targetId);

    int toggleFavoriteDelete(@Param("userId") Long userId, @Param("targetType") String targetType,
            @Param("targetId") Long targetId);

    int countFavorite(@Param("userId") Long userId, @Param("targetType") String targetType,
            @Param("targetId") Long targetId);

    List<Map<String, Object>> selectFavorites(@Param("userId") Long userId);

    int toggleFollowInsert(@Param("userId") Long userId, @Param("targetType") String targetType,
            @Param("targetId") Long targetId);

    int toggleFollowDelete(@Param("userId") Long userId, @Param("targetType") String targetType,
            @Param("targetId") Long targetId);

    int countFollow(@Param("userId") Long userId, @Param("targetType") String targetType,
            @Param("targetId") Long targetId);

    int syncArtistFollowerCount(@Param("artistId") Long artistId);

    List<Map<String, Object>> selectFollowing(@Param("userId") Long userId);

    List<Map<String, Object>> selectFollowers(@Param("targetType") String targetType,
            @Param("targetId") Long targetId);

    List<Map<String, Object>> selectTeamMembers(@Param("userId") Long userId,
            @Param("indirect") boolean indirect);

    int upsertFootprint(@Param("userId") Long userId, @Param("targetType") String targetType,
            @Param("targetId") Long targetId);

    List<Map<String, Object>> selectFootprints(@Param("userId") Long userId);

    int clearFootprints(@Param("userId") Long userId);

    int insertFeedback(Map<String, Object> feedback);

    List<Map<String, Object>> selectFeedback(@Param("userId") Long userId);

    int insertMerchantApplication(Map<String, Object> merchant);

    Map<String, Object> selectMerchantByUser(@Param("userId") Long userId);

    int insertSellerGoods(Map<String, Object> goods);

    int updateSellerGoods(Map<String, Object> goods);

    int insertSellerArtist(Map<String, Object> artist);

    Map<String, Object> selectFirstArtistByMerchant(@Param("merchantId") Long merchantId);

    int updateSellerArtist(Map<String, Object> artist);

    int updateMerchantProfile(Map<String, Object> merchant);

    int insertSellerAuction(Map<String, Object> auction);

    int insertContentSubmission(Map<String, Object> content);
    Long lockContent(Long contentId);
    List<Map<String,Object>> selectMerchantArticles(Map<String,Object> query);
    int insertMerchantArticle(Map<String,Object> article);
    int resubmitMerchantArticle(Map<String,Object> article);

    Map<String, Object> selectOrderForMerchant(@Param("orderId") Long orderId,
            @Param("merchantId") Long merchantId);

    List<Map<String, Object>> selectWalletTransactions(@Param("userId") Long userId);

    int insertWithdrawal(Map<String, Object> withdrawal);

    List<Map<String, Object>> selectWithdrawals(@Param("userId") Long userId);

    Map<String, Object> selectMemberProgress(@Param("userId") Long userId);

    Map<String, Object> selectMineStats(@Param("userId") Long userId);

    Map<String, Object> selectDashboardStats();

    List<Map<String, Object>> selectDashboardTrend();

    List<Map<String, Object>> selectRecentOrders();

    List<Map<String, Object>> selectAdminResource(Map<String, Object> query);

    Map<String, Object> selectAdminResourceById(Map<String, Object> query);

    int insertAdminResource(Map<String, Object> command);

    int updateAdminResource(Map<String, Object> command);

    int deleteAdminResource(Map<String, Object> command);

    Map<String,Object> selectPlatformShop();
    Map<String,Object> selectLiveMerchantForHost(@Param("roomId") Long roomId,@Param("userId") Long userId,@Param("goodsId") Long goodsId);
    List<Map<String,Object>> selectMerchantOptions();
    List<Map<String,Object>> selectAuctionGoodsOptions(Map<String,Object> query);
    int convertGoodsToAuction(@Param("goodsId") Long goodsId,@Param("merchantId") Long merchantId);

    List<Map<String,Object>> selectGoodsSkus(@Param("goodsId") Long goodsId);
    Map<String,Object> selectGoodsSku(@Param("goodsId") Long goodsId,@Param("skuId") Long skuId);
    int countOpenGoodsOrders(@Param("goodsId") Long goodsId);
    int retireGoodsSkus(@Param("goodsId") Long goodsId);
    int insertGoodsSku(Map<String,Object> row);
    int updateGoodsSku(Map<String,Object> row);
    int syncGoodsSkuMode(@Param("goodsId") Long goodsId,@Param("enabled") int enabled);
    int decreaseSkuStock(@Param("goodsId") Long goodsId,@Param("skuId") Long skuId,@Param("quantity") int quantity);
    int increaseSkuStock(@Param("goodsId") Long goodsId,@Param("skuId") Long skuId,@Param("quantity") int quantity);
    int decreasePairStock(@Param("goodsId") Long goodsId, @Param("quantity") int quantity, @Param("version") int version);
    int restoreSkuGoodsStock(@Param("goodsId") Long goodsId,@Param("quantity") int quantity);
}
