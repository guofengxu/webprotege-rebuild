const enUS = {
  account: {
    pageTitle: "Account settings",
    userId: "User ID",
    displayName: "Display name",
    email: "Email",
    appRoles: "Application roles",
    noRoles: "None",
    tabApiKeys: "API keys",
    tabDevices: "Devices",
    loading: "Loading…",
    loadError: "Could not load data",
    retry: "Retry",
    name: "Name",
    scope: "Scope",
    createdAt: "Created",
    lastUsedAt: "Last used",
    neverUsed: "Never used",
    revoke: "Revoke",
    createApiKey: "Create",
    createApiKeyTitle: "Create API key",
    apiKeyNameRequired: "Enter a name",
    apiKeyScopeRead: "Read",
    apiKeyScopePropose: "Propose",
    apiKeyScopeFull: "Full",
    apiKeyScopeReadHint:
      "Allows safe REST methods (GET, HEAD) and read-only MCP tools.",
    apiKeyScopeProposeHint:
      "Same as Read, and can create change proposals through MCP. Recommended for agents.",
    apiKeyScopeFullHint:
      "Allows all REST and MCP operations, including writing the ontology directly.",
    apiKeyScopeRecommend:
      "For agents, prefer Propose: the key can read and propose changes, but cannot skip confirmation and write the ontology directly.",
    apiKeyScopeFullWarning:
      "This key can modify the ontology directly, without confirmation.",
    apiKeyScopeFullMarker: "No confirmation",
    create: "Create",
    cancel: "Cancel",
    creating: "Creating…",
    issuedTitle: "API key created",
    issuedWarning:
      "This key is shown only once. You will not be able to view the plaintext after closing this dialog.",
    copy: "Copy",
    copySuccess: "Copied",
    copyFailed: "Copy failed. Please copy the key manually.",
    close: "Close",
    revokeApiKeyTitle: "Revoke API key",
    revokeApiKeyMessage:
      "Revoke “{name}”? Requests using this key will fail immediately.",
    revokeApiKeyProposalsHint:
      "Pending change proposals created with this key can no longer be approved.",
    revokeConfirm: "Revoke",
    deviceName: "Device",
    accessExpiresAt: "Access token expires",
    refreshExpiresAt: "Refresh token expires",
    revokeDeviceTitle: "Revoke device",
    revokeDeviceMessage:
      "Revoke device “{name}”? The device will need to sign in again.",
    emptyApiKeys: "No API keys yet",
    emptyDevices: "No signed-in devices",
  },
};

export default enUS;
