import type { FeatureRegistration } from "@/features/workspace/registry";
import TagVisibilityControl from "./TagVisibilityControl.vue";

export const registration: FeatureRegistration = {
  hierarchyToolbar: [TagVisibilityControl],
};
