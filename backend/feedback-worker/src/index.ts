/**
 * Pinely 反馈 / 赞赏后端（Cloudflare Worker）。
 *
 * 职责只有三件：
 *   1. POST /feedback          收安卓端 Bug 反馈，转发邮件到 MAIL_TO。
 *   2. GET  /alipay-code       下发当前支付宝口令文案（KV 优先，环境变量兜底）。
 *   3. POST /alipay-code/report 用户提交的口令上报，转发邮件到 MAIL_TO。
 *   4. PUT  /alipay-code       管理员（Bearer ADMIN_TOKEN）改口令，写 KV，
 *                              改完不用发版，安卓端下次打开支持页即取到新口令。
 *
 * 所有密钥只从环境变量 / secret 读，代码里不写死任何 key / 密码：
 *   RESEND_API_KEY  Resend API key（secret）
 *   MAIL_FROM       发信地址，如 Pinely <feedback@your-domain>（var 或 secret）
 *   MAIL_TO         收件人，默认 zzh3012723276@gmail.com（var，可改）
 *   ADMIN_TOKEN     改口令用的管理员令牌（secret，自己生成一串随机字符）
 *   ALIPAY_CODE     口令兜底文案（var/secret，KV 里有值时以 KV 为准）
 *   ALIPAY_NOTE     口令兜底备注（可选）
 *   ALLOWED_ORIGIN  CORS 允许源；未配时不发 Allow-Origin（默认收紧，
 *                   不再是 *）。安卓/iOS 原生请求不受 CORS 限制，
 *                   收紧不影响 App 反馈；将来网页端要调再显式配源。
 *   FEEDBACK_KV     KV namespace 绑定（存口令 + 限流计数），可选但强烈建议绑
 *
 * 邮件走 Resend API。没配 RESEND_API_KEY / MAIL_FROM 时返回 503
 * mail_not_configured，绝不假装发送成功——安卓端收到后会提示用户改走
 * mailto 兜底。
 *
 * 备选方案（未启用，仅留注释）：MailChannels
 *   Cloudflare Workers 曾可通过 https://api.mailchannels.net/tx/v1/send
 *   免费发信，但需先给发信域名配 SPF/DKIM 并做 Domain Lockdown TXT 记录，
 *   且免费政策已多次变动。要切过去时把 sendMail() 里的 fetch 换成
 *   MailChannels 的 personalizations 形状即可，其余校验/限流逻辑不动。
 */

export interface Env {
  FEEDBACK_KV?: KVNamespace;
  RESEND_API_KEY?: string;
  MAIL_FROM?: string;
  MAIL_TO?: string;
  ADMIN_TOKEN?: string;
  ALIPAY_CODE?: string;
  ALIPAY_NOTE?: string;
  ALLOWED_ORIGIN?: string;
}

const DEFAULT_MAIL_TO = "zzh3012723276@gmail.com";
const ALIPAY_KV_KEY = "alipay_code";

// ---- 限额（与安卓端 FeedbackBackend 的客户端预检保持一致） ----
const MAX_BODY_BYTES = 8 * 1024 * 1024; // 整个请求体（含 base64 附件）
const MAX_TITLE_CHARS = 120;
const MAX_CONTENT_CHARS = 10_000;
const MAX_LOG_CHARS = 20_000;
const MAX_CONTACT_CHARS = 200;
const MAX_VERSION_CHARS = 64;
const MAX_DEVICE_CHARS = 200;
const MAX_CODE_CHARS = 200;
const MAX_NOTE_CHARS = 500;
const MAX_ATTACHMENTS = 6;
const MAX_ATTACHMENT_BYTES = 2 * 1024 * 1024; // 单个附件解码后
const MAX_ATTACHMENTS_TOTAL_BYTES = 5 * 1024 * 1024; // 附件解码后总和

// ---- 限流：同一 IP 每小时窗口内 ----
const RATE_LIMIT_WINDOW_SECONDS = 3600;
const RATE_LIMIT_FEEDBACK = 10;
const RATE_LIMIT_REPORT = 10;

const ALLOWED_ATTACHMENT_MIME_PREFIXES = ["image/", "video/", "text/"];
const ALLOWED_ATTACHMENT_MIME = new Set([
  "application/pdf",
  "application/zip",
  "application/json",
  "application/octet-stream",
]);

interface DeviceInfo {
  manufacturer?: string;
  model?: string;
  androidRelease?: string;
  sdkInt?: number;
  appVersion?: string;
}

interface AttachmentInput {
  filename: string;
  contentType: string;
  dataBase64: string;
  decodedBytes: number;
}

// ---------------------------------------------------------------------------
// 响应工具：成功 { ok:true, ... }，失败统一 { ok:false, error, message }
// ---------------------------------------------------------------------------

function corsHeaders(env: Env): Record<string, string> {
  const origin = env.ALLOWED_ORIGIN?.trim();
  return {
    // 未配 ALLOWED_ORIGIN 时不发 Allow-Origin：浏览器跨源读不到响应，
    // 管理员改口令等接口不被任意网页借用；原生 App 不受 CORS 影响。
    ...(origin ? { "Access-Control-Allow-Origin": origin } : {}),
    "Access-Control-Allow-Methods": "GET, POST, PUT, OPTIONS",
    "Access-Control-Allow-Headers": "Content-Type, Authorization",
    "Access-Control-Max-Age": "86400",
  };
}

function jsonResponse(
  env: Env,
  status: number,
  body: Record<string, unknown>,
  extraHeaders: Record<string, string> = {},
): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      ...corsHeaders(env),
      ...extraHeaders,
    },
  });
}

function errorResponse(
  env: Env,
  status: number,
  error: string,
  message: string,
): Response {
  return jsonResponse(env, status, { ok: false, error, message });
}

// ---------------------------------------------------------------------------
// 输入校验小工具
// ---------------------------------------------------------------------------

function asTrimmedString(value: unknown, maxChars: number): string | null {
  if (typeof value !== "string") return null;
  const trimmed = value.trim();
  if (trimmed.length > maxChars) return null;
  return trimmed;
}

/** 可选字符串：缺省/空 -> ""；类型不对或超长 -> null（表示校验失败）。 */
function optionalString(value: unknown, maxChars: number): string | null {
  if (value === undefined || value === null) return "";
  return asTrimmedString(value, maxChars);
}

function parseDeviceInfo(value: unknown): DeviceInfo | null {
  if (value === undefined || value === null) return {};
  if (typeof value !== "object" || Array.isArray(value)) return null;
  const raw = value as Record<string, unknown>;
  const manufacturer = optionalString(raw.manufacturer, 100);
  const model = optionalString(raw.model, 100);
  const androidRelease = optionalString(raw.androidRelease, 50);
  const appVersion = optionalString(raw.appVersion, MAX_VERSION_CHARS);
  if (
    manufacturer === null ||
    model === null ||
    androidRelease === null ||
    appVersion === null
  ) {
    return null;
  }
  let sdkInt: number | undefined;
  if (raw.sdkInt !== undefined && raw.sdkInt !== null) {
    if (
      typeof raw.sdkInt !== "number" ||
      !Number.isInteger(raw.sdkInt) ||
      raw.sdkInt < 0 ||
      raw.sdkInt > 10_000
    ) {
      return null;
    }
    sdkInt = raw.sdkInt;
  }
  return {
    manufacturer: manufacturer || undefined,
    model: model || undefined,
    androidRelease: androidRelease || undefined,
    sdkInt,
    appVersion: appVersion || undefined,
  };
}

