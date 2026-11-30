export function parsePlatformTime(value) {
  if (!value) return NaN
  // Order and seckill timestamps without an offset use Asia/Shanghai.
  const timestamp = value.replace(' ', 'T')
  return Date.parse(/(Z|[+-]\d{2}:?\d{2})$/i.test(timestamp) ? timestamp : `${timestamp}+08:00`)
}
