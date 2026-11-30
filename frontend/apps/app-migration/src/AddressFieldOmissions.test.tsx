// @vitest-environment jsdom
import { afterEach, expect, it, vi } from "vitest";
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { AddressFieldOmissions } from "./AddressFieldOmissions";
import { emptyPlan, previewBefore, validateRule } from "./plan";
import { exportColumns } from "./RecipePanel";
import type { MigrationRow, MigrationSource } from "./types";

afterEach(cleanup);
const row: MigrationRow = { sourceRowId:"cliente:7", source:{Pais:"ABCDE",CountryID:""}, result:{},
  changes:[], issues:[], addressFieldOmissionCandidates:[{targetField:"targetCountry", sourceField:"Pais",expectedValue:"ABCDE"}] };
const plan = emptyPlan("copy");
it("limits an omission to one field and one row, previews the literal and allows reversal", () => {
  const change = vi.fn();
  const props = { row, plan, locale:"es" as const, table:"cliente", disabled:false,onChange:change };
  const view = render(<AddressFieldOmissions {...props}/>);
  fireEvent.click(screen.getByRole("button",{name:"Dejar vacío · País"}));
  const next = change.mock.calls[0][0];
  const [rule] = next.rules;
  expect(rule).toMatchObject({type:"ADDRESS_FIELD_OMISSION", table:"cliente", sourceField:"Pais", expectedValue:"ABCDE", selection:{rowIds:["cliente:7"]}});
  expect(validateRule(rule)).toBe(true);
  expect(exportColumns({sourceSha256:"copy",sourceSchemaVersion:"1"} as MigrationSource,next)).toBe(null);
  expect(previewBefore({...row,result:{targetCountry:null}, changes:[{field:"targetCountry",before:"ABCDE",after:null,rule:rule.id}],
    issues:[{code:"ADDRESS_FIELD_OMITTED",severity:"WARNING",field:"targetCountry"}]},"targetCountry")).toBe("ABCDE");
  view.rerender(<AddressFieldOmissions {...props} plan={next} disabled/>);
  fireEvent.click(screen.getByRole("button",{name:"Deshacer omisión · País"}));
  expect(change).toHaveBeenCalledTimes(1);
  view.rerender(<AddressFieldOmissions {...props} plan={next}/>);
  fireEvent.click(screen.getByRole("button",{name:"Deshacer omisión · País"}));
  expect(change.mock.calls[1][0]).toEqual(plan);
  view.rerender(<AddressFieldOmissions {...props} row={{...row,addressFieldOmissionCandidates:[]}}/>);
  expect(screen.queryByRole("button")).toBe(null);
});
