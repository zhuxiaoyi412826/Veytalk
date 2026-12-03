import http from './request'

/**
 * 多人会议（直播板块）控制面 REST 接口。
 *
 * 与通话/直播同构：这里只有「控制面」——建房、拉配置、查列表、凭码校验；
 * mesh 信令（join/leave/offer/answer/ice/state/floor/mute/kick）走已认证的 WebSocket
 * 长连接（type=meeting，下行 meeting-signal，见 ws/dispatch.js 与 stores/meeting.js）。
 * 会议实时态全在 Redis（后端 MeetingSignalingService），不落库、零 DDL。
 */

/**
 * 拉取会议配置（开关 / 人数上限 / ICE 清单）。
 * 在直播页 onMounted 预热一次（入口显隐依赖 enabled，不能等点击才拉——见开发指南的死循环坑）。
 * @returns {Promise<{ enabled: boolean, maxSlots: number, iceServers: Array }>}
 */
export function getMeetingConfig() {
  return http.get('/meeting/config', { silent: true })
}

/**
 * 发起一场会议（建房，服务端生成 meetingId 与 6 位会议码）。
 * @param {{ title?: string, mediaType?: 'audio'|'video' }} payload
 * @returns {Promise<{ meetingId: string, meetingCode: string, title: string, mediaType: string, hostUserId: string }>}
 */
export function createMeeting({ title, mediaType } = {}) {
  return http.post('/meeting', null, { params: { title: title || '', mediaType: mediaType || 'video' } })
}

/**
 * 进行中的会议列表（板块卡片展示与一键加入）。
 * @returns {Promise<Array<{ meetingId: string, meetingCode: string, title: string, hostUserId: string,
 *            mediaType: string, floorUserId: string|null, memberCount: number, createdAt: number }>>}
 */
export function listMeetings() {
  return http.get('/meeting/active', { silent: true })
}

/**
 * 凭会议码查询会议（加入前校验存在/未满）。
 * @param {string} code 6 位会议码（大小写不敏感，服务端统一转大写）
 * @returns {Promise<null|object>} 会议的精简信息；不存在或已散会时为空
 */
export function joinMeetingByCode(code) {
  return http.get('/meeting/info', { params: { code }, silent: true })
}
