-- KEYS[1] = coupon:{batchId}:stock
-- KEYS[2] = coupon:{batchId}:user
-- KEYS[3] = coupon:{batchId}:status
-- ARGV[1] = userId
-- ARGV[2] = nowMs
-- ARGV[3] = startMs
-- ARGV[4] = endMs
-- 返回：1 成功 / -1 库存不足 / -2 重复领取 / -3 未开始 / -4 已结束

-- 1. status 快速拒绝
local status = redis.call('GET', KEYS[3])
if status == '0' then return -3 end
if status == '2' then return -4 end

-- 2. 时间精校验（status 未及时更新时兜底）
local now = tonumber(ARGV[2])
if now < tonumber(ARGV[3]) then return -3 end
if now > tonumber(ARGV[4]) then return -4 end

-- 3. 限领：每人每批 1 张
if redis.call('SISMEMBER', KEYS[2], ARGV[1]) == 1 then
    return -2
end

-- 4. 库存判断 + 扣减 + 标记用户
local stock = tonumber(redis.call('GET', KEYS[1]) or '0')
if stock < 1 then
    return -1
end

redis.call('DECRBY', KEYS[1], 1)
redis.call('SADD', KEYS[2], ARGV[1])
return 1