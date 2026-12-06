package com.im.common.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.util.List;

/**
 * 批量调整余额的结果汇总（V1.0.11 资金运营台），由 {@code AdminWalletSpi#batchAdjust} 返回。
 *
 * <p>之所以给「失败明细」而不是简单返回成功数：批量调整<b>不整批回滚</b>（每人一个独立
 * 事务，见 SPI 注释），操作人必须知道到底哪几个人没动到、各自为什么——否则一百人里有
 * 三人被冻结跳过，台账上就是一次「成功调整一百人」的假账。
 *
 * <p>{@code failures} 的元素格式固定为 {@code "userId: 原因"}（原因直接取业务异常文案，
 * 如「该账户资金功能已被冻结」），前端原样换行展示，不做二次解析。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class AdminBatchAdjustResultDTO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 请求名单去重后的人数（真正被逐个处理的数量） */
    private Integer attempted;

    /** 成功人数 */
    private Integer successCount;

    /** 失败人数（= failures.size()，恒等式别让前端自己数，两边口径迟早打架） */
    private Integer failCount;

    /** 失败明细，元素格式 {@code "userId: 原因"}；全成功时为空列表而不是 null */
    private List<String> failures;
}
