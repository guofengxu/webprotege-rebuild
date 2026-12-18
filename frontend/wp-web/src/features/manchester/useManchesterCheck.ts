import type {
  CheckManchesterFrameResult,
  FreshEntityRequestBody,
} from "@wp/api-types";
import {
  onScopeDispose,
  ref,
  toValue,
  watch,
  type MaybeRefOrGetter,
  type Ref,
} from "vue";
import { useApiClient } from "@/shared/api/client";
import { checkManchesterFrame } from "./api";

export const MANCHESTER_CHECK_DEBOUNCE_MS = 500;

export type UseManchesterCheckOptions = {
  projectId: MaybeRefOrGetter<string>;
  entityType: MaybeRefOrGetter<string>;
  iri: MaybeRefOrGetter<string>;
  draft: MaybeRefOrGetter<string | undefined>;
  serverText: MaybeRefOrGetter<string | undefined>;
  freshEntities: MaybeRefOrGetter<readonly FreshEntityRequestBody[]>;
  enabled?: MaybeRefOrGetter<boolean>;
};

export type UseManchesterCheckResult = {
  result: Ref<CheckManchesterFrameResult | undefined>;
  checking: Ref<boolean>;
  recheckNow: () => void;
};

export function useManchesterCheck(
  options: UseManchesterCheckOptions,
): UseManchesterCheckResult {
  const client = useApiClient();
  const result = ref<CheckManchesterFrameResult | undefined>();
  const checking = ref(false);
  let timer: ReturnType<typeof setTimeout> | undefined;
  let seq = 0;

  watch(
    () => [
      toValue(options.projectId),
      toValue(options.entityType),
      toValue(options.iri),
      toValue(options.draft),
      toValue(options.enabled) ?? true,
    ],
    () => {
      result.value = undefined;
      schedule();
    },
  );

  function schedule(): void {
    if (timer !== undefined) {
      clearTimeout(timer);
    }
    const scheduledSeq = ++seq;
    timer = setTimeout(() => {
      timer = undefined;
      void send(scheduledSeq);
    }, MANCHESTER_CHECK_DEBOUNCE_MS);
  }

  function recheckNow(): void {
    if (timer !== undefined) {
      clearTimeout(timer);
      timer = undefined;
    }
    void send(++seq);
  }

  async function send(mySeq: number): Promise<void> {
    if (mySeq !== seq) {
      return;
    }
    const enabled = toValue(options.enabled) ?? true;
    const draft = toValue(options.draft);
    const serverText = toValue(options.serverText);
    if (!enabled || draft === undefined || draft === serverText) {
      result.value = undefined;
      checking.value = false;
      return;
    }
    checking.value = true;
    try {
      const response = await checkManchesterFrame(
        client,
        toValue(options.projectId),
        toValue(options.entityType),
        toValue(options.iri),
        {
          to: draft,
          freshEntities: [...toValue(options.freshEntities)],
        },
      );
      if (mySeq !== seq) {
        return;
      }
      result.value = response;
    } catch {
      if (mySeq !== seq) {
        return;
      }
      result.value = undefined;
    } finally {
      if (mySeq === seq) {
        checking.value = false;
      }
    }
  }

  onScopeDispose(() => {
    seq += 1;
    if (timer !== undefined) {
      clearTimeout(timer);
      timer = undefined;
    }
  });

  return {
    result,
    checking,
    recheckNow,
  };
}
