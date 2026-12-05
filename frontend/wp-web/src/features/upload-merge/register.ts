import type { FeatureRegistration } from "@/features/workspace/registry";
import UploadMergeButton from "./UploadMergeButton.vue";

export const registration: FeatureRegistration = {
  workspaceToolbar: [UploadMergeButton],
};
