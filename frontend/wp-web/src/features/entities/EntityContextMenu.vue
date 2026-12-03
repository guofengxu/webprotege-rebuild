<script setup lang="ts">
import type { EntityNode } from "@wp/api-types";
import { ElMessage } from "element-plus";
import {
  computed,
  nextTick,
  onBeforeUnmount,
  onMounted,
  ref,
  watch,
} from "vue";
import { useI18n } from "vue-i18n";
import { createActionForKind, deleteActionForKind } from "@/features/permissions/entityActions";
import { useProjectPermissions } from "@/features/permissions/useProjectPermissions";
import {
  kindToEntityType,
  type WorkspaceKind,
} from "@/features/workspace/hierarchyKinds";
import { useWorkspaceRoute } from "@/features/workspace/useWorkspaceRoute";
import EntityTagsSelector from "@/features/tags/EntityTagsSelector.vue";
import WatchDialog from "@/features/watches/WatchDialog.vue";
import { ApiError, problemMessage } from "@/shared/api/problem";
import { useDeleteEntities } from "./api";
import CreateEntitiesDialog from "./CreateEntitiesDialog.vue";
import { confirmDelete } from "./DeleteEntitiesConfirm";

export type ContextMenuTarget = {
  readonly node: EntityNode;
  readonly clientX: number;
  readonly clientY: number;
  readonly source: "tree" | "individual-row";
};

const props = defineProps<{
  projectId: string;
  kind: WorkspaceKind;
  target: ContextMenuTarget | null;
}>();

const emit = defineEmits<{
  close: [];
}>();

const { t } = useI18n();
const { entityIri, selectEntity } = useWorkspaceRoute();
const deleteEntities = useDeleteEntities(() => props.projectId);
const { permission } = useProjectPermissions(() => props.projectId);
const createClassPermission = permission("CREATE_CLASS");
const createPropertyPermission = permission("CREATE_PROPERTY");
const createIndividualPermission = permission("CREATE_INDIVIDUAL");
const deleteClassPermission = permission("DELETE_CLASS");
const deletePropertyPermission = permission("DELETE_PROPERTY");
const deleteIndividualPermission = permission("DELETE_INDIVIDUAL");
const watchPermission = permission("WATCH_CHANGES");
const editTagsPermission = permission("EDIT_ENTITY_TAGS");

const dropdownRef = ref<{
  handleOpen: () => void;
  handleClose: () => void;
} | null>(null);

const virtualRef = ref<{
  getBoundingClientRect: () => DOMRect;
} | null>(null);

const createOpen = ref(false);
const createParent = ref<{ iri: string; label: string } | undefined>(
  undefined,
);
const createEntityType = ref(kindToEntityType(props.kind));
const watchOpen = ref(false);
const watchTarget = ref<{
  iri: string;
  entityType: string;
  displayName: string;
} | null>(null);
const tagsOpen = ref(false);
const tagsTarget = ref<{
  iri: string;
  entityType: string;
  displayName: string;
} | null>(null);

type MenuCommand = "create" | "delete" | "watch" | "edit-tags";

type MenuItem = {
  readonly command: MenuCommand;
  readonly label: string;
  readonly disabled: boolean;
  readonly description?: string;
};

const menuItems = computed((): MenuItem[] => {
  const target = props.target;
  if (target === null) {
    return [];
  }
  const createState = permissionStateForCreate(props.kind);
  const deleteState = permissionStateForDelete(props.kind);
  const items: MenuItem[] = [];
  if (props.kind === "individual" && target.source === "tree") {
    pushMenuItem(items, "create", t("entities.createIndividual"), createState);
  } else if (props.kind === "individual" && target.source === "individual-row") {
    pushMenuItem(items, "delete", t("entities.delete"), deleteState);
  } else if (props.kind === "class") {
    pushMenuItem(items, "create", t("entities.createChildClass"), createState);
    pushMenuItem(items, "delete", t("entities.delete"), deleteState);
  } else {
    pushMenuItem(items, "create", t("entities.createChildProperty"), createState);
    pushMenuItem(items, "delete", t("entities.delete"), deleteState);
  }
  pushWatchItem(items);
  pushEditTagsItem(items);
  return items;
});

