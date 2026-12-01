import type { FeatureRegistration } from "@/features/workspace/registry";
import WatchesLink from "./WatchesLink.vue";

export const registration: FeatureRegistration = {
  workspaceToolbar: [WatchesLink],
};
