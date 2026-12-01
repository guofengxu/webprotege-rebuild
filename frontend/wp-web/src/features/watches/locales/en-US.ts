import type zhCN from "./zh-CN";

const enUS = {
  watches: {
    menuItem: "Watch…",
    dialogTitle: "Set watch",
    dialogLabel: "Choose a watch type",
    entityLabel: "Entity",
    typeLabel: "Watch type",
    none: "Not watching",
    entity: "Entity",
    branch: "Branch",
    noneHint: "Stop receiving change emails for this entity.",
    entityHint: "Notify only when this entity itself changes.",
    branchHint:
      "Notify when this entity or its descendants (including individuals) change.",
    submit: "OK",
    cancel: "Cancel",
    loadError: "Could not load the current watch",
    actionError: "Could not save the watch",
    retry: "Retry",
    listLink: "My watches",
    pageTitle: "My watches",
    listLabel: "My watches list",
    displayName: "Entity",
    entityType: "Type",
    watchType: "Watch type",
    actions: "Actions",
    empty: "You are not watching any entities",
    unwatch: "Unwatch",
    unwatchNamed: "Unwatch {name}",
    unwatchSuccess: "Stopped watching {name}",
    openEntityNamed: "Open entity {name}",
    forbidden: "You do not have permission to watch entities",
    entityTypes: {
      CLASS: "Class",
      OBJECT_PROPERTY: "Object property",
      DATA_PROPERTY: "Data property",
      ANNOTATION_PROPERTY: "Annotation property",
      NAMED_INDIVIDUAL: "Individual",
    },
  },
} satisfies typeof zhCN;

export default enUS;
