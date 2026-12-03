package com.im.user.service;

import com.im.common.api.PageResult;
import com.im.common.domain.GiftBriefDTO;
import com.im.user.dto.vo.AiPackageVO;
import com.im.user.dto.vo.WalletTxVO;
import com.im.user.dto.vo.WalletVO;

import java.util.List;

/**
 * 钱包与礼物目录领域服务（im-user 本地接口）。
 *
 * <p>余额原子的加减（{@link #credit}/{@link #deduct}）与业务编排（{@link #recharge}/{@link #checkin}）都收在这里；
 * 跨模块暴露给 im-live 送礼的窄接口由 {@code WalletSpiImpl} 委托本服务的余额方法与目录方法实现。
 */
public interface WalletService {

    /** 钱包功能总开关 */
    boolean enabled();

    /** 组装钱包视图：余额 + 礼物目录 + 前端所需配置 */
    WalletVO getWallet(Long userId);

    /** 取余额，钱包行不存在按 0 处理 */
    long getBalance(Long userId);

    /** 入账（充值/签到/后台调整），amount 为正数；写余额与账本流水，同事务 */
    void credit(Long userId, long amount, String type, Long refId, String remark);

    /** 扣款，amount 为正数；余额不足抛 {@code WALLET_BALANCE_NOT_ENOUGH}；写余额与账本流水，同事务 */
    void deduct(Long userId, long amount, String type, Long refId, String remark);

    /**
     * 用户之间转积分的支出（转账与发红包），amount 为正数；余额不足抛 {@code WALLET_BALANCE_NOT_ENOUGH}。
     *
     * <p>与 {@link #deduct} 的唯一区别是<b>不累加</b> {@code total_consumed}：那一列的口径是
     * 「向平台买服务的累计」（送礼等），而转账只是把钱从我的行挪到对方的行，平台没有多收一分钱。
     * 入账侧直接复用 {@link #credit}（它走的也是不污染累计充值的那条通用入账）。
     */
    void debit(Long userId, long amount, String type, Long refId, String remark);

    /** 充值：校验开关与额度上下界 → 走支付通道 → 入账；返回刷新后的钱包视图 */
    WalletVO recharge(Long userId, long amount);

    /** 每日签到：按自然日去重赠送积分；重复签到抛 {@code CHECKIN_ALREADY_DONE}；返回刷新后的钱包视图 */
    WalletVO checkin(Long userId);

    /**
     * 积分明细：本人账本流水分页，按流水 ID 倒序（新的在前）。
     *
     * <p>只读本人，没有「查别人的明细」这条路——账本里躺着的是余额快照与消费事由，
     * 属于个人数据，跨用户访问一律走后台 {@code /api/admin/wallet/tx}（要 {@code system:wallet} 权限）。
     *
     * @param type    流水类型串，空表示全部；不在码表内的串只会筛出空集，不报错
     * @param current 页码，从 1 开始
     * @param size    每页条数，实现方夹在上限内（防止把设置页的列表接口当成导账本用）
     */
    PageResult<WalletTxVO> transactions(Long userId, String type, long current, long size);

    /** 上架礼物目录，按 sort 升序 */
    List<GiftBriefDTO> giftCatalog();

    /** 取单个上架礼物；不存在或已下架返回 null */
    GiftBriefDTO findGift(Long giftId);

    /**
     * 上架的 AI 充值套餐列表（V1.0.14），按 {@code sort} 升序。供充值页渲染，只回 status=1 的。
     */
    List<AiPackageVO> listPackages();

    /**
     * 购买一个 AI 充值套餐（V1.0.14）：校验钱包开关与套餐在架 → 走支付通道模拟收款 →
     * 按 {@code points + bonus} 以 {@code recharge} 类型入账（{@code refId=packageId}）。
     *
     * @return 刷新后的钱包视图（含新余额）
     */
    WalletVO buyPackage(Long userId, Long packageId);
}
