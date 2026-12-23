const API_KEY_HEADER = "X-API-Key";
const PROTOCOL_VERSION = "2025-06-18";

export type McpToolEnvelope<T> = {
  result: T;
  truncated: boolean;
  hint: string | null;
};

export class McpToolCallError extends Error {
  constructor(
    readonly code: string,
    message: string,
  ) {
    super(message);
    this.name = "McpToolCallError";
  }
}

type JsonRpcId = number;

type JsonRpcSuccess = {
  jsonrpc: "2.0";
  id: JsonRpcId;
  result: unknown;
};

type JsonRpcFailure = {
  jsonrpc: "2.0";
  id: JsonRpcId;
  error: {
    code: number;
    message: string;
  };
};

type McpContentItem = {
  type?: string;
  text?: string;
};

type McpCallToolResult = {
  content?: McpContentItem[];
  isError?: boolean;
};

/**
 * Minimal Streamable HTTP MCP client. The API key stays in process memory and is
 * never written to logs or thrown messages.
 */
export class McpClient {
  private nextId = 1;

  private initialized = false;

  constructor(
    private readonly baseUrl: string,
    private readonly apiKey: string,
  ) {}

  async callTool<T>(
    name: string,
    args: Record<string, unknown>,
  ): Promise<McpToolEnvelope<T>> {
    await this.ensureInitialized();
    const payload = await this.rpc("tools/call", {
      name,
      arguments: args,
    });
    const tool = asCallToolResult(payload);
    const envelope = parseTextPayload(tool);
    if (tool.isError === true) {
      const code =
        typeof envelope.code === "string" && envelope.code.length > 0
          ? envelope.code
          : "TOOL_ERROR";
      const message =
        typeof envelope.message === "string" ? envelope.message : name;
      throw new McpToolCallError(code, `MCP ${name}: ${message}`);
    }
    return envelope as McpToolEnvelope<T>;
  }

  private async ensureInitialized(): Promise<void> {
    if (this.initialized) {
      return;
    }
    await this.rpc("initialize", {
      protocolVersion: PROTOCOL_VERSION,
      capabilities: {},
      clientInfo: { name: "wp-web-e2e", version: "0" },
    });
    await this.notify("notifications/initialized");
    this.initialized = true;
  }

  private async rpc(
    method: string,
    params: Record<string, unknown>,
  ): Promise<unknown> {
    const id = this.nextId;
    this.nextId += 1;
    const response = await this.post({
      jsonrpc: "2.0",
      id,
      method,
      params,
    });
    const message = parseJsonRpc(response.body, response.contentType, id);
    if (isJsonRpcFailure(message)) {
      throw new Error(`MCP ${method}: ${message.error.message}`);
    }
    if (!isJsonRpcSuccess(message) || message.id !== id) {
      throw new Error(`MCP ${method}: unexpected JSON-RPC response`);
    }
    return message.result;
  }

  private async notify(method: string): Promise<void> {
    await this.post({
      jsonrpc: "2.0",
      method,
    });
  }

  private async post(body: unknown): Promise<{
    body: string;
    contentType: string | null;
  }> {
    const response = await fetch(`${this.baseUrl}/mcp`, {
      method: "POST",
      headers: {
        Accept: "application/json, text/event-stream",
        "Content-Type": "application/json",
        [API_KEY_HEADER]: this.apiKey,
      },
      body: JSON.stringify(body),
    });
    const text = await response.text();
    if (!response.ok) {
      throw new Error(`MCP HTTP ${response.status}`);
    }
    return {
      body: text,
      contentType: response.headers.get("content-type"),
    };
  }
}

function parseJsonRpc(
  body: string,
  contentType: string | null,
  id: JsonRpcId,
): unknown {
  const trimmed = body.trim();
  if (
    (contentType !== null && contentType.includes("text/event-stream")) ||
    trimmed.startsWith("event:") ||
    trimmed.startsWith("data:")
  ) {
    return parseSseMessage(trimmed, id);
  }
  return JSON.parse(trimmed) as unknown;
}

function parseSseMessage(body: string, id: JsonRpcId): unknown {
  const blocks = body.split(/\r?\n\r?\n/);
  for (const block of blocks) {
    const data = block
      .split(/\r?\n/)
      .filter((line) => line.startsWith("data:"))
      .map((line) => line.slice("data:".length).trimStart())
      .join("\n");
    if (data.length === 0) {
      continue;
    }
    const parsed: unknown = JSON.parse(data);
    if (
      (isJsonRpcSuccess(parsed) || isJsonRpcFailure(parsed)) &&
      parsed.id === id
    ) {
      return parsed;
    }
  }
  throw new Error("MCP SSE: missing JSON-RPC message");
}

function isJsonRpcSuccess(value: unknown): value is JsonRpcSuccess {
  if (value === null || typeof value !== "object") {
    return false;
  }
  const record = value as Record<string, unknown>;
  return record.jsonrpc === "2.0" && "result" in record && "id" in record;
}

function isJsonRpcFailure(value: unknown): value is JsonRpcFailure {
  if (value === null || typeof value !== "object") {
    return false;
  }
  const record = value as Record<string, unknown>;
  return record.jsonrpc === "2.0" && "error" in record;
}

function asCallToolResult(value: unknown): McpCallToolResult {
  if (value === null || typeof value !== "object") {
    throw new Error("MCP tools/call: missing result");
  }
  return value as McpCallToolResult;
}

function parseTextPayload(tool: McpCallToolResult): Record<string, unknown> {
  const first = tool.content?.[0];
  const text = first?.text;
  if (typeof text !== "string" || text.length === 0) {
    throw new Error("MCP tools/call: missing text content");
  }
  const parsed: unknown = JSON.parse(text);
  if (parsed === null || typeof parsed !== "object") {
    throw new Error("MCP tools/call: text content is not an object");
  }
  return parsed as Record<string, unknown>;
}
