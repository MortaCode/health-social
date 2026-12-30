--[[
  notify_agg.lua —— 点赞通知聚合（原子）
  ------------------------------------------------------------------
  目标：同一个接收者、同一篇文章的多次点赞，在聚合窗口内合并成一条通知。
  为什么必须原子：
    "HGET nid → 没有就新建 → HSET nid" 是 check-then-act，
    并发点赞会各自看到 nid 为空，插入多条通知，聚合失效。
    把"取 nid / 首次分配 / 计数 / 记录触发者"放进一段 Lua，Redis 单线程执行保证只建一条。

  KEYS[1] = notif:agg:{aggKey}          Hash  { nid, count }
  KEYS[2] = notif:agg:actors:{aggKey}   List  最近 N 个触发者昵称（LPUSH，LTRIM 保留前 N 个）

  ARGV[1] = actorName    本次触发者昵称
  ARGV[2] = ttlSeconds   聚合窗口（秒）
  ARGV[3] = maxActors    最多保留几个昵称
  ARGV[4] = newNid       调用方预生成的通知 ID（雪花 ID，首次创建时使用）

  返回：{ created, nid, count, namesJoined }
        created     : 1 = 本次新建了通知（需要 INSERT），0 = 已有通知（需要 UPDATE 聚合计数）
        nid         : 通知 ID
        count       : 窗口内累计点赞人数
        namesJoined : 触发者昵称，用 ASCII 0x01 连接（避免昵称含逗号导致切分错误）
]]
local aggKey = KEYS[1]
local actorsKey = KEYS[2]
local actorName = ARGV[1]
local ttl = tonumber(ARGV[2]) or 1800
local maxActors = tonumber(ARGV[3]) or 3
local newNid = ARGV[4]

local nid = redis.call('HGET', aggKey, 'nid')
local count = redis.call('HINCRBY', aggKey, 'count', 1)
local created = 0

if not nid then
    nid = newNid
    redis.call('HSET', aggKey, 'nid', nid)
    created = 1
end

redis.call('LPUSH', actorsKey, actorName)
redis.call('LTRIM', actorsKey, 0, maxActors - 1)

redis.call('EXPIRE', aggKey, ttl)
redis.call('EXPIRE', actorsKey, ttl)

local names = redis.call('LRANGE', actorsKey, 0, -1)
local joined = table.concat(names, string.char(1))

return { created, nid, count, joined }
