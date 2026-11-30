package com.im.common.spi;

import com.im.common.api.PageResult;
import com.im.common.domain.AdminLoginRecordDTO;
import com.im.common.domain.AdminRoleDTO;
import com.im.common.domain.AdminUserDTO;
import com.im.common.domain.AdminUserEditDTO;
import com.im.common.domain.AdminUserQueryDTO;

import java.util.Collection;
import java.util.List;

/**
 * 后台用户管理契约，由 im-user 实现。
 *
 * <p>星型架构下 im-admin 不能引 {@code UserMapper}，但它确实需要「按关键词翻页找用户」、「批量拿回一批
 * 用户的账号状态」和「禁用/恢复账号」这几件只有用户模块能做的事。<b>后台依旧改不了密码、
 * 改不了昵称</b>：前者等于把「知道账号即可接管账号」做成常规操作，后者会绕过敏感词校验——
 * 昵称只走 {@link #markViolation} 那条「重置为随机名、本人重设后解除」的链路。
 * 1.0.10 新增的代改能力（{@link #updateProfileByAdmin}）只覆盖账号/手机号/头像三项，
 * 每一次都落服务端日志（谁改的、改成什么、哪个操作人）。
 *
 * <p>四期第三批把「封禁时长」加进来时，<b>没有</b>新增方法而是给 {@code setDisabled} 加了
 * 一个可空参数并留了一个四参 {@code default} 重载：既没打断存量调用方（举报处置那侧继续传
 * {@code null} 就是永久），也没在本契约上多开一个能改账号状态的口子。
 *
 * <p>实现方的三条硬约束（写在接口上而不是只写在 im-user 的实现注释里，因为换个人实现也要守）：
 * <ul>
 *   <li>分页大小与关键词长度要自己夹上限，调用方（后台）传来的参数不可信；</li>
 *   <li>排序口径写死为注册时间倒序，不接受外部传入的 order by；</li>
 *   <li>{@code phone} 必须脱敏后再返回。</li>
 * </ul>
 */
public interface AdminUserSpi {

    /**
     * 翻页查用户。
     */
    PageResult<AdminUserDTO> pageUsers(AdminUserQueryDTO query);

    /**
     * 查单个用户的后台档案。
     *
     * @return 不存在时返回 {@code null}
     */
    AdminUserDTO detail(Long userId);

    /**
     * 批量取后台档案，给举报队列与看板上的「被举报人现在什么状态」用。
     *
     * <p>为什么需要一个批量方法而不是让调用方逐行 {@link #detail}：
     * 一屏二十行就是二十次查询，而这个接口存在的理由恰好是「后台不能自己去 join 用户表」，
     * 于是 N+1 只能在这里堵掉。不存在的 ID 直接出现在结果里（缺失项不补一个空对象），
     * 调用方把「查不到」当作「账号已注销」处理。
     *
     * @param userIds 调用方应控住规模（后台一屏最多 100 行），为空直接返回空列表
     */
    List<AdminUserDTO> listByIds(Collection<Long> userIds);

    /**
     * 禁用 / 恢复账号（不限时，即<b>永久封禁</b>）。给不关心时长的调用方用，
     * 等价于 {@code setDisabled(userId, disabled, operatorId, reason, null)}。
     */
    default AdminUserDTO setDisabled(Long userId, boolean disabled, Long operatorId, String reason) {
        return setDisabled(userId, disabled, operatorId, reason, null);
    }

    /**
     * 禁用 / 恢复账号。
     *
     * <p>禁用即把 {@code im_user.status} 置 0，同时踢掉该用户的全部 WebSocket 连接：
     * 不踢的话，他手上那条长连接还能继续收发消息，「禁用」要等到下次登录才生效，
     * 那是个会说谎的按钮。
     *
     * <p>实现方应保证幂等（重复禁用返回当前状态即可），并拒绝两种危险调用：
     * 禁用自己、禁用最后一个管理员账号。
     *
     * <p>关于 {@code disableMinutes}：到期时间由<b>服务端时钟</b>算，不把绝对时间当参数传——
     * 管理员浏览器上的时间不可信，而一个提前一小时的「到期」就是提前解封。
     * 到期后的自动解封由 im-user 自己的定时任务完成，<b>不经过本契约</b>：
     * 把一个「批量改账号状态」的方法开到 SPI 上，等于给每个依赖这个契约的模块都开了那扇门。
     *
     * @param userId         目标用户
     * @param disabled       {@code true} 禁用，{@code false} 恢复
     * @param operatorId     操作管理员，用于审计日志与自我豁免判定
     * @param reason         事由，会写进服务端日志
     * @param disableMinutes 封禁时长（分钟）；{@code null} 或非正数表示永久封禁。
     *                       仅在 {@code disabled=true} 时有意义，恢复时本列会被清空
     * @return 处置后的用户档案
     */
    AdminUserDTO setDisabled(Long userId, boolean disabled, Long operatorId, String reason, Long disableMinutes);

