export type JsonValue = unknown;

export interface StorageProvider {
  get<T>(keys: string | string[] | Record<string, JsonValue | null> | null): Promise<T>;
  set(values: Record<string, JsonValue>): Promise<void>;
}

export const createStorageProvider = (chromeStorage: chrome.storage.StorageArea): StorageProvider => {
  return {
    async get<T>(keys: string | string[] | Record<string, JsonValue | null> | null) {
      return (await chromeStorage.get(keys)) as unknown as T;
    },
    async set(values) {
      await chromeStorage.set(values);
    },
  };
};
