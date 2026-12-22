import type zhCN from "./zh-CN";

const enUS = {
  proposals: {
    button: "Pending proposals",
    buttonAria: "Pending proposals, {count}",
    drawerTitle: "Change proposals",
    empty: "No proposals match this filter",
    filter: "Status",
    tool: "Tool",
    summary: "Summary",
    state: "Status",
    proposer: "Proposer",
    apiKey: "Key",
    keyRevoked: "Key revoked",
    createdAt: "Created",
    expiresAt: "Expires",
    basedOnRevision: "Proposed against revision {base}, current revision {current}",
    loading: "Loading proposals",
    tools: {
      propose_create_entities: "Create entities",
      propose_update_entity_frame: "Update entity frame",
      propose_delete_entities: "Delete entities",
    },
    states: {
      PENDING: "Pending",
      EXECUTING: "Executing",
      APPLIED: "Applied",
      FAILED: "Failed",
      REJECTED: "Rejected",
      EXPIRED: "Expired",
      UNKNOWN: "Unknown",
    },
  },
} satisfies typeof zhCN;

export default enUS;
