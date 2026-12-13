-- KEYS[1] = coupon:{batchId}:stock
-- KEYS[2] = coupon:{batchId}:user
-- ARGV[1] = userId
-- 返回：1 回补成功 / 0 无需回补（从未扣成功或已回补过）

if redis.call('SISMEMBER', KEYS[2], ARGV[1]) == 1 then
    redis.call('SREM', KEYS[2], ARGV[1])
    redis.call('INCR', KEYS[1])
    return 1
end
return 0