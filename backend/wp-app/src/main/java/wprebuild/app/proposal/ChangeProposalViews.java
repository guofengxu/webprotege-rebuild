package wprebuild.app.proposal;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import wprebuild.app.access.ApiKeyService;
import wprebuild.kernel.id.UserId;

/**
 * Maps stored proposals to list/detail views, including Key name and revocation flags.
 *
 * <p>GateGuard facts: called by {@code ListChangeProposalsHandler}, {@code
 * GetChangeProposalHandler}; Glob found none; no data files; user asked 完成任务卡
 * P8-04-proposal-lifecycle.
 */
@Component
class ChangeProposalViews {

    private final ApiKeyService apiKeys;

    ChangeProposalViews(ApiKeyService apiKeys) {
        this.apiKeys = Objects.requireNonNull(apiKeys, "api keys");
    }

    ChangeProposalPage page(List<ChangeProposal> rows, UserId viewer, int page, int size, long total) {
        Map<UUID, String> names = names(rows);
        List<ChangeProposalItem> items = rows.stream()
                .map(row -> ChangeProposalItem.from(row, viewer, names))
                .toList();
        return new ChangeProposalPage(items, page, size, total);
    }

    ChangeProposalDetail detail(ChangeProposal row, UserId viewer) {
        return ChangeProposalDetail.from(row, viewer, names(List.of(row)));
    }

    private Map<UUID, String> names(List<ChangeProposal> rows) {
        Set<UUID> keyIds = new LinkedHashSet<>();
        for (ChangeProposal row : rows) {
            if (row.apiKeyId() != null) {
                keyIds.add(row.apiKeyId());
            }
        }
        if (keyIds.isEmpty()) {
            return Map.of();
        }
        return apiKeys.existingKeyNames(keyIds);
    }
}
