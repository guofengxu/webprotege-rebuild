import type { FeatureRegistration } from "@/features/workspace/registry";
import ProposalsButton from "./ProposalsButton.vue";

export const registration: FeatureRegistration = {
  workspaceToolbar: [ProposalsButton],
};
