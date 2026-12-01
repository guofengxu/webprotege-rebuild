import type { FeatureRoutes } from "@/app/featureRoutes";
import WatchesPage from "./WatchesPage.vue";

export const featureRoutes = {
  project: [
    {
      path: "watches",
      name: "watches",
      component: WatchesPage,
    },
  ],
} satisfies FeatureRoutes;
