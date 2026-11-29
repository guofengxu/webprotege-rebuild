import {
  useQuery,
  useQueryClient,
  type QueryKey,
} from "@tanstack/vue-query";
import {
  computed,
  readonly,
  ref,
  shallowRef,
  toRaw,
  toValue,
  watch,
  type ComputedRef,
  type MaybeRefOrGetter,
  type Ref,
} from "vue";
import {
  useProjectPermissions,
  type PermissionState,
} from "@/features/permissions/useProjectPermissions";
import { ApiError } from "@/shared/api/problem";
import { cloneFrame, framesEqual } from "@/features/frames/frameModel";
import type { EntityFormsResult } from "./api";

export type EntityFormsSaveResult = {
  forms: EntityFormsResult;
  revision: number;
};

export type UseEntityFormsEditorOptions = {
  projectId: MaybeRefOrGetter<string>;
  queryKey: MaybeRefOrGetter<QueryKey>;
  load: () => Promise<EntityFormsResult>;
  save: (body: {
    pristine: EntityFormsResult;
    edited: EntityFormsResult;
  }) => Promise<EntityFormsSaveResult>;
  onSaved?: (result: EntityFormsSaveResult) => void | Promise<void>;
};

export type UseEntityFormsEditorResult = {
  server: Readonly<Ref<EntityFormsResult | undefined>>;
  draft: Ref<EntityFormsResult | undefined>;
  isDirty: ComputedRef<boolean>;
  isSaving: Ref<boolean>;
  conflict: Ref<boolean>;
  serverChanged: Ref<boolean>;
  readOnly: ComputedRef<boolean>;
  editPermission: ComputedRef<PermissionState>;
  isLoadError: ComputedRef<boolean>;
  loadError: ComputedRef<unknown>;
  save: () => Promise<void>;
  reset: () => void;
  reloadFromServer: () => Promise<void>;
};

const CONFLICT_CODES = new Set(["STALE_HEAD", "FORM_DATA_CHANGED"]);

export function useEntityFormsEditor(
  options: UseEntityFormsEditorOptions,
): UseEntityFormsEditorResult {
  const queryClient = useQueryClient();
  const resolvedKey = computed(() => toValue(options.queryKey));
  const { permission } = useProjectPermissions(() => toValue(options.projectId));
  const ontologyPermission = permission("EDIT_ONTOLOGY");
  const forbiddenByServer = ref(false);

  watch(ontologyPermission, (state) => {
    if (state === "allowed") {
      forbiddenByServer.value = false;
    }
  });

  const editPermission = computed((): PermissionState => {
    if (forbiddenByServer.value) {
      return "denied";
    }
    return ontologyPermission.value;
  });

  const readOnly = computed(
    () =>
      editPermission.value === "denied" || editPermission.value === "pending",
  );

  const query = useQuery({
    queryKey: resolvedKey,
    queryFn: () => options.load(),
  });

  const base = shallowRef<EntityFormsResult | undefined>();
  const cleanDraft = shallowRef<EntityFormsResult | undefined>();
  const draft = ref<EntityFormsResult | undefined>();
  const isSaving = ref(false);
  const conflict = ref(false);
  const serverChanged = ref(false);
  const applyingLocal = ref(false);

  const server = computed(() => query.data.value);
  const isDirty = computed(() => {
    if (draft.value === undefined || cleanDraft.value === undefined) {
      return false;
    }
    return !framesEqual(draft.value, cleanDraft.value);
  });

  watch(
    () => query.data.value,
    (data) => {
      if (data === undefined || applyingLocal.value) {
        return;
      }
      if (base.value === undefined || !isDirty.value) {
        applyServer(data);
        serverChanged.value = false;
        return;
      }
      if (!framesEqual(data, base.value)) {
        serverChanged.value = true;
      }
    },
    { immediate: true },
  );

  function applyServer(forms: EntityFormsResult): void {
    base.value = forms;
    const cloned = cloneFrame(forms);
    cleanDraft.value = cloned;
    draft.value = cloneFrame(cloned);
  }

  function reset(): void {
    if (cleanDraft.value === undefined) {
      return;
    }
    draft.value = cloneFrame(cleanDraft.value);
  }

  async function reloadFromServer(): Promise<void> {
    const result = await query.refetch();
    const data = result.data;
    if (data === undefined) {
      return;
    }
    applyServer(data);
    conflict.value = false;
    serverChanged.value = false;
  }

  async function save(): Promise<void> {
    if (
      base.value === undefined ||
      draft.value === undefined ||
      isSaving.value ||
      readOnly.value ||
      conflict.value
    ) {
      return;
    }
    isSaving.value = true;
    applyingLocal.value = true;
    try {
      const pristine = toRaw(base.value);
      const edited = cloneFrame(toRaw(draft.value) as EntityFormsResult);
      const result = await options.save({ pristine, edited });
      queryClient.setQueryData(resolvedKey.value, result.forms);
      applyServer(result.forms);
      conflict.value = false;
      serverChanged.value = false;
      await options.onSaved?.(result);
    } catch (error) {
      if (
        error instanceof ApiError &&
        error.status === 409 &&
        error.code !== undefined &&
        CONFLICT_CODES.has(error.code)
      ) {
        conflict.value = true;
        return;
      }
      if (error instanceof ApiError && error.status === 403) {
        forbiddenByServer.value = true;
        return;
      }
      throw error;
    } finally {
      applyingLocal.value = false;
      isSaving.value = false;
    }
  }

  const isLoadError = computed(() => query.isError.value);
  const loadError = computed(() => query.error.value);

  return {
    server: readonly(server) as Readonly<Ref<EntityFormsResult | undefined>>,
    draft: draft as Ref<EntityFormsResult | undefined>,
    isDirty,
    isSaving,
    conflict,
    serverChanged,
    readOnly,
    editPermission,
    isLoadError,
    loadError,
    save,
    reset,
    reloadFromServer,
  };
}
