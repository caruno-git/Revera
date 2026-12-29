import { sanitizeField } from "../../badge-core/canonical.mjs";
import {
  MAX_BODY_BYTES,
  jsonResponse,
  readBearerToken,
  readJsonRequestBody,
} from "../../badge-core/http.mjs";
import {
  DESKTOP_KEY_RE,
  DEVICE_ID_RE,
  FORBIDDEN_KEYS,
  MAX_YOTO_DURATION_SECONDS,
  MIN_YOTO_DURATION_SECONDS,
  UUID_RE,
  isValidDesktopKey,
  isValidDeviceId,
  keyOverlapsSecret,
  parseBoundDevices,
  parseYotoIssueInput,
} from "../../badge-core/validation.mjs";

export {
  DESKTOP_KEY_RE,
  DEVICE_ID_RE,
  FORBIDDEN_KEYS,
  MAX_BODY_BYTES,
  MAX_YOTO_DURATION_SECONDS,
  MIN_YOTO_DURATION_SECONDS,
  UUID_RE,
  isValidDesktopKey,
  isValidDeviceId,
  jsonResponse,
  keyOverlapsSecret,
  parseBoundDevices,
  parseYotoIssueInput,
  readBearerToken,
  readJsonRequestBody as readJsonBody,
  sanitizeField,
};

export function readYotoSecret(env) {
  const val = String(env.YOTO_KEY_DELIVERY_SECRET || "").trim();
  if (!val || val.startsWith("UNCONFIGURED_")) return "";
  return val;
}
