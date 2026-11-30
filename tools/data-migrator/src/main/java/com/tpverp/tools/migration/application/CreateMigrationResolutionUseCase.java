package com.tpverp.tools.migration.application;

import com.tpverp.tools.migration.ConservativeMigrationPolicyAnalyzer;
import com.tpverp.tools.migration.MigrationPolicyFindingCode;
import com.tpverp.tools.migration.MigrationResolutionTemplateGenerator;
import com.tpverp.tools.migration.resolution.MigrationResolutionTemplate;
import java.nio.file.Path;

public final class CreateMigrationResolutionUseCase {

    private final AnalyzeBackupUseCase analyze;
    private final ConservativeMigrationPolicyAnalyzer policy;
    private final MigrationResolutionTemplateGenerator generator;

    public CreateMigrationResolutionUseCase(
            AnalyzeBackupUseCase analyze,
            ConservativeMigrationPolicyAnalyzer policy,
            MigrationResolutionTemplateGenerator generator) {
        this.analyze = analyze;
        this.policy = policy;
        this.generator = generator;
    }

    public MigrationResolutionTemplate execute(Path source) {
        var analysis = analyze.execute(source);
        if (analysis.blockingMalformedRows() > 0) {
            throw new IllegalArgumentException("RESOLUTION_SOURCE_STRUCTURE_BLOCKED");
        }
        var policyReport = policy.analyze(source);
        if (policyReport.accepted()) {
            throw new IllegalArgumentException("RESOLUTION_NOT_REQUIRED");
        }
        // Product identifier collisions cannot be repaired by selecting a barcode owner.
        // Shared secondary barcodes remain informational inventory in the template.
        if (policyReport.count(MigrationPolicyFindingCode.PRODUCT_IDENTIFIER_COLLISION) > 0) {
            throw new IllegalArgumentException("RESOLUTION_PRODUCT_IDENTIFIERS_BLOCKED");
        }
        if (policyReport.count(MigrationPolicyFindingCode.VOUCHER_DOCUMENT_NUMBER_INVALID) > 0
                || policyReport.count(MigrationPolicyFindingCode.VOUCHER_DOCUMENT_NUMBER_DUPLICATE) > 0) {
            throw new IllegalArgumentException("RESOLUTION_VOUCHER_DOCUMENT_NUMBERS_BLOCKED");
        }
        var template = generator.generate(source, analysis.sha256());
        long expectedParties = policyReport.count(
                MigrationPolicyFindingCode.CUSTOMER_FISCAL_IDENTIFIER_MISSING)
                + policyReport.count(MigrationPolicyFindingCode
                        .CUSTOMER_FISCAL_IDENTIFIER_DUPLICATE)
                + policyReport.count(MigrationPolicyFindingCode
                        .SUPPLIER_FISCAL_IDENTIFIER_MISSING)
                + policyReport.count(MigrationPolicyFindingCode
                        .SUPPLIER_FISCAL_IDENTIFIER_DUPLICATE);
        if (template.parties().size() != expectedParties
                || !template.vouchers().isEmpty() || expectedParties != policyReport.blockingRows()) {
            throw new IllegalStateException("RESOLUTION_INVENTORY_MISMATCH");
        }
        return template;
    }
}
