package com.evpnc.consent.registry.governance;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Contract test verifying the architect-approval-on-head workflow and documentation (RC-01).
 */
class ArchitectApprovalWorkflowTest {

    private static final Pattern USES_PINNED_SHA = Pattern.compile(
            "architect-approval-on-head\\.yml@([0-9a-f]{40})");
    private static final Pattern TEMPLATES_REF_SHA = Pattern.compile(
            "templates-ref:\\s*([0-9a-f]{40})");

    @Test
    void workflowPinsImmutableCommitShaUsesLeastPrivilegeAndRequiredTriggers() throws IOException {
        Path workflowPath = Path.of(".github/workflows/architect-approval.yml");
        assertThat(Files.exists(workflowPath)).isTrue();
        String yaml = Files.readString(workflowPath, StandardCharsets.UTF_8);

        assertThat(yaml)
                .contains("pull_request:")
                .contains("pull_request_review:")
                .contains("issue_comment:")
                .contains("branches: [main]")
                .contains("contents: read")
                .contains("pull-requests: read")
                .contains("issues: read")
                .contains("statuses: write")
                .contains("cancel-in-progress: false")
                .doesNotContain("contents: write");

        Matcher usesMatcher = USES_PINNED_SHA.matcher(yaml);
        Matcher refMatcher = TEMPLATES_REF_SHA.matcher(yaml);
        assertThat(usesMatcher.find()).isTrue();
        assertThat(refMatcher.find()).isTrue();
        assertThat(refMatcher.group(1)).isEqualTo(usesMatcher.group(1));
    }

    @Test
    void documentationSpecifiesExactHeadShaVerdictFormatAndRoles() throws IOException {
        Path docsPath = Path.of("docs/architect-approval-on-head.md");
        assertThat(Files.exists(docsPath)).isTrue();
        String doc = Files.readString(docsPath, StandardCharsets.UTF_8);

        assertThat(doc)
                .contains("architect-approval-on-head")
                .contains("[<role>] VERDICT: <APPROVE|REQUEST_CHANGES|REJECT> head=<full 40-character head SHA>")
                .contains("cicd-devsecops")
                .contains("technology-architect")
                .contains("application-architect")
                .contains("merged-via-gate");
    }
}
