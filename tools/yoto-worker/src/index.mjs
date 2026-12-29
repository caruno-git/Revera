import { handleAdmin } from "./handlers-admin.mjs";
import { handleKeyActivateOrVerify, handleYotoIssue } from "./handlers-keys.mjs";
import { jsonResponse, readYotoSecret } from "./http-validation.mjs";

export default {
  async fetch(request, env) {
    try {
      const url = new URL(request.url);
      const pathname = url.pathname;
      const method = request.method;

      if (method === "GET" && pathname === "/health") {
        return jsonResponse(
          {
            ok: true,
            publicKey: String(env.KEY_PUBLIC_KEY_B64 || "").trim(),
            yotoEnabled: Boolean(readYotoSecret(env)),
          },
          200,
        );
      }

      if (method === "POST" && (pathname === "/api/v1/yoto/issue" || pathname === "/issue")) {
        return await handleYotoIssue(request, env);
      }

      if (method === "POST" && pathname === "/api/v1/keys/activate") {
        return await handleKeyActivateOrVerify(request, env, true);
      }

      if (method === "POST" && pathname === "/api/v1/keys/verify") {
        return await handleKeyActivateOrVerify(request, env, false);
      }

      if (pathname.startsWith("/api/v1/admin/")) {
        return await handleAdmin(request, env, pathname);
      }

      return jsonResponse({ error: "not_found" }, 404);
    } catch (err) {
      const status = typeof err?.status === "number" ? err.status : 500;
      const code = status === 500 ? "internal_error" : err.message;
      if (status >= 500) {
        console.error(JSON.stringify({ event: "unhandled_error", error: err instanceof Error ? err.message : String(err) }));
      }
      return jsonResponse({ error: code }, status);
    }
  },
};
