export function parsePlatformTime(value?: string | null) {
  if (!value) return NaN
  // Offset-less timestamps from the order and seckill APIs use Asia/Shanghai.
  const timestamp = value.replace(' ', 'T')
  return Date.parse(/(Z|[+-]\d{2}:?\d{2})$/i.test(timestamp) ? timestamp : `${timestamp}+08:00`)
}
