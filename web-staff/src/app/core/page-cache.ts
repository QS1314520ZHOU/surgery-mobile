/**
 * 页面数据内存缓存：从详情返回列表时先展示上次数据并静默刷新，
 * 不整页闪 loading。仅内存（退出登录整页跳转即清空），每次进入仍发请求刷新。
 */
const cache = new Map<string, unknown>();

export function cacheGet<T>(key: string): T | undefined {
  return cache.get(key) as T | undefined;
}

export function cacheSet(key: string, value: unknown): void {
  cache.set(key, value);
}