/** 邮件正文里的设备段：结构化字段优先，退回 device 字符串。 */
function deviceLines(device: string, info: DeviceInfo): string[] {
  const lines: string[] = [];
  const model = [info.manufacturer, info.model].filter(Boolean).join(" ");
  if (model) lines.push(`手机型号：${model}`);
  if (info.androidRelease || info.sdkInt !== undefined) {
    const sdk = info.sdkInt !== undefined ? `（SDK ${info.sdkInt}）` : "";
    lines.push(`安卓版本：Android ${info.androidRelease ?? ""}${sdk}`.trim());
  }
  if (info.appVersion) lines.push(`App 版本：${info.appVersion}`);
  if (lines.length === 0 && device) lines.push(`设备：${device}`);
  else if (device && device !== model) lines.push(`设备（客户端上报）：${device}`);
  return lines;
}

function sanitizeFilename(name: string): string {
  // 去掉路径与控制字符，邮件附件名只留 basename。
  const base = name.split(/[\\/]/).pop() ?? "attachment";
  const cleaned = base.replace(/[\u0000-\u001f\u007f"]/g, "").trim();
  return (cleaned || "attachment").slice(0, 120);
}

/** 解 base64 头部字节做魔数校验（只解前 ~768 字节，够认文件头）。 */
function decodeBase64Head(compact: string): Uint8Array {
  const head = compact.slice(0, 1024);
  const aligned = head.slice(0, head.length - (head.length % 4));
  try {
    const binary = atob(aligned);
    const bytes = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
    return bytes;
  } catch {
    return new Uint8Array();
  }
}

function startsWithBytes(bytes: Uint8Array, magic: number[], offset = 0): boolean {
  return magic.every((b, i) => bytes[offset + i] === b);
}

/**
 * 附件魔数校验：声明类型不可信。HTML/SVG 是可执行标记，伪装成
 * 图片/文本附件转发到邮箱有钓鱼/脚本风险，一律拒；常见图片/PDF/ZIP/
 * MP4 声明了就必须对得上文件头。认不出的类型（如日志文本、octet-stream）
 * 只查标记伪装，不强认魔数，免得误杀调试包。
 */
function attachmentMagicOk(contentType: string, compact: string): boolean {
  if (contentType === "text/html" || contentType === "image/svg+xml" ||
      contentType === "application/xhtml+xml") {
    return false;
  }
  const bytes = decodeBase64Head(compact);
  if (bytes.length === 0) return false;
  // 标记伪装：跳过 BOM/空白后以 HTML/SVG/XML 标记开头。
  let start = 0;
  if (startsWithBytes(bytes, [0xef, 0xbb, 0xbf])) start = 3;
  while (start < bytes.length && bytes[start] <= 0x20) start++;
  const headText = new TextDecoder().decode(bytes.slice(start, start + 512))
    .toLowerCase();
  if (headText.startsWith("<!doctype html") || headText.startsWith("<html") ||
      headText.startsWith("<svg") || headText.startsWith("<script") ||
      (headText.startsWith("<?xml") && headText.includes("<svg"))) {
    return false;
  }
  switch (contentType) {
    case "image/png":
      return startsWithBytes(bytes, [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
    case "image/jpeg":
      return startsWithBytes(bytes, [0xff, 0xd8, 0xff]);
    case "image/gif":
      return headText.startsWith("gif87a") || headText.startsWith("gif89a");
    case "image/webp":
      return headText.startsWith("riff") && headText.slice(8, 12) === "webp";
    case "image/bmp":
      return headText.startsWith("bm");
    case "application/pdf":
      return headText.startsWith("%pdf-");
    case "application/zip":
      return startsWithBytes(bytes, [0x50, 0x4b, 0x03, 0x04]) ||
        startsWithBytes(bytes, [0x50, 0x4b, 0x05, 0x06]) ||
        startsWithBytes(bytes, [0x50, 0x4b, 0x07, 0x08]);
    case "video/mp4":
    case "video/quicktime":
      return headText.slice(4, 8) === "ftyp";
    default:
      // 其余 image/*（heic/avif 等）至少不能是标记（上面已查），
      // 文件头五花八门不强认；text/*、json、octet-stream 同理。
      return true;
  }
}

function parseAttachments(
  value: unknown,
): { attachments: AttachmentInput[] } | { error: string; message: string } {
  if (value === undefined || value === null) return { attachments: [] };
  if (!Array.isArray(value)) {
    return { error: "invalid_attachments", message: "附件格式不对" };
  }
  if (value.length > MAX_ATTACHMENTS) {
    return {
      error: "too_many_attachments",
      message: `附件最多 ${MAX_ATTACHMENTS} 个`,
    };
  }
  const attachments: AttachmentInput[] = [];
  let total = 0;
  for (const item of value) {
    if (typeof item !== "object" || item === null || Array.isArray(item)) {
      return { error: "invalid_attachments", message: "附件格式不对" };
    }
    const raw = item as Record<string, unknown>;
    const filename = asTrimmedString(raw.filename, 200);
    const contentType = asTrimmedString(raw.contentType, 100)?.toLowerCase();
    const dataBase64 = typeof raw.dataBase64 === "string" ? raw.dataBase64 : null;
    if (!filename || !contentType || dataBase64 === null) {
      return { error: "invalid_attachments", message: "附件缺文件名/类型/内容" };
    }
    const mimeOk =
      ALLOWED_ATTACHMENT_MIME.has(contentType) ||
      ALLOWED_ATTACHMENT_MIME_PREFIXES.some((p) => contentType.startsWith(p));
    if (!mimeOk) {
      return {
        error: "attachment_type_not_allowed",
        message: `不支持的附件类型：${contentType}`,
      };
    }
    const compact = dataBase64.replace(/\s+/g, "");
    if (compact.length === 0 || !/^[A-Za-z0-9+/]+={0,2}$/.test(compact)) {
      return { error: "invalid_attachments", message: "附件内容不是合法的 base64" };
    }
    const padding = compact.endsWith("==") ? 2 : compact.endsWith("=") ? 1 : 0;
    const decodedBytes = Math.floor((compact.length * 3) / 4) - padding;
    if (decodedBytes <= 0 || decodedBytes > MAX_ATTACHMENT_BYTES) {
      return {
        error: "attachment_too_large",
        message: `单个附件不能超过 ${MAX_ATTACHMENT_BYTES / 1024 / 1024}MB`,
      };
    }
    if (!attachmentMagicOk(contentType, compact)) {
      return {
        error: "attachment_type_not_allowed",
        message: "附件内容与声明类型不符（HTML/SVG 不接受）",
      };
    }
    total += decodedBytes;
    if (total > MAX_ATTACHMENTS_TOTAL_BYTES) {
      return {
        error: "attachments_too_large",
        message: `附件总大小不能超过 ${MAX_ATTACHMENTS_TOTAL_BYTES / 1024 / 1024}MB`,
      };
    }
    attachments.push({
      filename: sanitizeFilename(filename),
      contentType,
      dataBase64: compact,
      decodedBytes,
    });
  }
  return { attachments };
}

/** 读取 JSON 请求体，带大小上限。返回 null 表示已生成错误响应。 */
async function readJsonBody(
  request: Request,
  env: Env,
): Promise<{ body: Record<string, unknown> } | { response: Response }> {
  const contentLength = Number(request.headers.get("content-length") ?? "0");
  if (contentLength > MAX_BODY_BYTES) {
    return {
      response: errorResponse(env, 413, "payload_too_large", "提交内容太大了"),
    };
  }
  // 流式限读：边读边数，超 8MB 立刻断流，不整包读进内存再查大小
  // （无 Content-Length 的分块请求此前能把整包塞进来）。
  let text: string;
  if (request.body) {
    const reader = request.body.getReader();
    const chunks: Uint8Array[] = [];
    let total = 0;
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      total += value.byteLength;
      if (total > MAX_BODY_BYTES) {
        await reader.cancel().catch(() => undefined);
        return {
          response: errorResponse(env, 413, "payload_too_large", "提交内容太大了"),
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
        response: errorResponse(env, 413, "payload_too_large", "提交内容太大了"),
      };
    }
  }
  let parsed: unknown;
  try {
    parsed = JSON.parse(text);
  } catch {
    return {
      response: errorResponse(env, 400, "invalid_json", "请求不是合法的 JSON"),
    };
  }
  if (typeof parsed !== "object" || parsed === null || Array.isArray(parsed)) {
    return {
      response: errorResponse(env, 400, "invalid_json", "请求体必须是 JSON 对象"),
    };
  }
  return { body: parsed as Record<string, unknown> };
}

/**
 * 蜜罐：正常客户端永远发空字符串。填了值的多半是机器人表单填充，
 * 直接假装成功丢弃，不发邮件、也不暴露被识破。
 */
function isHoneypotTripped(body: Record<string, unknown>): boolean {
  const trap = body.website;
  return typeof trap === "string" && trap.trim().length > 0;
}

// ---------------------------------------------------------------------------
// 限流：KV 每请求独立 key 计数优先；没绑 KV 时退回 isolate 内存计数。
// 方案与残余风险见 rateLimitKeyPrefix 上方注释。
// ---------------------------------------------------------------------------

const memoryRateLimit = new Map<string, { count: number; windowStart: number }>();
const MEMORY_RATE_LIMIT_MAX_KEYS = 10_000;

/**
 * 限流计数（无 D1 权限、Pages 部署也没有 Rate Limiting binding 可配，
 * 2027-01-03 实测 D1 API 401）：每请求独立 KV key
 * （rl2:<bucket>:<subject哈希>:<窗口>:<uuid>，TTL 两倍窗口），
 * 计数靠 list 前缀数 key。独立 key 没有读-改-写竞态，并发请求不会
 * 互相覆盖把计数冲掉。残余风险：KV 最终一致，list 可能晚几十秒
 * 看到刚写的 key，窗口内极端并发仍可超限一截——这是防滥用不是
 * 计费；真要硬限流得给 token 加 D1 权限或配 CF Rate Limiting。
 * 没绑 KV 时退回 isolate 内存计数（单机一份、重启清零、容量有界）。
 */
async function rateLimitKeyPrefix(bucket: string, subject: string): Promise<string> {
  const windowId = Math.floor(Date.now() / 1000 / RATE_LIMIT_WINDOW_SECONDS);
  const subjectHash = (await sha256Hex(subject)).slice(0, 32);
  return `rl2:${bucket}:${subjectHash}:${windowId}:`;
}

async function peekRateLimit(
  env: Env,
  bucket: string,
  subject: string,
  limit: number,
): Promise<number> {
  if (env.FEEDBACK_KV) {
    const prefix = await rateLimitKeyPrefix(bucket, subject);
    // 只需知道是否到限，list 上限取 limit，不全量翻页。
    const listed = await env.FEEDBACK_KV.list({ prefix, limit });
    return listed.keys.length;
  }
  const entry = memoryRateLimit.get(`${bucket}:${subject}`);
  if (!entry ||
      Date.now() - entry.windowStart >= RATE_LIMIT_WINDOW_SECONDS * 1000) {
    return 0;
  }
  return entry.count;
}

async function recordRateLimitEvent(
  env: Env,
  bucket: string,
  subject: string,
): Promise<void> {
  if (env.FEEDBACK_KV) {
    const prefix = await rateLimitKeyPrefix(bucket, subject);
    await env.FEEDBACK_KV.put(`${prefix}${crypto.randomUUID()}`, "1", {
      expirationTtl: RATE_LIMIT_WINDOW_SECONDS * 2,
    });
    return;
  }
  const now = Date.now();
  const key = `${bucket}:${subject}`;
  const entry = memoryRateLimit.get(key);
  if (!entry || now - entry.windowStart >= RATE_LIMIT_WINDOW_SECONDS * 1000) {
    if (memoryRateLimit.size >= MEMORY_RATE_LIMIT_MAX_KEYS) {
      for (const [k, v] of memoryRateLimit) {
        if (now - v.windowStart >= RATE_LIMIT_WINDOW_SECONDS * 1000) {
          memoryRateLimit.delete(k);
        }
      }
      // 还满就淘汰最旧的，Map 不许无限长。
      while (memoryRateLimit.size >= MEMORY_RATE_LIMIT_MAX_KEYS) {
        const oldest = memoryRateLimit.keys().next().value;
        if (oldest === undefined) break;
        memoryRateLimit.delete(oldest);
      }
    }
    memoryRateLimit.set(key, { count: 1, windowStart: now });
    return;
  }
  entry.count += 1;
}

async function checkRateLimit(
  env: Env,
  bucket: string,
  subject: string,
  limit: number,
): Promise<boolean> {
  if ((await peekRateLimit(env, bucket, subject, limit)) >= limit) return false;
  await recordRateLimitEvent(env, bucket, subject);
  return true;
}

function clientIp(request: Request): string {
  // 只信 Cloudflare 注入的 cf-connecting-ip；x-forwarded-for 客户端
  // 可伪造，拿它限流等于把限流桶交给攻击者选。无 cf 头（本地调试）
  // 统一 unknown 共用一桶。
  return request.headers.get("cf-connecting-ip")?.trim() || "unknown";
}

// ---------------------------------------------------------------------------
// 发邮件（Resend）
// ---------------------------------------------------------------------------

type MailResult =
  | { ok: true }
  | { ok: false; status: number; error: string; message: string };

async function sendMail(
  env: Env,
  subject: string,
  text: string,
  attachments: AttachmentInput[] = [],
): Promise<MailResult> {
  const apiKey = env.RESEND_API_KEY?.trim();
  const from = env.MAIL_FROM?.trim();
  if (!apiKey || !from) {
    return {
      ok: false,
      status: 503,
      error: "mail_not_configured",
      message: "邮件服务还没配置好，请先用邮件直接发送",
    };
  }
  const to = env.MAIL_TO?.trim() || DEFAULT_MAIL_TO;
  const payload: Record<string, unknown> = {
    from,
    to: [to],
    // 主题去掉换行，防邮件头注入。
    subject: subject.replace(/[\r\n]+/g, " ").slice(0, 200),
    text,
  };
  if (attachments.length > 0) {
    payload.attachments = attachments.map((a) => ({
      filename: a.filename,
      content: a.dataBase64,
      content_type: a.contentType,
    }));
  }
  let response: Response;
  try {
    response = await fetch("https://api.resend.com/emails", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${apiKey}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify(payload),
    });
  } catch (err) {
    console.error("Resend request failed", err);
    return {
      ok: false,
      status: 502,
      error: "mail_send_failed",
      message: "邮件发送失败，请稍后再试或用邮件直接发送",
    };
  }
  if (!response.ok) {
    // 只记状态码，不把上游响应体透传给客户端（可能含账号细节）。
    console.error("Resend rejected mail, status", response.status);
    return {
      ok: false,
      status: 502,
      error: "mail_send_failed",
      message: "邮件发送失败，请稍后再试或用邮件直接发送",
    };
  }
  return { ok: true };
}

// ---------------------------------------------------------------------------
// 路由处理
// ---------------------------------------------------------------------------

async function handleFeedback(request: Request, env: Env): Promise<Response> {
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
    return errorResponse(env, 400, "invalid_feedback", "标题和内容不能为空（或太长了）");
  }
  if (version === null || device === null || contact === null || log === null) {
    return errorResponse(env, 400, "invalid_feedback", "某个字段太长了");
  }
  if (deviceInfo === null) {
    return errorResponse(env, 400, "invalid_feedback", "设备信息格式不对");
  }
  const parsedAttachments = parseAttachments(body.attachments);
  if ("error" in parsedAttachments) {
    return errorResponse(env, 400, parsedAttachments.error, parsedAttachments.message);
  }

  const allowed = await checkRateLimit(
    env,
    "feedback",
    clientIp(request),
    RATE_LIMIT_FEEDBACK,
  );
  if (!allowed) {
    return errorResponse(env, 429, "rate_limited", "提交太频繁了，过一会儿再试");
  }

  const lines = [
    `标题：${title}`,
    "",
    "内容：",
    content,
    "",
    "—— 自动识别的设备信息 ——",
    ...deviceLines(device, deviceInfo),
  ];
  if (version && !deviceInfo.appVersion) lines.push(`App 版本：${version}`);
  if (contact) lines.push(`联系方式：${contact}`);
  if (log) lines.push("", "—— 日志 ——", log);
  if (parsedAttachments.attachments.length > 0) {
    lines.push(
      "",
      `附件：${parsedAttachments.attachments.map((a) => a.filename).join("、")}`,
    );
  }

  const ts = Date.now();
  let stored = false;
  if (env.FEEDBACK_KV) {
    // 随机后缀防同毫秒并发互相覆盖；90 天 TTL 不永久堆积（邮件才是正本）。
    await env.FEEDBACK_KV.put(`feedback:${ts}:${crypto.randomUUID()}`, JSON.stringify({title,content,version,device,contact,log,deviceInfo,attachments:parsedAttachments.attachments.map(a=>({filename:a.filename,contentType:a.contentType,decodedBytes:a.decodedBytes})),receivedAt:new Date(ts).toISOString()}), { expirationTtl: 90 * 24 * 3600 });
    stored = true;
  }
  let mailed = false;
  if (env.RESEND_API_KEY?.trim()) {
    const mail = await sendMail(env, `[Pinely 反馈] ${title}`, lines.join("\n"), parsedAttachments.attachments);
    mailed = mail.ok;
    if (!mail.ok && !stored) return errorResponse(env, mail.status, mail.error, mail.message);
  }
  if (!stored && !mailed) return errorResponse(env,503,"mail_not_configured","邮件服务还没配置好，请先用邮件直接发送");
  return jsonResponse(env, 200, { ok: true, stored, mailed });
}

interface StoredAlipayCode {
  code: string;
  note: string;
  updatedAt: string | null;
}

async function readAlipayCode(env: Env): Promise<StoredAlipayCode | null> {
  if (env.FEEDBACK_KV) {
    const raw = await env.FEEDBACK_KV.get(ALIPAY_KV_KEY);
    if (raw) {
      try {
        const parsed = JSON.parse(raw) as Partial<StoredAlipayCode>;
        if (typeof parsed.code === "string" && parsed.code.trim()) {
          return {
            code: parsed.code,
            note: typeof parsed.note === "string" ? parsed.note : "",
            updatedAt:
              typeof parsed.updatedAt === "string" ? parsed.updatedAt : null,
          };
        }
      } catch {
        // KV 里存的不是 JSON 时按纯文本口令处理，方便手动在控制台填。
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

async function handleGetAlipayCode(env: Env): Promise<Response> {
  const stored = await readAlipayCode(env);
  if (!stored) {
    return jsonResponse(env,200,{ok:true,code:"",note:"作者还没设置当前口令",updatedAt:null});
  }
  return jsonResponse(
    env,
    200,
    { ok: true, code: stored.code, note: stored.note, updatedAt: stored.updatedAt },
    // 口令本来就是公开下发的，允许边缘缓存 60 秒；管理员改完口令
    // 最多晚 60 秒在客户端生效，换取少打 KV。
    { "Cache-Control": "public, max-age=60" },
  );
}

async function handleReportAlipayCode(
  request: Request,
  env: Env,
): Promise<Response> {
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
    return errorResponse(env, 400, "invalid_code", "口令不能为空（或太长了）");
  }
  if (note === null || version === null || device === null || deviceInfo === null) {
    return errorResponse(env, 400, "invalid_code", "某个字段太长了或格式不对");
  }

  const allowed = await checkRateLimit(
    env,
    "alipay-report",
    clientIp(request),
    RATE_LIMIT_REPORT,
  );
  if (!allowed) {
    return errorResponse(env, 429, "rate_limited", "提交太频繁了，过一会儿再试");
  }

  const lines = [
    `支付宝红包口令：${code}`,
    `备注：${note || "（无）"}`,
    "",
    "—— 自动识别的设备信息 ——",
    ...deviceLines(device, deviceInfo),
  ];
  if (version && !deviceInfo.appVersion) lines.push(`App 版本：${version}`);

  const ts = Date.now();
  let stored = false;
  if (env.FEEDBACK_KV) { await env.FEEDBACK_KV.put(`alipay-report:${ts}:${crypto.randomUUID()}`, JSON.stringify({code,note,version,device,deviceInfo,receivedAt:new Date(ts).toISOString()}), { expirationTtl: 90 * 24 * 3600 }); stored=true; }
  let mailed=false;
  if (env.RESEND_API_KEY?.trim()) { const mail=await sendMail(env,"Pinely 支付宝红包口令赞赏",lines.join("\n")); mailed=mail.ok; if(!mail.ok&&!stored) return errorResponse(env,mail.status,mail.error,mail.message); }
  if(!stored&&!mailed) return errorResponse(env,503,"mail_not_configured","邮件服务还没配置好，请先用邮件直接发送");
  return jsonResponse(env,200,{ok:true,stored,mailed});
}

/** 常量时间比较：先各自 SHA-256 再逐字节比，避免长度/前缀时序泄漏。 */
async function tokensEqual(a: string, b: string): Promise<boolean> {
  const encoder = new TextEncoder();
  const [digestA, digestB] = await Promise.all([
    crypto.subtle.digest("SHA-256", encoder.encode(a)),
    crypto.subtle.digest("SHA-256", encoder.encode(b)),
  ]);
  const bytesA = new Uint8Array(digestA);
  const bytesB = new Uint8Array(digestB);
  let diff = 0;
  for (let i = 0; i < bytesA.length; i++) diff |= bytesA[i] ^ bytesB[i];
  return diff === 0;
}

async function handlePutAlipayCode(
  request: Request,
  env: Env,
): Promise<Response> {
  const adminToken = env.ADMIN_TOKEN?.trim();
  if (!adminToken) {
    return errorResponse(
      env,
      503,
      "admin_not_configured",
      "管理员令牌还没配置，不能改口令",
    );
  }
  // 失败限流：同 IP 每小时错 10 次就封窗，防在线猜令牌；
  // 成功不计数，管理员正常改口令不受影响。
  if ((await peekRateLimit(env, "admin-auth", clientIp(request), 10)) >= 10) {
    return errorResponse(env, 429, "rate_limited", "尝试太频繁了，过一会儿再试");
  }
  const auth = request.headers.get("authorization") ?? "";
  const presented = auth.startsWith("Bearer ") ? auth.slice("Bearer ".length) : "";
  if (!presented || !(await tokensEqual(presented, adminToken))) {
    await recordRateLimitEvent(env, "admin-auth", clientIp(request));
    return errorResponse(env, 401, "unauthorized", "管理员令牌不对");
  }
  if (!env.FEEDBACK_KV) {
    return errorResponse(
      env,
      503,
      "kv_not_configured",
      "没绑 KV，口令没法持久化；请先绑 FEEDBACK_KV 再改口令",
    );
  }
  const parsed = await readJsonBody(request, env);
  if ("response" in parsed) return parsed.response;
  const code = asTrimmedString(parsed.body.code, MAX_CODE_CHARS);
  const note = optionalString(parsed.body.note, MAX_NOTE_CHARS);
  if (!code || note === null) {
    return errorResponse(env, 400, "invalid_code", "口令不能为空（或备注太长了）");
  }
  const stored: StoredAlipayCode = {
    code,
    note,
    updatedAt: new Date().toISOString(),
  };
  await env.FEEDBACK_KV.put(ALIPAY_KV_KEY, JSON.stringify(stored));
  return jsonResponse(env, 200, { ok: true, ...stored });
}

/**
 * 匿名投票（远程公告 poll）：不登录、不记身份。客户端生成随机
 * voterToken 存本机，服务端只存 SHA-256(announcementId:token) 哈希
 * 防同一 token 重复投。清数据换 token 能再投，这是匿名方案的固有限制。
 *
 * 计数不存汇总数：每张选票是独立 KV key（vote:<id>:voter:<hash>，
 * 选项放 value 和 metadata 里），票数靠 list 前缀 + metadata 现算。
 * 这样没有「读汇总→加一→写回」的竞态，并发投票不会互相覆盖丢票；
 * 同一 token 并发投两个选项也只落同一个 key、只算一票。D1 原子自增
 * 本来更强，但当前 Cloudflare token 没有 D1 权限（API 401），先用
 * 这个方案。残余风险：KV 最终一致，list 可能晚几十秒才看到新选票，
 * 所以投票响应里强制把自己这票算进去；极端情况下同一 token 在
 * 一致性窗口内改投别的选项会覆盖原选票（仍只算一票，不会多算）。
 */
async function sha256Hex(text: string): Promise<string> {
  const digest = await crypto.subtle.digest(
    "SHA-256",
    new TextEncoder().encode(text),
  );
  return [...new Uint8Array(digest)]
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

/**
 * 全量对账票数：list 全部选票 key，按 metadata 里的选项计数。
 * 只在汇总 key 缺失/过期时跑（见 getVoteCounts），不再每票全量 list。
 * optionCount 已知时过滤掉旧公告残留的越界选项票。
 * 无 metadata 的旧选票读 value 兜底并回填 metadata（每轮最多回填
 * 20 张、最多读 200 张，防旧数据把配额打爆；没轮到的下轮对账再迁）。
 */
async function tallyVoteCounts(
  env: Env,
  id: string,
  optionCount?: number,
): Promise<{ counts: number[]; ballotKeys: Set<string> }> {
  const counts: number[] = [];
  const ballotKeys = new Set<string>();
  if (!env.FEEDBACK_KV) return { counts, ballotKeys };
  const prefix = `vote:${id}:voter:`;
  let cursor: string | undefined;
  let legacyReads = 0;
  let legacyBackfills = 0;
  // 最多翻 50 页（每页 1000），防异常数据把请求拖死。
  for (let page = 0; page < 50; page++) {
    const listed = await env.FEEDBACK_KV.list({ prefix, cursor, limit: 1000 });
    for (const key of listed.keys) {
      ballotKeys.add(key.name);
      const meta = key.metadata as { o?: unknown } | undefined;
      let option = typeof meta?.o === "number" ? meta.o : null;
      if (option === null && legacyReads < 200) {
        legacyReads++;
        const raw = await env.FEEDBACK_KV.get(key.name);
        const parsed = raw === null ? NaN : Number(raw);
        option = Number.isInteger(parsed) ? parsed : null;
        if (option !== null && legacyBackfills < 20) {
          legacyBackfills++;
          // 回填 metadata，下轮对账不用再逐张读 value。
          await env.FEEDBACK_KV.put(key.name, String(option), {
            metadata: { o: option },
          }).catch(() => undefined);
        }
      }
      if (option !== null && option >= 0 && option <= 19 &&
          (optionCount === undefined || option < optionCount)) {
        while (counts.length <= option) counts.push(0);
        counts[option] += 1;
      }
    }
    if (listed.list_complete) break;
    cursor = listed.cursor;
  }
  if (optionCount !== undefined) {
    while (counts.length < optionCount) counts.push(0);
    counts.length = Math.min(counts.length, optionCount);
  }
  return { counts, ballotKeys };
}

/**
 * 增量汇总 key vote:<id>:counts（{counts, updatedAt}）：新票只读它、
 * 加一、写回，不再每票全量 list 选票。并发加一是读-改-写、可能
 * 少算，靠 GET 侧汇总过期（30 秒）后全量对账修正；选票 key 才是
 * 真相，汇总只是缓存。汇总写失败不否定已落盘的选票。
 */
interface VoteSummary {
  counts: number[];
  updatedAt: number;
}

const VOTE_SUMMARY_FRESH_MS = 30_000;

async function readVoteSummary(env: Env, id: string): Promise<VoteSummary | null> {
  if (!env.FEEDBACK_KV) return null;
  try {
    const raw = await env.FEEDBACK_KV.get(`vote:${id}:counts`);
    if (!raw) return null;
    const parsed = JSON.parse(raw) as Partial<VoteSummary>;
    if (!Array.isArray(parsed.counts) ||
        typeof parsed.updatedAt !== "number") {
      return null;
    }
    const counts = parsed.counts.slice(0, 20).map((n) =>
      typeof n === "number" && Number.isInteger(n) && n >= 0 ? n : 0);
    return { counts, updatedAt: parsed.updatedAt };
  } catch {
    return null;
  }
}

async function writeVoteSummary(
  env: Env,
  id: string,
  counts: number[],
): Promise<void> {
  if (!env.FEEDBACK_KV) return;
  await env.FEEDBACK_KV.put(
    `vote:${id}:counts`,
    JSON.stringify({ counts, updatedAt: Date.now() } satisfies VoteSummary),
  ).catch(() => undefined);
}

// GET /vote 的短缓存（单 isolate 内存，10 秒），容量有界防 Map 无限长。
const voteCountsMemoryCache = new Map<
  string,
  { at: number; counts: number[] }
>();
const VOTE_COUNTS_CACHE_MAX = 100;

function setVoteCountsCache(id: string, counts: number[]): void {
  voteCountsMemoryCache.delete(id);
  voteCountsMemoryCache.set(id, { at: Date.now(), counts });
  while (voteCountsMemoryCache.size > VOTE_COUNTS_CACHE_MAX) {
    const oldest = voteCountsMemoryCache.keys().next().value;
    if (oldest === undefined) break;
    voteCountsMemoryCache.delete(oldest);
  }
}

function padCounts(counts: number[], optionCount?: number): number[] {
  const out = counts.slice(0, optionCount ?? 20);
  if (optionCount !== undefined) {
    while (out.length < optionCount) out.push(0);
  }
  return out;
}

/**
 * 读票数：内存缓存（10 秒）→ 汇总 key 新鲜（30 秒）直接用 →
 * 汇总缺失/过期才全量对账并回写汇总。这样 GET 刷量最多每 30 秒
 * 触发一次全量 list（再加 GET 本身的 IP 限流），打不爆 KV 配额。
 */
async function getVoteCounts(
  env: Env,
  id: string,
  optionCount?: number,
): Promise<number[]> {
  const cached = voteCountsMemoryCache.get(id);
  if (cached && Date.now() - cached.at < 10_000) {
    return padCounts(cached.counts, optionCount);
  }
  const summary = await readVoteSummary(env, id);
  if (summary && Date.now() - summary.updatedAt < VOTE_SUMMARY_FRESH_MS) {
    const counts = padCounts(summary.counts, optionCount);
    setVoteCountsCache(id, counts);
    return counts;
  }
  const { counts } = await tallyVoteCounts(env, id, optionCount);
  await writeVoteSummary(env, id, counts);
  setVoteCountsCache(id, counts);
  return counts;
}

async function handleGetVote(
  request: Request,
  url: URL,
  env: Env,
): Promise<Response> {
  const id = (url.searchParams.get("id") ?? "").trim();
  if (!id || id.length > 100) {
    return errorResponse(env, 400, "invalid_id", "公告 id 无效");
  }
  // GET 也限流：此前无限流刷 GET 能把 KV list 配额打爆。
  const allowed = await checkRateLimit(env, "vote-get", clientIp(request), 300);
  if (!allowed) {
    return errorResponse(env, 429, "rate_limited", "查询太频繁了，过一会儿再试");
  }
  // 当前公告对得上时按它的选项数过滤旧票；对不上/拉不到仍返回
  // 已有票数（客户端可能在看旧公告结果），只封顶 20 项。
  const ann = await loadAnnouncementForVote(env).catch(() => null);
  const optionCount = ann && ann.id === id ? ann.optionCount : undefined;
  const counts = await getVoteCounts(env, id, optionCount);
  return jsonResponse(env, 200, { ok: true, counts });
}

interface AnnouncementSnapshot {
  id: string;
  enabled: boolean;
  optionCount: number;
  /** null = 不限平台（缺失或空数组）；否则小写平台名列表。 */
  platforms: string[] | null;
  minVersion: string;
  maxVersion: string;
}

const ANNOUNCEMENT_URL =
  "https://raw.githubusercontent.com/3012723276-dot/Pinely/refs/heads/main/announcement.json";
const ANNOUNCEMENT_CACHE_KV_KEY = "announcement:cache";
// GitHub 拉不到时最多用 24 小时内的缓存公告校验，再旧就拒绝投票，
// 绝不跳过校验放行。
const ANNOUNCEMENT_CACHE_MAX_AGE_MS = 24 * 3600 * 1000;
let announcementMemoryCache: { at: number; ann: AnnouncementSnapshot } | null =
  null;

/**
 * 解析 announcement.json 成校验需要的最小形状，口径与安卓端一致、
 * 严格校验保留原始下标：id ≤100、标题 ≤200、正文 ≤10000；poll 出现
 * 时 options 必须是 ≤20 个非空字符串（每项 ≤200，空数组=普通公告无投票），含空字符串选项/非
 * 字符串/超 20 整份公告无效——绝不滤掉空项让下标错位。platforms
 * 出现时必须是字符串数组（空数组=不限），min/maxVersion 出现时
 * 必须是 ≤64 的字符串，类型不对整份无效。形状不对返回 null，
 * 当拉取失败处理（投票拒绝，不跳过校验）。
 * 注：iOS 端仍是滤空项/截 20 的旧口径，公告作者不能发含空选项的
 * poll，否则 iOS 能点、后端拒投（iOS 对齐不在本轮范围）。
 */
function parseAnnouncementSnapshot(raw: unknown): AnnouncementSnapshot | null {
  if (typeof raw !== "object" || raw === null || Array.isArray(raw)) {
    return null;
  }
  const ann = raw as Record<string, unknown>;
  if (typeof ann.id !== "string" || !ann.id.trim() ||
      ann.id.trim().length > 100) {
    return null;
  }
  if (typeof ann.title !== "string" || !ann.title.trim() ||
      ann.title.trim().length > 200) {
    return null;
  }
  if (typeof ann.body !== "string" || !ann.body.trim() ||
      ann.body.trim().length > 10_000) {
    return null;
  }
  if (typeof ann.enabled !== "boolean") return null;
  let platforms: string[] | null = null;
  if (ann.platforms !== undefined) {
    if (!Array.isArray(ann.platforms) || ann.platforms.length > 10 ||
        ann.platforms.some((p) =>
          typeof p !== "string" || !p.trim() || p.trim().length > 20)) {
      return null;
    }
    const list = (ann.platforms as string[])
      .map((p) => p.trim().toLowerCase());
    platforms = list.length > 0 ? list : null;
  }
  for (const key of ["minVersion", "maxVersion"] as const) {
    const value = ann[key];
    if (value !== undefined &&
        (typeof value !== "string" || value.trim().length > 64)) {
      return null;
    }
  }
  let optionCount = 0;
  if (ann.poll !== undefined && ann.poll !== null) {
    if (typeof ann.poll !== "object" || Array.isArray(ann.poll)) return null;
    const options = (ann.poll as Record<string, unknown>).options;
    if (!Array.isArray(options) || options.length > 20 ||
        options.some((o) =>
          typeof o !== "string" || !o.trim() || o.trim().length > 200)) {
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
    maxVersion: typeof ann.maxVersion === "string" ? ann.maxVersion.trim() : "",
  };
}

/** 快照形状校验（KV 缓存里存的是已解析快照，不是公告原文）。 */
function coerceAnnouncementSnapshot(value: unknown): AnnouncementSnapshot | null {
  const snap = value as Partial<AnnouncementSnapshot> | null;
  if (!snap || typeof snap.id !== "string" || !snap.id.trim() ||
      snap.id.trim().length > 100 ||
      typeof snap.enabled !== "boolean" ||
      typeof snap.optionCount !== "number" ||
      !Number.isInteger(snap.optionCount) ||
      snap.optionCount < 0 || snap.optionCount > 20) {
    return null;
  }
  const platforms = snap.platforms === null || snap.platforms === undefined
    ? null
    : Array.isArray(snap.platforms) &&
        snap.platforms.every((p) => typeof p === "string")
      ? snap.platforms
      : undefined;
  if (platforms === undefined) return null;
  return {
    id: snap.id.trim(),
    enabled: snap.enabled,
    optionCount: snap.optionCount,
    platforms,
    minVersion: typeof snap.minVersion === "string" ? snap.minVersion : "",
    maxVersion: typeof snap.maxVersion === "string" ? snap.maxVersion : "",
  };
}

/**
 * 拿当前公告做投票校验：内存缓存 60 秒 → 现拉 GitHub（成功就刷新
 * KV 缓存，best-effort：缓存写失败绝不否定刚拉到的新公告、更不
 * 回退到 24 小时旧快照）→ 拉不到用 KV 里最近一次成功的公告 →
 * 都没有返回 null，调用方拒绝投票，不许跳过 id/选项校验。
 */
async function loadAnnouncementForVote(
  env: Env,
  ctx?: ExecutionContext,
): Promise<AnnouncementSnapshot | null> {
  if (
    announcementMemoryCache &&
    Date.now() - announcementMemoryCache.at < 60_000
  ) {
    return announcementMemoryCache.ann;
  }
  try {
    const res = await fetch(ANNOUNCEMENT_URL, {
      // 边缘缓存 60 秒，别每次投票都打 GitHub。
      cf: { cacheTtl: 60, cacheEverything: true },
    } as RequestInit);
    if (res.ok) {
      const ann = parseAnnouncementSnapshot(await res.json());
      if (ann) {
        announcementMemoryCache = { at: Date.now(), ann };
        if (env.FEEDBACK_KV) {
          const put = env.FEEDBACK_KV.put(
            ANNOUNCEMENT_CACHE_KV_KEY,
            JSON.stringify({ fetchedAt: Date.now(), ann }),
          ).catch(() => undefined);
          // waitUntil 后台写，写失败也不影响本次用新公告校验。
          if (ctx) ctx.waitUntil(put);
        }
        return ann;
      }
    }
  } catch {
    // 落到 KV 缓存兜底。
  }
  if (env.FEEDBACK_KV) {
    try {
      const raw = await env.FEEDBACK_KV.get(ANNOUNCEMENT_CACHE_KV_KEY);
      if (raw) {
        const parsed = JSON.parse(raw) as {
          fetchedAt?: unknown;
          ann?: unknown;
        };
        const ann = coerceAnnouncementSnapshot(parsed.ann);
        if (
          ann &&
          typeof parsed.fetchedAt === "number" &&
          Date.now() - parsed.fetchedAt <= ANNOUNCEMENT_CACHE_MAX_AGE_MS
        ) {
          announcementMemoryCache = { at: Date.now(), ann };
          return ann;
        }
      }
    } catch {
      // 缓存也坏了就拒绝投票。
    }
  }
  return null;
}

/** 版本号比较：去 v 前缀、按段比数字（与双端 compareAppVersions 同口径）。 */
function compareVersions(a: string, b: string): number {
  const pa = a.trim().replace(/^[vV]/, "").split(".");
  const pb = b.trim().replace(/^[vV]/, "").split(".");
  for (let i = 0; i < Math.max(pa.length, pb.length); i++) {
    const na = Number.parseInt(pa[i] ?? "0", 10) || 0;
    const nb = Number.parseInt(pb[i] ?? "0", 10) || 0;
    if (na !== nb) return na < nb ? -1 : 1;
  }
  return 0;
}

async function handlePostVote(
  request: Request,
  env: Env,
  ctx?: ExecutionContext,
): Promise<Response> {
  if (!env.FEEDBACK_KV) {
    return errorResponse(env, 503, "kv_not_configured", "投票后端还没配置好");
  }
  const parsed = await readJsonBody(request, env);
  if ("response" in parsed) return parsed.response;
  const body = parsed.body;
  const id = typeof body.announcementId === "string" ? body.announcementId.trim() : "";
  const token = typeof body.voterToken === "string" ? body.voterToken.trim() : "";
  const option = body.optionIndex;
  if (!id || id.length > 100 || token.length < 16 || token.length > 200 ||
      typeof option !== "number" || !Number.isInteger(option) ||
      option < 0 || option > 19) {
    return errorResponse(env, 400, "invalid_vote", "投票参数无效");
  }
  // platform/version 定向校验：新客户端传 platform+version，后端按
  // 公告 platforms/min/max 复核，防直接调 API 绕过定向给别的端/
  // 版本刷票。缺失兼容旧版客户端放行（定向不是安全边界，id/选项/
  // 启用状态照样严格校验）；传了就必须是合法值且落在定向范围内。
  const platform = body.platform;
  const version = body.version;
  if (platform !== undefined &&
      (typeof platform !== "string" ||
        !["ios", "android"].includes(platform.trim().toLowerCase()))) {
    return errorResponse(env, 400, "invalid_vote", "投票参数无效");
  }
  if (version !== undefined &&
      (typeof version !== "string" || !version.trim() ||
        version.trim().length > 64)) {
    return errorResponse(env, 400, "invalid_vote", "投票参数无效");
  }
  // 校验公告 id、启用状态与选项数跟当前 announcement.json 一致，
  // 防预埋/刷不存在的票；公告关了（enabled=false）不再接受投票。
  const ann = await loadAnnouncementForVote(env, ctx);
  if (!ann) {
    return errorResponse(
      env, 503, "announcement_unavailable", "公告校验暂时不可用，请稍后重试",
    );
  }
  if (ann.id !== id || option >= ann.optionCount) {
    return errorResponse(env, 400, "invalid_vote", "投票参数无效");
  }
  if (!ann.enabled) {
    return errorResponse(env, 403, "announcement_disabled", "这条公告已经关闭投票");
  }
  if (typeof platform === "string" && ann.platforms &&
      !ann.platforms.includes(platform.trim().toLowerCase())) {
    return errorResponse(env, 403, "announcement_not_targeted", "这条公告不面向当前平台");
  }
  if (typeof version === "string") {
    if (ann.minVersion && compareVersions(version, ann.minVersion) < 0) {
      return errorResponse(env, 403, "announcement_not_targeted", "当前版本不在公告范围内");
    }
    if (ann.maxVersion && compareVersions(version, ann.maxVersion) > 0) {
      return errorResponse(env, 403, "announcement_not_targeted", "当前版本不在公告范围内");
    }
  }
  // 限流：按 voter token 10 次/小时（正常一票加几次重试足够），
  // 按 IP 200 次/小时（共享出口/校园网多人共用一个 IP 不互顶，
  // 单 IP 轮换 token 刷票也封顶 200 票/小时）。
  const tokenHash = await sha256Hex(`${id}:${token}`);
  const tokenAllowed = await checkRateLimit(
    env, "vote-token", tokenHash, 10,
  );
  if (!tokenAllowed) {
    return errorResponse(env, 429, "rate_limited", "投票太频繁了，过一会儿再试");
  }
  const ipAllowed = await checkRateLimit(env, "vote-ip", clientIp(request), 200);
  if (!ipAllowed) {
    return errorResponse(env, 429, "rate_limited", "投票太频繁了，过一会儿再试");
  }
  const voterKey = `vote:${id}:voter:${tokenHash}`;
  const previous = await env.FEEDBACK_KV.getWithMetadata<{ o?: unknown; t?: unknown }>(
    voterKey,
  );
  if (previous.value !== null) {
    const previousOption = Number(previous.value);
    const ballotAt = typeof previous.metadata?.t === "number"
      ? previous.metadata.t
      : null;
    const summary = await readVoteSummary(env, id);
    let counts: number[];
    if (summary && Date.now() - summary.updatedAt < VOTE_SUMMARY_FRESH_MS) {
      counts = padCounts(summary.counts, ann.optionCount);
      // 汇总可能还没算进自己这票（汇总写失败/并发少算且未到对账
      // 时机）：选票时间晚于汇总更新时间就强制补上。
      if (Number.isInteger(previousOption) &&
          previousOption >= 0 && previousOption < ann.optionCount &&
          ballotAt !== null && summary.updatedAt < ballotAt) {
        counts[previousOption] += 1;
      }
    } else {
      const tallied = await tallyVoteCounts(env, id, ann.optionCount);
      counts = tallied.counts;
      if (!tallied.ballotKeys.has(voterKey) &&
          Number.isInteger(previousOption) &&
          previousOption >= 0 && previousOption < ann.optionCount) {
        counts[previousOption] += 1;
      }
      await writeVoteSummary(env, id, counts);
    }
    setVoteCountsCache(id, counts);
    return jsonResponse(env, 200, {
      ok: true,
      alreadyVoted: true,
      optionIndex: previousOption,
      counts,
    });
  }
  // 选票独立 key 落盘即算一票，没有汇总计数竞态。
  await env.FEEDBACK_KV.put(voterKey, String(option), {
    metadata: { o: option, t: Date.now() },
  });
  // 增量更新汇总，不全量 list；汇总缺失（首次/旧数据迁移）才对账
  // 一次播种，之后每票只动汇总 key。
  let counts: number[];
  const summary = await readVoteSummary(env, id);
  if (summary) {
    counts = padCounts(summary.counts, ann.optionCount);
    counts[option] += 1;
    await writeVoteSummary(env, id, counts);
  } else {
    const tallied = await tallyVoteCounts(env, id, ann.optionCount);
    counts = tallied.counts;
    // list 最终一致可能还没看到自己这票，响应与汇总都强制算上。
    if (!tallied.ballotKeys.has(voterKey)) counts[option] += 1;
    await writeVoteSummary(env, id, counts);
  }
  setVoteCountsCache(id, counts);
  return jsonResponse(env, 200, {
    ok: true,
    alreadyVoted: false,
    optionIndex: option,
    counts,
  });
}

export default {
  async fetch(request: Request, env: Env, ctx?: ExecutionContext): Promise<Response> {
    const url = new URL(request.url);
    const path = url.pathname.replace(/\/+$/, "") || "/";

    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: corsHeaders(env) });
    }

    try {
      if (path === "/") {
        if (request.method !== "GET") {
          return errorResponse(env, 405, "method_not_allowed", "这个接口只支持 GET");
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
            "POST /vote",
          ],
        });
      }
      if (path === "/feedback") {
        if (request.method !== "POST") {
          return errorResponse(env, 405, "method_not_allowed", "这个接口只支持 POST");
        }
        return await handleFeedback(request, env);
      }
      if (path === "/alipay-code") {
        if (request.method === "GET") return await handleGetAlipayCode(env);
        if (request.method === "PUT") return await handlePutAlipayCode(request, env);
        return errorResponse(env, 405, "method_not_allowed", "这个接口只支持 GET / PUT");
      }
      if (path === "/alipay-code/report") {
        if (request.method !== "POST") {
          return errorResponse(env, 405, "method_not_allowed", "这个接口只支持 POST");
        }
        return await handleReportAlipayCode(request, env);
      }
      if (path === "/vote") {
        if (request.method === "GET") return await handleGetVote(request, url, env);
        if (request.method === "POST") return await handlePostVote(request, env, ctx);
        return errorResponse(env, 405, "method_not_allowed", "这个接口只支持 GET / POST");
      }
      return errorResponse(env, 404, "not_found", "没有这个接口");
    } catch (err) {
      console.error("Unhandled error", err);
      return errorResponse(env, 500, "internal_error", "服务器开小差了，请稍后再试");
    }
  },
};
