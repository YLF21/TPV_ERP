package com.tpverp.tools.migration.preflight;

import static org.assertj.core.api.Assertions.assertThat;

import com.tpverp.tools.migration.MigrationAnalysisReport;
import com.tpverp.tools.migration.ConservativeMigrationPolicyReport;
import com.tpverp.tools.migration.MigrationPolicyFindingCode;
import com.tpverp.tools.migration.MigrationPolicySeverity;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class PreflightReportTest {

    @Test
    void acceptsOnlyAnEmptyCompatibleReadOnlyDestination() throws Exception {
        var counts = emptyOperationalCounts();
        var target = new TargetInspection(165, 0, 0, 1, true, true, true, 0, 0, counts);
        var report = PreflightReport.from(source(), 165, target);

        assertThat(report.accepted()).isTrue();
        assertThat(report.checks()).allMatch(PreflightReport.Check::passed);
        String json = JsonMapper.builder().build().writeValueAsString(report);
        assertThat(json).doesNotContain("private-source-name", "private customer", "C:\\private");
    }

    @Test
    void rejectsOperationalRowsOrAnotherClientSession() {
        var counts = emptyOperationalCounts();
        counts.put("PRODUCTOS", 1L);
        var target = new TargetInspection(165, 0, 0, 1, true, true, true, 0, 1, counts);

        var report = PreflightReport.from(source(), 165, target);

        assertThat(report.accepted()).isFalse();
        assertThat(report.checks())
                .filteredOn(check -> !check.passed())
                .extracting(PreflightReport.Check::code)
                .containsExactlyInAnyOrder("NO_OTHER_CLIENT_SESSIONS", "NO_OPERATIONAL_DATA");
    }

    @Test
    void reportsAPreviousMigrationSeparatelyFromOperationalData() {
        var counts = emptyOperationalCounts();
        counts.put("MIGRACIONES", 1L);
        var target = new TargetInspection(165, 0, 0, 1, true, true, true, 0, 0, counts);

        var report = PreflightReport.from(source(), 165, target);

        assertThat(report.accepted()).isFalse();
        assertThat(report.checks())
                .filteredOn(check -> !check.passed())
                .extracting(PreflightReport.Check::code)
                .containsExactly("NO_PREVIOUS_MIGRATIONS");
    }

    @Test
    void rejectsEachOperationalScopeIncludingDraftsAndCapturedSnapshots() {
        for (var query : TargetSchemaContract.operationalQueries()) {
            if (query.code().equals("MIGRACIONES")) continue;
            var counts = emptyOperationalCounts();
            counts.put(query.code(), 1L);
            var target = new TargetInspection(308, 0, 0, 1, true, true, true, 0, 0, counts);
            var report = PreflightReport.from(source(), 308, target);
            assertThat(report.accepted()).as(query.code()).isFalse();
            assertThat(report.checks()).filteredOn(check -> !check.passed())
                    .extracting(PreflightReport.Check::code).containsExactly("NO_OPERATIONAL_DATA");
        }
    }

    @Test
    void rejectsAggregateSourcePolicyBlockersBeforeWriting() {
        var counts = emptyOperationalCounts();
        var target = new TargetInspection(165, 0, 0, 1, true, true, true, 0, 0, counts);
        var policy = new ConservativeMigrationPolicyReport(Map.of(
                MigrationPolicyFindingCode.VOUCHER_DOCUMENT_NUMBER_DUPLICATE,
                new ConservativeMigrationPolicyReport.Finding(
                        MigrationPolicySeverity.BLOCKING, 2)));

        var report = PreflightReport.from(source(), 165, target, policy);

        assertThat(report.accepted()).isFalse();
        assertThat(report.checks())
                .filteredOn(check -> !check.passed())
                .extracting(PreflightReport.Check::code)
                .containsExactly("SOURCE_POLICY");
        assertThat(report.sourcePolicy().blockingRows()).isEqualTo(2);
    }

    private static LinkedHashMap<String, Long> emptyOperationalCounts() {
        var counts = new LinkedHashMap<String, Long>();
        TargetSchemaContract.operationalQueries().forEach(query -> counts.put(query.code(), 0L));
        return counts;
    }

    private static MigrationAnalysisReport source() {
        return new MigrationAnalysisReport(
                "Migración de datos",
                10,
                20,
                "A".repeat(64),
                "2026-08-20T00:00:00Z",
                Map.of(),
                1,
                1,
                1,
                1,
                0,
                0,
                List.of(),
                List.of());
    }
}