    /* ==================== 后台角色分配（二期） ==================== */

    /**
     * 列出可分配的角色（{@code status=1} 且未删除）。给后台「配角色」的下拉用。
     */
    List<AdminRoleDTO> listRoles();

    /**
     * 查某个用户当前持有的角色主键。
     */
    List<Long> listUserRoleIds(Long userId);

    /**
     * 用传入的角色集合<b>整体替换</b>该用户的角色，改完必须失效该用户的权限缓存。
     *
     * <p>实现方要守住三条：
     * <ul>
     *   <li><b>拒绝改自己的角色</b>（{@code userId.equals(operatorId)}）：超管把自己从 admin 摘下来
     *       等于把后台门锁上并从里面拆钥匙，与 {@link #setDisabled} 的自我豁免同一理由；</li>
     *   <li>若这次改动会让某个<b>可用的 admin 角色持有者</b>不再持有 admin、且他是最后一个可用管理员，
     *       要拒绝（后台不能因这次改动变成无人可登录）；</li>
     *   <li>写库成功后调用权限数据源的 {@code evictCache(userId)}，否则对方最长要 30 分钟后才生效。</li>
     * </ul>
     *
     * @param userId     目标用户
     * @param roleIds    期望的角色主键集合（整体替换语义，空集=清空全部角色）
     * @param operatorId 操作管理员，用于自我豁免判定与日志
     * @return 变更后的角色主键集合
     */
    List<Long> setUserRoles(Long userId, List<Long> roleIds, Long operatorId);

    /* ==================== 用户详情弹窗与违规处置（1.0.10） ==================== */

    /**
     * 某个账号的登录与设备变动记录（后台「历史登录」弹窗），按发生时间倒序。
     *
     * <p>★ 只到 IP 不到城市：服务端没有任何归属地库，编不出城市名。
     * 实现方自己夹 limit 上限（与用户侧 {@code /api/device/records} 同源），调用方传来的数字不可信。
     */
    List<AdminLoginRecordDTO> listLoginRecords(Long userId, int limit);

    /**
     * 后台代改用户资料：账号 / 手机号 / 头像，{@code null} 的列不动。
     *
     * <p>实现方必须守住与用户自助入口同一套硬约束：账号格式与唯一性、手机号格式与
     * 唯一性（空串=解绑）、头像长度上限；改完必须失效该用户的简报缓存
     * （{@code im:user:brief:*}），否则全站几十处昵称/头像渲染最长 30 分钟还拿旧值。
     * 每次变更落服务端日志（operatorId 与改前改后）。
     *
     * @return 变更后的档案；用户不存在返回 {@code null}
     */
    AdminUserDTO updateProfileByAdmin(Long userId, AdminUserEditDTO edit, Long operatorId);

    /**
     * 违规标记：把昵称重置为随机用户名、/或清除头像，并通知用户本人。
     *
     * <p>这是「以随机用户名代替」的实现路径：真实改写 {@code im_user.nickname} 为
     * 「用户+4位随机数」而不是展示层遮罩（全站昵称都从用户简报取数，遮罩要么漏一处
     * 要么把缓存体系改一遍）；违规原文不保留，事由写进 {@code violation_reason}。
     * 解除由用户本人完成：重新设置昵称清 bit0、重传头像清 bit1，两半各自解除；
     * 解除逻辑在 {@code UserServiceImpl.updateProfile/updateAvatar}，不在本契约上开「撤销标记」的口子——
     * 后台能一键恢复原昵称的话，「不保留违规原文」这件事就白说了。
     *
     * <p>实现方要做的三件事：写库（violation_type 按位或上 scope、reason、time）、
     * 失效简报缓存、推 {@code notify(bizType=profile-violation)} 帧（用户不在线则静默，
     * 他下次登录看资料页横幅也能知道）。重复标记是覆盖语义（换事由与范围），不是报错。
     *
     * @param scope      违规范围位：{@code AdminUserDTO.VIOLATION_NICKNAME} /
     *                   {@code VIOLATION_AVATAR} / 两者按位或；越界由实现方拒绝
     * @param reason     事由，必填（它要送达用户本人，空事由等于「平台说你违规但不告诉你为什么」）
     * @param operatorId 操作管理员，进服务端日志
     * @return 处置后的档案
     */
    AdminUserDTO markViolation(Long userId, int scope, String reason, Long operatorId);
}
