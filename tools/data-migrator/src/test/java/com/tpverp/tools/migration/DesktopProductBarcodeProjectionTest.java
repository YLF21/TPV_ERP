package com.tpverp.tools.migration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class DesktopProductBarcodeProjectionTest {
    @Test void inventoriesNinetyThousandProductsOnceThenProjectsWithoutAnyFurtherScan() {
        AtomicInteger scans = new AtomicInteger();
        AtomicInteger visited = new AtomicInteger();
        var projection = DesktopProductBarcodeProjection.inspect(consumer -> {
            scans.incrementAndGet();
            for (int i = 0; i < 90_000; i++) {
                consumer.accept(row(i, "P" + i, i < 17 ? "SHARED" : "BAR" + i));
                visited.incrementAndGet();
            }
        });
        assertThat(projection.groups()).isEqualTo(1);
        for (int i = 0; i < 90_000; i++) {
            var original = row(i, "P" + i, i < 17 ? "SHARED" : "BAR" + i);
            var effective = projection.apply(original);
            assertThat(effective.result().get("targetBarcode")).isEqualTo(i < 17 ? null : "BAR" + i);
            assertThat(effective.result().get("targetCode")).isEqualTo("P" + i);
            assertThat(effective.result().get("NombreES")).isEqualTo("Same name");
            assertThat(effective.result().get("PrecioDetalle")).isEqualTo("12.3400");
            assertThat(original.result().get("targetBarcode")).isEqualTo(i < 17 ? "SHARED" : "BAR" + i);
        }
        assertThat(scans.get()).isEqualTo(1);
        assertThat(visited.get()).isEqualTo(90_000);
    }

    @Test void normalizesLikeWriterButNeverDropsABarThatMatchesAnyPrimary() {
        var rows = List.of(row(1, "P1", " shared "), row(2, "P2", "SHARED"),
                row(3, "P3", "P5"), row(4, "P4", " p5 "), row(5, "P5", "UNIQUE"),
                row(6, "P6", "00123"), row(7, "P7", "123"));
        var projection = DesktopProductBarcodeProjection.inspect(consumer -> rows.forEach(consumer));
        assertThat(projection.groups()).isEqualTo(1);
        assertThat(projection.apply(rows.get(0)).result().get("targetBarcode")).isNull();
        assertThat(projection.apply(rows.get(1)).result().get("targetBarcode")).isNull();
        for (int i = 2; i < rows.size(); i++) assertThat(projection.apply(rows.get(i))).isSameAs(rows.get(i));
    }

    @Test void anyGloballyDuplicatedPrimaryPreventsSuppressingThatWholeBarcodeGroup() {
        var rows = List.of(row(1, "P1", "SHARED"), row(2, "P2", "SHARED"), row(3, " p1 ", "UNIQUE"));
        var projection = DesktopProductBarcodeProjection.inspect(consumer -> rows.forEach(consumer));
        assertThat(projection.groups()).isZero();
        rows.forEach(row -> assertThat(projection.apply(row)).isSameAs(row));
    }

    private static DesktopMigrationTransform.Preview row(int id, String code, String barcode) {
        var source = Map.of("ArticuloID", code, "CodigoBarra", barcode, "NombreES", "Same name", "PrecioDetalle", "12.3400");
        var result = new java.util.LinkedHashMap<>(source);
        result.put("targetCode", code); result.put("targetBarcode", barcode);
        return new DesktopMigrationTransform.Preview("articulo:" + id, source, result, List.of(), List.of());
    }
}
