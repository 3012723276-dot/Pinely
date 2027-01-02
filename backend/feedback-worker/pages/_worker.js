// src/index.ts
var DEFAULT_MAIL_TO = "zzh3012723276@gmail.com";
var ALIPAY_KV_KEY = "alipay_code";
var MAX_BODY_BYTES = 8 * 1024 * 1024;
var MAX_TITLE_CHARS = 120;
var MAX_CONTENT_CHARS = 1e4;
var MAX_LOG_CHARS = 2e4;
var MAX_CONTACT_CHARS = 200;
var MAX_VERSION_CHARS = 64;
var MAX_DEVICE_CHARS = 200;
var MAX_CODE_CHARS = 200;
var MAX_NOTE_CHARS = 500;
var MAX_ATTACHMENTS = 6;
var MAX_ATTACHMENT_BYTES = 2 * 1024 * 1024;
var MAX_ATTACHMENTS_TOTAL_BYTES = 5 * 1024 * 1024;
var RATE_LIMIT_WINDOW_SECONDS = 3600;
var RATE_LIMIT_FEEDBACK = 10;
var RATE_LIMIT_REPORT = 10;
var ALLOWED_ATTACHMENT_MIME_PREFIXES = ["image/", "video/", "text/"];
var ALLOWED_ATTACHMENT_MIME = /* @__PURE__ */ new Set([
  "application/pdf",
  "application/zip",
  "application/json",
  "application/octet-stream"
]);
function corsHeaders(env) {
  const origin = env.ALLOWED_ORIGIN?.trim();
  return {
    // 未配 ALLOWED_ORIGIN 时不发 Allow-Origin：浏览器跨源读不到响应，
    // 管理员改口令等接口不被任意网页借用；原生 App 不受 CORS 影响。
    ...origin ? { "Access-Control-Allow-Origin": origin } : {},
    "Access-Control-Allow-Methods": "GET, POST, PUT, OPTIONS",
    "Access-Control-Allow-Headers": "Content-Type, Authorization",
    "Access-Control-Max-Age": "86400"
  };
}
function jsonResponse(env, status, body, extraHeaders = {}) {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      ...corsHeaders(env),
      ...extraHeaders
    }
  });
}
function errorResponse(env, status, error, message) {
  return jsonResponse(env, status, { ok: false, error, message });
}
function asTrimmedString(value, maxChars) {
  if (typeof value !== "string") return null;
  const trimmed = value.trim();
  if (trimmed.length > maxChars) return null;
  return trimmed;
}
function optionalString(value, maxChars) {
  if (value === void 0 || value === null) return "";
  return asTrimmedString(value, maxChars);
}
function parseDeviceInfo(value) {
  if (value === void 0 || value === null) return {};
  if (typeof value !== "object" || Array.isArray(value)) return null;
  const raw = value;
  const manufacturer = optionalString(raw.manufacturer, 100);
  const model = optionalString(raw.model, 100);
  const androidRelease = optionalString(raw.androidRelease, 50);
  const appVersion = optionalString(raw.appVersion, MAX_VERSION_CHARS);
  if (manufacturer === null || model === null || androidRelease === null || appVersion === null) {
    return null;
  }
  let sdkInt;
  if (raw.sdkInt !== void 0 && raw.sdkInt !== null) {
    if (typeof raw.sdkInt !== "number" || !Number.isInteger(raw.sdkInt) || raw.sdkInt < 0 || raw.sdkInt > 1e4) {
      return null;
    }
    sdkInt = raw.sdkInt;
  }
  return {
    manufacturer: manufacturer || void 0,
    model: model || void 0,
    androidRelease: androidRelease || void 0,
    sdkInt,
    appVersion: appVersion || void 0
  };
}
function deviceLines(device, info) {
  const lines = [];
  const model = [info.manufacturer, info.model].filter(Boolean).join(" ");
  if (model) lines.push(`\u624B\u673A\u578B\u53F7\uFF1A${model}`);
  if (info.androidRelease || info.sdkInt !== void 0) {
    const sdk = info.sdkInt !== void 0 ? `\uFF08SDK ${info.sdkInt}\uFF09` : "";
    lines.push(`\u5B89\u5353\u7248\u672C\uFF1AAndroid ${info.androidRelease ?? ""}${sdk}`.trim());
  }
  if (info.appVersion) lines.push(`App \u7248\u672C\uFF1A${info.appVersion}`);
  if (lines.length === 0 && device) lines.push(`\u8BBE\u5907\uFF1A${device}`);
  else if (device && device !== model) lines.push(`\u8BBE\u5907\uFF08\u5BA2\u6237\u7AEF\u4E0A\u62A5\uFF09\uFF1A${device}`);
  return lines;
}
function sanitizeFilename(name) {
  const base = name.split(/[\\/]/).pop() ?? "attachment";
  const cleaned = base.replace(/[\u0000-\u001f\u007f"]/g, "").trim();
  return (cleaned || "attachment").slice(0, 120);
}
function decodeBase64Head(compact) {
  const head = compact.slice(0, 1024);
  const aligned = head.slice(0, head.length - head.length % 4);
  try {
    const binary = atob(aligned);
    const bytes = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
    return bytes;
  } catch {
    return new Uint8Array();
  }
}
function startsWithBytes(bytes, magic, offset = 0) {
  return magic.every((b, i) => bytes[offset + i] === b);
}
function attachmentMagicOk(contentType, compact) {
  if (contentType === "text/html" || contentType === "image/svg+xml" || contentType === "application/xhtml+xml") {
    return false;
  }
  const bytes = decodeBase64Head(compact);
  if (bytes.length === 0) return false;
  let start = 0;
  if (startsWithBytes(bytes, [239, 187, 191])) start = 3;
  while (start < bytes.length && bytes[start] <= 32) start++;
  const headText = new TextDecoder().decode(bytes.slice(start, start + 512)).toLowerCase();
  if (headText.startsWith("<!doctype html") || headText.startsWith("<html") || headText.startsWith("<svg") || headText.startsWith("<script") || headText.startsWith("<?xml") && headText.includes("<svg")) {
    return false;
  }
  switch (contentType) {
    case "image/png":
      return startsWithBytes(bytes, [137, 80, 78, 71, 13, 10, 26, 10]);
    case "image/jpeg":
      return startsWithBytes(bytes, [255, 216, 255]);
    case "image/gif":
      return headText.startsWith("gif87a") || headText.startsWith("gif89a");
    case "image/webp":
      return headText.startsWith("riff") && headText.slice(8, 12) === "webp";
    case "image/bmp":
      return headText.startsWith("bm");
    case "application/pdf":
      return headText.startsWith("%pdf-");
    case "application/zip":
      return startsWithBytes(bytes, [80, 75, 3, 4]) || startsWithBytes(bytes, [80, 75, 5, 6]) || startsWithBytes(bytes, [80, 75, 7, 8]);
    case "video/mp4":
    case "video/quicktime":
      return headText.slice(4, 8) === "ftyp";
    default:
      return true;
  }
}
function parseAttachments(value) {
  if (value === void 0 || value === null) return { attachments: [] };
  if (!Array.isArray(value)) {
    return { error: "invalid_attachments", message: "\u9644\u4EF6\u683C\u5F0F\u4E0D\u5BF9" };
  }
  if (value.length > MAX_ATTACHMENTS) {
    return {
      error: "too_many_attachments",
      message: `\u9644\u4EF6\u6700\u591A ${MAX_ATTACHMENTS} \u4E2A`
    };
  }
  const attachments = [];
  let total = 0;
  for (const item of value) {
    if (typeof item !== "object" || item === null || Array.isArray(item)) {
      return { error: "invalid_attachments", message: "\u9644\u4EF6\u683C\u5F0F\u4E0D\u5BF9" };
    }
    const raw = item;
    const filename = asTrimmedString(raw.filename, 200);
    const contentType = asTrimmedString(raw.contentType, 100)?.toLowerCase();
    const dataBase64 = typeof raw.dataBase64 === "string" ? raw.dataBase64 : null;
    if (!filename || !contentType || dataBase64 === null) {
      return { error: "invalid_attachments", message: "\u9644\u4EF6\u7F3A\u6587\u4EF6\u540D/\u7C7B\u578B/\u5185\u5BB9" };
    }
    const mimeOk = ALLOWED_ATTACHMENT_MIME.has(contentType) || ALLOWED_ATTACHMENT_MIME_PREFIXES.some((p) => contentType.startsWith(p));
    if (!mimeOk) {
      return {
        error: "attachment_type_not_allowed",
        message: `\u4E0D\u652F\u6301\u7684\u9644\u4EF6\u7C7B\u578B\uFF1A${contentType}`
      };
    }
    const compact = dataBase64.replace(/\s+/g, "");
    if (compact.length === 0 || !/^[A-Za-z0-9+/]+={0,2}$/.test(compact)) {
      return { error: "invalid_attachments", message: "\u9644\u4EF6\u5185\u5BB9\u4E0D\u662F\u5408\u6CD5\u7684 base64" };
    }
    const padding = compact.endsWith("==") ? 2 : compact.endsWith("=") ? 1 : 0;
    const decodedBytes = Math.floor(compact.length * 3 / 4) - padding;
    if (decodedBytes <= 0 || decodedBytes > MAX_ATTACHMENT_BYTES) {
      return {
        error: "attachment_too_large",
        message: `\u5355\u4E2A\u9644\u4EF6\u4E0D\u80FD\u8D85\u8FC7 ${MAX_ATTACHMENT_BYTES / 1024 / 1024}MB`
      };
    }
    if (!attachmentMagicOk(contentType, compact)) {
      return {
        error: "attachment_type_not_allowed",
        message: "\u9644\u4EF6\u5185\u5BB9\u4E0E\u58F0\u660E\u7C7B\u578B\u4E0D\u7B26\uFF08HTML/SVG \u4E0D\u63A5\u53D7\uFF09"
      };
    }
    total += decodedBytes;
    if (total > MAX_ATTACHMENTS_TOTAL_BYTES) {
      return {
        error: "attachments_too_large",
        message: `\u9644\u4EF6\u603B\u5927\u5C0F\u4E0D\u80FD\u8D85\u8FC7 ${MAX_ATTACHMENTS_TOTAL_BYTES / 1024 / 1024}MB`
      };
    }
    attachments.push({
      filename: sanitizeFilename(filename),
      contentType,
      dataBase64: compact,
      decodedBytes
    });
  }
  return { attachments };
}
async function readJsonBody(request, env) {
  const contentLength = Number(request.headers.get("content-length") ?? "0");
  if (contentLength > MAX_BODY_BYTES) {
    return {
      response: errorResponse(env, 413, "payload_too_large", "\u63D0\u4EA4\u5185\u5BB9\u592A\u5927\u4E86")
    };
  }
  let text;
  if (request.body) {
    const reader = request.body.getReader();
    const chunks = [];
    let total = 0;
    for (; ; ) {
      const { done, value } = await reader.read();
      if (done) break;
      total += value.byteLength;
      if (total > MAX_BODY_BYTES) {
        await reader.cancel().catch(() => void 0);
        return {
          response: errorResponse(env, 413, "payload_too_large", "\u63D0\u4EA4\u5185\u5BB9\u592A\u5927\u4E86")
        };
      }
      chunks.push(value);
    }
    const merged = new Uint8Array(total);
    let offset = 0;
    for (const chunk of chunks) {
      merged.set(chunk, offset);
      offset += chunk.byteLength;
    }
    text = new TextDecoder().decode(merged);
  } else {
    text = await request.text();
    if (new TextEncoder().encode(text).length > MAX_BODY_BYTES) {
      return {
        response: errorResponse(env, 413, "payload_too_large", "\u63D0\u4EA4\u5185\u5BB9\u592A\u5927\u4E86")
      };
    }
  }
  let parsed;
  try {
    parsed = JSON.parse(text);
  } catch {
    return {
      response: errorResponse(env, 400, "invalid_json", "\u8BF7\u6C42\u4E0D\u662F\u5408\u6CD5\u7684 JSON")
    };
  }
  if (typeof parsed !== "object" || parsed === null || Array.isArray(parsed)) {
    return {
      response: errorResponse(env, 400, "invalid_json", "\u8BF7\u6C42\u4F53\u5FC5\u987B\u662F JSON \u5BF9\u8C61")
    };
  }
  return { body: parsed };
}
function isHoneypotTripped(body) {
  const trap = body.website;
  return typeof trap === "string" && trap.trim().length > 0;
}
var memoryRateLimit = /* @__PURE__ */ new Map();
var MEMORY_RATE_LIMIT_MAX_KEYS = 1e4;
async function rateLimitKeyPrefix(bucket, subject) {
  const windowId = Math.floor(Date.now() / 1e3 / RATE_LIMIT_WINDOW_SECONDS);
  const subjectHash = (await sha256Hex(subject)).slice(0, 32);
  return `rl2:${bucket}:${subjectHash}:${windowId}:`;
}
async function peekRateLimit(env, bucket, subject, limit) {
  if (env.FEEDBACK_KV) {
    const prefix = await rateLimitKeyPrefix(bucket, subject);
    const listed = await env.FEEDBACK_KV.list({ prefix, limit });
    return listed.keys.length;
  }
  const entry = memoryRateLimit.get(`${bucket}:${subject}`);
  if (!entry || Date.now() - entry.windowStart >= RATE_LIMIT_WINDOW_SECONDS * 1e3) {
    return 0;
  }
  return entry.count;
}
async function recordRateLimitEvent(env, bucket, subject) {
  if (env.FEEDBACK_KV) {
    const prefix = await rateLimitKeyPrefix(bucket, subject);
    await env.FEEDBACK_KV.put(`${prefix}${crypto.randomUUID()}`, "1", {
      expirationTtl: RATE_LIMIT_WINDOW_SECONDS * 2
    });
    return;
  }
  const now = Date.now();
  const key = `${bucket}:${subject}`;
  const entry = memoryRateLimit.get(key);
  if (!entry || now - entry.windowStart >= RATE_LIMIT_WINDOW_SECONDS * 1e3) {
    if (memoryRateLimit.size >= MEMORY_RATE_LIMIT_MAX_KEYS) {
      for (const [k, v] of memoryRateLimit) {
        if (now - v.windowStart >= RATE_LIMIT_WINDOW_SECONDS * 1e3) {
          memoryRateLimit.delete(k);
        }
      }
      while (memoryRateLimit.size >= MEMORY_RATE_LIMIT_MAX_KEYS) {
        const oldest = memoryRateLimit.keys().next().value;
        if (oldest === void 0) break;
        memoryRateLimit.delete(oldest);
      }
    }
    memoryRateLimit.set(key, { count: 1, windowStart: now });
    return;
  }
  entry.count += 1;
}
async function checkRateLimit(env, bucket, subject, limit) {
  if (await peekRateLimit(env, bucket, subject, limit) >= limit) return false;
  await recordRateLimitEvent(env, bucket, subject);
  return true;
}
function clientIp(request) {
  return request.headers.get("cf-connecting-ip")?.trim() || "unknown";
}
async function sendMail(env, subject, text, attachments = []) {
  const apiKey = env.RESEND_API_KEY?.trim();
  const from = env.MAIL_FROM?.trim();
  if (!apiKey || !from) {
    return {
      ok: false,
      status: 503,
      error: "mail_not_configured",
      message: "\u90AE\u4EF6\u670D\u52A1\u8FD8\u6CA1\u914D\u7F6E\u597D\uFF0C\u8BF7\u5148\u7528\u90AE\u4EF6\u76F4\u63A5\u53D1\u9001"
    };
  }
  const to = env.MAIL_TO?.trim() || DEFAULT_MAIL_TO;
  const payload = {
    from,
    to: [to],
    // 主题去掉换行，防邮件头注入。
    subject: subject.replace(/[\r\n]+/g, " ").slice(0, 200),
    text
  };
  if (attachments.length > 0) {
    payload.attachments = attachments.map((a) => ({
      filename: a.filename,
      content: a.dataBase64,
      content_type: a.contentType
    }));
  }
  let response;
  try {
    response = await fetch("https://api.resend.com/emails", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${apiKey}`,
        "Content-Type": "application/json"
      },
      body: JSON.stringify(payload)
    });
  } catch (err) {
    console.error("Resend request failed", err);
    return {
      ok: false,
      status: 502,
      error: "mail_send_failed",
      message: "\u90AE\u4EF6\u53D1\u9001\u5931\u8D25\uFF0C\u8BF7\u7A0D\u540E\u518D\u8BD5\u6216\u7528\u90AE\u4EF6\u76F4\u63A5\u53D1\u9001"
    };
  }
  if (!response.ok) {
    console.error("Resend rejected mail, status", response.status);
    return {
      ok: false,
      status: 502,
      error: "mail_send_failed",
      message: "\u90AE\u4EF6\u53D1\u9001\u5931\u8D25\uFF0C\u8BF7\u7A0D\u540E\u518D\u8BD5\u6216\u7528\u90AE\u4EF6\u76F4\u63A5\u53D1\u9001"
    };
  }
  return { ok: true };
}
async function handleFeedback(request, env) {
  const parsed = await readJsonBody(request, env);
  if ("response" in parsed) return parsed.response;
  const body = parsed.body;
  if (isHoneypotTripped(body)) return jsonResponse(env, 200, { ok: true });
  const title = asTrimmedString(body.title, MAX_TITLE_CHARS);
  const content = asTrimmedString(body.content, MAX_CONTENT_CHARS);
  const version = optionalString(body.version, MAX_VERSION_CHARS);
  const device = optionalString(body.device, MAX_DEVICE_CHARS);
  const contact = optionalString(body.contact, MAX_CONTACT_CHARS);
  const log = optionalString(body.log, MAX_LOG_CHARS);
  const deviceInfo = parseDeviceInfo(body.deviceInfo);
  if (!title || !content) {
    return errorResponse(env, 400, "invalid_feedback", "\u6807\u9898\u548C\u5185\u5BB9\u4E0D\u80FD\u4E3A\u7A7A\uFF08\u6216\u592A\u957F\u4E86\uFF09");
  }
  if (version === null || device === null || contact === null || log === null) {
    return errorResponse(env, 400, "invalid_feedback", "\u67D0\u4E2A\u5B57\u6BB5\u592A\u957F\u4E86");
  }
  if (deviceInfo === null) {
    return errorResponse(env, 400, "invalid_feedback", "\u8BBE\u5907\u4FE1\u606F\u683C\u5F0F\u4E0D\u5BF9");
  }
  const parsedAttachments = parseAttachments(body.attachments);
  if ("error" in parsedAttachments) {
    return errorResponse(env, 400, parsedAttachments.error, parsedAttachments.message);
  }
  const allowed = await checkRateLimit(
    env,
    "feedback",
    clientIp(request),
    RATE_LIMIT_FEEDBACK
  );
  if (!allowed) {
    return errorResponse(env, 429, "rate_limited", "\u63D0\u4EA4\u592A\u9891\u7E41\u4E86\uFF0C\u8FC7\u4E00\u4F1A\u513F\u518D\u8BD5");
  }
  const lines = [
    `\u6807\u9898\uFF1A${title}`,
    "",
    "\u5185\u5BB9\uFF1A",
    content,
    "",
    "\u2014\u2014 \u81EA\u52A8\u8BC6\u522B\u7684\u8BBE\u5907\u4FE1\u606F \u2014\u2014",
    ...deviceLines(device, deviceInfo)
  ];
  if (version && !deviceInfo.appVersion) lines.push(`App \u7248\u672C\uFF1A${version}`);
  if (contact) lines.push(`\u8054\u7CFB\u65B9\u5F0F\uFF1A${contact}`);
  if (log) lines.push("", "\u2014\u2014 \u65E5\u5FD7 \u2014\u2014", log);
  if (parsedAttachments.attachments.length > 0) {
    lines.push(
      "",
      `\u9644\u4EF6\uFF1A${parsedAttachments.attachments.map((a) => a.filename).join("\u3001")}`
    );
  }
  const ts = Date.now();
  let stored = false;
  if (env.FEEDBACK_KV) {
    await env.FEEDBACK_KV.put(`feedback:${ts}:${crypto.randomUUID()}`, JSON.stringify({ title, content, version, device, contact, log, deviceInfo, attachments: parsedAttachments.attachments.map((a) => ({ filename: a.filename, contentType: a.contentType, decodedBytes: a.decodedBytes })), receivedAt: new Date(ts).toISOString() }), { expirationTtl: 90 * 24 * 3600 });
    stored = true;
  }
  let mailed = false;
  if (env.RESEND_API_KEY?.trim()) {
    const mail = await sendMail(env, `[Pinely \u53CD\u9988] ${title}`, lines.join("\n"), parsedAttachments.attachments);
    mailed = mail.ok;
    if (!mail.ok && !stored) return errorResponse(env, mail.status, mail.error, mail.message);
  }
  if (!stored && !mailed) return errorResponse(env, 503, "mail_not_configured", "\u90AE\u4EF6\u670D\u52A1\u8FD8\u6CA1\u914D\u7F6E\u597D\uFF0C\u8BF7\u5148\u7528\u90AE\u4EF6\u76F4\u63A5\u53D1\u9001");
  return jsonResponse(env, 200, { ok: true, stored, mailed });
}
async function readAlipayCode(env) {
  if (env.FEEDBACK_KV) {
    const raw = await env.FEEDBACK_KV.get(ALIPAY_KV_KEY);
    if (raw) {
      try {
        const parsed = JSON.parse(raw);
        if (typeof parsed.code === "string" && parsed.code.trim()) {
          return {
            code: parsed.code,
            note: typeof parsed.note === "string" ? parsed.note : "",
            updatedAt: typeof parsed.updatedAt === "string" ? parsed.updatedAt : null
          };
        }
      } catch {
        if (raw.trim()) return { code: raw.trim(), note: "", updatedAt: null };
      }
    }
  }
  const fallback = env.ALIPAY_CODE?.trim();
  if (fallback) {
    return { code: fallback, note: env.ALIPAY_NOTE?.trim() ?? "", updatedAt: null };
  }
  return null;
}
async function handleGetAlipayCode(env) {
  const stored = await readAlipayCode(env);
  if (!stored) {
    return jsonResponse(env, 200, { ok: true, code: "", note: "\u4F5C\u8005\u8FD8\u6CA1\u8BBE\u7F6E\u5F53\u524D\u53E3\u4EE4", updatedAt: null });
  }
  return jsonResponse(
    env,
    200,
    { ok: true, code: stored.code, note: stored.note, updatedAt: stored.updatedAt },
    // 口令本来就是公开下发的，允许边缘缓存 60 秒；管理员改完口令
    // 最多晚 60 秒在客户端生效，换取少打 KV。
    { "Cache-Control": "public, max-age=60" }
  );
}
async function handleReportAlipayCode(request, env) {
  const parsed = await readJsonBody(request, env);
  if ("response" in parsed) return parsed.response;
  const body = parsed.body;
  if (isHoneypotTripped(body)) return jsonResponse(env, 200, { ok: true });
  const code = asTrimmedString(body.code, MAX_CODE_CHARS);
  const note = optionalString(body.note, MAX_NOTE_CHARS);
  const version = optionalString(body.version, MAX_VERSION_CHARS);
  const device = optionalString(body.device, MAX_DEVICE_CHARS);
  const deviceInfo = parseDeviceInfo(body.deviceInfo);
  if (!code) {
    return errorResponse(env, 400, "invalid_code", "\u53E3\u4EE4\u4E0D\u80FD\u4E3A\u7A7A\uFF08\u6216\u592A\u957F\u4E86\uFF09");
  }
  if (note === null || version === null || device === null || deviceInfo === null) {
    return errorResponse(env, 400, "invalid_code", "\u67D0\u4E2A\u5B57\u6BB5\u592A\u957F\u4E86\u6216\u683C\u5F0F\u4E0D\u5BF9");
  }
  const allowed = await checkRateLimit(
    env,
    "alipay-report",
    clientIp(request),
    RATE_LIMIT_REPORT
  );
  if (!allowed) {
    return errorResponse(env, 429, "rate_limited", "\u63D0\u4EA4\u592A\u9891\u7E41\u4E86\uFF0C\u8FC7\u4E00\u4F1A\u513F\u518D\u8BD5");
  }
  const lines = [
    `\u652F\u4ED8\u5B9D\u7EA2\u5305\u53E3\u4EE4\uFF1A${code}`,
    `\u5907\u6CE8\uFF1A${note || "\uFF08\u65E0\uFF09"}`,
    "",
    "\u2014\u2014 \u81EA\u52A8\u8BC6\u522B\u7684\u8BBE\u5907\u4FE1\u606F \u2014\u2014",
    ...deviceLines(device, deviceInfo)
  ];
  if (version && !deviceInfo.appVersion) lines.push(`App \u7248\u672C\uFF1A${version}`);
  const ts = Date.now();
  let stored = false;
  if (env.FEEDBACK_KV) {
    await env.FEEDBACK_KV.put(`alipay-report:${ts}:${crypto.randomUUID()}`, JSON.stringify({ code, note, version, device, deviceInfo, receivedAt: new Date(ts).toISOString() }), { expirationTtl: 90 * 24 * 3600 });
    stored = true;
  }
  let mailed = false;
  if (env.RESEND_API_KEY?.trim()) {
    const mail = await sendMail(env, "Pinely \u652F\u4ED8\u5B9D\u7EA2\u5305\u53E3\u4EE4\u8D5E\u8D4F", lines.join("\n"));
    mailed = mail.ok;
    if (!mail.ok && !stored) return errorResponse(env, mail.status, mail.error, mail.message);
  }
  if (!stored && !mailed) return errorResponse(env, 503, "mail_not_configured", "\u90AE\u4EF6\u670D\u52A1\u8FD8\u6CA1\u914D\u7F6E\u597D\uFF0C\u8BF7\u5148\u7528\u90AE\u4EF6\u76F4\u63A5\u53D1\u9001");
  return jsonResponse(env, 200, { ok: true, stored, mailed });
}
async function tokensEqual(a, b) {
  const encoder = new TextEncoder();
  const [digestA, digestB] = await Promise.all([
    crypto.subtle.digest("SHA-256", encoder.encode(a)),
    crypto.subtle.digest("SHA-256", encoder.encode(b))
  ]);
  const bytesA = new Uint8Array(digestA);
  const bytesB = new Uint8Array(digestB);
  let diff = 0;
  for (let i = 0; i < bytesA.length; i++) diff |= bytesA[i] ^ bytesB[i];
  return diff === 0;
}
async function handlePutAlipayCode(request, env) {
  const adminToken = env.ADMIN_TOKEN?.trim();
  if (!adminToken) {
    return errorResponse(
      env,
      503,
      "admin_not_configured",
      "\u7BA1\u7406\u5458\u4EE4\u724C\u8FD8\u6CA1\u914D\u7F6E\uFF0C\u4E0D\u80FD\u6539\u53E3\u4EE4"
    );
  }
  if (await peekRateLimit(env, "admin-auth", clientIp(request), 10) >= 10) {
    return errorResponse(env, 429, "rate_limited", "\u5C1D\u8BD5\u592A\u9891\u7E41\u4E86\uFF0C\u8FC7\u4E00\u4F1A\u513F\u518D\u8BD5");
  }
  const auth = request.headers.get("authorization") ?? "";
  const presented = auth.startsWith("Bearer ") ? auth.slice("Bearer ".length) : "";
  if (!presented || !await tokensEqual(presented, adminToken)) {
    await recordRateLimitEvent(env, "admin-auth", clientIp(request));
    return errorResponse(env, 401, "unauthorized", "\u7BA1\u7406\u5458\u4EE4\u724C\u4E0D\u5BF9");
  }
  if (!env.FEEDBACK_KV) {
    return errorResponse(
      env,
      503,
      "kv_not_configured",
      "\u6CA1\u7ED1 KV\uFF0C\u53E3\u4EE4\u6CA1\u6CD5\u6301\u4E45\u5316\uFF1B\u8BF7\u5148\u7ED1 FEEDBACK_KV \u518D\u6539\u53E3\u4EE4"
    );
  }
  const parsed = await readJsonBody(request, env);
  if ("response" in parsed) return parsed.response;
  const code = asTrimmedString(parsed.body.code, MAX_CODE_CHARS);
  const note = optionalString(parsed.body.note, MAX_NOTE_CHARS);
  if (!code || note === null) {
    return errorResponse(env, 400, "invalid_code", "\u53E3\u4EE4\u4E0D\u80FD\u4E3A\u7A7A\uFF08\u6216\u5907\u6CE8\u592A\u957F\u4E86\uFF09");
  }
  const stored = {
    code,
    note,
    updatedAt: (/* @__PURE__ */ new Date()).toISOString()
  };
  await env.FEEDBACK_KV.put(ALIPAY_KV_KEY, JSON.stringify(stored));
  return jsonResponse(env, 200, { ok: true, ...stored });
}
async function sha256Hex(text) {
  const digest = await crypto.subtle.digest(
    "SHA-256",
    new TextEncoder().encode(text)
  );
  return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, "0")).join("");
}
async function tallyVoteCounts(env, id, optionCount) {
  const counts = [];
  const ballotKeys = /* @__PURE__ */ new Set();
  if (!env.FEEDBACK_KV) return { counts, ballotKeys };
  const prefix = `vote:${id}:voter:`;
  let cursor;
  let legacyReads = 0;
  let legacyBackfills = 0;
  for (let page = 0; page < 50; page++) {
    const listed = await env.FEEDBACK_KV.list({ prefix, cursor, limit: 1e3 });
    for (const key of listed.keys) {
      ballotKeys.add(key.name);
      const meta = key.metadata;
      let option = typeof meta?.o === "number" ? meta.o : null;
      if (option === null && legacyReads < 200) {
        legacyReads++;
        const raw = await env.FEEDBACK_KV.get(key.name);
        const parsed = raw === null ? NaN : Number(raw);
        option = Number.isInteger(parsed) ? parsed : null;
        if (option !== null && legacyBackfills < 20) {
          legacyBackfills++;
          await env.FEEDBACK_KV.put(key.name, String(option), {
            metadata: { o: option }
          }).catch(() => void 0);
        }
      }
      if (option !== null && option >= 0 && option <= 19 && (optionCount === void 0 || option < optionCount)) {
        while (counts.length <= option) counts.push(0);
        counts[option] += 1;
      }
    }
    if (listed.list_complete) break;
    cursor = listed.cursor;
  }
  if (optionCount !== void 0) {
    while (counts.length < optionCount) counts.push(0);
    counts.length = Math.min(counts.length, optionCount);
  }
  return { counts, ballotKeys };
}
var VOTE_SUMMARY_FRESH_MS = 3e4;
async function readVoteSummary(env, id) {
  if (!env.FEEDBACK_KV) return null;
  try {
    const raw = await env.FEEDBACK_KV.get(`vote:${id}:counts`);
    if (!raw) return null;
    const parsed = JSON.parse(raw);
    if (!Array.isArray(parsed.counts) || typeof parsed.updatedAt !== "number") {
      return null;
    }
    const counts = parsed.counts.slice(0, 20).map((n) => typeof n === "number" && Number.isInteger(n) && n >= 0 ? n : 0);
    return { counts, updatedAt: parsed.updatedAt };
  } catch {
    return null;
  }
}
async function writeVoteSummary(env, id, counts) {
  if (!env.FEEDBACK_KV) return;
  await env.FEEDBACK_KV.put(
    `vote:${id}:counts`,
    JSON.stringify({ counts, updatedAt: Date.now() })
  ).catch(() => void 0);
}
var voteCountsMemoryCache = /* @__PURE__ */ new Map();
var VOTE_COUNTS_CACHE_MAX = 100;
function setVoteCountsCache(id, counts) {
  voteCountsMemoryCache.delete(id);
  voteCountsMemoryCache.set(id, { at: Date.now(), counts });
  while (voteCountsMemoryCache.size > VOTE_COUNTS_CACHE_MAX) {
    const oldest = voteCountsMemoryCache.keys().next().value;
    if (oldest === void 0) break;
    voteCountsMemoryCache.delete(oldest);
  }
}
function padCounts(counts, optionCount) {
  const out = counts.slice(0, optionCount ?? 20);
  if (optionCount !== void 0) {
    while (out.length < optionCount) out.push(0);
  }
  return out;
}
async function getVoteCounts(env, id, optionCount) {
  const cached = voteCountsMemoryCache.get(id);
  if (cached && Date.now() - cached.at < 1e4) {
    return padCounts(cached.counts, optionCount);
  }
  const summary = await readVoteSummary(env, id);
  if (summary && Date.now() - summary.updatedAt < VOTE_SUMMARY_FRESH_MS) {
    const counts2 = padCounts(summary.counts, optionCount);
    setVoteCountsCache(id, counts2);
    return counts2;
  }
  const { counts } = await tallyVoteCounts(env, id, optionCount);
  await writeVoteSummary(env, id, counts);
  setVoteCountsCache(id, counts);
  return counts;
}
async function handleGetVote(request, url, env) {
  const id = (url.searchParams.get("id") ?? "").trim();
  if (!id || id.length > 100) {
    return errorResponse(env, 400, "invalid_id", "\u516C\u544A id \u65E0\u6548");
  }
  const allowed = await checkRateLimit(env, "vote-get", clientIp(request), 300);
  if (!allowed) {
    return errorResponse(env, 429, "rate_limited", "\u67E5\u8BE2\u592A\u9891\u7E41\u4E86\uFF0C\u8FC7\u4E00\u4F1A\u513F\u518D\u8BD5");
  }
  const ann = await loadAnnouncementForVote(env).catch(() => null);
  const optionCount = ann && ann.id === id ? ann.optionCount : void 0;
  const counts = await getVoteCounts(env, id, optionCount);
  return jsonResponse(env, 200, { ok: true, counts });
}
var ANNOUNCEMENT_URL = "https://raw.githubusercontent.com/3012723276-dot/Pinely/refs/heads/main/announcement.json";
var ANNOUNCEMENT_CACHE_KV_KEY = "announcement:cache";
var ANNOUNCEMENT_CACHE_MAX_AGE_MS = 24 * 3600 * 1e3;
var announcementMemoryCache = null;
function parseAnnouncementSnapshot(raw) {
  if (typeof raw !== "object" || raw === null || Array.isArray(raw)) {
    return null;
  }
  const ann = raw;
  if (typeof ann.id !== "string" || !ann.id.trim() || ann.id.trim().length > 100) {
    return null;
  }
  if (typeof ann.title !== "string" || !ann.title.trim() || ann.title.trim().length > 200) {
    return null;
  }
  if (typeof ann.body !== "string" || !ann.body.trim() || ann.body.trim().length > 1e4) {
    return null;
  }
  if (typeof ann.enabled !== "boolean") return null;
  let platforms = null;
  if (ann.platforms !== void 0) {
    if (!Array.isArray(ann.platforms) || ann.platforms.length > 10 || ann.platforms.some((p) => typeof p !== "string" || !p.trim() || p.trim().length > 20)) {
      return null;
    }
    const list = ann.platforms.map((p) => p.trim().toLowerCase());
    platforms = list.length > 0 ? list : null;
  }
  for (const key of ["minVersion", "maxVersion"]) {
    const value = ann[key];
    if (value !== void 0 && (typeof value !== "string" || value.trim().length > 64)) {
      return null;
    }
  }
  let optionCount = 0;
  if (ann.poll !== void 0 && ann.poll !== null) {
    if (typeof ann.poll !== "object" || Array.isArray(ann.poll)) return null;
    const options = ann.poll.options;
    if (!Array.isArray(options) || options.length > 20 || options.some((o) => typeof o !== "string" || !o.trim() || o.trim().length > 200)) {
      return null;
    }
    optionCount = options.length;
  }
  return {
    id: ann.id.trim(),
    enabled: ann.enabled,
    optionCount,
    platforms,
    minVersion: typeof ann.minVersion === "string" ? ann.minVersion.trim() : "",
    maxVersion: typeof ann.maxVersion === "string" ? ann.maxVersion.trim() : ""
  };
}
function coerceAnnouncementSnapshot(value) {
  const snap = value;
  if (!snap || typeof snap.id !== "string" || !snap.id.trim() || snap.id.trim().length > 100 || typeof snap.enabled !== "boolean" || typeof snap.optionCount !== "number" || !Number.isInteger(snap.optionCount) || snap.optionCount < 0 || snap.optionCount > 20) {
    return null;
  }
  const platforms = snap.platforms === null || snap.platforms === void 0 ? null : Array.isArray(snap.platforms) && snap.platforms.every((p) => typeof p === "string") ? snap.platforms : void 0;
  if (platforms === void 0) return null;
  return {
    id: snap.id.trim(),
    enabled: snap.enabled,
    optionCount: snap.optionCount,
    platforms,
    minVersion: typeof snap.minVersion === "string" ? snap.minVersion : "",
    maxVersion: typeof snap.maxVersion === "string" ? snap.maxVersion : ""
  };
}
async function loadAnnouncementForVote(env, ctx) {
  if (announcementMemoryCache && Date.now() - announcementMemoryCache.at < 6e4) {
    return announcementMemoryCache.ann;
  }
  try {
    const res = await fetch(ANNOUNCEMENT_URL, {
      // 边缘缓存 60 秒，别每次投票都打 GitHub。
      cf: { cacheTtl: 60, cacheEverything: true }
    });
    if (res.ok) {
      const ann = parseAnnouncementSnapshot(await res.json());
      if (ann) {
        announcementMemoryCache = { at: Date.now(), ann };
        if (env.FEEDBACK_KV) {
          const put = env.FEEDBACK_KV.put(
            ANNOUNCEMENT_CACHE_KV_KEY,
            JSON.stringify({ fetchedAt: Date.now(), ann })
          ).catch(() => void 0);
          if (ctx) ctx.waitUntil(put);
        }
        return ann;
      }
    }
  } catch {
  }
  if (env.FEEDBACK_KV) {
    try {
      const raw = await env.FEEDBACK_KV.get(ANNOUNCEMENT_CACHE_KV_KEY);
      if (raw) {
        const parsed = JSON.parse(raw);
        const ann = coerceAnnouncementSnapshot(parsed.ann);
        if (ann && typeof parsed.fetchedAt === "number" && Date.now() - parsed.fetchedAt <= ANNOUNCEMENT_CACHE_MAX_AGE_MS) {
          announcementMemoryCache = { at: Date.now(), ann };
          return ann;
        }
      }
    } catch {
    }
  }
  return null;
}
function compareVersions(a, b) {
  const pa = a.trim().replace(/^[vV]/, "").split(".");
  const pb = b.trim().replace(/^[vV]/, "").split(".");
  for (let i = 0; i < Math.max(pa.length, pb.length); i++) {
    const na = Number.parseInt(pa[i] ?? "0", 10) || 0;
    const nb = Number.parseInt(pb[i] ?? "0", 10) || 0;
    if (na !== nb) return na < nb ? -1 : 1;
  }
  return 0;
}
async function handlePostVote(request, env, ctx) {
  if (!env.FEEDBACK_KV) {
    return errorResponse(env, 503, "kv_not_configured", "\u6295\u7968\u540E\u7AEF\u8FD8\u6CA1\u914D\u7F6E\u597D");
  }
  const parsed = await readJsonBody(request, env);
  if ("response" in parsed) return parsed.response;
  const body = parsed.body;
  const id = typeof body.announcementId === "string" ? body.announcementId.trim() : "";
  const token = typeof body.voterToken === "string" ? body.voterToken.trim() : "";
  const option = body.optionIndex;
  if (!id || id.length > 100 || token.length < 16 || token.length > 200 || typeof option !== "number" || !Number.isInteger(option) || option < 0 || option > 19) {
    return errorResponse(env, 400, "invalid_vote", "\u6295\u7968\u53C2\u6570\u65E0\u6548");
  }
  const platform = body.platform;
  const version = body.version;
  if (platform !== void 0 && (typeof platform !== "string" || !["ios", "android"].includes(platform.trim().toLowerCase()))) {
    return errorResponse(env, 400, "invalid_vote", "\u6295\u7968\u53C2\u6570\u65E0\u6548");
  }
  if (version !== void 0 && (typeof version !== "string" || !version.trim() || version.trim().length > 64)) {
    return errorResponse(env, 400, "invalid_vote", "\u6295\u7968\u53C2\u6570\u65E0\u6548");
  }
  const ann = await loadAnnouncementForVote(env, ctx);
  if (!ann) {
    return errorResponse(
      env,
      503,
      "announcement_unavailable",
      "\u516C\u544A\u6821\u9A8C\u6682\u65F6\u4E0D\u53EF\u7528\uFF0C\u8BF7\u7A0D\u540E\u91CD\u8BD5"
    );
  }
  if (ann.id !== id || option >= ann.optionCount) {
    return errorResponse(env, 400, "invalid_vote", "\u6295\u7968\u53C2\u6570\u65E0\u6548");
  }
  if (!ann.enabled) {
    return errorResponse(env, 403, "announcement_disabled", "\u8FD9\u6761\u516C\u544A\u5DF2\u7ECF\u5173\u95ED\u6295\u7968");
  }
  if (typeof platform === "string" && ann.platforms && !ann.platforms.includes(platform.trim().toLowerCase())) {
    return errorResponse(env, 403, "announcement_not_targeted", "\u8FD9\u6761\u516C\u544A\u4E0D\u9762\u5411\u5F53\u524D\u5E73\u53F0");
  }
  if (typeof version === "string") {
    if (ann.minVersion && compareVersions(version, ann.minVersion) < 0) {
      return errorResponse(env, 403, "announcement_not_targeted", "\u5F53\u524D\u7248\u672C\u4E0D\u5728\u516C\u544A\u8303\u56F4\u5185");
    }
    if (ann.maxVersion && compareVersions(version, ann.maxVersion) > 0) {
      return errorResponse(env, 403, "announcement_not_targeted", "\u5F53\u524D\u7248\u672C\u4E0D\u5728\u516C\u544A\u8303\u56F4\u5185");
    }
  }
  const tokenHash = await sha256Hex(`${id}:${token}`);
  const tokenAllowed = await checkRateLimit(
    env,
    "vote-token",
    tokenHash,
    10
  );
  if (!tokenAllowed) {
    return errorResponse(env, 429, "rate_limited", "\u6295\u7968\u592A\u9891\u7E41\u4E86\uFF0C\u8FC7\u4E00\u4F1A\u513F\u518D\u8BD5");
  }
  const ipAllowed = await checkRateLimit(env, "vote-ip", clientIp(request), 200);
  if (!ipAllowed) {
    return errorResponse(env, 429, "rate_limited", "\u6295\u7968\u592A\u9891\u7E41\u4E86\uFF0C\u8FC7\u4E00\u4F1A\u513F\u518D\u8BD5");
  }
  const voterKey = `vote:${id}:voter:${tokenHash}`;
  const previous = await env.FEEDBACK_KV.getWithMetadata(
    voterKey
  );
  if (previous.value !== null) {
    const previousOption = Number(previous.value);
    const ballotAt = typeof previous.metadata?.t === "number" ? previous.metadata.t : null;
    const summary2 = await readVoteSummary(env, id);
    let counts2;
    if (summary2 && Date.now() - summary2.updatedAt < VOTE_SUMMARY_FRESH_MS) {
      counts2 = padCounts(summary2.counts, ann.optionCount);
      if (Number.isInteger(previousOption) && previousOption >= 0 && previousOption < ann.optionCount && ballotAt !== null && summary2.updatedAt < ballotAt) {
        counts2[previousOption] += 1;
      }
    } else {
      const tallied = await tallyVoteCounts(env, id, ann.optionCount);
      counts2 = tallied.counts;
      if (!tallied.ballotKeys.has(voterKey) && Number.isInteger(previousOption) && previousOption >= 0 && previousOption < ann.optionCount) {
        counts2[previousOption] += 1;
      }
      await writeVoteSummary(env, id, counts2);
    }
    setVoteCountsCache(id, counts2);
    return jsonResponse(env, 200, {
      ok: true,
      alreadyVoted: true,
      optionIndex: previousOption,
      counts: counts2
    });
  }
  await env.FEEDBACK_KV.put(voterKey, String(option), {
    metadata: { o: option, t: Date.now() }
  });
  let counts;
  const summary = await readVoteSummary(env, id);
  if (summary) {
    counts = padCounts(summary.counts, ann.optionCount);
    counts[option] += 1;
    await writeVoteSummary(env, id, counts);
  } else {
    const tallied = await tallyVoteCounts(env, id, ann.optionCount);
    counts = tallied.counts;
    if (!tallied.ballotKeys.has(voterKey)) counts[option] += 1;
    await writeVoteSummary(env, id, counts);
  }
  setVoteCountsCache(id, counts);
  return jsonResponse(env, 200, {
    ok: true,
    alreadyVoted: false,
    optionIndex: option,
    counts
  });
}
var index_default = {
  async fetch(request, env, ctx) {
    const url = new URL(request.url);
    const path = url.pathname.replace(/\/+$/, "") || "/";
    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: corsHeaders(env) });
    }
    try {
      if (path === "/") {
        if (request.method !== "GET") {
          return errorResponse(env, 405, "method_not_allowed", "\u8FD9\u4E2A\u63A5\u53E3\u53EA\u652F\u6301 GET");
        }
        return jsonResponse(env, 200, {
          ok: true,
          service: "pinely-feedback",
          version: 1,
          // 不再泄露 mail/KV 是否配置（配置布尔已去掉，只报 ok 与端点）。
          endpoints: [
            "POST /feedback",
            "GET /alipay-code",
            "POST /alipay-code/report",
            "PUT /alipay-code",
            "GET /vote",
            "POST /vote"
          ]
        });
      }
      if (path === "/feedback") {
        if (request.method !== "POST") {
          return errorResponse(env, 405, "method_not_allowed", "\u8FD9\u4E2A\u63A5\u53E3\u53EA\u652F\u6301 POST");
        }
        return await handleFeedback(request, env);
      }
      if (path === "/alipay-code") {
        if (request.method === "GET") return await handleGetAlipayCode(env);
        if (request.method === "PUT") return await handlePutAlipayCode(request, env);
        return errorResponse(env, 405, "method_not_allowed", "\u8FD9\u4E2A\u63A5\u53E3\u53EA\u652F\u6301 GET / PUT");
      }
      if (path === "/alipay-code/report") {
        if (request.method !== "POST") {
          return errorResponse(env, 405, "method_not_allowed", "\u8FD9\u4E2A\u63A5\u53E3\u53EA\u652F\u6301 POST");
        }
        return await handleReportAlipayCode(request, env);
      }
      if (path === "/vote") {
        if (request.method === "GET") return await handleGetVote(request, url, env);
        if (request.method === "POST") return await handlePostVote(request, env, ctx);
        return errorResponse(env, 405, "method_not_allowed", "\u8FD9\u4E2A\u63A5\u53E3\u53EA\u652F\u6301 GET / POST");
      }
      return errorResponse(env, 404, "not_found", "\u6CA1\u6709\u8FD9\u4E2A\u63A5\u53E3");
    } catch (err) {
      console.error("Unhandled error", err);
      return errorResponse(env, 500, "internal_error", "\u670D\u52A1\u5668\u5F00\u5C0F\u5DEE\u4E86\uFF0C\u8BF7\u7A0D\u540E\u518D\u8BD5");
    }
  }
};
export {
  index_default as default
};
