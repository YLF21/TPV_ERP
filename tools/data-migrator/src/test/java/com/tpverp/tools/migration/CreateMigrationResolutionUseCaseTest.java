package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.tpverp.tools.migration.application.AnalyzeBackupUseCase;
import com.tpverp.tools.migration.application.CreateMigrationResolutionUseCase;
import com.tpverp.tools.migration.resolution.MigrationResolutionTemplate;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CreateMigrationResolutionUseCaseTest {

    private static final Path SOURCE = Path.of("source.BHB");
    private static final String HASH = "A".repeat(64);

    @Test
    void sharedSecondaryBarcodesRemainInventoryButDoNotRequireAProductDecision() {
        var policy = mock(ConservativeMigrationPolicyAnalyzer.class);
        when(policy.analyze(SOURCE)).thenReturn(new ConservativeMigrationPolicyReport(Map.of(
                MigrationPolicyFindingCode.CUSTOMER_FISCAL_IDENTIFIER_DUPLICATE,
                new ConservativeMigrationPolicyReport.Finding(MigrationPolicySeverity.BLOCKING, 1),
                MigrationPolicyFindingCode.SHARED_BARCODE_OMITTED,
                new ConservativeMigrationPolicyReport.Finding(MigrationPolicySeverity.WARNING, 2))));
        var generator = mock(MigrationResolutionTemplateGenerator.class);
        var shared = new MigrationResolutionTemplate.ProductIdentifierConflict("token", "SHARED",
                List.of(new MigrationResolutionTemplate.ProductCandidate("A", "First"),
                        new MigrationResolutionTemplate.ProductCandidate("B", "Second")), null);
        var template = new MigrationResolutionTemplate(MigrationResolutionTemplate.FORMAT,
                HASH, "2026-11-28T00:00:00Z", true,
                List.of(new MigrationResolutionTemplate.PartyConflict("party",
                        MigrationResolutionTemplate.PartyKind.CUSTOMER, "1", "Customer", null,
                        null, null)), List.of(shared), List.of());
        when(generator.generate(SOURCE, HASH)).thenReturn(template);

        assertEquals(template, useCase(policy, generator).execute(SOURCE));
    }

    @Test
    void realPrimarySecondaryCollisionCannotBecomeAnOwnerChoice() {
        var policy = mock(ConservativeMigrationPolicyAnalyzer.class);
        when(policy.analyze(SOURCE)).thenReturn(new ConservativeMigrationPolicyReport(Map.of(
                MigrationPolicyFindingCode.PRODUCT_IDENTIFIER_COLLISION,
                new ConservativeMigrationPolicyReport.Finding(MigrationPolicySeverity.BLOCKING, 2))));

        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> useCase(policy, mock(MigrationResolutionTemplateGenerator.class)).execute(SOURCE));
        assertEquals("RESOLUTION_PRODUCT_IDENTIFIERS_BLOCKED", failure.getMessage());
    }

    private static CreateMigrationResolutionUseCase useCase(
            ConservativeMigrationPolicyAnalyzer policy,
            MigrationResolutionTemplateGenerator generator) {
        var analyze = mock(AnalyzeBackupUseCase.class);
        var report = mock(MigrationAnalysisReport.class);
        when(report.sha256()).thenReturn(HASH);
        when(analyze.execute(SOURCE)).thenReturn(report);
        return new CreateMigrationResolutionUseCase(analyze, policy, generator);
    }
}
