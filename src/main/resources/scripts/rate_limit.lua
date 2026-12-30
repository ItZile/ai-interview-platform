-- KEYS[1]: 限流 key（比如 "rate:user:1"）
-- ARGV[1]: 限流阈值（比如 10）
-- ARGV[2]: 窗口大小（秒，比如 1）

local key = KEYS[1]
local limit = tonumber(ARGV[1])
local window = tonumber(ARGV[2])

-- INCR 原子自增
local current = redis.call('INCR', key)

-- 如果是第一次访问，设置过期时间
if current == 1 then
    redis.call('EXPIRE', key, window)
end

-- 超过阈值，返回 0；否则返回 1
if current > limit then
    return 0
end
return 1