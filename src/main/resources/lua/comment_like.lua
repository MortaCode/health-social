--[[
  comment_like.lua —— 评论点赞 / 取消点赞 原子脚本
  ------------------------------------------------------------------
  与 like.lua 同思路，但多了一个"待回写集合"：
  评论点赞量远小于文章点赞，不做 MQ 削峰，改为
    1) Lua 原子维护计数与幂等集合；
    2) 把发生变化的 commentId 写入 dirty 集合；
    3) 定时任务批量把 Redis 计数回写到 t_comment.like_count。
  这样既保证幂等（SADD/SREM 返回 1 才算变化），又避免每次点赞都打一次 DB。

  KEYS[1] = comment:like:count:{commentId}
  KEYS[2] = comment:like:set:{userId}
  KEYS[3] = comment:like:dirty

  ARGV[1] = commentId
  ARGV[2] = op         '1' 点赞  '0' 取消
  ARGV[3] = countTtl   计数兜底过期（秒，0 表示不过期）

  返回：{ liked, count, changed }
]]
local countKey = KEYS[1]
local setKey = KEYS[2]
local dirtyKey = KEYS[3]

local commentId = ARGV[1]
local op = ARGV[2]
local countTtl = tonumber(ARGV[3] or '0') or 0

local liked = 0
local changed = 0
local delta = 0

if op == '1' then
    if redis.call('SADD', setKey, commentId) == 1 then
        liked = 1
        delta = 1
        changed = 1
    else
        liked = 1
        changed = 0
    end
else
    if redis.call('SREM', setKey, commentId) == 1 then
        liked = 0
        delta = -1
        changed = 1
    else
        liked = 0
        changed = 0
    end
end

local count = tonumber(redis.call('GET', countKey) or '0')

if delta ~= 0 then
    count = redis.call('INCRBY', countKey, delta)
    -- 防御：计数不能为负（如 DB 初始化与 Redis 不一致）
    if count < 0 then
        count = redis.call('INCRBY', countKey, -delta)
        changed = 0
    end
    -- 标记待回写（无论最终 changed 是否为 1，只要计数动过就同步一次，保证 DB 收敛）
    redis.call('SADD', dirtyKey, commentId)
end

if countTtl > 0 then
    redis.call('EXPIRE', countKey, countTtl)
end

return { liked, count, changed }
