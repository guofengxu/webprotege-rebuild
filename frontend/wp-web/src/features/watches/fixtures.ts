import type { EntityWatchResponse } from "@wp/api-types";

export const PIZZA_WATCH: EntityWatchResponse = {
  entity: "http://ex.org/Pizza",
  entityType: "CLASS",
  displayName: "Pizza",
  watchType: "BRANCH",
};

export const MARGHERITA_WATCH: EntityWatchResponse = {
  entity: "http://ex.org/ont#Margherita",
  entityType: "NAMED_INDIVIDUAL",
  displayName: "Margherita",
  watchType: "ENTITY",
};

export const NONE_WATCH: EntityWatchResponse = {
  entity: PIZZA_WATCH.entity,
  entityType: PIZZA_WATCH.entityType,
  displayName: PIZZA_WATCH.displayName,
  watchType: null,
};

export const MY_WATCHES: EntityWatchResponse[] = [PIZZA_WATCH, MARGHERITA_WATCH];
