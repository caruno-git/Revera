import {
  DESKTOP_KEY_RE,
  DEVICE_ID_RE,
  FORBIDDEN_KEYS,
  MAX_YOTO_DURATION_SECONDS,
  MIN_YOTO_DURATION_SECONDS,
  UUID_RE,
  generateCode,
  generateDesktopKey,
  isValidDesktopKey,
  isValidDeviceId,
  isValidUserId,
  keyOverlapsSecret,
  mergeBadges,
  parseCodeOptions,
  parseYotoIssueInput,
} from "../badge-core/validation.mjs";

export {
  DESKTOP_KEY_RE,
  DEVICE_ID_RE,
  FORBIDDEN_KEYS,
  MAX_YOTO_DURATION_SECONDS,
  MIN_YOTO_DURATION_SECONDS,
  UUID_RE,
  generateCode,
  generateDesktopKey,
  isValidDesktopKey,
  isValidDeviceId,
  isValidUserId,
  keyOverlapsSecret,
  parseCodeOptions,
  parseYotoIssueInput,
};

export function mergeBadge(user, badge) {
  user.badges = mergeBadges(user.badges, badge);
}
