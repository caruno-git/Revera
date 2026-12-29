import { canonicalKeyLeasePayload } from "../../badge-core/canonical.mjs";
import {
  createKeyCache,
  importEcdsaPrivateKey,
  signKeyLeaseWeb,
  timingSafeTokenEqualAsync,
} from "../../badge-core/crypto-web.mjs";
import { generateDesktopKey } from "../../badge-core/validation.mjs";

const getPrivateKey = createKeyCache(importEcdsaPrivateKey);

export {
  canonicalKeyLeasePayload,
  generateDesktopKey,
  timingSafeTokenEqualAsync as timingSafeTokenEqual,
};

export async function signKeyLease({
  keyId,
  deviceId,
  telegramUserId,
  issuedAt,
  activatedAt,
  expiresAt,
  privateKeyB64,
  publicKeyB64,
  now,
}) {
  const privateKey = await getPrivateKey(privateKeyB64);
  return signKeyLeaseWeb({
    keyId,
    deviceId,
    telegramUserId,
    issuedAt,
    activatedAt,
    expiresAt,
    privateKey,
    publicKeyB64,
    now,
  });
}
