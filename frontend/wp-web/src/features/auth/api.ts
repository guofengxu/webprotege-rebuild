import type { components } from "@wp/api-types";
import type { ApiClient } from "@/shared/api/client";
import { unwrap } from "@/shared/api/problem";

type LoginProviderResponse = components["schemas"]["LoginProviderResponse"];

export async function listLoginProviders(
  client: ApiClient,
): Promise<LoginProviderResponse[]> {
  return unwrap(await client.GET("/api/auth/providers"));
}
