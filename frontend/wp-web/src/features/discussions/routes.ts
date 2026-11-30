import type { FeatureRoutes } from "@/app/featureRoutes";
import CommentedEntitiesPage from "./CommentedEntitiesPage.vue";

export const featureRoutes = {
  project: [
    {
      path: "discussions",
      name: "discussions",
      component: CommentedEntitiesPage,
    },
  ],
} satisfies FeatureRoutes;
