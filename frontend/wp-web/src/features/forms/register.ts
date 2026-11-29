import type { FeatureRegistration } from "@/features/workspace/registry";
import EntityFormsTab from "./EntityFormsTab.vue";

export const registration: FeatureRegistration = {
  detailTabs: [
    {
      key: "forms",
      labelKey: "forms.entityTab",
      component: EntityFormsTab,
    },
  ],
};
