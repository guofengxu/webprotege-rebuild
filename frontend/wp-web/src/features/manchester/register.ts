import type { FeatureRegistration } from "@/features/workspace/registry";
import ManchesterTab from "./ManchesterTab.vue";

export const registration: FeatureRegistration = {
  detailTabs: [
    {
      key: "manchester",
      labelKey: "manchester.tab",
      component: ManchesterTab,
    },
  ],
};
