import type { SettingsTab } from "@/features/settings/settingsTabs";
import ProjectTagsTab from "./ProjectTagsTab.vue";

export const settingsTab = {
  key: "tags",
  labelKey: "tags.settingsTab",
  order: 55,
  component: ProjectTagsTab,
} satisfies SettingsTab;
