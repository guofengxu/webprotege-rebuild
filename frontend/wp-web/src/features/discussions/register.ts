import type { FeatureRegistration } from "@/features/workspace/registry";
import CommentedEntitiesLink from "./CommentedEntitiesLink.vue";
import EntityDiscussionsTab from "./EntityDiscussionsTab.vue";

export const registration: FeatureRegistration = {
  detailTabs: [
    {
      key: "discussions",
      labelKey: "discussions.entityTab",
      component: EntityDiscussionsTab,
    },
  ],
  workspaceToolbar: [CommentedEntitiesLink],
};
