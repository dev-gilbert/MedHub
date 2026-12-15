import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe,expect,it } from "vitest";
import OutpatientWorkspace from "./OutpatientWorkspace";

describe("OutpatientWorkspace",()=>{
 it("renders the outpatient workflow areas and clinical governance boundary",()=>{
  const call=(async <T,>()=>[] as T) as <T,>(path:string,init?:RequestInit)=>Promise<T>;
  const html=renderToStaticMarkup(createElement(OutpatientWorkspace,{
   facilityId:"00000000-0000-0000-0000-000000000001",
   departments:[{id:"d1",name:"General"}],
   points:[{id:"p1",name:"Reception"}],
   call
  }));
  expect(html).toContain("Reception &amp; queue");
  expect(html).toContain("Triage");
  expect(html).toContain("Encounters");
  expect(html).toContain("Orders &amp; catalog");
  expect(html).toContain("Billing");
  expect(html).toContain("Follow-up");
  expect(html).toContain("Reports");
  expect(html).toContain("does not independently score");
 });
});
