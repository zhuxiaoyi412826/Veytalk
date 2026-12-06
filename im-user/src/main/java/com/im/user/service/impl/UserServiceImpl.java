package com.im.user.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.im.common.api.PageResult;
import com.im.common.api.ResultCode;
import com.im.common.cache.ThreeLevelCache;
import com.im.common.constant.ImConstants;
import com.im.common.exception.BusinessException;
import com.im.common.security.PasswordEncryptor;
import com.im.common.spi.FriendRelationSpi;
import com.im.common.spi.OnlineStatusSpi;
import com.im.common.spi.PermissionProvider;
import com.im.common.spi.SystemContactSpi;
import com.im.common.spi.UserDataEraseSpi;
import com.im.common.util.TextUtil;
import com.im.user.convert.UserConvert;
import com.im.user.dto.req.BindPhoneRequest;
import com.im.user.dto.req.ChangePasswordRequest;
import com.im.user.dto.req.SendSmsRequest;
import com.im.user.dto.req.UpdateProfileRequest;
import com.im.user.dto.req.UserSearchQuery;
import com.im.user.dto.vo.UserCardVO;
import com.im.user.dto.vo.UserVO;
import com.im.user.entity.User;
import com.im.user.entity.UserProfile;
import com.im.user.entity.UserRole;
import com.im.user.mapper.RoleMapper;
import com.im.user.mapper.UserMapper;
import com.im.user.mapper.UserRoleMapper;
import com.im.user.service.CaptchaService;
import com.im.user.service.DatingProfileService;
import com.im.user.service.UserService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 用户领域服务实现。
 *
 * <p>好友关系字段通过 {@link FriendRelationSpi} 按需注入：im-friend 未装配时（例如只跑用户模块的测试）
 * 卡片仍能正常返回，只是关系标记全部为 false。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UserServiceImpl implements UserService {

    private final UserMapper userMapper;
    private final UserRoleMapper userRoleMapper;
    private final RoleMapper roleMapper;
    private final PasswordEncryptor passwordEncryptor;
    private final OnlineStatusSpi onlineStatusSpi;
    private final PermissionProvider permissionProvider;
    private final ObjectProvider<FriendRelationSpi> friendRelationSpiProvider;
    /** 绑定手机号时需校验短信验证码；CaptchaService 不依赖 UserService，无循环依赖 */
    private final CaptchaService captchaService;
    /** 资料变更后失效 UserQuerySpiImpl 写入的三级缓存，key 前缀收口在 ImConstants */
    private final ThreeLevelCache cache;
    /** 账号注销时收集各模块的数据清除实现；某模块未装配则该模块不参与级联（im-user 单独跑不报错） */
    private final ObjectProvider<UserDataEraseSpi> userDataEraseSpiProvider;
    /** 新用户注册后装配客服/文件传输助手两个保留联系人；im-friend 未装配时该步骤自动跳过 */
    private final ObjectProvider<SystemContactSpi> systemContactSpiProvider;
    /** 资料卡的在线状态要按对方的 {@code show_online} 收口；这里只用它的只读方法，不构成循环依赖 */
    private final DatingProfileService datingProfileService;

    @Override
    public User requireById(Long userId) {
        User user = userId == null ? null : userMapper.selectById(userId);
        if (user == null) {
            throw new BusinessException(ResultCode.USER_NOT_FOUND);
        }
        return user;
    }

    @Override
    public User findByUsername(String username) {
        if (TextUtil.isBlank(username)) {
            return null;
        }
        return userMapper.selectOne(Wrappers.<User>lambdaQuery()
                .eq(User::getUsername, username.trim())
                .last("LIMIT 1"));
    }

    @Override
    public User findByPhone(String phone) {
        if (TextUtil.isBlank(phone)) {
            return null;
        }
        return userMapper.selectOne(Wrappers.<User>lambdaQuery()
                .eq(User::getPhone, phone.trim())
                .last("LIMIT 1"));
    }

    @Override
    public User findByEmail(String email) {
        if (TextUtil.isBlank(email)) {
            return null;
        }
        return userMapper.selectOne(Wrappers.<User>lambdaQuery()
                .eq(User::getEmail, email.trim())
                .last("LIMIT 1"));
    }

    @Override
    public User findByAccount(String account) {
        if (TextUtil.isBlank(account)) {
            return null;
        }
        String value = account.trim();
        User user = findByUsername(value);
        return user != null ? user : findByPhone(value);
    }

    @Override
    public boolean existsUsername(String username) {
        return TextUtil.isNotBlank(username) && userMapper.exists(Wrappers.<User>lambdaQuery()
                .eq(User::getUsername, username.trim()));
    }

    @Override
    public boolean existsPhone(String phone) {
        return TextUtil.isNotBlank(phone) && userMapper.exists(Wrappers.<User>lambdaQuery()
                .eq(User::getPhone, phone.trim()));
    }

    @Override
    public boolean existsEmail(String email) {
        return TextUtil.isNotBlank(email) && userMapper.exists(Wrappers.<User>lambdaQuery()
                .eq(User::getEmail, email.trim()));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public User createUser(String username, String rawPassword, String nickname, String phone, String email) {
        String account = username == null ? null : username.trim();
        if (TextUtil.isBlank(account)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "账号不能为空");
        }
        BusinessException.throwIf(existsUsername(account), ResultCode.USER_ALREADY_EXISTS);
        BusinessException.throwIf(existsPhone(phone), ResultCode.USER_PHONE_EXISTS);
        BusinessException.throwIf(existsEmail(email), ResultCode.USER_EMAIL_EXISTS);

        User user = new User();
        user.setUsername(account);
        user.setPassword(passwordEncryptor.encode(rawPassword));
        user.setNickname(TextUtil.isBlank(nickname) ? account : nickname.trim());
        user.setPhone(TextUtil.isBlank(phone) ? null : phone.trim());
        user.setEmail(TextUtil.isBlank(email) ? null : email.trim());
        user.setGender(User.GENDER_UNKNOWN);
        user.setStatus(User.STATUS_NORMAL);
        userMapper.insert(user);

        bindDefaultRole(user.getId());
        provisionSystemContacts(user.getId());
        log.info("新用户注册成功: userId={}, username={}", user.getId(), user.getUsername());
        return user;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public User createAutoUser(String username, String nickname, String phone, String email) {
        String account = username == null ? null : username.trim();
        if (TextUtil.isBlank(account)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "账号不能为空");
        }
        BusinessException.throwIf(existsUsername(account), ResultCode.USER_ALREADY_EXISTS);
        BusinessException.throwIf(existsPhone(phone), ResultCode.USER_PHONE_EXISTS);
        BusinessException.throwIf(existsEmail(email), ResultCode.USER_EMAIL_EXISTS);

        User user = new User();
        user.setUsername(account);
        // 写入哨兵而非有效密文：这类账号无法用密码登录，直到用户首次设置密码
        user.setPassword(User.NO_PASSWORD);
        user.setNickname(TextUtil.isBlank(nickname) ? account : nickname.trim());
        user.setPhone(TextUtil.isBlank(phone) ? null : phone.trim());
        user.setEmail(TextUtil.isBlank(email) ? null : email.trim());
        user.setGender(User.GENDER_UNKNOWN);
        user.setStatus(User.STATUS_NORMAL);
        userMapper.insert(user);

        bindDefaultRole(user.getId());
        provisionSystemContacts(user.getId());
        log.info("验证码登录自动建号: userId={}, username={}", user.getId(), user.getUsername());
        return user;
    }

    /**
     * 绑定注册默认角色；种子数据缺失时只告警不阻断注册。
     */
    private void bindDefaultRole(Long userId) {
        Long roleId = roleMapper.selectIdByRoleCode(ImConstants.ROLE_USER);
        if (roleId == null) {
            log.warn("未找到默认角色 {}，请确认已执行 sql/im_data.sql", ImConstants.ROLE_USER);
            return;
        }
        userRoleMapper.insert(new UserRole(userId, roleId));
    }

    /**
     * 注册事务提交后装配系统保留联系人（客服 + 文件传输助手）。
     *
     * <p>挂到 afterCommit 而非就地执行：关系与会话的建立在 im-friend / im-conversation 各自带事务，
     * 且都属于「注册成功后才该发生」的副作用——放在提交前会与注册主事务抢同一连接的语义、提交失败又留下脏关系。
     * best-effort：任何异常都只记日志，绝不回拖已成功的注册。
     */
    private void provisionSystemContacts(Long userId) {
        SystemContactSpi spi = systemContactSpiProvider.getIfAvailable();
        if (spi == null) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    safeProvision(spi, userId);
                }
            });
        } else {
            safeProvision(spi, userId);
        }
    }

    private void safeProvision(SystemContactSpi spi, Long userId) {
        try {
            spi.provisionContacts(userId);
        } catch (Exception e) {
            log.warn("[系统联系人] 注册后装配失败: userId={}, {}", userId, e.getMessage());
        }
    }

    @Override
    public UserVO getProfile(Long userId) {
        UserVO vo = UserConvert.toVO(requireById(userId));
        vo.setOnline(isOnline(userId));
        vo.setRoles(listRoles(userId));
        vo.setPermissions(listPermissions(userId));
        return vo;
    }

    @Override
    public UserVO updateProfile(Long userId, UpdateProfileRequest request) {
        User current = requireById(userId);
        User patch = new User();
        patch.setId(userId);
        boolean changed = false;
        boolean nicknameChanged = false;
        boolean avatarChanged = false;

        if (TextUtil.isNotBlank(request.getNickname())) {
            patch.setNickname(request.getNickname().trim());
            nicknameChanged = !request.getNickname().trim().equals(current.getNickname());
            changed = true;
        }
        if (request.getAvatar() != null) {
            patch.setAvatar(TextUtil.sanitize(request.getAvatar(), 512));
            avatarChanged = !patch.getAvatar().equals(current.getAvatar());
            changed = true;
        }
        if (request.getGender() != null) {
            patch.setGender(request.getGender());
            changed = true;
        }
        if (request.getSignature() != null) {
            patch.setSignature(TextUtil.sanitize(request.getSignature(), 255));
            changed = true;
        }
        if (request.getEmail() != null) {
            patch.setEmail(request.getEmail().trim());
            changed = true;
        }
        if (!changed) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "没有需要修改的字段");
        }
        userMapper.updateById(patch);
        // 本人重设被后台重置的昵称/清除的头像即视为整改完成，自动解除对应违规位
        clearViolationBits(userId, current, nicknameChanged, avatarChanged);
        cache.evict(ImConstants.CACHE_USER_BRIEF_PREFIX + userId);
        return getProfile(userId);
    }

    /**
     * 用户本人重设资料后清掉对应的违规标记位（见 {@code User#violationType} 语义）。
     *
     * <p>后台 {@code markViolation} 只写不删：解除的唯一途径是用户自己重新设置昵称/头像，
     * 这里就是那条路。两个位都清掉时把事由与时间一并置 null，避免残留作废信息。
     */
    private void clearViolationBits(Long userId, User current, boolean nicknameChanged, boolean avatarChanged) {
        Integer type = current.getViolationType();
        if (type == null || type == 0) {
            return;
        }
        int left = type;
        if (nicknameChanged) {
            left &= ~User.VIOLATION_NICKNAME;
        }
        if (avatarChanged) {
            left &= ~User.VIOLATION_AVATAR;
        }
        if (left == type) {
            return;
        }
        userMapper.update(null, Wrappers.<User>lambdaUpdate()
                .eq(User::getId, userId)
                .set(User::getViolationType, left)
                .set(User::getViolationReason, left == 0 ? null : current.getViolationReason())
                .set(User::getViolationTime, left == 0 ? null : current.getViolationTime()));
        log.info("用户 {} 重设资料，违规标记 {} -> {}", userId, type, left);
    }

    @Override
    public void changePassword(Long userId, ChangePasswordRequest request) {
        User user = requireById(userId);
        // 哨兵密码 = 验证码登录自动建号、从未设置过密码：允许直接设置新密码，不校验原密码。
        // 已经设过密码的账号仍必须提供正确的原密码，避免登录态被盗后直接改密。
        boolean firstTimeSet = User.NO_PASSWORD.equals(user.getPassword());
        if (!firstTimeSet) {
            if (TextUtil.isBlank(request.getOldPassword())
                    || !passwordEncryptor.matches(request.getOldPassword(), user.getPassword())) {
                throw new BusinessException(ResultCode.USER_OLD_PASSWORD_ERROR);
            }
            if (request.getOldPassword().equals(request.getNewPassword())) {
                throw new BusinessException(ResultCode.BAD_REQUEST, "新密码不能与原密码相同");
            }
        }
        User patch = new User();
        patch.setId(userId);
        patch.setPassword(passwordEncryptor.encode(request.getNewPassword()));
        userMapper.updateById(patch);
        log.info("用户 {} {}密码成功", userId, firstTimeSet ? "首次设置" : "修改");
    }

    @Override
    public void resetPassword(Long userId, String newPassword) {
        User user = requireById(userId);
        // 不校验原密码：用户正是因为忘了密码才走这条路，身份由验证码保证。
        // 但仍拒绝「新旧密码相同」：否则找回密码能变成一次空操作，
        // 用户以为改成功了，实际密码没变，下次依旧登不进去。
        if (!User.NO_PASSWORD.equals(user.getPassword())
                && passwordEncryptor.matches(newPassword, user.getPassword())) {
            throw new BusinessException(ResultCode.PASSWORD_RESET_NEW_SAME);
        }
        User patch = new User();
        patch.setId(userId);
        patch.setPassword(passwordEncryptor.encode(newPassword));
        userMapper.updateById(patch);
        log.info("用户 {} 凭验证码重置密码成功", userId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void bindPhone(Long userId, BindPhoneRequest request) {
        User user = requireById(userId);
        String phone = request.getPhone().trim();
        // 先校验短信验证码（一次性消费），再判断占用，避免验证码被无效请求白白消耗；
        // 场景必须是 bind，与发码时一致，否则在分场景的 Redis 键里根本找不到这个码
        captchaService.verifySms(SendSmsRequest.SCENE_BIND, phone, request.getSmsCode());
        User occupied = findByPhone(phone);
        if (occupied != null && !occupied.getId().equals(userId)) {
            throw new BusinessException(ResultCode.USER_PHONE_EXISTS);
        }
        if (phone.equals(user.getPhone())) {
            // 已经是当前手机号，幂等返回，不重复写库
            return;
        }
        User patch = new User();
        patch.setId(userId);
        patch.setPhone(phone);
        userMapper.updateById(patch);
        log.info("用户 {} 绑定手机号 {}", userId, TextUtil.maskPhone(phone));
    }

    @Override
    public void updateAvatar(Long userId, String avatarUrl) {
        User current = userMapper.selectById(userId);
        User patch = new User();
        patch.setId(userId);
        patch.setAvatar(avatarUrl);
        userMapper.updateById(patch);
        if (current != null && avatarUrl != null && !avatarUrl.equals(current.getAvatar())) {
            // 头像被后台以违规为由清除后，用户重传新头像即完成整改，解除头像违规位
            clearViolationBits(userId, current, false, true);
        }
        cache.evict(ImConstants.CACHE_USER_BRIEF_PREFIX + userId);
    }

    @Override
    public void touchLogin(Long userId, String ip) {
        User patch = new User();
        patch.setId(userId);
        patch.setLastLoginTime(LocalDateTime.now());
        patch.setLastLoginIp(ip);
        userMapper.updateById(patch);
    }

    @Override
    public PageResult<UserCardVO> search(UserSearchQuery query, Long currentUserId) {
        Page<User> page = query.toPage();
        String keyword = query.getKeyword() == null ? "" : query.getKeyword().trim();
        if (keyword.isEmpty()) {
            return PageResult.empty(page.getCurrent(), page.getSize());
        }

        LambdaQueryWrapper<User> wrapper = Wrappers.<User>lambdaQuery()
                .eq(User::getStatus, User.STATUS_NORMAL)
                // 保留账号（客服/文件传输助手）不对外可搜，避免被普通用户乱加、乱发消息
                .notIn(User::getId, ImConstants.SYSTEM_CONTACT_IDS);
        wrapper.and(w -> {
            w.like(User::getUsername, keyword).or().like(User::getNickname, keyword);
            // 精确模式下手机号走全等，避免模糊匹配泄露号段
            if (query.isExact()) {
                w.or().eq(User::getPhone, keyword);
            } else {
                w.or().like(User::getPhone, keyword);
            }
        });
        if (currentUserId != null) {
            wrapper.ne(User::getId, currentUserId);
        }
        wrapper.orderByDesc(User::getId);
        userMapper.selectPage(page, wrapper);

        List<User> records = page.getRecords();
        Set<Long> onlineIds = records.isEmpty()
                ? Collections.emptySet()
                : new HashSet<>(onlineStatusSpi.filterOnline(records.stream().map(User::getId).toList()));
        // 一次批量取回整页的交友资料：逐行读会在每页上多加 size 次查询，而收口在线状态每行都要用
        Map<Long, UserProfile> profileMap = records.isEmpty()
                ? Collections.emptyMap()
                : datingProfileService.findMap(records.stream().map(User::getId).toList());
        List<UserCardVO> cards = records.stream()
                .map(user -> buildCard(user, onlineIds.contains(user.getId()), currentUserId,
                        profileMap.get(user.getId())))
                .toList();
        return PageResult.of(cards, page.getTotal(), page.getCurrent(), page.getSize());
    }

    @Override
    public UserCardVO getCard(Long targetUserId, Long currentUserId) {
        User target = requireById(targetUserId);
        return buildCard(target, isOnline(targetUserId), currentUserId, datingProfileService.find(targetUserId));
    }

    /**
     * 组装资料卡片、补齐好友关系，并按对方的隐私开关收口在线状态。
     *
     * <p>收口放在这里而不是各条查询里：{@code online} 在本系统只有这一个出口，所有列表与卡片都经过
     * 这个方法，在这里判一次就全覆盖；交给前端判断等于每个页面各写一份隐私规则，漏一个就是一个泄露点。
     *
     * <p>好友不受 {@code show_online} 约束：这个开关的语义是「别让陌生人看到我在线」，
     * 对已经是好友的人隐藏在线，只会让熟人以为账号弃用了。
     */
    private UserCardVO buildCard(User user, boolean online, Long currentUserId, UserProfile profile) {
        UserCardVO card = UserConvert.toCard(user);
        FriendRelationSpi friendSpi = friendRelationSpiProvider.getIfAvailable();
        boolean self = currentUserId == null || currentUserId.equals(user.getId());
        boolean friend = false;
        if (!self && friendSpi != null) {
            friend = friendSpi.isFriend(currentUserId, user.getId());
            card.setFriend(friend);
            card.setRemark(friendSpi.getRemark(currentUserId, user.getId()));
            card.setBlocked(friendSpi.isBlockedBy(currentUserId, user.getId()));
            card.setBlockedByOther(friendSpi.isBlockedBy(user.getId(), currentUserId));
        }
        card.setOnline(online && (self || friend || shownToStranger(profile)));
        return card;
    }

    /** 没有资料行 = 从没进过交友页，按建表默认值（显示）处理，不该因为缺行就被判成隐身。 */
    private static boolean shownToStranger(UserProfile profile) {
        return profile == null || profile.onlineVisibleToStranger();
    }

    @Override
    public Map<Long, Boolean> batchOnline(Collection<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Collections.emptyMap();
        }
        Set<Long> online = new HashSet<>(onlineStatusSpi.filterOnline(userIds));
        Map<Long, Boolean> result = new LinkedHashMap<>(userIds.size());
        for (Long userId : userIds) {
            if (userId != null) {
                result.put(userId, online.contains(userId));
            }
        }
        return result;
    }

    @Override
    public List<String> listRoles(Long userId) {
        return permissionProvider.getRoleList(userId, ImConstants.LOGIN_TYPE);
    }

    @Override
    public List<String> listPermissions(Long userId) {
        return permissionProvider.getPermissionList(userId, ImConstants.LOGIN_TYPE);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void cancelAccount(Long userId, String rawPassword) {
        // 保留账号是系统功能载体，不允许被注销（客服 / 文件传输助手）
        if (ImConstants.SYSTEM_CONTACT_IDS.contains(userId)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "系统保留账号不可注销");
        }
        User user = requireById(userId);
        // 验证码自动建号且未设密码的账号无法用密码二次确认，先引导设置密码再注销
        if (User.NO_PASSWORD.equals(user.getPassword())) {
            throw new BusinessException(ResultCode.USER_PASSWORD_NOT_SET);
        }
        if (!passwordEncryptor.matches(rawPassword, user.getPassword())) {
            throw new BusinessException(ResultCode.USER_PASSWORD_ERROR);
        }

        // 匿名化：用显式 set 覆盖 PII（updateById 忽略 null 字段，无法把列改空），
        // 让库里的这一行不再指向可识别的个人——历史消息里的 from_user_id 因此只剩假名
        userMapper.update(null, Wrappers.<User>lambdaUpdate()
                .eq(User::getId, userId)
                .set(User::getUsername, "cancelled_" + userId)
                .set(User::getNickname, "已注销用户")
                .set(User::getPassword, User.NO_PASSWORD)
                .set(User::getStatus, User.STATUS_DISABLED)
                .set(User::getAvatar, null)
                .set(User::getSignature, null)
                .set(User::getPhone, null)
                .set(User::getEmail, null)
                .set(User::getLastLoginIp, null));
        // 逻辑删除主记录：此后一切按 ID 的常规查询都取不到该用户，与匿名化叠加构成「删除」
        userMapper.deleteById(userId);
        userRoleMapper.delete(Wrappers.<UserRole>lambdaQuery().eq(UserRole::getUserId, userId));
        cache.evict(ImConstants.CACHE_USER_BRIEF_PREFIX + userId);

        // 级联清除各模块持有的用户数据：与各 mapper 共用同一数据源、并入本事务，
        // 任一模块删除失败整体回滚，绝不出现「删一半」
        int modules = 0;
        for (UserDataEraseSpi spi : userDataEraseSpiProvider) {
            spi.eraseUserData(userId);
            modules++;
        }
        log.info("[账号注销] 用户 {} 已注销：主记录匿名化+逻辑删除，级联清除 {} 个模块的数据", userId, modules);
    }

    private boolean isOnline(Long userId) {
        return !onlineStatusSpi.getOnlineDevices(userId).isEmpty();
    }
}
