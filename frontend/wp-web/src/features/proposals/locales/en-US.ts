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
    loadingDetail: "Loading proposal details",
    arguments: "Arguments",
    agentDescription: "Agent note (unverified)",
    openDetail: "View details",
    backToList: "Back to list",
    approve: "Approve",
    reject: "Reject",
    withdraw: "Withdraw",
    resolve: "Resolve",
    cancel: "Cancel",
    approveConfirm: "Approve this proposal?\n{summary}",
    resolveTitle: "Resolve this proposal",
    resolveApplied: "Applied (revision {revision})",
    resolveAbandoned: "Not applied",
    resolveConfirm: "Confirm resolution",
    errors: {
      PERMISSION_DENIED: "You do not have permission for this action",
      FRAME_CHANGED: "This entity was changed somewhere else",
      PROPOSAL_NOT_PENDING: "This proposal is no longer pending",
      PROPOSAL_EXPIRED: "This proposal has expired",
      PROPOSAL_KEY_REVOKED:
        "The API key that created this proposal has been revoked",
      PROPOSAL_NOT_UNKNOWN: "This proposal is not awaiting verification",
      PROPOSAL_VIEW_STALE:
        "The project has been updated; review it again before approving",
    },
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
