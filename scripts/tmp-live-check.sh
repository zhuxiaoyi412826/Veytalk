#!/usr/bin/env bash
# 临时诊断：直播推流 500 的权限取证（用后即删）
cd /opt/im-docker

echo "===== A. nginx worker 跑在哪个 uid ====="
docker compose exec -T nginx sh -c 'grep -n "^user" /etc/nginx/nginx.conf; echo "--- 进程表 ---"; ps aux 2>/dev/null | grep "nginx: worker" | grep -v grep'

echo
echo "===== B. 8088 推流 server 块与 /live 相关配置 ====="
docker compose exec -T nginx sh -c 'grep -nE "listen|dav_methods|dav_access|root |location|client_max_body_size|create_short_path" /etc/nginx/conf.d/im.conf | sed -n "1,70p"'

echo
echo "===== C. data/live 里到底有没有过房间目录（宿主视角）====="
ls -la data/live
echo "--- 目录属主与 nginx uid 对照 ---"
stat -c '%n owner=%U(%u) group=%G(%g) perm=%a' data/live

echo
echo "===== D. 以 nginx 的身份（uid 101）实测能否建目录 ====="
docker compose exec -T nginx sh -c 'id -u; mkdir -p /data/live/999001/probe && echo MKDIR_OK && rmdir /data/live/999001 && echo RMDIR_OK' || echo "!! 上面任一步失败 = 权限不足"

echo
echo "===== E. im-server 侧直播开关与地址 ====="
docker compose exec -T im-server sh -c 'env | grep -i "^IM_LIVE" | sort'
