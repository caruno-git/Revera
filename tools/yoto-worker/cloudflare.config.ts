import { bindings, defineConfig } from "cf/config";
import * as entrypoint from "./src/index.mjs" with { type: "cf-worker" };

export default defineConfig({
  accountId: "a7fdf2d7aa1a0d36e7739c6e02e36255",
  worker: {
    name: "revera-yoto-keys",
    compatibilityDate: "2026-12-17",
    compatibilityFlags: ["nodejs_compat"],
    entrypoint,
    domains: ["keys.caruno.wtf"],
    observability: {
      enabled: true,
      logs: { enabled: true },
      traces: { enabled: true, headSamplingRate: 0.05 },
      issues: { enabled: true },
    },
    env: {
      DB: bindings.d1({
        id: "ccf09498-3560-47b1-8ef5-f2e2de99f714",
        name: "revera-yoto-keys",
      }),
      YOTO_KEY_MAX_DEVICES: bindings.text("1"),
      KEY_ADMIN_TOKEN: bindings.secret(),
      KEY_PRIVATE_KEY_B64: bindings.secret(),
      KEY_PUBLIC_KEY_B64: bindings.secret(),
      YOTO_KEY_DELIVERY_SECRET: bindings.secret(),
    },
  },
});
