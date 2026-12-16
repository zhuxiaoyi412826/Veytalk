package com.im.admin.service;

import com.im.common.api.PageResult;
import com.im.common.api.ResultCode;
import com.im.common.domain.AdminWorkCommentDTO;
import com.im.common.domain.AdminWorkCommentQueryDTO;
import com.im.common.exception.BusinessException;
import com.im.common.spi.AdminWorkCommentSpi;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * 后台「全板块作品评论」治理：薄封装，全部动作经 {@link AdminWorkCommentSpi} 交给 im-live 执行。
 *
 * <p>与 {@link AdminWorkService} 同构——本类不碰任何表（星型架构：im-admin 不 import 业务 Mapper）。
 * 它唯一持有的逻辑是「模块缺席时说人话」：没装直播模块的部署里这些端点返回明确的「模块未装配」，
 * 而不是 NoSuchBeanDefinition 变出来的 5000。
 *
 * <p>响应直接透出 {@link AdminWorkCommentDTO} 不再抄一层 VO：这个 DTO 生来就是后台口径
 * （含已屏蔽行、含内部 ID、不含任何凭证），再抄一层只是把「两个类字段不一致」变成新的坑。
 */
@Service
@RequiredArgsConstructor
public class AdminWorkCommentService {

    private final ObjectProvider<AdminWorkCommentSpi> commentSpiProvider;

    public PageResult<AdminWorkCommentDTO> page(AdminWorkCommentQueryDTO query) {
        return requireSpi().page(query);
    }

    public AdminWorkCommentDTO setStatus(Long id, boolean blocked, Long operatorId, String reason) {
        return requireSpi().setStatus(id, blocked, operatorId, reason);
    }

    public void delete(Long id, Long operatorId) {
        requireSpi().delete(id, operatorId);
    }

    private AdminWorkCommentSpi requireSpi() {
        AdminWorkCommentSpi spi = commentSpiProvider.getIfAvailable();
        if (spi == null) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "直播模块未装配，后台无法管理评论");
        }
        return spi;
    }
}