function permissionStateForCreate(
  kind: WorkspaceKind,
): "allowed" | "denied" | "pending" {
  const action = createActionForKind(kind);
  if (action === "CREATE_CLASS") {
    return createClassPermission.value;
  }
  if (action === "CREATE_INDIVIDUAL") {
    return createIndividualPermission.value;
  }
  return createPropertyPermission.value;
}

function permissionStateForDelete(
  kind: WorkspaceKind,
): "allowed" | "denied" | "pending" {
  const action = deleteActionForKind(kind);
  if (action === "DELETE_CLASS") {
    return deleteClassPermission.value;
  }
  if (action === "DELETE_INDIVIDUAL") {
    return deleteIndividualPermission.value;
  }
  return deletePropertyPermission.value;
}

function pushMenuItem(
  items: MenuItem[],
  command: MenuCommand,
  label: string,
  state: "allowed" | "denied" | "pending",
): void {
  if (state === "denied") {
    return;
  }
  items.push({
    command,
    label,
    disabled: state === "pending",
  });
}

function pushWatchItem(items: MenuItem[]): void {
  const allowed = watchPermission.value === "allowed";
  items.push({
    command: "watch",
    label: t("watches.menuItem"),
    disabled: !allowed,
    description:
      watchPermission.value === "denied" ? t("watches.forbidden") : undefined,
  });
}

function pushEditTagsItem(items: MenuItem[]): void {
  const allowed = editTagsPermission.value === "allowed";
  items.push({
    command: "edit-tags",
    label: t("tags.menuItem"),
    disabled: !allowed,
    description:
      editTagsPermission.value === "denied"
        ? t("tags.menuForbidden")
        : undefined,
  });
}

watch(
  () => props.target,
  async (target) => {
    if (target === null) {
      dropdownRef.value?.handleClose();
      return;
    }
    if (menuItems.value.length === 0) {
      emit("close");
      return;
    }
    const { clientX, clientY } = target;
    virtualRef.value = {
      getBoundingClientRect: () =>
        new DOMRect(clientX, clientY, 0, 0),
    };
    await nextTick();
    dropdownRef.value?.handleOpen();
    await nextTick();
    focusMenuItem(0);
  },
);

onMounted(() => {
  document.addEventListener("keydown", onDocumentKeydown);
});

onBeforeUnmount(() => {
  document.removeEventListener("keydown", onDocumentKeydown);
});

function menuItemElements(): HTMLElement[] {
  return Array.from(
    document.body.querySelectorAll<HTMLElement>(".el-dropdown-menu__item"),
  );
}

function focusMenuItem(index: number): void {
  const items = menuItemElements();
  if (items.length === 0) {
    return;
  }
  const next = ((index % items.length) + items.length) % items.length;
  items[next]?.focus();
}

function focusedMenuItemIndex(): number {
  const items = menuItemElements();
  const active = document.activeElement;
  if (!(active instanceof HTMLElement)) {
    return -1;
  }
  return items.indexOf(active);
}

function onDocumentKeydown(event: KeyboardEvent): void {
  if (props.target === null) {
    return;
  }
  if (event.key === "Escape" || event.code === "Escape") {
    event.preventDefault();
    dropdownRef.value?.handleClose();
    emit("close");
    return;
  }
  const items = menuItemElements();
  if (items.length === 0) {
    return;
  }
  if (event.key === "ArrowDown") {
    event.preventDefault();
    const current = focusedMenuItemIndex();
    focusMenuItem(current < 0 ? 0 : current + 1);
    return;
  }
  if (event.key === "ArrowUp") {
    event.preventDefault();
    const current = focusedMenuItemIndex();
    focusMenuItem(current < 0 ? items.length - 1 : current - 1);
    return;
  }
  if (event.key === "Enter") {
    const current = focusedMenuItemIndex();
    if (current < 0) {
      return;
    }
    const item = items[current];
    if (item?.getAttribute("aria-disabled") === "true") {
      event.preventDefault();
      return;
    }
    event.preventDefault();
    item?.click();
  }
}

