import crypto from "node:crypto";
import fs from "node:fs";
import fsp from "node:fs/promises";
import path from "node:path";
import { toNullProtoMap } from "../badge-core/validation.mjs";
import { generateDesktopKey, isValidDesktopKey, keyOverlapsSecret } from "./validation.mjs";

export const MAX_LOG_BYTES = 5 * 1024 * 1024;
export { toNullProtoMap };

function createEmptyStore() {
  return {
    users: Object.create(null),
    codes: Object.create(null),
    desktopKeys: Object.create(null),
    yotoRequests: Object.create(null),
  };
}

export function loadStore(storePath) {
  if (!fs.existsSync(storePath)) {
    return createEmptyStore();
  }
  try {
    const parsed = JSON.parse(fs.readFileSync(storePath, "utf8"));
    return {
      users: toNullProtoMap(parsed?.users),
      codes: toNullProtoMap(parsed?.codes),
      desktopKeys: toNullProtoMap(parsed?.desktopKeys),
      yotoRequests: toNullProtoMap(parsed?.yotoRequests),
    };
  } catch {
    return createEmptyStore();
  }
}

export async function writeStoreAtomic(storePath, serialized) {
  await fsp.mkdir(path.dirname(storePath), { recursive: true });
  const tmp = `${storePath}.tmp.${process.pid}.${Date.now()}.${crypto.randomBytes(4).toString("hex")}`;
  await fsp.writeFile(tmp, serialized, "utf8");
  await fsp.rename(tmp, storePath);
}

export function createStoreManager(storePath) {
  const store = loadStore(storePath);
  let storeWriteQueue = Promise.resolve();

  const saveStore = () => {
    const serialized = JSON.stringify(store, null, 2);
    const job = storeWriteQueue.then(() => writeStoreAtomic(storePath, serialized));
    storeWriteQueue = job.catch(() => {});
    return job;
  };

  const flush = () => storeWriteQueue;

  return { store, saveStore, flush };
}

export async function createLogWriter(logFile) {
  await fsp.mkdir(path.dirname(logFile), { recursive: true });
  let logWriteQueue = Promise.resolve();

  const writeLog = (msg) => {
    const line = `${new Date().toISOString()} ${msg}\n`;
    logWriteQueue = logWriteQueue
      .then(async () => {
        try {
          const st = await fsp.stat(logFile);
          if (st.size >= MAX_LOG_BYTES) {
            await fsp.rename(logFile, `${logFile}.1`);
          }
        } catch {
          // Log file does not exist yet; appendFile below will create it.
        }
        await fsp.appendFile(logFile, line, "utf8");
      })
      .catch(() => {});
  };

  const flush = () => logWriteQueue;

  return { writeLog, flush };
}

export function allocateUniqueDesktopKey(store, yotoSecret, customKey = "") {
  if (customKey) {
    if (!isValidDesktopKey(customKey)) return null;
    if (Object.hasOwn(store.desktopKeys, customKey)) return null;
    if (keyOverlapsSecret(customKey, yotoSecret)) return null;
    return customKey;
  }
  for (let i = 0; i < 16; i += 1) {
    const candidate = generateDesktopKey();
    if (Object.hasOwn(store.desktopKeys, candidate)) continue;
    if (keyOverlapsSecret(candidate, yotoSecret)) continue;
    return candidate;
  }
  return null;
}
