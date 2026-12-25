/**
 * 页面数据内存缓存：从详情返回列表时先展示上次数据并静默刷新，
 * 不整页闪 loading。仅内存（退出登录整页跳转即清空），每次进入仍发请求刷新。
 * 上限 50 条（患者详情/搜索词等 key 会随使用增长，含患者数据不无限驻留）；
 * 登录/退出时 cacheClear，避免上一账号数据串到下一账号。
 */
const MAX_ENTRIES = 50;
const cache = new Map<string, unknown>();

export function cacheGet<T>(key: string): T | undefined {
  return cache.get(key) as T | undefined;
}

export function cacheSet(key: string, value: unknown): void {
  // delete+set 让已有 key 刷新到最新位置，按插入序淘汰最旧。
  cache.delete(key);
  cache.set(key, value);
  while (cache.size > MAX_ENTRIES) {
    const oldest = cache.keys().next().value;
    if (oldest === undefined) break;
    cache.delete(oldest);
  }
}

export function cacheClear(): void {
  cache.clear();
}