function onVisibleChange(open: boolean): void {
  if (!open) {
    emit("close");
  }
}

async function onCommand(command: string | number | object): Promise<void> {
  const target = props.target;
  if (target === null || typeof command !== "string") {
    return;
  }
  if (command === "create") {
    openCreate(target);
    return;
  }
  if (command === "delete") {
    await runDelete(target.node);
    return;
  }
  if (command === "watch") {
    openWatch(target);
    return;
  }
  if (command === "edit-tags") {
    openEditTags(target);
  }
}

function openWatch(target: ContextMenuTarget): void {
  if (watchPermission.value !== "allowed") {
    return;
  }
  watchTarget.value = {
    iri: target.node.iri,
    entityType: target.node.entityType,
    displayName: target.node.displayName,
  };
  watchOpen.value = true;
}

function openEditTags(target: ContextMenuTarget): void {
  if (editTagsPermission.value !== "allowed") {
    return;
  }
  tagsTarget.value = {
    iri: target.node.iri,
    entityType: target.node.entityType,
    displayName: target.node.displayName,
  };
  tagsOpen.value = true;
}

function openCreate(target: ContextMenuTarget): void {
  if (permissionStateForCreate(props.kind) !== "allowed") {
    return;
  }
  if (props.kind === "individual" && target.source === "tree") {
    createEntityType.value = "NAMED_INDIVIDUAL";
  } else {
    createEntityType.value = kindToEntityType(props.kind);
  }
  createParent.value = {
    iri: target.node.iri,
    label: target.node.displayName,
  };
  createOpen.value = true;
}

async function runDelete(node: EntityNode): Promise<void> {
  if (permissionStateForDelete(props.kind) !== "allowed") {
    return;
  }
  const items = [{ iri: node.iri, label: node.displayName }];
  const confirmed = await confirmDelete(items, t);
  if (!confirmed) {
    return;
  }
  try {
    await deleteEntities.mutateAsync({ iris: [node.iri] });
    if (entityIri.value === node.iri) {
      selectEntity(null);
    }
  } catch (error) {
    if (error instanceof ApiError && error.code === "PERMISSION_DENIED") {
      ElMessage.error(problemMessage(error, t));
      return;
    }
    ElMessage.error(problemMessage(error, t));
  }
}
</script>

<template>
  <el-dropdown
    ref="dropdownRef"
    :virtual-ref="virtualRef ?? undefined"
    virtual-triggering
    trigger="contextmenu"
    placement="bottom-start"
    :show-arrow="false"
    :tabindex="-1"
    role="menu"
    :aria-label="t('entities.menuLabel')"
    @command="onCommand"
    @visible-change="onVisibleChange"
  >
    <span class="entity-context-menu__anchor" />
    <template #dropdown>
      <el-dropdown-menu>
        <el-dropdown-item
          v-for="item in menuItems"
          :key="item.command"
          :command="item.command"
          :disabled="item.disabled"
          :title="item.description"
          :aria-description="item.description"
        >
          {{ item.label }}
        </el-dropdown-item>
      </el-dropdown-menu>
    </template>
  </el-dropdown>

  <CreateEntitiesDialog
    v-model="createOpen"
    :project-id="projectId"
    :entity-type="createEntityType"
    :parent="createParent"
  />

  <WatchDialog
    v-model="watchOpen"
    :project-id="projectId"
    :entity="watchTarget?.iri ?? ''"
    :entity-type="watchTarget?.entityType ?? 'CLASS'"
    :display-name="watchTarget?.displayName ?? ''"
  />

  <EntityTagsSelector
    v-model="tagsOpen"
    :project-id="projectId"
    :entity="tagsTarget?.iri ?? ''"
    :entity-type="tagsTarget?.entityType ?? 'CLASS'"
    :display-name="tagsTarget?.displayName ?? ''"
  />
</template>

<style scoped>
.entity-context-menu__anchor {
  position: fixed;
  width: 0;
  height: 0;
  overflow: hidden;
  pointer-events: none;
}
</style>
